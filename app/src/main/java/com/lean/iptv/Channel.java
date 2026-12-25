package com.lean.iptv;

import java.util.Objects;

/** Plain data holder for one channel. */
public class Channel {
    public final String name;
    public final String url;
    public final String group;
    public final String logo;
    final String title, key, topic, search;
    final boolean bangla;

    public Channel(String name, String url, String group, String logo) {
        this.name = name == null ? "" : name;
        this.url = url == null ? "" : url;
        this.group = group == null ? "Other" : group;
        this.logo = (logo == null || logo.isEmpty()) ? null : logo;
        title = Guide.title(this.name);
        key = title.toLowerCase(java.util.Locale.ROOT);
        search = Guide.searchKey(this.name) + " " + Guide.searchKey(title);
        bangla = Guide.bangla(this);
        topic = Guide.topic(this);
    }

    boolean matches(String tab) {
        return Guide.ALL.equals(tab) || (Guide.BANGLA.equals(tab) && bangla) || topic.equals(tab);
    }

    /** Merge fresher metadata (e.g. better logo/group/name) for the same URL. */
    Channel mergeMetadata(Channel fresher) {
        if (fresher == null || !url.equals(fresher.url)) return this;
        String nextName = !fresher.name.isEmpty() ? fresher.name : name;
        String nextGroup = (!fresher.group.isEmpty() && !"Other".equals(fresher.group)
                && !"Favorites".equals(fresher.group)) ? fresher.group : group;
        String nextLogo = fresher.logo != null ? fresher.logo : logo;
        if (Objects.equals(name, nextName) && Objects.equals(group, nextGroup)
                && Objects.equals(logo, nextLogo)) {
            return this;
        }
        return new Channel(nextName, url, nextGroup, nextLogo);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Channel)) return false;
        Channel other = (Channel) o;
        return url.equals(other.url)
                && name.equals(other.name)
                && group.equals(other.group)
                && Objects.equals(logo, other.logo);
    }

    @Override
    public int hashCode() {
        return Objects.hash(url, name, group, logo);
    }
}
