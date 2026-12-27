package com.lean.tarango.mobile.core;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Gallery-invisible binary channel logo cache:
 *  - RAM LruCache for instant 60-120fps scrolling
 *  - Disk persistence in hidden `.logo_bin/<hash>.tlg` XOR-obfuscated binary format
 *    with `.nomedia` so Android Photos / Gallery NEVER indexes channel logos.
 */
public final class LogoCache {

    private static final byte[] MAGIC = "TRGLOGO1".getBytes(StandardCharsets.US_ASCII);
    private static final String BIN_DIR = ".logo_bin";
    private static final int MAX_LOGO_BYTES = 1_500_000;
    private static final int MAX_DECODE_DIM = 160;

    public interface Callback {
        void onResult(String url, Bitmap bitmap);
    }

    private final File binDir;
    private final LruCache<String, Bitmap> ram;
    private final Set<String> failed = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ExecutorService pool;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public LogoCache(File dataDir) {
        this.binDir = new File(dataDir, BIN_DIR);
        if (!binDir.exists()) binDir.mkdirs();
        File nomedia = new File(binDir, ".nomedia");
        if (!nomedia.exists()) {
            ChannelCache.writeAtomicBytes(nomedia, new byte[0]);
        }
        int maxMemKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.min(16 * 1024, Math.max(4 * 1024, maxMemKb / 12));
        this.ram = new LruCache<String, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        this.pool = Executors.newFixedThreadPool(6, r -> {
            Thread t = new Thread(r, "tarango-logo");
            t.setDaemon(true);
            return t;
        });
    }

    public Bitmap peekMemory(String url) {
        if (url == null || url.isEmpty()) return null;
        return ram.get(CustomSources.fnv1aHex(url));
    }

    public void load(String url, Callback cb) {
        if (url == null || url.isEmpty()) {
            cb.onResult(url, null);
            return;
        }
        String key = CustomSources.fnv1aHex(url);
        Bitmap hit = ram.get(key);
        if (hit != null) {
            cb.onResult(url, hit);
            return;
        }
        if (failed.contains(key)) {
            cb.onResult(url, null);
            return;
        }
        pool.execute(() -> {
            Bitmap bmp = getOrFetchSync(url, key);
            mainHandler.post(() -> cb.onResult(url, bmp));
        });
    }

    private Bitmap getOrFetchSync(String url, String key) {
        Bitmap hit = ram.get(key);
        if (hit != null) return hit;

        File binFile = new File(binDir, key + ".tlg");
        if (binFile.exists()) {
            byte[] decoded = readDecodedDisk(binFile);
            if (decoded != null) {
                Bitmap bmp = decodeScaled(decoded);
                if (bmp != null) {
                    ram.put(key, bmp);
                    return bmp;
                }
            }
        }

        byte[] raw = fetchNetwork(url);
        if (raw == null || sniffMimeCode(raw) == 0) {
            failed.add(key);
            return null;
        }
        byte mime = sniffMimeCode(raw);
        if (mime == 5) {
            // SVG isn't decoded by Android BitmapFactory directly; fall back to clean monogram
            failed.add(key);
            return null;
        }
        Bitmap bmp = decodeScaled(raw);
        if (bmp == null) {
            failed.add(key);
            return null;
        }
        byte[] encoded = encodeLogoBinary(mime, raw);
        ChannelCache.writeAtomicBytes(binFile, encoded);
        ram.put(key, bmp);
        return bmp;
    }

    private static byte[] readDecodedDisk(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] encoded = ChannelCache.readAllBytes(fis, MAX_LOGO_BYTES + 16);
            return decodeLogoBinary(encoded);
        } catch (IOException e) {
            return null;
        }
    }

    private static byte[] fetchNetwork(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(4500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                byte[] bytes = ChannelCache.readAllBytes(is, MAX_LOGO_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_LOGO_BYTES) return null;
                return bytes;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    private static Bitmap decodeScaled(byte[] bytes) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / sample > MAX_DECODE_DIM * 2
                || bounds.outHeight / sample > MAX_DECODE_DIM * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] encodeLogoBinary(byte mimeCode, byte[] raw) {
        byte[] out = new byte[MAGIC.length + 1 + raw.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[MAGIC.length] = mimeCode;
        for (int i = 0; i < raw.length; i++) {
            int mask = 0xA5 ^ ((i * 31) & 0xFF);
            out[MAGIC.length + 1 + i] = (byte) ((raw[i] & 0xFF) ^ mask);
        }
        return out;
    }

    public static byte[] decodeLogoBinary(byte[] encoded) {
        if (encoded == null || encoded.length <= MAGIC.length + 1) return null;
        for (int i = 0; i < MAGIC.length; i++) {
            if (encoded[i] != MAGIC[i]) return null;
        }
        byte mime = encoded[MAGIC.length];
        if (mime <= 0 || mime > 5) return null;
        int payloadLen = encoded.length - MAGIC.length - 1;
        byte[] out = new byte[payloadLen];
        for (int i = 0; i < payloadLen; i++) {
            int mask = 0xA5 ^ ((i * 31) & 0xFF);
            out[i] = (byte) ((encoded[MAGIC.length + 1 + i] & 0xFF) ^ mask);
        }
        return out;
    }

    public static byte sniffMimeCode(byte[] b) {
        if (b == null || b.length < 4) return 0;
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return 1;
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return 2;
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
            && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return 3;
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return 4;
        }
        String head = new String(b, 0, Math.min(b.length, 128), StandardCharsets.UTF_8);
        if (head.trim().startsWith("<svg") || head.contains("<svg")) {
            return 5;
        }
        return 0;
    }
}
