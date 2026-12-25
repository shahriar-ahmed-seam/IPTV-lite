package com.lean.iptv;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight, atomic persistent store for channel verification state and metadata.
 *
 * Stored in app filesDir (not cacheDir) so verified channels survive restarts,
 * device reboots, long periods of inactivity, and OS cache cleanup.
 */
final class ChannelCache {

    static final int STATE_VERIFIED = 1;
    static final int STATE_UNAVAILABLE = 2;

    static final String FILE_NAME = "verified_channels.dat";
    private static final String HEADER = "TARANGO_CACHE_V1";
    private static final String FOOTER = "#END";
    private static final String SEP = "\u0001";

    static final class Record {
        final String url;
        String name;
        String group;
        String logo;
        int state;
        long lastVerifiedAt;
        long lastCheckedAt;
        int consecutiveFailures;
        long firstFailureAt;
        long lastFailureAt;
        long nextRetryAt;
        private Channel cachedChannel;

        Record(String url, String name, String group, String logo, int state,
               long lastVerifiedAt, long lastCheckedAt, int consecutiveFailures,
               long firstFailureAt, long lastFailureAt, long nextRetryAt) {
            this.url = url;
            this.name = name == null ? "" : name;
            this.group = (group == null || group.isEmpty()) ? "Other" : group;
            this.logo = (logo == null || logo.isEmpty()) ? null : logo;
            this.state = state;
            this.lastVerifiedAt = lastVerifiedAt;
            this.lastCheckedAt = lastCheckedAt;
            this.consecutiveFailures = consecutiveFailures;
            this.firstFailureAt = firstFailureAt;
            this.lastFailureAt = lastFailureAt;
            this.nextRetryAt = nextRetryAt;
        }

        static Record fromChannel(Channel c, int state, long now) {
            return new Record(c.url, c.name, c.group, c.logo, state,
                    state == STATE_VERIFIED ? now : 0L, now, 0, 0L, 0L, 0L);
        }

        boolean isVerified() {
            return state == STATE_VERIFIED;
        }

        boolean isUnavailable() {
            return state == STATE_UNAVAILABLE;
        }

        Channel toChannel() {
            if (cachedChannel == null) {
                cachedChannel = new Channel(name, url, group, logo);
            }
            return cachedChannel;
        }

        void updateMetadata(Channel c) {
            if (c == null || !url.equals(c.url)) return;
            Channel merged = toChannel().mergeMetadata(c);
            if (merged != cachedChannel) {
                name = merged.name;
                group = merged.group;
                logo = merged.logo;
                cachedChannel = merged;
            }
        }
    }

    private final File file;
    private final File backupFile;

    ChannelCache(File dir) {
        this.file = new File(dir, FILE_NAME);
        this.backupFile = new File(dir, FILE_NAME + ".bak");
    }

    boolean exists() {
        return file.exists() || backupFile.exists();
    }

    /** Loads persisted records in original insertion order. Falls back to .bak if corrupted. */
    LinkedHashMap<String, Record> load() {
        LinkedHashMap<String, Record> primary = readFile(file);
        if (primary != null) return primary;
        LinkedHashMap<String, Record> backup = readFile(backupFile);
        if (backup != null) return backup;
        return new LinkedHashMap<>();
    }

    /** Serializes a snapshot of records on the caller thread so disk I/O can run off-UI safely. */
    static String serialize(Iterable<Record> records) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append(HEADER).append('\n');
        for (Record r : records) {
            if (r == null || r.url == null || r.url.isEmpty()) continue;
            if (r.state != STATE_VERIFIED && r.state != STATE_UNAVAILABLE) continue;
            sb.append(r.state).append(SEP)
                    .append(r.lastVerifiedAt).append(SEP)
                    .append(r.lastCheckedAt).append(SEP)
                    .append(r.consecutiveFailures).append(SEP)
                    .append(r.firstFailureAt).append(SEP)
                    .append(r.lastFailureAt).append(SEP)
                    .append(r.nextRetryAt).append(SEP)
                    .append(clean(r.url)).append(SEP)
                    .append(clean(r.name)).append(SEP)
                    .append(clean(r.group)).append(SEP)
                    .append(clean(r.logo)).append('\n');
        }
        sb.append(FOOTER).append('\n');
        return sb.toString();
    }

    /** Atomically writes serialized content with fsync + rename, maintaining a backup copy. */
    boolean writeSnapshot(String snapshot) {
        if (snapshot == null) return false;
        synchronized (ChannelCache.class) {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            // Keep last known good file in .bak before replacing primary.
            if (file.exists() && file.length() > 0) {
                copyAtomic(file, backupFile);
            }
            return writeAtomic(file, snapshot);
        }
    }

    /**
     * Migrates legacy v1.3.1 SharedPreferences("verified") entries (url -> lastVerifiedAt)
     * into the persistent record map, regardless of timestamp age.
     */
    static int importLegacyVerified(Map<String, ?> legacyPrefs,
                                    Map<String, Channel> knownChannels,
                                    Map<String, Record> target) {
        if (legacyPrefs == null || legacyPrefs.isEmpty()) return 0;
        int imported = 0;
        for (Map.Entry<String, ?> entry : legacyPrefs.entrySet()) {
            String url = entry.getKey();
            Object value = entry.getValue();
            if (url == null || url.isEmpty() || !(value instanceof Long)) continue;
            if (target.containsKey(url)) continue;
            Channel c = knownChannels.get(url);
            if (c == null) continue;
            long verifiedAt = (Long) value;
            Record r = new Record(c.url, c.name, c.group, c.logo,
                    STATE_VERIFIED, verifiedAt, verifiedAt, 0, 0L, 0L, 0L);
            target.put(url, r);
            imported++;
        }
        return imported;
    }

    private static LinkedHashMap<String, Record> readFile(File source) {
        if (!source.exists() || source.length() == 0) return null;
        LinkedHashMap<String, Record> out = new LinkedHashMap<>();
        boolean sawFooter = false;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(source), StandardCharsets.UTF_8))) {
            String header = br.readLine();
            if (!HEADER.equals(header)) return null;
            String line;
            while ((line = br.readLine()) != null) {
                if (FOOTER.equals(line)) {
                    sawFooter = true;
                    break;
                }
                if (line.isEmpty()) continue;
                String[] p = line.split(SEP, -1);
                if (p.length < 11) continue;
                try {
                    int state = Integer.parseInt(p[0]);
                    if (state != STATE_VERIFIED && state != STATE_UNAVAILABLE) continue;
                    long lastVerifiedAt = Long.parseLong(p[1]);
                    long lastCheckedAt = Long.parseLong(p[2]);
                    int consecutiveFailures = Integer.parseInt(p[3]);
                    long firstFailureAt = Long.parseLong(p[4]);
                    long lastFailureAt = Long.parseLong(p[5]);
                    long nextRetryAt = Long.parseLong(p[6]);
                    String url = p[7];
                    if (url.isEmpty()) continue;
                    String name = p[8];
                    String group = p[9];
                    String logo = p[10].isEmpty() ? null : p[10];
                    out.put(url, new Record(url, name, group, logo, state,
                            lastVerifiedAt, lastCheckedAt, consecutiveFailures,
                            firstFailureAt, lastFailureAt, nextRetryAt));
                } catch (NumberFormatException ignored) {
                    // Skip a single malformed line without losing the rest of the cache.
                }
            }
            return sawFooter ? out : null;
        } catch (IOException e) {
            return null;
        }
    }

    static boolean writeAtomic(File target, String content) {
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (IOException ignored) {
                    // Some virtual filesystems don't support fsync; rename is still atomic.
                }
            }
            if (tmp.renameTo(target)) return true;
            // Fallback for platforms where renameTo won't overwrite an existing file.
            if (target.exists() && target.delete() && tmp.renameTo(target)) return true;
            tmp.delete();
            return false;
        } catch (IOException e) {
            tmp.delete();
            return false;
        }
    }

    private static void copyAtomic(File src, File dst) {
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        try {
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                try { out.getFD().sync(); } catch (IOException ignored) {}
            }
            if (!tmp.renameTo(dst)) {
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) tmp.delete();
            }
        } catch (IOException e) {
            tmp.delete();
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace(SEP, " ").replace('\n', ' ').replace('\r', ' ');
    }
}
