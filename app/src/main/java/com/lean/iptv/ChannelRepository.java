package com.lean.iptv;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;

/**
 * Stale-while-revalidate channel repository.
 *
 * Catalog, records, and verification queue are main-thread confined.
 * Background workers perform only I/O and return immutable results.
 *
 * Core rule: previously verified channels are displayed IMMEDIATELY on startup
 * regardless of cache age, and are never wiped during automatic or manual refresh.
 * Cache expiry only schedules background revalidation.
 */
public final class ChannelRepository {
    private static final int TIMEOUT_MS = 9000;
    private static final long SAVE_THROTTLE_MS = 10_000L;
    private static final int SAVE_BATCH_SIZE = 20;
    private static final long MANUAL_RECHECK_COOLDOWN_MS = 30_000L;

    private static final ChannelRepository INSTANCE = new ChannelRepository();
    public static ChannelRepository get() { return INSTANCE; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService diskWriter = Executors.newSingleThreadExecutor();
    private final ExecutorService workers = Executors.newFixedThreadPool(3);

    private final Map<String, Channel> catalog = new LinkedHashMap<>();
    private final Map<String, ChannelCache.Record> records = new LinkedHashMap<>();
    private final Set<String> currentPlaylistUrls = new HashSet<>();
    private final Set<String> checkedThisRun = new HashSet<>();
    private final Set<String> busy = new HashSet<>();
    private final Set<String> pendingUrls = new HashSet<>();
    private final Set<String> scheduledRetries = new HashSet<>();
    private final Deque<Channel> pending = new ArrayDeque<>();
    private final Map<String, Integer> sourceChannelCounts = new HashMap<>();

    private final VerificationPolicy policy = new VerificationPolicy();
    private Context appContext;
    private ChannelCache cache;
    private SharedPreferences legacyPrefs;
    private Favorites favorites;
    private Runnable listener;

    private volatile int fetchGeneration;
    private volatile boolean playbackActive;
    private volatile boolean offline;

    private boolean initialized;
    private boolean localLoaded;
    private boolean legacyMigrationPending;
    private boolean loadingPlaylists;
    private boolean dirty;
    private boolean scheduledPublish;
    private int dirtyUpdates;
    private int maxWorkers = 3;
    private long lastPlaylistFetchAt;
    private long lastSaveAt;
    private String priority = Guide.BANGLA;

    List<Channel> playing = Collections.emptyList();

    /** Package-private test hook to simulate a cold process restart in instrumentation tests. */
    void resetForTest() {
        fetchGeneration++;
        ui.removeCallbacksAndMessages(null);
        catalog.clear();
        records.clear();
        currentPlaylistUrls.clear();
        checkedThisRun.clear();
        busy.clear();
        pendingUrls.clear();
        scheduledRetries.clear();
        pending.clear();
        sourceChannelCounts.clear();
        policy.resetSessionHealth();
        listener = null;
        initialized = false;
        localLoaded = false;
        legacyMigrationPending = false;
        loadingPlaylists = false;
        dirty = false;
        scheduledPublish = false;
        dirtyUpdates = 0;
        lastPlaylistFetchAt = 0L;
        lastSaveAt = 0L;
        playbackActive = false;
        offline = false;
    }

    /** Flushes pending background disk writes for deterministic tests. */
    void flushDiskForTest() {
        try {
            diskWriter.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {}
    }

    /**
     * Attaches UI and starts/resumes stale-while-revalidate loading.
     * On cold start, loads persisted verified channels synchronously so the UI
     * renders all previously verified channels immediately on frame 1.
     */
    void start(Context context, Runnable callback, boolean manualReload) {
        listener = callback;
        appContext = context.getApplicationContext();
        favorites = Favorites.get(appContext);

        if (!initialized) {
            initialized = true;
            maxWorkers = computeMaxWorkers(appContext);
            cache = new ChannelCache(appContext.getFilesDir());
            legacyPrefs = appContext.getSharedPreferences("verified", Context.MODE_PRIVATE);
            offline = !isDeviceOnline(appContext);

            LinkedHashMap<String, ChannelCache.Record> loaded = cache.load();
            for (ChannelCache.Record r : loaded.values()) {
                records.put(r.url, r);
                catalog.put(r.url, r.toChannel());
            }
            Map<String, ?> legacy = legacyPrefs.getAll();
            boolean alreadyMigrated = legacyPrefs.getBoolean("_migrated_v2", false);
            legacyMigrationPending = !alreadyMigrated && legacy != null && !legacy.isEmpty();
        }

        // Render cached verified channels immediately before any background work runs.
        if (callback != null) callback.run();

        long now = System.currentTimeMillis();
        if (manualReload) {
            startBackgroundRefresh(true);
        } else if (!localLoaded || legacyMigrationPending) {
            startBackgroundRefresh(false);
        } else if (!offline && !playbackActive && shouldRefreshPlaylists(now)) {
            startBackgroundRefresh(false);
        } else {
            enqueueEligible(false, now);
            pump();
        }
    }

    /** Explicit user-triggered refresh ("আবার যাচাই করুন"). Never clears displayed channels. */
    void manualRefresh(Context context, Runnable callback) {
        start(context, callback, true);
    }

    /** Called periodically from GridActivity to handle connectivity changes & scheduled retries. */
    void onConnectivityTick(Context context, boolean lost) {
        appContext = context.getApplicationContext();
        boolean wasOffline = offline;
        offline = lost;

        if (wasOffline != lost) {
            policy.resetSessionHealth();
            if (!lost) {
                // Connection restored: resume verification and refresh playlists if needed.
                long now = System.currentTimeMillis();
                if (!playbackActive) {
                    if (shouldRefreshPlaylists(now) || !localLoaded) {
                        startBackgroundRefresh(false);
                    } else {
                        enqueueEligible(false, now);
                        pump();
                    }
                }
            }
            return;
        }

        if (!offline && !playbackActive) {
            long now = System.currentTimeMillis();
            if (shouldRefreshPlaylists(now) && !loadingPlaylists) {
                startBackgroundRefresh(false);
            } else {
                enqueueEligible(false, now);
                pump();
            }
        }
    }

    void setOffline(boolean lost) {
        if (offline != lost) {
            offline = lost;
            policy.resetSessionHealth();
        }
    }

    /** Pauses new verification/fetch work during video playback and resumes on return. */
    void setPlaybackActive(boolean active) {
        boolean changed = (playbackActive != active);
        playbackActive = active;
        if (active) {
            save(true);
        } else if (changed && !offline && listener != null) {
            enqueueEligible(false, System.currentTimeMillis());
            pump();
        }
    }

    /** Called when user explicitly deletes a custom source from "নিজের তালিকা". */
    void onCustomSourceRemoved(Context context, String sourceUrl) {
        if (sourceUrl == null || context == null) return;
        appContext = context.getApplicationContext();
        String cacheName = "cache_custom_" + Integer.toHexString(sourceUrl.hashCode()) + ".m3u8";
        File f = new File(appContext.getFilesDir(), cacheName);
        if (f.exists()) f.delete();
        sourceChannelCounts.remove(cacheName);
    }

    private void startBackgroundRefresh(boolean manualReload) {
        if (appContext == null) return;
        final Context app = appContext;
        final int run = ++fetchGeneration;
        loadingPlaylists = true;

        if (manualReload) {
            checkedThisRun.clear();
        }

        final List<PlaylistSource> sources = PlaylistSource.all(app);
        final List<Channel> favChannels = favorites != null
                ? favorites.list() : Collections.emptyList();
        final boolean needLocal = !localLoaded || legacyMigrationPending || manualReload;
        final boolean needRemote = !offline && !playbackActive
                && (manualReload || shouldRefreshPlaylists(System.currentTimeMillis()));

        files.execute(() -> {
            if (needLocal) {
                List<Channel> local = new ArrayList<>();
                Map<String, Integer> localCounts = new HashMap<>();
                for (PlaylistSource s : sources) {
                    String cachedRaw = readFile(new File(app.getFilesDir(), s.cacheFile));
                    List<Channel> parsedCache = M3UParser.parse(cachedRaw);
                    if (!parsedCache.isEmpty()) {
                        localCounts.put(s.cacheFile, parsedCache.size());
                        local.addAll(parsedCache);
                    }
                    if (s.assetFile != null) {
                        List<Channel> assetChannels = M3UParser.parse(readAsset(app, s.assetFile));
                        local.addAll(assetChannels);
                        if (!localCounts.containsKey(s.cacheFile) && !assetChannels.isEmpty()) {
                            localCounts.put(s.cacheFile, assetChannels.size());
                        }
                    }
                }
                local.addAll(favChannels);
                Map<String, ?> legacySnapshot = legacyMigrationPending && legacyPrefs != null
                        ? legacyPrefs.getAll() : null;

                ui.post(() -> {
                    if (fetchGeneration != run) return;
                    sourceChannelCounts.putAll(localCounts);
                    if (legacySnapshot != null && !legacySnapshot.isEmpty()) {
                        Map<String, Channel> lookup = new LinkedHashMap<>();
                        for (Channel c : local) {
                            if (!lookup.containsKey(c.url)) lookup.put(c.url, c);
                        }
                        int imported = ChannelCache.importLegacyVerified(
                                legacySnapshot, lookup, records);
                        if (imported > 0) {
                            for (ChannelCache.Record r : records.values()) {
                                if (!catalog.containsKey(r.url)) {
                                    catalog.put(r.url, r.toChannel());
                                }
                            }
                            markDirty();
                        }
                        legacyMigrationPending = false;
                        if (legacyPrefs != null) {
                            legacyPrefs.edit().putBoolean("_migrated_v2", true).apply();
                        }
                    }
                    localLoaded = true;
                    mergeChannels(local, true, manualReload);
                    if (dirty) save(true);
                });
            }

            boolean fetchedAnyRemote = false;
            if (needRemote) {
                for (PlaylistSource s : sources) {
                    if (fetchGeneration != run || offline || playbackActive) break;
                    if (s.url == null) continue;
                    String raw = fetch(s.url);
                    List<Channel> fresh = M3UParser.parse(raw);
                    if (fresh.isEmpty()) continue;

                    fetchedAnyRemote = true;
                    // Protect cached playlist file from corrupted or severely truncated responses.
                    int prevCount = getCachedSourceCount(app, s.cacheFile, s.assetFile);
                    boolean suspiciouslyTruncated = prevCount >= 20 && fresh.size() < prevCount / 5;
                    if (!suspiciouslyTruncated) {
                        ChannelCache.writeAtomic(new File(app.getFilesDir(), s.cacheFile), raw);
                    }
                    final int freshSize = fresh.size();
                    final boolean updateCount = !suspiciouslyTruncated;
                    ui.post(() -> {
                        if (fetchGeneration != run) return;
                        if (updateCount) sourceChannelCounts.put(s.cacheFile, freshSize);
                        mergeChannels(fresh, true, manualReload);
                    });
                }
            }

            final boolean completedFetch = fetchedAnyRemote || !needRemote;
            ui.post(() -> {
                if (fetchGeneration != run) return;
                loadingPlaylists = false;
                if (completedFetch && needRemote && !offline && !playbackActive) {
                    lastPlaylistFetchAt = System.currentTimeMillis();
                }
                enqueueEligible(manualReload, System.currentTimeMillis());
                publish();
                pump();
            });
        });
    }

    private int getCachedSourceCount(Context app, String cacheFile, String assetFile) {
        String existing = readFile(new File(app.getFilesDir(), cacheFile));
        if (existing != null) {
            int count = M3UParser.parse(existing).size();
            if (count > 0) return count;
        }
        if (assetFile != null) {
            String asset = readAsset(app, assetFile);
            if (asset != null) return M3UParser.parse(asset).size();
        }
        return 0;
    }

    private boolean shouldRefreshPlaylists(long now) {
        if (lastPlaylistFetchAt == 0L) return true;
        long elapsed = now - lastPlaylistFetchAt;
        return elapsed < 0 || elapsed >= policy.playlistRefreshIntervalMs;
    }

    /** Merges incoming playlist channels into catalog WITHOUT ever clearing verified channels. */
    private void mergeChannels(List<Channel> incoming, boolean fromActivePlaylist,
                               boolean forceRecheck) {
        for (Channel c : incoming) {
            if (c == null || c.url == null || c.url.isEmpty()) continue;
            if (fromActivePlaylist) currentPlaylistUrls.add(c.url);
            Channel existing = catalog.get(c.url);
            if (existing == null) {
                catalog.put(c.url, c);
            } else {
                Channel merged = existing.mergeMetadata(c);
                if (merged != existing) {
                    catalog.put(c.url, merged);
                    ChannelCache.Record r = records.get(c.url);
                    if (r != null) {
                        r.updateMetadata(merged);
                        markDirty();
                    }
                }
            }
        }
        enqueueEligible(forceRecheck, System.currentTimeMillis());
        publish();
        pump();
    }

    /** Enqueues channels that need verification or revalidation in priority order. */
    private void enqueueEligible(boolean forceRecheck, long now) {
        List<Channel> priorityFront = new ArrayList<>();
        List<Channel> normalActive = new ArrayList<>();
        List<Channel> unavailableRetries = new ArrayList<>();

        for (Channel c : catalog.values()) {
            if (busy.contains(c.url) || pendingUrls.contains(c.url)) continue;
            ChannelCache.Record r = records.get(c.url);

            boolean eligible;
            if (forceRecheck) {
                if (checkedThisRun.contains(c.url)) {
                    eligible = false;
                } else if (r != null && r.lastCheckedAt > 0
                        && now >= r.lastCheckedAt
                        && (now - r.lastCheckedAt) < MANUAL_RECHECK_COOLDOWN_MS
                        && r.consecutiveFailures == 0) {
                    eligible = false;
                } else {
                    eligible = true;
                }
            } else {
                if (r == null) {
                    eligible = !checkedThisRun.contains(c.url);
                } else {
                    eligible = policy.needsBackgroundCheck(r, now);
                }
            }

            if (!eligible) continue;

            if (r != null && r.isUnavailable()) {
                unavailableRetries.add(c);
            } else if (c.matches(priority)) {
                priorityFront.add(c);
            } else {
                normalActive.add(c);
            }
        }

        // Insert priority tab items at front (preserving catalog order),
        // then normal items, then unavailable retries at the back.
        for (int i = priorityFront.size() - 1; i >= 0; i--) {
            Channel c = priorityFront.get(i);
            pending.addFirst(c);
            pendingUrls.add(c.url);
        }
        for (Channel c : normalActive) {
            pending.addLast(c);
            pendingUrls.add(c.url);
        }
        for (Channel c : unavailableRetries) {
            pending.addLast(c);
            pendingUrls.add(c.url);
        }
    }

    void prioritize(String tab) {
        priority = Guide.ALL.equals(tab) ? Guide.BANGLA : tab;
        if (pending.isEmpty()) {
            pump();
            return;
        }
        List<Channel> first = new ArrayList<>();
        for (Iterator<Channel> it = pending.iterator(); it.hasNext(); ) {
            Channel c = it.next();
            ChannelCache.Record r = records.get(c.url);
            if (c.matches(priority) && (r == null || !r.isUnavailable())) {
                first.add(c);
                it.remove();
            }
        }
        for (int i = first.size() - 1; i >= 0; i--) {
            pending.addFirst(first.get(i));
        }
        pump();
    }

    void stop() {
        listener = null;
        save(true);
    }

    private void pump() {
        while (!offline && !playbackActive && listener != null
                && busy.size() < maxWorkers && !pending.isEmpty()) {
            Channel c = pending.removeFirst();
            pendingUrls.remove(c.url);
            if (!catalog.containsKey(c.url)) continue;
            busy.add(c.url);
            workers.execute(() -> {
                StreamProbe.Result result = StreamProbe.probe(c.url);
                ui.post(() -> handleProbeResult(c, result));
            });
        }
    }

    private void handleProbeResult(Channel c, StreamProbe.Result result) {
        busy.remove(c.url);
        long now = System.currentTimeMillis();
        boolean onlineNow = !offline && isDeviceOnline(appContext);
        if (!onlineNow) offline = true;

        checkedThisRun.add(c.url);

        ChannelCache.Record r = records.get(c.url);
        if (result == StreamProbe.Result.OK) {
            boolean wasVerified = r != null && r.isVerified();
            boolean wasUnavailable = r != null && r.isUnavailable();
            if (r == null) {
                r = ChannelCache.Record.fromChannel(c, ChannelCache.STATE_VERIFIED, now);
                records.put(c.url, r);
            } else {
                r.updateMetadata(c);
            }
            policy.onSuccess(r, wasVerified, wasUnavailable, c.url, now);
            markDirty();
            if (!wasVerified) {
                healFavoritesForVerifiedChannel(c);
            }
            publish();
        } else {
            int totalVerified = countVerified();
            VerificationPolicy.Decision decision =
                    policy.onProbeFailure(r, result, onlineNow, totalVerified, now);

            switch (decision.action) {
                case IGNORED_OFFLINE:
                    // Re-queue for when connectivity returns; do not touch channel state.
                    checkedThisRun.remove(c.url);
                    if (!pendingUrls.contains(c.url)) {
                        pending.addFirst(c);
                        pendingUrls.add(c.url);
                    }
                    break;

                case RETRY_LATER:
                case SUSPENDED_MASS_FAILURE:
                    if (r != null) {
                        markDirty();
                        if (r.isVerified() && decision.retryDelayMs > 0) {
                            scheduleDelayedRetry(c, decision.retryDelayMs);
                        }
                    }
                    break;

                case MARKED_UNAVAILABLE:
                    markDirty();
                    migrateFavoriteIfReplaced(c);
                    publish();
                    break;

                case UNVERIFIED_FAILED:
                default:
                    break;
            }
        }

        save(false);
        pump();
    }

    private void scheduleDelayedRetry(Channel c, long delayMs) {
        if (!scheduledRetries.add(c.url)) return;
        ui.postDelayed(() -> {
            scheduledRetries.remove(c.url);
            if (!catalog.containsKey(c.url)) return;
            if (!offline && !playbackActive && listener != null
                    && !busy.contains(c.url) && !pendingUrls.contains(c.url)) {
                pending.addFirst(c);
                pendingUrls.add(c.url);
                pump();
            }
        }, delayMs);
    }

    /** Called by PlayerActivity when a channel begins playing smoothly. */
    void onPlaybackSuccess(Channel c) {
        if (c == null || c.url == null) return;
        long now = System.currentTimeMillis();
        if (!catalog.containsKey(c.url)) catalog.put(c.url, c);
        ChannelCache.Record r = records.get(c.url);
        boolean wasVerified = r != null && r.isVerified();
        boolean wasUnavailable = r != null && r.isUnavailable();
        if (r == null) {
            r = ChannelCache.Record.fromChannel(c, ChannelCache.STATE_VERIFIED, now);
            records.put(c.url, r);
        } else {
            r.updateMetadata(c);
        }
        policy.onSuccess(r, wasVerified, wasUnavailable, c.url, now);
        markDirty();
        if (!wasVerified) {
            healFavoritesForVerifiedChannel(c);
        }
        save(true);
    }

    /**
     * Called by PlayerActivity on a playback error.
     * NEVER immediately removes a channel from the verified list — records a single
     * signal (if online) and queues background revalidation when returning to the grid.
     */
    void onPlaybackFailure(Channel c) {
        if (c == null || c.url == null) return;
        boolean onlineNow = !offline && isDeviceOnline(appContext);
        ChannelCache.Record r = records.get(c.url);
        if (policy.onPlaybackFailure(r, onlineNow, System.currentTimeMillis())) {
            markDirty();
            if (!busy.contains(c.url) && !pendingUrls.contains(c.url)) {
                pending.addFirst(c);
                pendingUrls.add(c.url);
            }
            save(false);
        }
    }

    // Backwards-compatible aliases
    void success(Channel c) { onPlaybackSuccess(c); }
    void failed(Channel c) { onPlaybackFailure(c); }

    /**
     * If a favorited channel is confirmed broken and another verified working URL exists
     * for the exact same station (same key), migrate the favorite to the working URL.
     * Never deletes favorites when no working replacement exists.
     */
    private void migrateFavoriteIfReplaced(Channel broken) {
        if (favorites == null || !favorites.isFavorite(broken.url)) return;
        Channel replacement = findBestVerifiedByKey(broken.key, broken.url);
        if (replacement != null) {
            favorites.replaceUrl(broken.url, replacement);
        }
    }

    /**
     * If a newly verified channel matches the station key of a currently unavailable
     * favorite, migrate the favorite to the working channel automatically.
     */
    private void healFavoritesForVerifiedChannel(Channel working) {
        if (favorites == null) return;
        for (Channel fav : favorites.list()) {
            if (fav.url.equals(working.url)) continue;
            if (!fav.key.equals(working.key)) continue;
            ChannelCache.Record favRec = records.get(fav.url);
            if (favRec != null && favRec.isUnavailable()) {
                favorites.replaceUrl(fav.url, working);
                break;
            }
        }
    }

    private Channel findBestVerifiedByKey(String key, String excludeUrl) {
        Channel best = null;
        ChannelCache.Record bestRec = null;
        for (Channel c : catalog.values()) {
            if (c.url.equals(excludeUrl) || !c.key.equals(key)) continue;
            ChannelCache.Record r = records.get(c.url);
            if (r == null || !r.isVerified()) continue;
            if (best == null
                    || (r.consecutiveFailures < bestRec.consecutiveFailures)
                    || (r.consecutiveFailures == bestRec.consecutiveFailures
                        && r.lastVerifiedAt > bestRec.lastVerifiedAt)) {
                best = c;
                bestRec = r;
            }
        }
        return best;
    }

    private int countVerified() {
        int count = 0;
        for (ChannelCache.Record r : records.values()) {
            if (r.isVerified()) count++;
        }
        return count;
    }

    private void markDirty() {
        dirty = true;
        dirtyUpdates++;
    }

    private void save(boolean force) {
        if (!dirty || cache == null) return;
        long now = System.currentTimeMillis();
        if (!force && dirtyUpdates < SAVE_BATCH_SIZE && (now - lastSaveAt) < SAVE_THROTTLE_MS) {
            return;
        }

        // Prune only very old (>14 days) unavailable tombstones not in any playlist or favorites.
        if (localLoaded && !loadingPlaylists) {
            for (Iterator<Map.Entry<String, ChannelCache.Record>> it = records.entrySet().iterator();
                 it.hasNext(); ) {
                ChannelCache.Record r = it.next().getValue();
                boolean inPlaylist = currentPlaylistUrls.contains(r.url);
                boolean isFav = favorites != null && favorites.isFavorite(r.url);
                if (policy.shouldPruneUnavailable(r, inPlaylist, isFav, now)) {
                    it.remove();
                    catalog.remove(r.url);
                }
            }
        }

        // Preserve catalog display order when persisting.
        List<ChannelCache.Record> ordered = new ArrayList<>(records.size());
        Set<String> seen = new HashSet<>(records.size());
        for (String url : catalog.keySet()) {
            ChannelCache.Record r = records.get(url);
            if (r != null) {
                ordered.add(r);
                seen.add(url);
            }
        }
        for (ChannelCache.Record r : records.values()) {
            if (!seen.contains(r.url)) ordered.add(r);
        }

        final String snapshot = ChannelCache.serialize(ordered);
        final ChannelCache targetCache = cache;
        dirty = false;
        dirtyUpdates = 0;
        lastSaveAt = now;
        diskWriter.execute(() -> targetCache.writeSnapshot(snapshot));
    }

    private void publish() {
        if (scheduledPublish) return;
        scheduledPublish = true;
        ui.postDelayed(() -> {
            scheduledPublish = false;
            if (listener != null) listener.run();
            if (!scanning()) save(true);
        }, 650);
    }

    boolean scanning() {
        return !offline && !playbackActive && (loadingPlaylists || !pending.isEmpty() || !busy.isEmpty());
    }

    int progress() { return checkedThisRun.size(); }

    /**
     * Stale-while-revalidate visibility:
     * A channel is visible whenever its persisted state is VERIFIED,
     * NEVER hidden simply because its verification timestamp aged past 1 hour.
     */
    boolean active(Channel c) {
        if (c == null || c.url == null) return false;
        ChannelCache.Record r = records.get(c.url);
        return r != null && r.isVerified();
    }

    List<Channel> visible(String tab, String query, boolean recovery, Favorites favs) {
        Map<String, Channel> rows = new LinkedHashMap<>();
        for (Channel c : catalog.values()) {
            if (tab.equals(Guide.FAV)
                    ? (favs == null || !favs.isFavorite(c.url))
                    : !c.matches(tab)) {
                continue;
            }
            if (!query.isEmpty() && !c.search.contains(query)) continue;
            if (recovery == active(c)) continue;

            String dedupeKey = recovery || tab.equals(Guide.FAV) ? c.url : c.key;
            Channel existing = rows.get(dedupeKey);
            if (existing == null || preferCandidate(c, existing, favs)) {
                rows.put(dedupeKey, c);
            }
        }
        List<Channel> out = new ArrayList<>(rows.values());
        Collections.sort(out, (a, b) -> Boolean.compare(b.bangla, a.bangla));
        return out;
    }

    private boolean preferCandidate(Channel candidate, Channel existing, Favorites favs) {
        ChannelCache.Record candRec = records.get(candidate.url);
        ChannelCache.Record existRec = records.get(existing.url);
        int candFails = candRec == null ? 0 : candRec.consecutiveFailures;
        int existFails = existRec == null ? 0 : existRec.consecutiveFailures;
        // Prefer a healthy stream over a stream currently experiencing failures.
        if (candFails == 0 && existFails > 0) return true;
        if (existFails == 0 && candFails > 0) return false;
        // Among equally healthy streams, prefer the favorited URL.
        return favs != null && favs.isFavorite(candidate.url) && !favs.isFavorite(existing.url);
    }

    List<Channel> backups(Channel selected) {
        List<Channel> out = new ArrayList<>();
        if (selected == null) return out;
        for (Channel c : catalog.values()) {
            if (!c.url.equals(selected.url) && c.key.equals(selected.key) && active(c)) {
                out.add(c);
            }
        }
        Collections.sort(out, (a, b) -> {
            ChannelCache.Record ra = records.get(a.url);
            ChannelCache.Record rb = records.get(b.url);
            int fa = ra == null ? 0 : ra.consecutiveFailures;
            int fb = rb == null ? 0 : rb.consecutiveFailures;
            if (fa != fb) return Integer.compare(fa, fb);
            long ta = ra == null ? 0L : ra.lastVerifiedAt;
            long tb = rb == null ? 0L : rb.lastVerifiedAt;
            return Long.compare(tb, ta);
        });
        return out;
    }

    private static int computeMaxWorkers(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.isLowRamDevice()) return 2;
        } catch (Exception ignored) {}
        if (Runtime.getRuntime().maxMemory() < 128L * 1024 * 1024) return 2;
        return 3;
    }

    private static boolean isDeviceOnline(Context ctx) {
        if (ctx == null) return true;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    private String fetch(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.connect();
            if (conn.getResponseCode() != 200) return null;
            return readStream(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String readFile(File f) {
        try {
            if (!f.exists()) return null;
            return readStream(new FileInputStream(f));
        } catch (Exception e) {
            return null;
        }
    }

    private String readAsset(Context ctx, String assetFile) {
        if (assetFile == null) return null;
        try {
            InputStream is = ctx.getAssets().open(assetFile);
            return readStream(is);
        } catch (Exception e) {
            return null;
        }
    }

    private String readStream(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (sb.length() + line.length() > 3000000) return null;
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
