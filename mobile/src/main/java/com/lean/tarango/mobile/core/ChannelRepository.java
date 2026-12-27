package com.lean.tarango.mobile.core;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Independent Local or Global IPTV channel repository:
 *  - Instant stale-while-revalidate startup from persistent ChannelCache
 *  - Parallel batch background verification (16 workers Local / 20 workers Global)
 *  - Automatic 20s transient retry for unverified channels so working links are never missed
 *  - Pauses background verification during playback and resumes cleanly on return
 *  - Independent live Bangla status/checking log per mode
 *  - Global Region/Country/Category live facets
 *  - Registers #EXTVLCOPT and Chrome-UA-rescued headers directly with LocalStreamProxy
 */
public final class ChannelRepository {

    public static final int LOCAL_WORKERS = 16;
    public static final int GLOBAL_WORKERS = 20;
    private static final long SAVE_THROTTLE_MS = 8_000L;
    private static final int SAVE_BATCH_SIZE = 50;
    private static final long MANUAL_RECHECK_COOLDOWN_MS = 30_000L;
    private static final int MAX_PLAYLIST_BYTES = 25_000_000;

    public interface Listener {
        void onRepositoryChanged();
    }

    public interface HeaderSink {
        void onStreamHeaders(String url, StreamProbe.StreamHeaders headers);
    }

    public static final class RegionFacet {
        public final String id;
        public final String label;
        public final int count;

        public RegionFacet(String id, String label, int count) {
            this.id = id;
            this.label = label;
            this.count = count;
        }
    }

    public static final class CountryFacet {
        public final String code;
        public final String label;
        public final int count;

        public CountryFacet(String code, String label, int count) {
            this.code = code;
            this.label = label;
            this.count = count;
        }
    }

    public static final class GlobalFacets {
        public final Map<String, Integer> categoryCounts;
        public final List<RegionFacet> regions;
        public final List<CountryFacet> countries;

        public GlobalFacets(
            Map<String, Integer> categoryCounts,
            List<RegionFacet> regions,
            List<CountryFacet> countries
        ) {
            this.categoryCounts = categoryCounts;
            this.regions = regions;
            this.countries = countries;
        }
    }

    public static final class RepoStatus {
        public final boolean isGlobal;
        public final boolean scanning;
        public final boolean loadingPlaylists;
        public final boolean offline;
        public final boolean paused;
        public final int progress;
        public final int totalCatalog;
        public final int verifiedCount;
        public final int maxWorkers;
        public final String logLine;
        public final boolean removalsSuspended;

        public RepoStatus(
            boolean isGlobal,
            boolean scanning,
            boolean loadingPlaylists,
            boolean offline,
            boolean paused,
            int progress,
            int totalCatalog,
            int verifiedCount,
            int maxWorkers,
            String logLine,
            boolean removalsSuspended
        ) {
            this.isGlobal = isGlobal;
            this.scanning = scanning;
            this.loadingPlaylists = loadingPlaylists;
            this.offline = offline;
            this.paused = paused;
            this.progress = progress;
            this.totalCatalog = totalCatalog;
            this.verifiedCount = verifiedCount;
            this.maxWorkers = maxWorkers;
            this.logLine = logLine;
            this.removalsSuspended = removalsSuspended;
        }
    }

    private final Context appContext;
    private final File dataDir;
    private final boolean isGlobal;
    private final int maxWorkers;
    private final String defaultPriority;
    private final List<PlaylistSource> builtInSources;
    private final boolean includeCustomSources;

    private final ChannelCache cache;
    private final Favorites favorites;
    private final RecentHistory recentHistory;
    private final CustomSources customSources;
    private final VerificationPolicy policy = new VerificationPolicy();

    private final Object lock = new Object();
    private final List<String> catalogOrder = new ArrayList<>();
    private final Map<String, Channel> catalog = new HashMap<>();
    private final Map<String, ChannelCache.Record> records = new HashMap<>();
    private final Set<String> currentPlaylistUrls = new HashSet<>();
    private final Set<String> checkedThisRun = new HashSet<>();
    private final Set<String> busy = new HashSet<>();
    private final Set<String> pendingUrls = new HashSet<>();
    private final Set<String> scheduledRetries = new HashSet<>();
    private final Set<String> transientRetried = new HashSet<>();
    private final Deque<Channel> pending = new ArrayDeque<>();
    private final Map<String, Integer> sourceChannelCounts = new HashMap<>();

    private long fetchGeneration = 0L;
    private boolean localLoaded = false;
    private boolean loadingPlaylists = false;
    private boolean paused;
    private boolean playbackActive = false;
    private boolean offline = false;
    private boolean dirty = false;
    private int dirtyUpdates = 0;
    private long lastPlaylistFetchAt = 0L;
    private long lastSaveAt = 0L;
    private String priority;
    private String lastCheckedName = "";
    private Boolean lastCheckedOk = null;
    private boolean publishScheduled = false;
    private boolean started = false;

    private volatile HeaderSink headerSink;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tarango-io");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService probePool;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tarango-sched");
        t.setDaemon(true);
        return t;
    });

    public ChannelRepository(
        Context ctx,
        File dataDir,
        boolean isGlobal,
        Favorites favorites,
        RecentHistory recentHistory,
        CustomSources customSources
    ) {
        this.appContext = ctx.getApplicationContext();
        this.dataDir = dataDir;
        this.isGlobal = isGlobal;
        this.maxWorkers = isGlobal ? GLOBAL_WORKERS : LOCAL_WORKERS;
        this.defaultPriority = isGlobal ? Guide.ALL : Guide.BANGLA;
        this.priority = this.defaultPriority;
        this.builtInSources = isGlobal ? PlaylistSource.builtInGlobal() : PlaylistSource.builtInLocal();
        this.includeCustomSources = !isGlobal;
        this.paused = isGlobal; // Global starts paused until user switches to Global!
        this.favorites = favorites;
        this.recentHistory = recentHistory;
        this.customSources = customSources;
        this.cache = new ChannelCache(
            dataDir,
            isGlobal ? ChannelCache.GLOBAL_FILE_NAME : ChannelCache.FILE_NAME
        );

        this.probePool = Executors.newFixedThreadPool(maxWorkers, r -> {
            Thread t = new Thread(r, isGlobal ? "tarango-probe-g" : "tarango-probe-l");
            t.setDaemon(true);
            return t;
        });

        // Instant synchronous load of persisted working channels (stale-while-revalidate!)
        synchronized (lock) {
            for (ChannelCache.Record rec : cache.load()) {
                Channel ch = rec.toChannel();
                catalogOrder.add(rec.url);
                catalog.put(rec.url, ch);
                records.put(rec.url, rec);
            }
        }
    }

    public boolean isGlobal() {
        return isGlobal;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void setHeaderSink(HeaderSink sink) {
        this.headerSink = sink;
        if (sink == null) return;
        List<Channel> withHeaders = new ArrayList<>();
        synchronized (lock) {
            for (Channel c : catalog.values()) {
                if (c.hasCustomHeaders()) withHeaders.add(c);
            }
        }
        for (Channel c : withHeaders) {
            sink.onStreamHeaders(c.url, new StreamProbe.StreamHeaders(c.userAgent, c.referer));
        }
    }

    public void start() {
        synchronized (lock) {
            if (started) return;
            started = true;
            offline = !isNetworkOnline();
        }
        for (int i = 0; i < maxWorkers; i++) {
            probePool.execute(this::workerLoop);
        }
        if (!paused) {
            ensureLoadedAndRefresh(false);
        }
    }

    public void setActiveMode(boolean active) {
        boolean shouldStartLoad = false;
        synchronized (lock) {
            paused = !active;
            if (active) {
                offline = !isNetworkOnline();
                if (!localLoaded || shouldRefreshPlaylistsLocked(System.currentTimeMillis())) {
                    shouldStartLoad = true;
                } else {
                    enqueueEligibleLocked(false, System.currentTimeMillis());
                }
                lock.notifyAll();
            }
        }
        if (shouldStartLoad) {
            ensureLoadedAndRefresh(false);
        }
        schedulePublish();
    }

    public void setPlaybackActive(boolean playing) {
        synchronized (lock) {
            if (playbackActive == playing) return;
            playbackActive = playing;
            if (!playing) {
                enqueueEligibleLocked(false, System.currentTimeMillis());
                lock.notifyAll();
            }
        }
        schedulePublish();
    }

    public void onNetworkAvailable() {
        boolean wasOffline;
        synchronized (lock) {
            wasOffline = offline;
            offline = false;
            if (!paused && (wasOffline || shouldRefreshPlaylistsLocked(System.currentTimeMillis()))) {
                enqueueEligibleLocked(false, System.currentTimeMillis());
                lock.notifyAll();
            }
        }
        if (wasOffline && !paused) {
            ensureLoadedAndRefresh(false);
        }
        schedulePublish();
    }

    public void onNetworkLost() {
        synchronized (lock) {
            offline = true;
        }
        schedulePublish();
    }

    public void manualRefresh() {
        synchronized (lock) {
            offline = !isNetworkOnline();
            checkedThisRun.clear();
            transientRetried.clear();
            policy.resetSessionHealth();
        }
        ensureLoadedAndRefresh(true);
        schedulePublish();
    }

    public void prioritize(String tab) {
        synchronized (lock) {
            priority = Guide.ALL.equals(tab) ? defaultPriority : tab;
            if (pending.isEmpty()) return;
            List<Channel> front = new ArrayList<>();
            Deque<Channel> rest = new ArrayDeque<>(pending.size());
            while (!pending.isEmpty()) {
                Channel c = pending.pollFirst();
                ChannelCache.Record r = records.get(c.url);
                boolean unavail = r != null && r.isUnavailable();
                if (c.matchesForMode(priority, isGlobal) && !unavail) {
                    front.add(c);
                } else {
                    rest.addLast(c);
                }
            }
            for (int i = front.size() - 1; i >= 0; i--) {
                rest.addFirst(front.get(i));
            }
            pending.addAll(rest);
        }
    }

    public void reportPlaybackSuccess(Channel ch) {
        if (ch == null || ch.url.isEmpty()) return;
        boolean changed;
        synchronized (lock) {
            if (!catalog.containsKey(ch.url)) {
                catalogOrder.add(ch.url);
                catalog.put(ch.url, ch);
            }
            changed = recordSuccessLocked(ch, System.currentTimeMillis());
            healFavoritesForVerifiedLocked(ch);
        }
        if (changed) schedulePublish();
        flushSnapshotAsync(false);
    }

    public void reportPlaybackFailure(Channel ch) {
        if (ch == null || ch.url.isEmpty()) return;
        boolean shouldSchedule = false;
        synchronized (lock) {
            boolean online = isNetworkOnline();
            ChannelCache.Record r = records.get(ch.url);
            if (policy.onPlaybackFailure(r, online, System.currentTimeMillis())) {
                markDirtyLocked();
                if (scheduledRetries.add(ch.url)) {
                    shouldSchedule = true;
                }
            }
        }
        if (shouldSchedule) {
            scheduler.schedule(() -> {
                synchronized (lock) {
                    scheduledRetries.remove(ch.url);
                    Channel c = catalog.get(ch.url);
                    if (c != null && !busy.contains(c.url) && pendingUrls.add(c.url)) {
                        pending.addFirst(c);
                        lock.notifyAll();
                    }
                }
            }, VerificationPolicy.DEFINITE_RETRY_DELAY_MS + 1000L, TimeUnit.MILLISECONDS);
        }
        flushSnapshotAsync(false);
    }

    public boolean addCustomSource(String name, String url) {
        if (customSources == null) return false;
        if (!customSources.add(name, url)) return false;
        ensureLoadedAndRefresh(false);
        return true;
    }

    public boolean removeCustomSource(String url) {
        if (customSources == null) return false;
        String cacheFile = customSources.remove(url);
        if (cacheFile == null) return false;
        new File(dataDir, cacheFile).delete();
        ensureLoadedAndRefresh(false);
        return true;
    }

    public void flushNow() {
        flushSnapshotAsync(true);
    }

    public Channel findByUrl(String url) {
        if (url == null) return null;
        synchronized (lock) {
            return catalog.get(url);
        }
    }

    public List<Channel> backups(String selectedUrl, String selectedKey) {
        List<Channel> candidates = new ArrayList<>();
        synchronized (lock) {
            for (String u : catalogOrder) {
                Channel c = catalog.get(u);
                if (c != null && !c.url.equals(selectedUrl) && c.key.equals(selectedKey) && activeLocked(c.url)) {
                    candidates.add(c);
                }
            }
            Collections.sort(candidates, (a, b) -> {
                ChannelCache.Record ra = records.get(a.url);
                ChannelCache.Record rb = records.get(b.url);
                int fa = ra != null ? ra.consecutiveFailures : 0;
                int fb = rb != null ? rb.consecutiveFailures : 0;
                if (fa != fb) return Integer.compare(fa, fb);
                long ta = ra != null ? ra.lastVerifiedAt : 0L;
                long tb = rb != null ? rb.lastVerifiedAt : 0L;
                return Long.compare(tb, ta);
            });
        }
        return candidates;
    }

    public List<Channel> visibleFiltered(
        String tab,
        String rawQuery,
        boolean recovery,
        String regionFilter,
        String countryFilter
    ) {
        String query = Guide.searchKey(rawQuery);
        String effectiveTab = query.isEmpty() ? tab : Guide.ALL;
        String regionF = regionFilter != null ? regionFilter.trim() : "";
        String countryF = countryFilter != null ? countryFilter.trim().toUpperCase(Locale.ROOT) : "";

        // Recent tab draws straight from RecentHistory (respecting search query)
        if (Guide.RECENT.equals(effectiveTab) && !recovery) {
            List<Channel> recent = recentHistory != null
                ? recentHistory.listForMode(isGlobal)
                : Collections.<Channel>emptyList();
            List<Channel> out = new ArrayList<>(recent.size());
            for (Channel c : recent) {
                if (!countryF.isEmpty() && !c.country.equals(countryF)) continue;
                if (countryF.isEmpty() && !regionF.isEmpty() && !c.region.equals(regionF)) continue;
                if (!query.isEmpty() && !c.search.contains(query)) continue;
                out.add(c);
            }
            return out;
        }

        List<Channel> out = new ArrayList<>();
        synchronized (lock) {
            List<String> rowOrder = new ArrayList<>();
            Map<String, Channel> rows = new HashMap<>();

            for (String url : catalogOrder) {
                Channel c = catalog.get(url);
                if (c == null) continue;
                if (recovery == activeLocked(c.url)) continue;

                if (!countryF.isEmpty()) {
                    if (!c.country.equals(countryF)) continue;
                } else if (!regionF.isEmpty() && !c.region.equals(regionF)) {
                    continue;
                }

                boolean tabOk = Guide.FAV.equals(effectiveTab)
                    ? favorites.isFavorite(c.url)
                    : c.matchesForMode(effectiveTab, isGlobal);
                if (!tabOk) continue;

                if (!query.isEmpty() && !c.search.contains(query)) continue;

                String dedupeKey = (recovery || Guide.FAV.equals(effectiveTab)) ? c.url : c.key;
                Channel existing = rows.get(dedupeKey);
                if (existing != null) {
                    if (preferCandidateLocked(c, existing)) {
                        rows.put(dedupeKey, c);
                    }
                } else {
                    rowOrder.add(dedupeKey);
                    rows.put(dedupeKey, c);
                }
            }

            for (String k : rowOrder) {
                Channel c = rows.get(k);
                if (c != null) out.add(c);
            }
        }

        if (!isGlobal) {
            Collections.sort(out, (a, b) -> Boolean.compare(b.bangla, a.bangla));
        }
        return out;
    }

    public Map<String, Integer> localCategoryCounts(String rawQuery, boolean recovery) {
        String query = Guide.searchKey(rawQuery);
        Map<String, Integer> counts = new HashMap<>();
        if (recentHistory != null && !recovery) {
            counts.put(Guide.RECENT, recentHistory.countForMode(false));
        }
        synchronized (lock) {
            Set<String> seenKeys = new HashSet<>();
            for (String url : catalogOrder) {
                Channel c = catalog.get(url);
                if (c == null) continue;
                if (recovery == activeLocked(c.url)) continue;
                if (!query.isEmpty() && !c.search.contains(query)) continue;
                String dk = recovery ? c.url : c.key;
                if (!seenKeys.add(dk)) continue;

                inc(counts, Guide.ALL);
                if (c.bangla) inc(counts, Guide.BANGLA);
                if (favorites.isFavorite(c.url)) inc(counts, Guide.FAV);
                inc(counts, c.topic);
            }
        }
        return counts;
    }

    public GlobalFacets globalFacets(String regionFilter, String countryFilter, String rawQuery, boolean recovery) {
        String query = Guide.searchKey(rawQuery);
        String regionF = regionFilter != null ? regionFilter.trim() : "";
        String countryF = countryFilter != null ? countryFilter.trim().toUpperCase(Locale.ROOT) : "";

        Map<String, Integer> regionCounts = new HashMap<>();
        Map<String, Integer> countryCounts = new HashMap<>();
        Map<String, Integer> categoryCounts = new HashMap<>();
        if (recentHistory != null && !recovery) {
            categoryCounts.put(Guide.RECENT, recentHistory.countForMode(true));
        }
        int totalMatchingQuery = 0;

        synchronized (lock) {
            Set<String> seenKeys = new HashSet<>();
            for (String url : catalogOrder) {
                Channel c = catalog.get(url);
                if (c == null) continue;
                if (recovery == activeLocked(c.url)) continue;
                if (!query.isEmpty() && !c.search.contains(query)) continue;
                String dk = recovery ? c.url : c.key;
                if (!seenKeys.add(dk)) continue;

                totalMatchingQuery++;
                if (!c.region.isEmpty()) {
                    inc(regionCounts, c.region);
                }
                if (!c.country.isEmpty() && (regionF.isEmpty() || c.region.equals(regionF))) {
                    inc(countryCounts, c.country);
                }

                boolean geoOk = !countryF.isEmpty()
                    ? c.country.equals(countryF)
                    : (regionF.isEmpty() || c.region.equals(regionF));
                if (geoOk) {
                    inc(categoryCounts, Guide.ALL);
                    if (favorites.isFavorite(c.url)) inc(categoryCounts, Guide.FAV);
                    for (String tp : c.globalTopics) {
                        inc(categoryCounts, tp);
                    }
                }
            }
        }

        List<RegionFacet> regions = new ArrayList<>(Guide.GLOBAL_REGIONS.length);
        for (String[] pair : Guide.GLOBAL_REGIONS) {
            String id = pair[0];
            String label = pair[1];
            int count = id.isEmpty() ? totalMatchingQuery : getOrZero(regionCounts, id);
            regions.add(new RegionFacet(id, label, count));
        }

        List<CountryFacet> countries = new ArrayList<>(countryCounts.size());
        for (Map.Entry<String, Integer> e : countryCounts.entrySet()) {
            countries.add(new CountryFacet(e.getKey(), Guide.countryDisplayLabel(e.getKey()), e.getValue()));
        }
        Collections.sort(countries, (a, b) -> {
            int cmp = Integer.compare(b.count, a.count);
            return cmp != 0 ? cmp : a.code.compareTo(b.code);
        });

        return new GlobalFacets(categoryCounts, regions, countries);
    }

    public RepoStatus getStatus() {
        synchronized (lock) {
            return new RepoStatus(
                isGlobal,
                scanningLocked(),
                loadingPlaylists,
                offline,
                paused,
                checkedThisRun.size(),
                catalog.size(),
                countVerifiedLocked(),
                maxWorkers,
                buildLogLineLocked(),
                policy.isRemovalsSuspended()
            );
        }
    }

    // ---------- Playlist Loading & Worker Pipeline ----------

    private void ensureLoadedAndRefresh(boolean forceRecheck) {
        final long gen;
        final List<PlaylistSource> sources;
        synchronized (lock) {
            fetchGeneration++;
            gen = fetchGeneration;
            loadingPlaylists = true;
            sources = new ArrayList<>(builtInSources);
            if (includeCustomSources && customSources != null) {
                sources.addAll(customSources.asSources());
            }
        }
        schedulePublish();

        ioPool.execute(() -> {
            // 1. Instant local disk/bundled seed load
            for (PlaylistSource src : sources) {
                String cachedRaw = ChannelCache.readTextFile(new File(dataDir, src.cacheFile));
                String raw = cachedRaw != null ? cachedRaw : readAsset(src.assetFile);
                if (raw != null && !raw.isEmpty()) {
                    List<Channel> parsed = M3UParser.parse(raw);
                    if (!parsed.isEmpty()) {
                        synchronized (lock) {
                            sourceChannelCounts.put(src.cacheFile, parsed.size());
                            mergeChannelsLocked(parsed, true, forceRecheck);
                        }
                        registerHeadersBatch(parsed);
                        schedulePublish();
                    }
                }
            }
            synchronized (lock) {
                localLoaded = true;
                lock.notifyAll();
            }

            // 2. Fetch fresh remote playlists when online
            if (!isNetworkOnline()) {
                synchronized (lock) {
                    offline = true;
                    if (gen == fetchGeneration) loadingPlaylists = false;
                }
                schedulePublish();
                return;
            }

            for (PlaylistSource src : sources) {
                if (src.url == null || src.url.isEmpty()) continue;
                String fetched = fetchRemotePlaylist(src.url);
                if (fetched == null || fetched.trim().isEmpty()) continue;
                List<Channel> parsed = M3UParser.parse(fetched);
                if (parsed.isEmpty()) continue;

                // Protect against truncated/corrupted upstream playlists (mass-drop guard)
                int prevCount;
                synchronized (lock) {
                    Integer pc = sourceChannelCounts.get(src.cacheFile);
                    prevCount = pc != null ? pc : 0;
                }
                if (prevCount >= 20 && parsed.size() < Math.max(5, prevCount / 5)) {
                    continue;
                }

                ChannelCache.writeAtomic(new File(dataDir, src.cacheFile), fetched);
                synchronized (lock) {
                    sourceChannelCounts.put(src.cacheFile, parsed.size());
                    mergeChannelsLocked(parsed, true, forceRecheck);
                }
                registerHeadersBatch(parsed);
                schedulePublish();
            }

            synchronized (lock) {
                if (gen == fetchGeneration) {
                    loadingPlaylists = false;
                    lastPlaylistFetchAt = System.currentTimeMillis();
                }
                lock.notifyAll();
            }
            flushSnapshotAsync(false);
            schedulePublish();
        });
    }

    private void workerLoop() {
        while (true) {
            Channel ch;
            synchronized (lock) {
                while (paused || playbackActive || offline || pending.isEmpty()) {
                    try {
                        lock.wait(3000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                ch = pending.pollFirst();
                if (ch == null) continue;
                pendingUrls.remove(ch.url);
                if (!busy.add(ch.url)) continue;
            }

            StreamProbe.StreamHeaders hdrs = new StreamProbe.StreamHeaders(ch.userAgent, ch.referer);
            StreamProbe.Outcome outcome = StreamProbe.probeWithHeaders(ch.url, hdrs);

            if (outcome.result == StreamProbe.ProbeResult.OK && outcome.rescuedHeaders != null) {
                Channel rescued = new Channel(
                    ch.name, ch.url, ch.group, ch.logo, ch.country,
                    outcome.rescuedHeaders.userAgent, outcome.rescuedHeaders.referer
                );
                ch = rescued;
                HeaderSink sink = this.headerSink;
                if (sink != null) {
                    sink.onStreamHeaders(ch.url, outcome.rescuedHeaders);
                }
            }

            final Channel finalCh = ch;
            boolean uiChanged = false;
            long scheduleRetryMs = 0L;
            boolean shouldTransientRetryUnverified = false;

            synchronized (lock) {
                busy.remove(finalCh.url);
                checkedThisRun.add(finalCh.url);
                lastCheckedName = finalCh.title;
                lastCheckedOk = (outcome.result == StreamProbe.ProbeResult.OK);

                long now = System.currentTimeMillis();
                boolean online = isNetworkOnline();
                if (!online) offline = true;

                if (outcome.result == StreamProbe.ProbeResult.OK) {
                    catalog.put(finalCh.url, finalCh);
                    uiChanged = recordSuccessLocked(finalCh, now);
                    healFavoritesForVerifiedLocked(finalCh);
                } else {
                    ChannelCache.Record rec = records.get(finalCh.url);
                    int verifiedCount = countVerifiedLocked();
                    VerificationPolicy.Decision d = policy.onProbeFailure(
                        rec, outcome.result, online, verifiedCount, now
                    );
                    if (rec != null) {
                        markDirtyLocked();
                    }
                    if (d.action == VerificationPolicy.Action.MARKED_UNAVAILABLE) {
                        migrateFavoriteIfReplacedLocked(finalCh);
                        uiChanged = true;
                    } else if (d.action == VerificationPolicy.Action.RETRY_LATER
                        && d.retryDelayMs > 0
                        && d.retryDelayMs <= 120_000L
                        && scheduledRetries.add(finalCh.url)) {
                        scheduleRetryMs = d.retryDelayMs;
                    } else if (d.action == VerificationPolicy.Action.UNVERIFIED_FAILED
                        && outcome.result == StreamProbe.ProbeResult.TRANSIENT_FAILURE
                        && transientRetried.add(finalCh.url)) {
                        shouldTransientRetryUnverified = true;
                    }
                }
            }

            if (scheduleRetryMs > 0L) {
                scheduler.schedule(() -> {
                    synchronized (lock) {
                        scheduledRetries.remove(finalCh.url);
                        Channel c = catalog.get(finalCh.url);
                        if (c != null && !busy.contains(c.url) && pendingUrls.add(c.url)) {
                            pending.addLast(c);
                            lock.notifyAll();
                        }
                    }
                }, scheduleRetryMs + 1000L, TimeUnit.MILLISECONDS);
            } else if (shouldTransientRetryUnverified) {
                scheduler.schedule(() -> {
                    synchronized (lock) {
                        Channel c = catalog.get(finalCh.url);
                        if (c != null && !records.containsKey(c.url)
                            && !busy.contains(c.url) && pendingUrls.add(c.url)) {
                            pending.addLast(c);
                            lock.notifyAll();
                        }
                    }
                }, 20_000L, TimeUnit.MILLISECONDS);
            }

            if (uiChanged || (checkedThisRun.size() % 4 == 0)) {
                schedulePublish();
            }
            flushSnapshotAsync(false);
        }
    }

    private void registerHeadersBatch(List<Channel> channels) {
        HeaderSink sink = this.headerSink;
        if (sink == null) return;
        for (Channel c : channels) {
            if (c.hasCustomHeaders()) {
                sink.onStreamHeaders(c.url, new StreamProbe.StreamHeaders(c.userAgent, c.referer));
            }
        }
    }

    private void mergeChannelsLocked(List<Channel> incoming, boolean fromActive, boolean forceRecheck) {
        for (Channel c : incoming) {
            if (c == null || c.url.isEmpty()) continue;
            if (fromActive) currentPlaylistUrls.add(c.url);
            Channel existing = catalog.get(c.url);
            if (existing != null) {
                Channel merged = existing.mergeMetadata(c);
                if (merged != null) {
                    ChannelCache.Record rec = records.get(c.url);
                    if (rec != null && rec.updateMetadata(merged)) {
                        markDirtyLocked();
                    }
                    catalog.put(c.url, merged);
                }
            } else {
                catalogOrder.add(c.url);
                catalog.put(c.url, c);
            }
        }
        enqueueEligibleLocked(forceRecheck, System.currentTimeMillis());
        lock.notifyAll();
    }

    private void enqueueEligibleLocked(boolean forceRecheck, long now) {
        List<Channel> priorityFront = new ArrayList<>();
        List<Channel> normalActive = new ArrayList<>();
        List<Channel> unavailRetries = new ArrayList<>();

        for (String url : catalogOrder) {
            if (busy.contains(url) || pendingUrls.contains(url)) continue;
            Channel ch = catalog.get(url);
            if (ch == null) continue;
            ChannelCache.Record rec = records.get(url);

            boolean eligible;
            if (forceRecheck) {
                if (checkedThisRun.contains(url)) {
                    eligible = false;
                } else if (rec != null) {
                    eligible = !(rec.lastCheckedAt > 0
                        && now >= rec.lastCheckedAt
                        && (now - rec.lastCheckedAt) < MANUAL_RECHECK_COOLDOWN_MS
                        && rec.consecutiveFailures == 0);
                } else {
                    eligible = true;
                }
            } else if (rec != null) {
                eligible = policy.needsBackgroundCheck(rec, now);
            } else {
                eligible = !checkedThisRun.contains(url);
            }

            if (!eligible) continue;

            if (rec != null && rec.isUnavailable()) {
                unavailRetries.add(ch);
            } else if (ch.matchesForMode(priority, isGlobal)) {
                priorityFront.add(ch);
            } else {
                normalActive.add(ch);
            }
        }

        for (int i = priorityFront.size() - 1; i >= 0; i--) {
            Channel ch = priorityFront.get(i);
            pendingUrls.add(ch.url);
            pending.addFirst(ch);
        }
        for (Channel ch : normalActive) {
            pendingUrls.add(ch.url);
            pending.addLast(ch);
        }
        for (Channel ch : unavailRetries) {
            pendingUrls.add(ch.url);
            pending.addLast(ch);
        }
    }

    private boolean recordSuccessLocked(Channel ch, long now) {
        ChannelCache.Record prev = records.get(ch.url);
        boolean wasVerified = prev != null && prev.isVerified();
        boolean wasUnavailable = prev != null && prev.isUnavailable();
        ChannelCache.Record rec = prev != null ? prev : ChannelCache.Record.fromChannel(ch, ChannelCache.STATE_VERIFIED, now);
        rec.updateMetadata(ch);
        policy.onSuccess(rec, wasVerified, wasUnavailable, ch.url, now);
        records.put(ch.url, rec);
        markDirtyLocked();
        return !wasVerified;
    }

    private void migrateFavoriteIfReplacedLocked(Channel broken) {
        if (!favorites.isFavorite(broken.url)) return;
        Channel replacement = findBestVerifiedByKeyLocked(broken.key, broken.url);
        if (replacement != null) {
            favorites.replaceUrl(broken.url, replacement);
        }
    }

    private void healFavoritesForVerifiedLocked(Channel working) {
        for (Channel fav : favorites.list()) {
            if (fav.url.equals(working.url) || !fav.key.equals(working.key)) continue;
            ChannelCache.Record rec = records.get(fav.url);
            if (rec != null && rec.isUnavailable()) {
                favorites.replaceUrl(fav.url, working);
                break;
            }
        }
    }

    private Channel findBestVerifiedByKeyLocked(String key, String excludeUrl) {
        Channel bestCh = null;
        ChannelCache.Record bestRec = null;
        for (String u : catalogOrder) {
            Channel c = catalog.get(u);
            if (c == null || c.url.equals(excludeUrl) || !c.key.equals(key)) continue;
            ChannelCache.Record r = records.get(u);
            if (r == null || !r.isVerified()) continue;
            if (bestRec == null
                || r.consecutiveFailures < bestRec.consecutiveFailures
                || (r.consecutiveFailures == bestRec.consecutiveFailures && r.lastVerifiedAt > bestRec.lastVerifiedAt)) {
                bestCh = c;
                bestRec = r;
            }
        }
        return bestCh;
    }

    private boolean preferCandidateLocked(Channel cand, Channel exist) {
        ChannelCache.Record rc = records.get(cand.url);
        ChannelCache.Record re = records.get(exist.url);
        int cf = rc != null ? rc.consecutiveFailures : 0;
        int ef = re != null ? re.consecutiveFailures : 0;
        if (cf == 0 && ef > 0) return true;
        if (ef == 0 && cf > 0) return false;
        return favorites.isFavorite(cand.url) && !favorites.isFavorite(exist.url);
    }

    private boolean activeLocked(String url) {
        ChannelCache.Record r = records.get(url);
        return r != null && r.isVerified();
    }

    private int countVerifiedLocked() {
        int c = 0;
        for (ChannelCache.Record r : records.values()) {
            if (r.isVerified()) c++;
        }
        return c;
    }

    private boolean scanningLocked() {
        return !offline && !playbackActive && !paused
            && (loadingPlaylists || !pending.isEmpty() || !busy.isEmpty());
    }

    private boolean shouldRefreshPlaylistsLocked(long now) {
        if (lastPlaylistFetchAt == 0L) return true;
        long elapsed = now - lastPlaylistFetchAt;
        return elapsed < 0L || elapsed >= VerificationPolicy.PLAYLIST_REFRESH_INTERVAL_MS;
    }

    private void markDirtyLocked() {
        dirty = true;
        dirtyUpdates++;
    }

    private String buildLogLineLocked() {
        int verified = countVerifiedLocked();
        int total = catalog.size();
        int checked = checkedThisRun.size();
        String prefix = isGlobal ? "বিশ্ব" : "স্থানীয়";

        if (offline) {
            return "ইন্টারনেট নেই · ক্যাশ থেকে " + Guide.digits(verified) + "টি " + prefix + " চ্যানেল";
        }
        if (policy.isRemovalsSuspended()) {
            return "নেটওয়ার্ক সমস্যা — চ্যানেল সরানো স্থগিত · সচল " + Guide.digits(verified) + "টি";
        }
        if (playbackActive) {
            return "প্লেব্যাক চলছে — ব্যাকগ্রাউন্ড যাচাই বিরতিতে · সচল " + Guide.digits(verified) + "টি";
        }
        if (loadingPlaylists && total == 0) {
            return isGlobal
                ? "বিশ্ব তালিকা (iptv-org) ডাউনলোড হচ্ছে…"
                : "চ্যানেল তালিকা লোড হচ্ছে…";
        }
        if (scanningLocked()) {
            String tail = "";
            if (!lastCheckedName.isEmpty()) {
                String mark = Boolean.TRUE.equals(lastCheckedOk) ? "✓"
                    : (Boolean.FALSE.equals(lastCheckedOk) ? "×" : "…");
                tail = " · " + mark + " " + lastCheckedName;
            }
            int denom = Math.max(total, checked);
            return "যাচাই (" + Guide.digits(maxWorkers) + "x) · "
                + Guide.digits(checked) + "/" + Guide.digits(denom)
                + " · সচল " + Guide.digits(verified) + "টি" + tail;
        }
        return prefix + " যাচাই সম্পন্ন · সচল " + Guide.digits(verified)
            + "টি (মোট " + Guide.digits(total) + "টি)";
    }

    private void flushSnapshotAsync(boolean force) {
        final String snapshot;
        synchronized (lock) {
            if (!dirty) return;
            long now = System.currentTimeMillis();
            if (!force && dirtyUpdates < SAVE_BATCH_SIZE && (now - lastSaveAt) < SAVE_THROTTLE_MS) {
                return;
            }
            if (localLoaded && !loadingPlaylists) {
                List<String> toPrune = new ArrayList<>();
                for (Map.Entry<String, ChannelCache.Record> e : records.entrySet()) {
                    if (policy.shouldPruneUnavailable(
                        e.getValue(),
                        currentPlaylistUrls.contains(e.getKey()),
                        favorites.isFavorite(e.getKey()),
                        now
                    )) {
                        toPrune.add(e.getKey());
                    }
                }
                for (String u : toPrune) {
                    records.remove(u);
                    catalog.remove(u);
                    catalogOrder.remove(u);
                }
            }
            List<ChannelCache.Record> ordered = new ArrayList<>(records.size());
            Set<String> seen = new HashSet<>(records.size());
            for (String u : catalogOrder) {
                ChannelCache.Record r = records.get(u);
                if (r != null) {
                    ordered.add(r);
                    seen.add(u);
                }
            }
            for (ChannelCache.Record r : records.values()) {
                if (!seen.contains(r.url)) ordered.add(r);
            }
            snapshot = ChannelCache.serialize(ordered);
            dirty = false;
            dirtyUpdates = 0;
            lastSaveAt = now;
        }
        ioPool.execute(() -> cache.writeSnapshot(snapshot));
    }

    private void schedulePublish() {
        synchronized (lock) {
            if (publishScheduled) return;
            publishScheduled = true;
        }
        mainHandler.postDelayed(() -> {
            synchronized (lock) {
                publishScheduled = false;
            }
            for (Listener l : listeners) {
                l.onRepositoryChanged();
            }
        }, 180L);
    }

    private String readAsset(String assetFile) {
        if (assetFile == null || assetFile.isEmpty()) return null;
        try {
            AssetManager am = appContext.getAssets();
            try (InputStream is = am.open(assetFile)) {
                byte[] bytes = ChannelCache.readAllBytes(is, MAX_PLAYLIST_BYTES);
                return new String(bytes, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static String fetchRemotePlaylist(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", StreamProbe.USER_AGENT);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                byte[] bytes = ChannelCache.readAllBytes(is, MAX_PLAYLIST_BYTES);
                return new String(bytes, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    public boolean isNetworkOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    private static void inc(Map<String, Integer> map, String key) {
        Integer cur = map.get(key);
        map.put(key, cur == null ? 1 : cur + 1);
    }

    private static int getOrZero(Map<String, Integer> map, String key) {
        Integer v = map.get(key);
        return v != null ? v : 0;
    }
}
