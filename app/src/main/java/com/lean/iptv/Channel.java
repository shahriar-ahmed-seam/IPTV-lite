package com.lean.iptv;

/** Plain data holder for one channel. */
public class Channel {
    public final String name;
    public final String url;
    public final String group;
    public final String logo;
    final String title, key, topic, search;
    final boolean bangla;

    public Channel(String name, String url, String group, String logo) {
        this.name = name;
        this.url = url;
        this.group = group;
        this.logo = logo;
        title = Guide.title(name);
        key = title.toLowerCase(java.util.Locale.ROOT);
        search = Guide.searchKey(name) + " " + Guide.searchKey(title);
        bangla = Guide.bangla(this);
        topic = Guide.topic(this);
    }

    boolean matches(String tab) {
        return Guide.ALL.equals(tab) || (Guide.BANGLA.equals(tab) && bangla) || topic.equals(tab);
    }
}
