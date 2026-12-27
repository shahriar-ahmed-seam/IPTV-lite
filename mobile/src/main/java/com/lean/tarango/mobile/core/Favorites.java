package com.lean.tarango.mobile.core;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared persistent favorites store across Local and Global modes with automatic
 * broken-URL migration when a station moves to a working stream URL.
 */
public final class Favorites {

    private static final String FILE_NAME = "favorites.dat";
    private static final char SEP = '\u0001';

    private final File file;
    private final Map<String, Channel> map = new LinkedHashMap<>();

    public Favorites(File dir) {
        this.file = new File(dir, FILE_NAME);
        load();
    }

    private synchronized void load() {
        map.clear();
        String raw = ChannelCache.readTextFile(file);
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split(String.valueOf(SEP), -1);
            if (p.length < 3) continue;
            String url = p[0].trim();
            if (url.isEmpty()) continue;
            String name = p[1];
            String group = p[2].isEmpty() ? "Other" : p[2];
            String logo = (p.length > 3 && !p[3].isEmpty()) ? p[3] : null;
            String country = p.length > 4 ? p[4] : "";
            String ua = (p.length > 5 && !p[5].isEmpty()) ? p[5] : null;
            String ref = (p.length > 6 && !p[6].isEmpty()) ? p[6] : null;
            map.put(url, new Channel(name, url, group, logo, country, ua, ref));
        }
    }

    public synchronized boolean isFavorite(String url) {
        return url != null && map.containsKey(url);
    }

    public synchronized boolean isEmpty() {
        return map.isEmpty();
    }

    public synchronized boolean toggle(Channel c) {
        if (c == null || c.url.isEmpty()) return false;
        boolean added;
        if (map.containsKey(c.url)) {
            map.remove(c.url);
            added = false;
        } else {
            map.put(c.url, c);
            added = true;
        }
        persist();
        return added;
    }

    public synchronized boolean replaceUrl(String oldUrl, Channel replacement) {
        if (oldUrl == null || replacement == null || !map.containsKey(oldUrl)) return false;
        if (oldUrl.equals(replacement.url)) return false;
        Map<String, Channel> rebuilt = new LinkedHashMap<>(map.size());
        for (Map.Entry<String, Channel> e : map.entrySet()) {
            if (e.getKey().equals(oldUrl)) {
                rebuilt.put(replacement.url, replacement);
            } else {
                rebuilt.put(e.getKey(), e.getValue());
            }
        }
        map.clear();
        map.putAll(rebuilt);
        persist();
        return true;
    }

    public synchronized List<Channel> list() {
        return new ArrayList<>(map.values());
    }

    private void persist() {
        StringBuilder sb = new StringBuilder();
        for (Channel c : map.values()) {
            sb.append(clean(c.url)).append(SEP)
                .append(clean(c.name)).append(SEP)
                .append(clean(c.group)).append(SEP)
                .append(clean(c.logo)).append(SEP)
                .append(clean(c.country)).append(SEP)
                .append(clean(c.userAgent)).append(SEP)
                .append(clean(c.referer)).append('\n');
        }
        ChannelCache.writeAtomic(file, sb.toString());
    }

    private static String clean(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
