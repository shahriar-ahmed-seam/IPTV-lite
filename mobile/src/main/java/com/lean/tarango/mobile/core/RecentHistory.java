package com.lean.tarango.mobile.core;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists the last 30 watched channels across Local and Global modes
 * to power the "সাম্প্রতিক" (Recently Watched) tab and the "Continue Watching" pill.
 */
public final class RecentHistory {

    private static final String FILE_NAME = "recent_history.dat";
    private static final char SEP = '\u0001';
    private static final int MAX_ITEMS = 30;

    public static final class Entry {
        public final Channel channel;
        public final boolean isGlobal;
        public final long watchedAt;

        public Entry(Channel channel, boolean isGlobal, long watchedAt) {
            this.channel = channel;
            this.isGlobal = isGlobal;
            this.watchedAt = watchedAt;
        }
    }

    private final File file;
    private final List<Entry> items = new ArrayList<>();

    public RecentHistory(File dir) {
        this.file = new File(dir, FILE_NAME);
        load();
    }

    private synchronized void load() {
        items.clear();
        String raw = ChannelCache.readTextFile(file);
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split(String.valueOf(SEP), -1);
            if (p.length < 6) continue;
            boolean isGlobal = "1".equals(p[0]);
            long ts;
            try {
                ts = Long.parseLong(p[1]);
            } catch (NumberFormatException e) {
                ts = 0L;
            }
            String url = p[2].trim();
            if (url.isEmpty()) continue;
            String name = p[3];
            String group = p[4].isEmpty() ? "Other" : p[4];
            String logo = p[5].isEmpty() ? null : p[5];
            String country = p.length > 6 ? p[6] : "";
            String ua = (p.length > 7 && !p[7].isEmpty()) ? p[7] : null;
            String ref = (p.length > 8 && !p[8].isEmpty()) ? p[8] : null;
            items.add(new Entry(new Channel(name, url, group, logo, country, ua, ref), isGlobal, ts));
        }
    }

    public synchronized void record(Channel channel, boolean isGlobal) {
        if (channel == null || channel.url.isEmpty()) return;
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).channel.url.equals(channel.url)) {
                items.remove(i);
            }
        }
        items.add(0, new Entry(channel, isGlobal, System.currentTimeMillis()));
        while (items.size() > MAX_ITEMS) {
            items.remove(items.size() - 1);
        }
        persist();
    }

    public synchronized Entry latestForMode(boolean isGlobal) {
        for (Entry e : items) {
            if (e.isGlobal == isGlobal) return e;
        }
        return null;
    }

    public synchronized List<Channel> listForMode(boolean isGlobal) {
        Map<String, Channel> dedup = new LinkedHashMap<>();
        for (Entry e : items) {
            if (e.isGlobal == isGlobal) {
                dedup.put(e.channel.url, e.channel);
            }
        }
        return new ArrayList<>(dedup.values());
    }

    public synchronized int countForMode(boolean isGlobal) {
        int c = 0;
        for (Entry e : items) {
            if (e.isGlobal == isGlobal) c++;
        }
        return c;
    }

    public synchronized void clear() {
        items.clear();
        persist();
    }

    private void persist() {
        StringBuilder sb = new StringBuilder();
        for (Entry e : items) {
            Channel c = e.channel;
            sb.append(e.isGlobal ? "1" : "0").append(SEP)
                .append(e.watchedAt).append(SEP)
                .append(clean(c.url)).append(SEP)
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
