package com.lean.tarango.mobile.core;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * User-added custom M3U playlist sources persisted atomically.
 */
public final class CustomSources {

    private static final String FILE_NAME = "custom_sources.dat";
    private static final char SEP = '\u0001';

    public static final class Entry {
        public final String name;
        public final String url;

        public Entry(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    private final File file;
    private final List<Entry> entries = new ArrayList<>();

    public CustomSources(File dir) {
        this.file = new File(dir, FILE_NAME);
        load();
    }

    private synchronized void load() {
        entries.clear();
        String raw = ChannelCache.readTextFile(file);
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            if (line.trim().isEmpty()) continue;
            int idx = line.indexOf(SEP);
            if (idx > 0 && idx + 1 < line.length()) {
                String name = line.substring(0, idx);
                String url = line.substring(idx + 1).trim();
                if (!url.isEmpty()) {
                    entries.add(new Entry(name, url));
                }
            }
        }
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries);
    }

    public synchronized boolean exists(String url) {
        if (url == null) return false;
        for (Entry e : entries) {
            if (e.url.equals(url)) return true;
        }
        return false;
    }

    public synchronized boolean add(String name, String url) {
        if (url == null) return false;
        String cleanUrl = url.trim();
        if (!(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://"))) {
            return false;
        }
        if (exists(cleanUrl)) return false;

        String cleanName = name != null
            ? name.trim().replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ')
            : "";
        if (cleanName.isEmpty()) cleanName = "আমার তালিকা";

        entries.add(new Entry(cleanName, cleanUrl));
        persist();
        return true;
    }

    public synchronized String remove(String url) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).url.equals(url)) {
                Entry removed = entries.remove(i);
                persist();
                return cacheFilenameForUrl(removed.url);
            }
        }
        return null;
    }

    public synchronized List<PlaylistSource> asSources() {
        List<PlaylistSource> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            out.add(new PlaylistSource(e.name, e.url, cacheFilenameForUrl(e.url), null));
        }
        return out;
    }

    private void persist() {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            sb.append(e.name).append(SEP).append(e.url).append('\n');
        }
        ChannelCache.writeAtomic(file, sb.toString());
    }

    public static String cacheFilenameForUrl(String url) {
        return "cache_custom_" + fnv1aHex(url) + ".m3u8";
    }

    public static String fnv1aHex(String s) {
        long hash = 0xcbf29ce484222325L;
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (byte b : bytes) {
            hash ^= (b & 0xFFL);
            hash *= 0x100000001b3L;
        }
        return String.format(java.util.Locale.ROOT, "%016x", hash);
    }
}
