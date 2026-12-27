package com.lean.tarango.mobile.core;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-CPU Live Stream Recorder:
 *  - Records HLS (segment-by-segment deduplication via LocalStreamProxy) or direct HTTP MPEG-TS
 *  - Zero transcoding, writes directly to Movies/Tarango/ via MediaStore (API 29+) or public Movies dir
 */
public final class StreamRecorder {

    public interface Callback {
        void onProgress(long elapsedMs, long bytesWritten);
        void onFinished(String savedLabel, long bytesWritten, String errorMsg);
    }

    private final AtomicBoolean active = new AtomicBoolean(false);
    private final AtomicLong bytesWritten = new AtomicLong(0L);
    private long startedAt = 0L;
    private Thread worker;

    public boolean isRecording() {
        return active.get();
    }

    public long getElapsedMs() {
        return active.get() ? (System.currentTimeMillis() - startedAt) : 0L;
    }

    public long getBytesWritten() {
        return bytesWritten.get();
    }

    public synchronized boolean start(
        Context ctx,
        String proxiedStreamUrl,
        String channelTitle,
        Callback callback
    ) {
        if (active.get()) return false;
        active.set(true);
        bytesWritten.set(0L);
        startedAt = System.currentTimeMillis();

        final Context appCtx = ctx.getApplicationContext();
        final String safeName = sanitizeFilename(channelTitle);
        final String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        final String fileName = "Tarango_" + safeName + "_" + ts + ".ts";

        worker = new Thread(() -> runRecord(appCtx, proxiedStreamUrl, fileName, callback), "tarango-rec");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    public synchronized void stop() {
        active.set(false);
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void runRecord(Context ctx, String proxiedUrl, String fileName, Callback cb) {
        OutputStream out = null;
        Uri mediaUri = null;
        String savedLabel = "Movies/Tarango/" + fileName;
        String error = null;

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp2t");
                values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Tarango");
                values.put(MediaStore.Video.Media.IS_PENDING, 1);
                mediaUri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (mediaUri == null) throw new IOException("MediaStore create failed");
                out = ctx.getContentResolver().openOutputStream(mediaUri);
            } else {
                File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "Tarango"
                );
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, fileName);
                savedLabel = f.getAbsolutePath();
                out = new FileOutputStream(f);
            }

            if (out == null) throw new IOException("Cannot open recording output");

            // Probe root via proxy: HLS manifest vs direct stream
            HttpURLConnection conn = openConn(proxiedUrl);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            String ct = conn.getContentType() != null ? conn.getContentType().toLowerCase(Locale.ROOT) : "";
            boolean isHls = ct.contains("mpegurl");

            if (isHls) {
                byte[] manifestBytes = ChannelCache.readAllBytes(conn.getInputStream(), 1_500_000);
                conn.disconnect();
                String text = new String(manifestBytes, StandardCharsets.UTF_8);
                String mediaUrl = proxiedUrl;
                if (text.contains("#EXT-X-STREAM-INF")) {
                    String variant = pickBestVariant(text);
                    if (variant != null) mediaUrl = variant;
                }
                recordHlsLoop(mediaUrl, out, cb);
            } else {
                recordDirect(conn, out, cb);
            }
        } catch (Exception e) {
            if (active.get()) {
                error = e.getMessage() != null ? e.getMessage() : "রেকর্ডিং ব্যর্থ";
            }
        } finally {
            active.set(false);
            if (out != null) {
                try { out.flush(); } catch (IOException ignored) {}
                try { out.close(); } catch (IOException ignored) {}
            }
            if (mediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    if (bytesWritten.get() > 0) {
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Video.Media.IS_PENDING, 0);
                        ctx.getContentResolver().update(mediaUri, done, null, null);
                    } else {
                        ctx.getContentResolver().delete(mediaUri, null, null);
                    }
                } catch (Exception ignored) {}
            }
            if (cb != null) {
                cb.onFinished(savedLabel, bytesWritten.get(), error);
            }
        }
    }

    private void recordHlsLoop(String mediaPlaylistUrl, OutputStream out, Callback cb) throws IOException {
        Set<String> seenSegs = new LinkedHashSet<>();
        boolean wroteInit = false;
        long lastProgressAt = 0L;

        while (active.get()) {
            HttpURLConnection conn = openConn(mediaPlaylistUrl);
            String manifest;
            try {
                if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) {
                    sleepQuiet(2000L);
                    continue;
                }
                byte[] data = ChannelCache.readAllBytes(conn.getInputStream(), 1_500_000);
                manifest = new String(data, StandardCharsets.UTF_8);
            } finally {
                conn.disconnect();
            }

            List<String> segs = new ArrayList<>();
            String initUri = null;
            boolean expect = false;
            for (String raw : manifest.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("#EXT-X-MAP:")) {
                    initUri = StreamProbe.extractQuotedAttr(line, "URI");
                } else if (line.startsWith("#EXTINF:")) {
                    expect = true;
                } else if (!line.startsWith("#") && !line.isEmpty() && expect) {
                    expect = false;
                    segs.add(line);
                }
            }

            if (!wroteInit && initUri != null && initUri.startsWith("http")) {
                copyUrlToOut(initUri, out);
                wroteInit = true;
            }

            // On first poll start near live edge (last 2 segments) so recording matches what user sees
            int startIdx = (seenSegs.isEmpty() && segs.size() > 2) ? (segs.size() - 2) : 0;
            boolean fetchedAny = false;
            for (int i = startIdx; i < segs.size() && active.get(); i++) {
                String segUrl = segs.get(i);
                if (!seenSegs.add(segUrl)) continue;
                if (seenSegs.size() > 200) {
                    seenSegs.remove(seenSegs.iterator().next());
                }
                copyUrlToOut(segUrl, out);
                fetchedAny = true;
                long now = System.currentTimeMillis();
                if (cb != null && now - lastProgressAt >= 800L) {
                    lastProgressAt = now;
                    cb.onProgress(now - startedAt, bytesWritten.get());
                }
            }
            sleepQuiet(fetchedAny ? 1800L : 2500L);
        }
    }

    private void recordDirect(HttpURLConnection conn, OutputStream out, Callback cb) throws IOException {
        try (InputStream is = conn.getInputStream()) {
            byte[] buf = new byte[16384];
            long lastProgressAt = 0L;
            int n;
            while (active.get() && (n = is.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                    long total = bytesWritten.addAndGet(n);
                    long now = System.currentTimeMillis();
                    if (cb != null && now - lastProgressAt >= 800L) {
                        lastProgressAt = now;
                        cb.onProgress(now - startedAt, total);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private void copyUrlToOut(String url, OutputStream out) {
        HttpURLConnection c = null;
        try {
            c = openConn(url);
            if (c.getResponseCode() < 200 || c.getResponseCode() >= 300) return;
            try (InputStream is = c.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while (active.get() && (n = is.read(buf)) >= 0) {
                    if (n > 0) {
                        out.write(buf, 0, n);
                        bytesWritten.addAndGet(n);
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String pickBestVariant(String master) {
        String best = null;
        long bestBw = -1L;
        long pendingBw = -1L;
        for (String raw : master.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                int idx = line.indexOf("BANDWIDTH=");
                long bw = 1_000_000L;
                if (idx >= 0) {
                    int s = idx + 10;
                    int e = s;
                    while (e < line.length() && Character.isDigit(line.charAt(e))) e++;
                    try { bw = Long.parseLong(line.substring(s, e)); } catch (Exception ignored) {}
                }
                pendingBw = bw;
            } else if (!line.startsWith("#") && !line.isEmpty() && pendingBw >= 0) {
                if (pendingBw > bestBw) {
                    bestBw = pendingBw;
                    best = line;
                }
                pendingBw = -1L;
            }
        }
        return best;
    }

    private static HttpURLConnection openConn(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(20000);
        conn.setRequestMethod("GET");
        return conn;
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {}
    }

    private static String sanitizeFilename(String s) {
        if (s == null || s.trim().isEmpty()) return "Live";
        String clean = s.replaceAll("[^a-zA-Z0-9\\u0980-\\u09FF_-]+", "_").trim();
        if (clean.length() > 28) clean = clean.substring(0, 28);
        return clean.isEmpty() ? "Live" : clean;
    }
}
