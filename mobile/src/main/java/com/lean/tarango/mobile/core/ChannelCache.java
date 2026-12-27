package com.lean.tarango.mobile.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe, atomic persistent cache for channel verification state & metadata.
 * Serializes writes via writeLock with unique temp filenames and validated .bak promotion
 * so concurrent saves can never race or wipe verified channels.
 */
public final class ChannelCache {

    public static final int STATE_VERIFIED = 1;
    public static final int STATE_UNAVAILABLE = 2;

    public static final String FILE_NAME = "verified_channels.dat";
    public static final String GLOBAL_FILE_NAME = "verified_global_channels.dat";

    private static final String HEADER = "TARANGO_CACHE_V1";
    private static final String FOOTER = "#END";
    private static final char SEP = '\u0001';
    private static final AtomicLong TMP_SEQ = new AtomicLong(1);

    public static final class Record {
        public final String url;
        public String name;
        public String group;
        public String logo;
        public String country;
        public String userAgent;
        public String referer;
        public int state;
        public long lastVerifiedAt;
        public long lastCheckedAt;
        public int consecutiveFailures;
        public long firstFailureAt;
        public long lastFailureAt;
        public long nextRetryAt;

        public Record(
            String url,
            String name,
            String group,
            String logo,
            String country,
            String userAgent,
            String referer,
            int state,
            long lastVerifiedAt,
            long lastCheckedAt,
            int consecutiveFailures,
            long firstFailureAt,
            long lastFailureAt,
            long nextRetryAt
        ) {
            this.url = url;
            this.name = name != null ? name : "";
            this.group = (group == null || group.isEmpty()) ? "Other" : group;
            this.logo = (logo == null || logo.isEmpty()) ? null : logo;
            this.country = country != null ? country : "";
            this.userAgent = (userAgent == null || userAgent.trim().isEmpty()) ? null : userAgent.trim();
            this.referer = (referer == null || referer.trim().isEmpty()) ? null : referer.trim();
            this.state = state;
            this.lastVerifiedAt = lastVerifiedAt;
            this.lastCheckedAt = lastCheckedAt;
            this.consecutiveFailures = consecutiveFailures;
            this.firstFailureAt = firstFailureAt;
            this.lastFailureAt = lastFailureAt;
            this.nextRetryAt = nextRetryAt;
        }

        public static Record fromChannel(Channel c, int state, long now) {
            return new Record(
                c.url, c.name, c.group, c.logo, c.country, c.userAgent, c.referer,
                state,
                state == STATE_VERIFIED ? now : 0L,
                now, 0, 0L, 0L, 0L
            );
        }

        public boolean isVerified() {
            return state == STATE_VERIFIED;
        }

        public boolean isUnavailable() {
            return state == STATE_UNAVAILABLE;
        }

        public Channel toChannel() {
            return new Channel(name, url, group, logo, country, userAgent, referer);
        }

        public boolean updateMetadata(Channel c) {
            if (c == null || !url.equals(c.url)) return false;
            Channel merged = toChannel().mergeMetadata(c);
            if (merged == null) return false;
            this.name = merged.name;
            this.group = merged.group;
            this.logo = merged.logo;
            this.country = merged.country;
            this.userAgent = merged.userAgent;
            this.referer = merged.referer;
            return true;
        }
    }

    private final File file;
    private final File backupFile;
    private final Object writeLock = new Object();

    public ChannelCache(File dir, String fileName) {
        this.file = new File(dir, fileName);
        this.backupFile = new File(dir, fileName + ".bak");
    }

    public boolean exists() {
        return file.exists() || backupFile.exists();
    }

    public List<Record> load() {
        List<Record> primary = readFile(file);
        if (primary != null) return primary;
        List<Record> backup = readFile(backupFile);
        if (backup != null) return backup;
        return new ArrayList<>();
    }

    public static String serialize(Iterable<Record> records) {
        StringBuilder out = new StringBuilder(8192);
        out.append(HEADER).append('\n');
        for (Record r : records) {
            if (r == null || r.url == null || r.url.isEmpty()) continue;
            if (r.state != STATE_VERIFIED && r.state != STATE_UNAVAILABLE) continue;
            out.append(r.state).append(SEP)
                .append(r.lastVerifiedAt).append(SEP)
                .append(r.lastCheckedAt).append(SEP)
                .append(r.consecutiveFailures).append(SEP)
                .append(r.firstFailureAt).append(SEP)
                .append(r.lastFailureAt).append(SEP)
                .append(r.nextRetryAt).append(SEP)
                .append(clean(r.url)).append(SEP)
                .append(clean(r.name)).append(SEP)
                .append(clean(r.group)).append(SEP)
                .append(clean(r.logo)).append(SEP)
                .append(clean(r.country)).append(SEP)
                .append(clean(r.userAgent)).append(SEP)
                .append(clean(r.referer)).append('\n');
        }
        out.append(FOOTER).append('\n');
        return out.toString();
    }

    public boolean writeSnapshot(String snapshot) {
        synchronized (writeLock) {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (file.exists() && isValidSnapshotFile(file)) {
                copyAtomic(file, backupFile);
            }
            return writeAtomic(file, snapshot);
        }
    }

    private static boolean isValidSnapshotFile(File f) {
        String raw = readTextFile(f);
        if (raw == null || raw.isEmpty()) return false;
        int firstNl = raw.indexOf('\n');
        String first = firstNl >= 0 ? raw.substring(0, firstNl).trim() : raw.trim();
        if (!HEADER.equals(first)) return false;
        String trimmed = raw.trim();
        return trimmed.endsWith(FOOTER);
    }

    private static List<Record> readFile(File f) {
        if (!f.exists() || !f.isFile()) return null;
        List<Record> out = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        boolean sawFooter = false;

        try (BufferedReader br = new BufferedReader(
            new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8), 16384)) {
            String header = br.readLine();
            if (!HEADER.equals(header)) return null;

            String line;
            while ((line = br.readLine()) != null) {
                if (FOOTER.equals(line)) {
                    sawFooter = true;
                    break;
                }
                if (line.isEmpty()) continue;
                String[] p = splitKeepEmpty(line, SEP);
                if (p.length < 11) continue;
                int state;
                long lastVerified, lastChecked, firstFail, lastFail, nextRetry;
                int consecFails;
                try {
                    state = Integer.parseInt(p[0]);
                    if (state != STATE_VERIFIED && state != STATE_UNAVAILABLE) continue;
                    lastVerified = Long.parseLong(p[1]);
                    lastChecked = Long.parseLong(p[2]);
                    consecFails = Integer.parseInt(p[3]);
                    firstFail = Long.parseLong(p[4]);
                    lastFail = Long.parseLong(p[5]);
                    nextRetry = Long.parseLong(p[6]);
                } catch (NumberFormatException e) {
                    continue;
                }
                String url = p[7];
                if (url.isEmpty()) continue;
                String name = p[8];
                String group = p[9].isEmpty() ? "Other" : p[9];
                String logo = p[10].isEmpty() ? null : p[10];
                String country = p.length > 11 ? p[11] : "";
                String ua = p.length > 12 && !p[12].trim().isEmpty() ? p[12].trim() : null;
                String ref = p.length > 13 && !p[13].trim().isEmpty() ? p[13].trim() : null;

                Record rec = new Record(
                    url, name, group, logo, country, ua, ref,
                    state, lastVerified, lastChecked, consecFails, firstFail, lastFail, nextRetry
                );
                Integer idx = seen.get(url);
                if (idx != null) {
                    out.set(idx, rec);
                } else {
                    seen.put(url, out.size());
                    out.add(rec);
                }
            }
        } catch (IOException e) {
            return null;
        }
        return sawFooter ? out : null;
    }

    private static String[] splitKeepEmpty(String s, char delim) {
        List<String> parts = new ArrayList<>(14);
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == delim) {
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(s.substring(start));
        return parts.toArray(new String[0]);
    }

    private static String clean(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static File uniqueTmp(File target) {
        long seq = TMP_SEQ.getAndIncrement();
        return new File(target.getParentFile(), target.getName() + ".tmp." + Thread.currentThread().getId() + "." + seq);
    }

    public static boolean writeAtomic(File target, String content) {
        return writeAtomicBytes(target, content.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean writeAtomicBytes(File target, byte[] bytes) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = uniqueTmp(target);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (IOException ignored) {}
        } catch (IOException e) {
            tmp.delete();
            return false;
        }
        if (tmp.renameTo(target)) {
            return true;
        }
        target.delete();
        if (tmp.renameTo(target)) {
            return true;
        }
        tmp.delete();
        return false;
    }

    private static boolean copyAtomic(File src, File dst) {
        try (FileInputStream fis = new FileInputStream(src)) {
            byte[] buf = new byte[(int) Math.min(src.length(), 16 * 1024 * 1024)];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            byte[] data = off == buf.length ? buf : java.util.Arrays.copyOf(buf, off);
            return writeAtomicBytes(dst, data);
        } catch (IOException e) {
            return false;
        }
    }

    public static String readTextFile(File f) {
        if (f == null || !f.exists() || !f.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] data = readAllBytes(fis, 25 * 1024 * 1024);
            return new String(data, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    public static byte[] readAllBytes(java.io.InputStream is, int maxBytes) throws IOException {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) >= 0) {
            if (total + n > maxBytes) {
                baos.write(buf, 0, maxBytes - total);
                break;
            }
            baos.write(buf, 0, n);
            total += n;
        }
        return baos.toByteArray();
    }
}
