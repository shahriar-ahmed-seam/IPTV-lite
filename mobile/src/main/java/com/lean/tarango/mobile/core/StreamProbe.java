package com.lean.tarango.mobile.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * High-accuracy IPTV stream prober with:
 *  - #EXTVLCOPT custom User-Agent & Referer support
 *  - Automatic Chrome UA fallback on 401/403/404/406 so working links are never missed
 *  - Shared in-memory CookieManager for session-bound IPTV streams
 *  - CMAF / fMP4 / EBML / MKV / FLV / Ogg / MPEG-TS / ADTS media sniffing
 *  - HLS DRM (SAMPLE-AES / Widevine / FairPlay / PlayReady / EXT-X-SESSION-KEY) rejection
 *  - Video-variant prioritization (up to 3 variants) & #EXT-X-MAP init check
 *  - DASH DRM rejection & <BaseURL>/init segment verification
 */
public final class StreamProbe {

    public static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 7.1; TV) ExoPlayer";
    public static final String BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final int MAX_MANIFEST_BYTES = 256 * 1024;
    private static final int CHUNK_BYTES = 1024;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 8500;
    private static final long DEADLINE_MS = 10500L;
    private static final int MAX_REDIRECTS = 8;

    static {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }
    }

    public enum ProbeResult {
        OK,
        TRANSIENT_FAILURE,
        DEFINITE_FAILURE
    }

    public static final class StreamHeaders {
        public final String userAgent;
        public final String referer;

        public StreamHeaders(String userAgent, String referer) {
            this.userAgent = (userAgent == null || userAgent.trim().isEmpty()) ? null : userAgent.trim();
            this.referer = (referer == null || referer.trim().isEmpty()) ? null : referer.trim();
        }

        public static final StreamHeaders EMPTY = new StreamHeaders(null, null);

        public boolean isEmpty() {
            return userAgent == null && referer == null;
        }
    }

    public static final class Outcome {
        public final ProbeResult result;
        public final StreamHeaders rescuedHeaders; // non-null if Chrome UA fallback rescued stream

        public Outcome(ProbeResult result, StreamHeaders rescuedHeaders) {
            this.result = result;
            this.rescuedHeaders = rescuedHeaders;
        }
    }

    private enum SampleErr {
        TRANSIENT,
        AUTH_OR_BLOCKED,
        DEFINITE;

        ProbeResult toProbeResult() {
            return this == TRANSIENT ? ProbeResult.TRANSIENT_FAILURE : ProbeResult.DEFINITE_FAILURE;
        }
    }

    private static final class Sample {
        final String finalUrl;
        final byte[] bytes;

        Sample(String finalUrl, byte[] bytes) {
            this.finalUrl = finalUrl;
            this.bytes = bytes;
        }

        String prefix() {
            int n = Math.min(bytes.length, 512);
            return new String(bytes, 0, n, StandardCharsets.UTF_8);
        }

        boolean isMedia() {
            return isMediaBytes(bytes);
        }
    }

    private static final class SampleOutcome {
        final Sample sample;
        final SampleErr err;

        SampleOutcome(Sample sample) {
            this.sample = sample;
            this.err = null;
        }

        SampleOutcome(SampleErr err) {
            this.sample = null;
            this.err = err;
        }
    }

    private static final class HlsSegment {
        final String url;
        final String keyUri;
        final String mapUri;
        final boolean hasGap;

        HlsSegment(String url, String keyUri, String mapUri, boolean hasGap) {
            this.url = url;
            this.keyUri = keyUri;
            this.mapUri = mapUri;
            this.hasGap = hasGap;
        }
    }

    private StreamProbe() {}

    public static Outcome probeWithHeaders(String url, StreamHeaders headers) {
        StreamHeaders h = headers != null ? headers : StreamHeaders.EMPTY;
        SampleErr err = probeInner(url, h);
        if (err == null) {
            return new Outcome(ProbeResult.OK, null);
        }
        if (err == SampleErr.AUTH_OR_BLOCKED && h.userAgent == null) {
            StreamHeaders fallback = new StreamHeaders(BROWSER_USER_AGENT, h.referer);
            SampleErr retryErr = probeInner(url, fallback);
            if (retryErr == null) {
                return new Outcome(ProbeResult.OK, fallback);
            }
            return new Outcome(retryErr.toProbeResult(), null);
        }
        return new Outcome(err.toProbeResult(), null);
    }

    private static SampleErr probeInner(String url, StreamHeaders headers) {
        SampleOutcome so = readSample(url, false, headers);
        if (so.err != null) return so.err;
        Sample sample = so.sample;

        if (sample.isMedia()) return null;

        String prefix = sample.prefix();
        if (prefix.contains("<MPD")) {
            return probeDash(sample, headers);
        }
        if (!prefix.contains("#EXTM3U")) {
            return SampleErr.DEFINITE;
        }

        String body = new String(sample.bytes, StandardCharsets.UTF_8);
        if (isHlsDrmProtected(body)) {
            return SampleErr.DEFINITE;
        }

        if (body.contains("#EXT-X-STREAM-INF")) {
            List<String> variants = extractHlsVariants(body, sample.finalUrl);
            boolean sawTransient = false;
            boolean sawAuth = false;
            int limit = Math.min(variants.size(), 3);
            for (int i = 0; i < limit; i++) {
                SampleOutcome vso = readSample(variants.get(i), false, headers);
                if (vso.err != null) {
                    if (vso.err == SampleErr.TRANSIENT) sawTransient = true;
                    else if (vso.err == SampleErr.AUTH_OR_BLOCKED) sawAuth = true;
                    continue;
                }
                String vBody = new String(vso.sample.bytes, StandardCharsets.UTF_8);
                SampleErr segErr = probeHlsSegments(vBody, vso.sample.finalUrl, headers);
                if (segErr == null) return null;
                if (segErr == SampleErr.TRANSIENT) sawTransient = true;
                else if (segErr == SampleErr.AUTH_OR_BLOCKED) sawAuth = true;
            }
            if (sawTransient) return SampleErr.TRANSIENT;
            if (sawAuth) return SampleErr.AUTH_OR_BLOCKED;
            return SampleErr.DEFINITE;
        }

        return probeHlsSegments(body, sample.finalUrl, headers);
    }

    public static boolean isHlsDrmProtected(String manifest) {
        if (manifest == null) return false;
        for (String raw : manifest.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-SESSION-KEY:")) return true;
            if (line.startsWith("#EXT-X-KEY:")) {
                String upper = line.toUpperCase(Locale.ROOT);
                if (upper.contains("METHOD=SAMPLE-AES")
                    || upper.contains("FAIRPLAY")
                    || upper.contains("WIDEVINE")
                    || upper.contains("PLAYREADY")
                    || upper.contains("COM.APPLE.STREAMINGKEYDELIVERY")
                    || upper.contains("EDEF8BA9-79D6-4ACE-A3C8-27DCD51D21ED")
                    || upper.contains("URI=\"SKD://")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static SampleErr probeHlsSegments(String manifest, String baseUrl, StreamHeaders headers) {
        if (isHlsDrmProtected(manifest)) return SampleErr.DEFINITE;

        List<HlsSegment> segments = extractHlsSegments(manifest, baseUrl);
        if (segments.isEmpty()) return SampleErr.DEFINITE;

        int tried = 0;
        boolean sawTransient = false;
        boolean sawAuth = false;
        for (int i = segments.size() - 1; i >= 0 && tried < 2; i--) {
            HlsSegment seg = segments.get(i);
            if (seg.hasGap) continue;
            tried++;

            if (seg.keyUri != null) {
                SampleOutcome kso = readSample(seg.keyUri, true, headers);
                if (kso.err != null) {
                    if (kso.err == SampleErr.TRANSIENT) sawTransient = true;
                    else if (kso.err == SampleErr.AUTH_OR_BLOCKED) sawAuth = true;
                    continue;
                }
                if (kso.sample.bytes.length != 16) continue;
            }

            if (seg.mapUri != null) {
                SampleOutcome mso = readSample(seg.mapUri, true, headers);
                if (mso.err != null) {
                    if (mso.err == SampleErr.TRANSIENT) sawTransient = true;
                    else if (mso.err == SampleErr.AUTH_OR_BLOCKED) sawAuth = true;
                    continue;
                }
                if (mso.sample.bytes.length == 0 || mso.sample.prefix().trim().startsWith("<")) {
                    continue;
                }
            }

            SampleOutcome dso = readSample(seg.url, true, headers);
            if (dso.err != null) {
                if (dso.err == SampleErr.TRANSIENT) sawTransient = true;
                else if (dso.err == SampleErr.AUTH_OR_BLOCKED) sawAuth = true;
                continue;
            }
            if (dso.sample.isMedia()
                || (seg.keyUri != null
                    && dso.sample.bytes.length >= CHUNK_BYTES
                    && !dso.sample.prefix().trim().startsWith("<"))) {
                return null;
            }
        }
        if (sawTransient) return SampleErr.TRANSIENT;
        if (sawAuth) return SampleErr.AUTH_OR_BLOCKED;
        return SampleErr.DEFINITE;
    }

    private static SampleErr probeDash(Sample sample, StreamHeaders headers) {
        String text = new String(sample.bytes, StandardCharsets.UTF_8);
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("contentprotection")
            && (lower.contains("cenc")
                || lower.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
                || lower.contains("9a04f079-9840-4286-ab92-e65be0885f95")
                || lower.contains("clearkey"))) {
            return SampleErr.DEFINITE;
        }

        String baseUrl = sample.finalUrl;
        int bs = text.indexOf("<BaseURL>");
        if (bs >= 0) {
            int be = text.indexOf("</BaseURL>", bs + 9);
            if (be > bs + 9) {
                String cand = text.substring(bs + 9, be).trim();
                String resolved = resolveUrl(sample.finalUrl, cand);
                if (resolved != null) {
                    if (cand.endsWith(".mp4") || cand.endsWith(".m4s")) {
                        SampleOutcome seg = readSample(resolved, true, headers);
                        if (seg.err != null) return seg.err;
                        return seg.sample.isMedia() ? null : SampleErr.DEFINITE;
                    }
                    baseUrl = resolved;
                }
            }
        }

        String initAttr = extractQuotedAttr(text, "initialization");
        if (initAttr != null && !initAttr.contains("$")) {
            String initUrl = resolveUrl(baseUrl, initAttr);
            if (initUrl != null) {
                SampleOutcome seg = readSample(initUrl, true, headers);
                if (seg.err != null) return seg.err;
                return seg.sample.isMedia() ? null : SampleErr.DEFINITE;
            }
        }

        if (text.contains("SegmentTemplate")
            && (lower.contains("mimetype=\"video") || lower.contains("contenttype=\"video"))) {
            return null;
        }
        return SampleErr.DEFINITE;
    }

    public static List<String> extractHlsVariants(String manifest, String baseUrl) {
        List<String> video = new ArrayList<>();
        List<String> audio = new ArrayList<>();
        Boolean pendingAudioOnly = null;

        for (String raw : manifest.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                String lower = line.toLowerCase(Locale.ROOT);
                boolean isAudioOnly = lower.contains("codecs=\"mp4a")
                    && !lower.contains("avc")
                    && !lower.contains("hev")
                    && !lower.contains("hvc")
                    && !lower.contains("vp9")
                    && !lower.contains("av01")
                    && !lower.contains("resolution=");
                pendingAudioOnly = isAudioOnly;
                continue;
            }
            if (line.startsWith("#")) continue;
            if (pendingAudioOnly != null) {
                String resolved = resolveUrl(baseUrl, line);
                if (resolved != null) {
                    if (pendingAudioOnly) audio.add(resolved);
                    else video.add(resolved);
                }
                pendingAudioOnly = null;
            }
        }
        video.addAll(audio);
        return video;
    }

    private static List<HlsSegment> extractHlsSegments(String manifest, String baseUrl) {
        List<HlsSegment> out = new ArrayList<>();
        String currentKey = null;
        String currentMap = null;
        boolean nextGap = false;
        boolean expectSeg = false;

        for (String raw : manifest.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=NONE")) {
                    currentKey = null;
                } else {
                    String uri = extractQuotedAttr(line, "URI");
                    if (uri != null) currentKey = resolveUrl(baseUrl, uri);
                }
                continue;
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                String uri = extractQuotedAttr(line, "URI");
                if (uri != null) currentMap = resolveUrl(baseUrl, uri);
                continue;
            }
            if ("#EXT-X-GAP".equals(line)) {
                nextGap = true;
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                expectSeg = true;
                continue;
            }
            if (line.startsWith("#")) continue;
            if (expectSeg) {
                expectSeg = false;
                String resolved = resolveUrl(baseUrl, line);
                if (resolved != null) {
                    out.add(new HlsSegment(resolved, currentKey, currentMap, nextGap));
                }
                nextGap = false;
            }
        }
        return out;
    }

    public static String extractQuotedAttr(String line, String attr) {
        String key = attr + "=\"";
        int start = line.indexOf(key);
        if (start < 0) return null;
        start += key.length();
        int end = line.indexOf('"', start);
        if (end < 0) return null;
        return line.substring(start, end);
    }

    public static String resolveUrl(String baseUrl, String relative) {
        if (relative == null || relative.isEmpty()) return null;
        try {
            if (relative.startsWith("http://") || relative.startsWith("https://")) {
                return relative;
            }
            return URI.create(baseUrl).resolve(relative).toString();
        } catch (Exception e) {
            try {
                return new URL(new URL(baseUrl), relative).toString();
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    public static boolean isMediaBytes(byte[] b) {
        if (b == null || b.length < 128) return false;
        // MPEG-TS (0x47 sync byte at 188-byte stride)
        if (b.length >= 512) {
            for (int i = 0; i < 188 && i + 376 < b.length; i++) {
                if ((b[i] & 0xFF) == 0x47
                    && (b[i + 188] & 0xFF) == 0x47
                    && (b[i + 376] & 0xFF) == 0x47) {
                    return true;
                }
            }
        }
        // ISO-BMFF / MP4 / CMAF / fMP4 boxes
        if (b.length >= 8) {
            String box = new String(b, 4, 4, StandardCharsets.US_ASCII);
            if ("ftyp".equals(box) || "styp".equals(box) || "moof".equals(box)
                || "sidx".equals(box) || "prft".equals(box) || "emsg".equals(box)
                || "mdat".equals(box) || "free".equals(box)) {
                return true;
            }
        }
        // Matroska / WebM EBML
        if ((b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
            && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) {
            return true;
        }
        // FLV / Ogg / ID3
        if ((b[0] == 'F' && b[1] == 'L' && b[2] == 'V' && b[3] == 1)
            || (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S')
            || (b[0] == 'I' && b[1] == 'D' && b[2] == '3')) {
            return true;
        }
        // ADTS AAC / MP3 sync
        return b.length >= 512 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0;
    }

    private static SampleOutcome readSample(String url, boolean chunkOnly, StreamHeaders headers) {
        long deadline = System.currentTimeMillis() + DEADLINE_MS;
        String current = url;
        HttpURLConnection conn = null;
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return new SampleOutcome(SampleErr.TRANSIENT);

                conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout((int) Math.min(CONNECT_TIMEOUT_MS, remaining));
                conn.setReadTimeout((int) Math.min(READ_TIMEOUT_MS, remaining));
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent",
                    headers.userAgent != null ? headers.userAgent : USER_AGENT);
                if (headers.referer != null) {
                    conn.setRequestProperty("Referer", headers.referer);
                }
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Connection", "close");

                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) return new SampleOutcome(SampleErr.DEFINITE);
                    String next = resolveUrl(current, loc);
                    if (next == null) return new SampleOutcome(SampleErr.DEFINITE);
                    current = next;
                    continue;
                }

                if (status < 200 || status >= 300) {
                    conn.disconnect();
                    conn = null;
                    if (status == 408 || status == 429 || status >= 500) {
                        return new SampleOutcome(SampleErr.TRANSIENT);
                    }
                    if (status == 401 || status == 403 || status == 404 || status == 406) {
                        return new SampleOutcome(SampleErr.AUTH_OR_BLOCKED);
                    }
                    return new SampleOutcome(SampleErr.DEFINITE);
                }

                int limit = chunkOnly ? CHUNK_BYTES : MAX_MANIFEST_BYTES;
                ByteArrayOutputStream baos = new ByteArrayOutputStream(chunkOnly ? CHUNK_BYTES : 8192);
                byte[] buf = new byte[4096];
                try (InputStream is = conn.getInputStream()) {
                    while (baos.size() < limit) {
                        if (System.currentTimeMillis() > deadline) {
                            return new SampleOutcome(SampleErr.TRANSIENT);
                        }
                        int toRead = Math.min(buf.length, limit - baos.size());
                        int n = is.read(buf, 0, toRead);
                        if (n < 0) break;
                        baos.write(buf, 0, n);
                        if (!chunkOnly && baos.size() >= CHUNK_BYTES && baos.size() < 2048) {
                            if (isMediaBytes(baos.toByteArray())) break;
                        }
                    }
                }
                return new SampleOutcome(new Sample(current, baos.toByteArray()));
            }
            return new SampleOutcome(SampleErr.DEFINITE);
        } catch (SocketTimeoutException e) {
            return new SampleOutcome(SampleErr.TRANSIENT);
        } catch (IOException e) {
            return new SampleOutcome(SampleErr.TRANSIENT);
        } catch (Exception e) {
            return new SampleOutcome(SampleErr.DEFINITE);
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }
}
