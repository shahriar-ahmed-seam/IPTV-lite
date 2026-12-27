package com.lean.tarango.mobile.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * M3U/M3U8 parser with tvg-id country extraction, #EXTVLCOPT (http-user-agent, http-referrer),
 * Kodi pipe headers (url|User-Agent=...&Referer=...), and DRM stream skipping.
 */
public final class M3UParser {

    private M3UParser() {}

    public static List<Channel> parse(String raw) {
        List<Channel> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;

        String pendingName = null;
        String pendingGroup = "Other";
        String pendingLogo = null;
        String pendingCountry = "";
        String pendingUa = null;
        String pendingReferer = null;

        int len = raw.length();
        int pos = 0;
        while (pos < len) {
            int nl = raw.indexOf('\n', pos);
            String lineRaw = nl >= 0 ? raw.substring(pos, nl) : raw.substring(pos);
            pos = nl >= 0 ? nl + 1 : len;

            String line = stripBom(lineRaw.trim());
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXTINF")) {
                String g = extractAttr(line, "group-title");
                pendingGroup = (g != null && !g.isEmpty()) ? g : "Other";

                String l = extractAttr(line, "tvg-logo");
                pendingLogo = (l != null && l.startsWith("http")) ? l : null;

                String id = extractAttr(line, "tvg-id");
                pendingCountry = id != null ? Guide.extractCountryFromTvgId(id) : "";

                pendingUa = null;
                pendingReferer = null;

                int comma = line.lastIndexOf(',');
                String name = (comma >= 0 && comma + 1 < line.length())
                    ? line.substring(comma + 1).trim() : "";

                if (name.startsWith("#KODIPROP") || name.contains("license_key")) {
                    pendingName = null;
                } else {
                    pendingName = name;
                }
                continue;
            }

            if (line.startsWith("#EXTVLCOPT:")) {
                String opt = line.substring("#EXTVLCOPT:".length());
                int eq = opt.indexOf('=');
                if (eq > 0 && eq + 1 < opt.length()) {
                    String k = opt.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String v = opt.substring(eq + 1).trim();
                    if (!v.isEmpty()) {
                        if ("http-user-agent".equals(k)) {
                            pendingUa = v;
                        } else if ("http-referrer".equals(k) || "http-referer".equals(k)) {
                            pendingReferer = v;
                        }
                    }
                }
                continue;
            }

            if (line.startsWith("#")) {
                if (line.contains("license_key") || line.startsWith("#KODIPROP")) {
                    pendingName = null;
                }
                continue;
            }

            if (pendingName != null) {
                String cleanUrl = line;
                String pipeUa = null;
                String pipeRef = null;
                int pipe = line.indexOf('|');
                if (pipe > 0) {
                    cleanUrl = line.substring(0, pipe).trim();
                    String rest = line.substring(pipe + 1);
                    String[] pairs = rest.split("&");
                    for (String pair : pairs) {
                        int eq = pair.indexOf('=');
                        if (eq > 0 && eq + 1 < pair.length()) {
                            String k = pair.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                            String v = trimQuotes(pair.substring(eq + 1).trim());
                            if (!v.isEmpty()) {
                                if ("user-agent".equals(k)) {
                                    pipeUa = v;
                                } else if ("referer".equals(k) || "referrer".equals(k)) {
                                    pipeRef = v;
                                }
                            }
                        }
                    }
                }

                String ua = pendingUa != null ? pendingUa : pipeUa;
                String ref = pendingReferer != null ? pendingReferer : pipeRef;
                if (!pendingName.isEmpty() && isPlayableUrl(cleanUrl)) {
                    out.add(new Channel(
                        pendingName, cleanUrl, pendingGroup, pendingLogo,
                        pendingCountry, ua, ref
                    ));
                }
            }

            pendingName = null;
            pendingGroup = "Other";
            pendingLogo = null;
            pendingCountry = "";
            pendingUa = null;
            pendingReferer = null;
        }
        return out;
    }

    private static boolean isPlayableUrl(String url) {
        return url.startsWith("http://") || url.startsWith("https://");
    }

    private static String stripBom(String s) {
        return (!s.isEmpty() && s.charAt(0) == '\uFEFF') ? s.substring(1) : s;
    }

    private static String trimQuotes(String s) {
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    static String extractAttr(String line, String attr) {
        String key = attr + "=\"";
        int start = line.indexOf(key);
        if (start < 0) return null;
        start += key.length();
        int end = line.indexOf('"', start);
        if (end < 0) return null;
        return line.substring(start, end).trim();
    }
}
