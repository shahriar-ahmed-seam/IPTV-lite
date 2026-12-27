package com.lean.tarango.mobile.core;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable IPTV channel model with full Local + Global metadata and optional
 * stream-specific HTTP headers (#EXTVLCOPT User-Agent / Referer).
 */
public final class Channel {

    public final String name;
    public final String url;
    public final String group;
    public final String logo;       // nullable
    public final String country;    // uppercase 2-letter code or ""
    public final String region;     // region id or ""
    public final String title;      // normalized Bangla station title or raw name
    public final String key;        // lowercase title for deduplication & backup lookup
    public final String topic;      // local category
    public final List<String> globalTopics;
    public final String search;     // dual-script searchable key
    public final boolean bangla;
    public final String userAgent;  // nullable
    public final String referer;    // nullable

    public Channel(String name, String url, String group, String logo) {
        this(name, url, group, logo, "", null, null);
    }

    public Channel(String name, String url, String group, String logo, String country) {
        this(name, url, group, logo, country, null, null);
    }

    public Channel(
        String name,
        String url,
        String group,
        String logo,
        String country,
        String userAgent,
        String referer
    ) {
        this.name = name != null ? name : "";
        this.url = url != null ? url : "";
        this.group = (group == null || group.isEmpty()) ? "Other" : group;
        this.logo = (logo == null || logo.trim().isEmpty()) ? null : logo.trim();
        this.userAgent = (userAgent == null || userAgent.trim().isEmpty()) ? null : userAgent.trim();
        this.referer = (referer == null || referer.trim().isEmpty()) ? null : referer.trim();

        String cc = country != null ? country.trim().toUpperCase(Locale.ROOT) : "";
        if ("GB".equals(cc)) cc = "UK";
        this.country = cc;
        this.region = Guide.regionForCountry(cc);
        this.title = Guide.title(this.name);
        this.key = this.title.toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        sb.append(Guide.searchKey(this.name)).append(' ').append(Guide.searchKey(this.title));
        if (!cc.isEmpty()) {
            Guide.CountryMeta meta = Guide.countryMeta(cc);
            sb.append(' ').append(cc.toLowerCase(Locale.ROOT));
            if (!meta.english.isEmpty()) {
                sb.append(' ').append(Guide.searchKey(meta.english));
            }
            if (!meta.bangla.isEmpty()) {
                sb.append(' ').append(Guide.searchKey(meta.bangla));
            }
        }
        this.search = sb.toString();

        this.bangla = Guide.isBangla(this.name, this.group, this.title);
        this.topic = Guide.topic(this.name, this.group);
        this.globalTopics = Guide.globalTopics(this.name, this.group);
    }

    public boolean matches(String tab) {
        return Guide.matchesTab(this, tab);
    }

    public boolean matchesForMode(String tab, boolean isGlobal) {
        return isGlobal ? Guide.matchesGlobalTab(this, tab) : Guide.matchesTab(this, tab);
    }

    public boolean hasCustomHeaders() {
        return userAgent != null || referer != null;
    }

    /** Merge fresher metadata (better logo/group/name/country/headers) for the same URL. */
    public Channel mergeMetadata(Channel fresher) {
        if (fresher == null || !url.equals(fresher.url)) return null;

        String nextName = !fresher.name.isEmpty() ? fresher.name : name;
        String nextGroup = (!fresher.group.isEmpty()
            && !"Other".equals(fresher.group)
            && !"Favorites".equals(fresher.group))
            ? fresher.group : group;
        String nextLogo = fresher.logo != null ? fresher.logo : logo;
        String nextCountry = !fresher.country.isEmpty() ? fresher.country : country;
        String nextUa = fresher.userAgent != null ? fresher.userAgent : userAgent;
        String nextRef = fresher.referer != null ? fresher.referer : referer;

        if (nextName.equals(name)
            && nextGroup.equals(group)
            && Objects.equals(nextLogo, logo)
            && nextCountry.equals(country)
            && Objects.equals(nextUa, userAgent)
            && Objects.equals(nextRef, referer)) {
            return null;
        }
        return new Channel(nextName, url, nextGroup, nextLogo, nextCountry, nextUa, nextRef);
    }
}
