package com.lean.tarango.mobile;

import com.lean.tarango.mobile.core.Channel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * In-memory handoff for large channel playlists (e.g., 8,000+ Global channels)
 * between MainActivity, PlayerActivity, and MultiViewActivity without overflowing
 * Android's 1 MB Binder Intent transaction limit.
 */
public final class PlaybackSession {

    private static List<Channel> activeList = Collections.emptyList();
    private static int activeIndex = 0;
    private static boolean activeGlobal = false;

    private PlaybackSession() {}

    public static synchronized void set(List<Channel> list, int index, boolean isGlobal) {
        activeList = list != null ? new ArrayList<>(list) : Collections.<Channel>emptyList();
        activeIndex = Math.max(0, Math.min(index, Math.max(0, activeList.size() - 1)));
        activeGlobal = isGlobal;
    }

    public static synchronized List<Channel> getList() {
        return new ArrayList<>(activeList);
    }

    public static synchronized int getIndex() {
        return activeIndex;
    }

    public static synchronized void setIndex(int idx) {
        if (!activeList.isEmpty()) {
            activeIndex = Math.max(0, Math.min(idx, activeList.size() - 1));
        }
    }

    public static synchronized boolean isGlobal() {
        return activeGlobal;
    }
}
