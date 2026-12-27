package com.lean.tarango.mobile.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Playlist source descriptors for Local (4 built-in sources with instant bundled seeds)
 * and Global (iptv-org/iptv worldwide index).
 */
public final class PlaylistSource {

    public final String name;
    public final String url;       // null for bundled-only
    public final String cacheFile;
    public final String assetFile; // null if remote-only

    public PlaylistSource(String name, String url, String cacheFile, String assetFile) {
        this.name = name;
        this.url = url;
        this.cacheFile = cacheFile;
        this.assetFile = assetFile;
    }

    public static List<PlaylistSource> builtInLocal() {
        return Arrays.asList(
            new PlaylistSource(
                "Source 1",
                "https://iptv-org.github.io/iptv/countries/bd.m3u",
                "cache_bd.m3u8",
                null
            ),
            new PlaylistSource(
                "বাংলা",
                null,
                "cache_bangla.m3u8",
                "iptv.m3u8"
            ),
            new PlaylistSource(
                "Source 2",
                "https://raw.githubusercontent.com/ashik4u/mrgify-clean/main/playlist.m3u",
                "cache_sports.m3u8",
                "sports.m3u8"
            ),
            new PlaylistSource(
                "My List",
                "https://raw.githubusercontent.com/shahriar-ahmed-seam/IPTV-lite/main/playlist.m3u",
                "cache_mylist.m3u8",
                "mylist.m3u8"
            )
        );
    }

    public static List<PlaylistSource> builtInGlobal() {
        return Collections.singletonList(
            new PlaylistSource(
                "Global IPTV (iptv-org)",
                "https://iptv-org.github.io/iptv/index.m3u",
                "cache_global_iptv_org.m3u8",
                null
            )
        );
    }
}
