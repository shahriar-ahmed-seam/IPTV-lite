package com.lean.iptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;

/** Catalog and queue are main-thread confined. Workers only return immutable results. */
public final class ChannelRepository {
    private static final int TIMEOUT_MS = 9000;
    private static final long FRESH = 60 * 60 * 1000L;
    private static final ChannelRepository INSTANCE = new ChannelRepository();
    public static ChannelRepository get() { return INSTANCE; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService workers = Executors.newFixedThreadPool(3);
    private final Map<String,Channel> catalog = new LinkedHashMap<>();
    private final Map<String,Long> good = new HashMap<>();
    private final Set<String> checked = new HashSet<>(), busy = new HashSet<>();
    private final Deque<Channel> pending = new ArrayDeque<>();
    private SharedPreferences cache;
    private Runnable listener;
    private volatile int generation;
    private boolean loading, changed, offline;
    private String priority = Guide.BANGLA;
    private long started, lastSuccess;
    private final Set<String> retry = new HashSet<>();

    List<Channel> playing = Collections.emptyList();

    void start(Context context, Runnable callback, boolean reload) {
        listener = callback;
        Context app = context.getApplicationContext();
        if (cache == null) cache = app.getSharedPreferences("verified", 0);
        if (!reload && generation != 0 && System.currentTimeMillis() - started < FRESH / 2) {
            pump();
            callback.run();
            return;
        }
        started = System.currentTimeMillis();
        retry.clear();
        int run = ++generation;
        loading = true;
        checked.clear();
        pending.clear();
        List<PlaylistSource> sources = PlaylistSource.all(app);
        List<Channel> saved = Favorites.get(app).list();
        files.execute(() -> {
            List<Channel> local = new ArrayList<>();
            for (PlaylistSource s : sources) {
                String raw = readFile(new File(app.getFilesDir(), s.cacheFile));
                local.addAll(M3UParser.parse(raw));
                if (s.assetFile != null) local.addAll(M3UParser.parse(readAsset(app, s.assetFile)));
            }
            local.addAll(saved);
            Map<String,?> previous = cache.getAll();
            ui.post(() -> {
                if (generation != run) return;
                catalog.clear();
                for (Channel c : local) {
                    Object t = previous.get(c.url);
                    if (t instanceof Long && !good.containsKey(c.url)) good.put(c.url, (Long)t);
                }
                add(local);
            });
            for (PlaylistSource s : sources) {
                if (run != generation) return;
                if (s.url == null) continue;
                String raw = fetch(s.url);
                List<Channel> fresh = M3UParser.parse(raw);
                if (fresh.isEmpty()) continue;
                writeFile(new File(app.getFilesDir(), s.cacheFile), raw);
                ui.post(() -> { if (generation == run) add(fresh); });
            }
            ui.post(() -> {
                if (generation != run) return;
                loading = false;
                publish();
            });
        });
        callback.run();
    }

    private void add(List<Channel> list) {
        for (Channel c : list) if (!catalog.containsKey(c.url)) catalog.put(c.url, c);
        pending.clear();
        for (Channel c : catalog.values())
            if (!checked.contains(c.url) && !busy.contains(c.url)) pending.add(c);
        prioritize(priority);
        publish();
    }

    void prioritize(String tab) {
        priority = Guide.ALL.equals(tab) ? Guide.BANGLA : tab;
        List<Channel> first = new ArrayList<>();
        for (Iterator<Channel> it = pending.iterator(); it.hasNext();) {
            Channel c = it.next();
            if (c.matches(priority)) { first.add(c); it.remove(); }
        }
        for (int i = first.size() - 1; i >= 0; i--) pending.addFirst(first.get(i));
        pump();
    }

    void stop() {
        listener = null;
        save();
    }

    void setOffline(boolean lost) {
        offline = lost;
    }

    boolean needsRefresh() {
        long elapsed = System.currentTimeMillis() - started;
        return elapsed < 0 || elapsed > FRESH / 2
                || (!scanning() && lastSuccess < started && elapsed > 60000);
    }

    private void pump() {
        while (!offline && listener != null && busy.size() < 3 && !pending.isEmpty()) {
            Channel c = pending.removeFirst();
            busy.add(c.url);
            int run = generation;
            workers.execute(() -> {
                boolean ok = StreamProbe.check(c.url);
                ui.post(() -> {
                    busy.remove(c.url);
                    if (run != generation) {
                        if (catalog.containsKey(c.url) && !pending.contains(c)) pending.addFirst(c);
                        pump();
                        return;
                    }
                    checked.add(c.url);
                    if (ok) success(c);
                    else if (active(c) && retry.add(c.url)) {
                        // One timeout is inconclusive. Retry once after a delay.
                        ui.postDelayed(() -> {
                            if (run == generation && catalog.containsKey(c.url)) {
                                pending.addFirst(c);
                                pump();
                            }
                        }, 30000);
                    } else if (!offline && lastSuccess > started && System.currentTimeMillis() - lastSuccess < 30000 && active(c)) failed(c);
                    pump();
                    publish();
                });
            });
        }
    }

    void success(Channel c) {
        lastSuccess = System.currentTimeMillis();
        good.put(c.url, lastSuccess);
        changed = true;
        if (listener == null) save();
    }

    void failed(Channel c) {
        if (good.remove(c.url) != null) {
            changed = true;
            if (listener == null && !busy.contains(c.url) && !pending.contains(c))
                pending.addFirst(c);
        }
        if (listener == null) save();
    }

    private void save() {
        if (!changed) return;
        changed = false;
        SharedPreferences.Editor edit = cache.edit().clear();
        for (String url : good.keySet())
            if (catalog.containsKey(url)) edit.putLong(url, good.get(url));
        edit.apply();
    }

    private boolean scheduled;
    private void publish() {
        if (scheduled) return;
        scheduled = true;
        ui.postDelayed(() -> {
            scheduled = false;
            if (listener != null) listener.run();
            if (!scanning() || checked.size() % 30 < 3) save();
        }, 650);
    }

    boolean scanning() { return loading || !pending.isEmpty() || !busy.isEmpty(); }
    int progress() { return checked.size(); }

    boolean active(Channel c) {
        Long time = good.get(c.url);
        long age = time == null ? Long.MAX_VALUE : System.currentTimeMillis() - time;
        return age >= 0 && age < FRESH;
    }

    List<Channel> visible(String tab, String query, boolean recovery, Favorites favorites) {
        Map<String,Channel> rows = new LinkedHashMap<>();
        for (Channel c : catalog.values()) {
            if (tab.equals(Guide.FAV) ? !favorites.isFavorite(c.url) : !c.matches(tab)) continue;
            if (!query.isEmpty() && !c.search.contains(query)) continue;
            if (recovery == active(c)) continue;
            String key = recovery || tab.equals(Guide.FAV) ? c.url : c.key;
            Channel old = rows.get(key);
            if (old == null || favorites.isFavorite(c.url)) rows.put(key, c);
        }
        List<Channel> out = new ArrayList<>(rows.values());
        Collections.sort(out, (a,b) -> Boolean.compare(b.bangla, a.bangla));
        return out;
    }

    List<Channel> backups(Channel selected) {
        List<Channel> out = new ArrayList<>();
        for (Channel c : catalog.values())
            if (!c.url.equals(selected.url) && c.key.equals(selected.key) && active(c)) out.add(c);
        return out;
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

    private void writeFile(File f, String content) {
        try {
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(content.getBytes());
            fos.close();
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Exception ignored) {}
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
