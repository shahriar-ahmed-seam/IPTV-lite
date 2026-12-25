package com.lean.iptv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tiny dependency-free image loader for channel logos.
 *
 * Stability first (this runs on a weak 3GB box):
 *  - ALL bitmap work catches Throwable, so an OutOfMemoryError can never crash the app.
 *  - Logos are aggressively downsampled to tile size and decoded as RGB_565 (half memory).
 *  - 2-level cache: memory LRU + persistent PNG files in filesDir (survives relaunch).
 *  - Tag check prevents wrong images on recycled RecyclerView tiles.
 *
 */
public final class LogoLoader {

    private static final int TARGET_PX = 96;        // tile logo target size (px)
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_BYTES = 1_500_000; // skip oversized source images
    private static final byte[] LOGO_MAGIC = new byte[]{'T','R','G','L','O','G','O','1'};

    private static LogoLoader instance;

    public static LogoLoader get(Context ctx) {
        if (instance == null) instance = new LogoLoader(ctx);
        return instance;
    }

    // Small pool for on-demand (visible) loads while scrolling.
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> mem;
    private final File diskDir;

    private final HashSet<String> missing = new HashSet<>();

    private LogoLoader(Context ctx) {
        // Cap the in-memory cache modestly (1/12 of heap) so it can't dominate the heap.
        int cacheKb = (int) Math.min(4096, Runtime.getRuntime().maxMemory() / 1024 / 12);
        mem = new LruCache<String, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        // filesDir (not cacheDir) so the OS won't wipe it under storage pressure.
        File dir = new File(ctx.getApplicationContext().getFilesDir(), ".logo_bin");
        if (!dir.exists()) dir.mkdirs();
        try { new File(dir, ".nomedia").createNewFile(); } catch (Throwable ignored) {}
        diskDir = dir;
        // Remove legacy plain PNG logo folder so Android gallery never indexes channel logos.
        File legacy = new File(ctx.getApplicationContext().getFilesDir(), "logos");
        if (legacy.exists() && legacy.isDirectory()) {
            File[] old = legacy.listFiles();
            if (old != null) for (File f : old) f.delete();
            legacy.delete();
        }
    }

    /**
     * Loads the logo for url into target. Sets the tag so a recycled view
     * that has since been rebound to another channel won't get a stale image.
     */
    public void load(String url, ImageView target, Runnable showNumber, Runnable showLogo) {
        if (url != null && url.equals(target.getTag())) return;
        target.setTag(url);
        showNumber.run();
        if (url == null || url.isEmpty() || missing.contains(url)) {
            target.setImageDrawable(null);
            return;
        }

        Bitmap cached = mem.get(url);
        if (cached != null) {
            target.setImageBitmap(cached);
            showLogo.run();
            return;
        }

        target.setImageDrawable(null); // clear while loading
        pool.execute(() -> {
            // Hard safety net: nothing in here may ever crash the app.
            try {
                Bitmap bmp = fromDisk(url);
                if (bmp == null) {
                    bmp = fromNetwork(url);
                    if (bmp != null) toDisk(url, bmp);
                }
                if (bmp == null) { ui.post(() -> missing.add(url)); return; }

                final Bitmap result = bmp;
                try {
                    mem.put(url, result);
                } catch (Throwable ignored) {}

                ui.post(() -> {
                    if (url.equals(target.getTag())) {
                        target.setImageBitmap(result);
                        showLogo.run();
                    }
                });
            } catch (Throwable t) {
                // OutOfMemoryError or anything else: drop the logo silently, keep the app alive.
            }
        });
    }

    // ---------- disk (opaque .tlg binary format so galleries never index logos) ----------

    private File diskFile(String url) {
        return new File(diskDir, Integer.toHexString(url.hashCode()) + ".tlg");
    }

    private Bitmap fromDisk(String url) {
        try {
            File f = diskFile(url);
            if (!f.exists()) return null;
            byte[] encoded = new byte[(int) f.length()];
            if (encoded.length <= LOGO_MAGIC.length) return null;
            try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                int off = 0, n;
                while (off < encoded.length && (n = fis.read(encoded, off, encoded.length - off)) > 0) {
                    off += n;
                }
                if (off != encoded.length) return null;
            }
            for (int i = 0; i < LOGO_MAGIC.length; i++) {
                if (encoded[i] != LOGO_MAGIC[i]) return null;
            }
            byte[] decoded = new byte[encoded.length - LOGO_MAGIC.length];
            for (int i = 0; i < decoded.length; i++) {
                int mask = 0xA5 ^ ((i * 31) & 0xFF);
                decoded[i] = (byte) (encoded[LOGO_MAGIC.length + i] ^ mask);
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(decoded, 0, decoded.length, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private void toDisk(String url, Bitmap bmp) {
        try {
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 90, png);
            byte[] raw = png.toByteArray();
            byte[] encoded = new byte[LOGO_MAGIC.length + raw.length];
            System.arraycopy(LOGO_MAGIC, 0, encoded, 0, LOGO_MAGIC.length);
            for (int i = 0; i < raw.length; i++) {
                int mask = 0xA5 ^ ((i * 31) & 0xFF);
                encoded[LOGO_MAGIC.length + i] = (byte) (raw[i] ^ mask);
            }
            // Write to a temp file then rename, so a half-written binary is never read.
            File target = diskFile(url);
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(encoded);
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }

    // ---------- network + downsample ----------

    private Bitmap fromNetwork(String urlStr) {
        try {
            byte[] data = readBytes(urlStr);
            if (data == null) return null;

            // Pass 1: bounds only (allocates no pixels).
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            // Pass 2: decode downsampled + RGB_565 (half the memory of ARGB_8888).
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable t) {
            // Includes OutOfMemoryError -> just return null, no logo, no crash.
            return null;
        }
    }

    private byte[] readBytes(String urlStr) {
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

            InputStream is = conn.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
                total += n;
                if (total > MAX_BYTES) {
                    is.close();
                    return null; // too big, skip rather than risk memory
                }
            }
            is.close();
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private int sampleSize(int w, int h) {
        int sample = 1;
        int larger = Math.max(w, h);
        while (larger / sample > TARGET_PX * 2) {
            sample *= 2;
        }
        return Math.max(1, sample);
    }
}
