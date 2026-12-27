package com.lean.tarango.mobile.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * Embedded localhost-only HTTP/1.1 stream proxy for Media3 ExoPlayer, MultiView, and StreamRecorder:
 *  - Custom #EXTVLCOPT User-Agent / Referer + rescued Chrome UA forwarding
 *  - Persistent CookieManager across redirects and session-bound CDNs
 *  - Seamless HLS short-session auto-renewal (?nimblesessionid=, ?token=, ?wmsAuthSign=, etc.)
 *  - ZERO total request timeout (per-read 20s timeout only) so continuous .ts/HTTP streams never drop
 *  - DASH .mpd <BaseURL> rewriting via /dash/<hk>/<b64_dir>/<tail>
 *  - Neighbor HLS pre-warming (+1, -1) into a 14 MB RAM cache for near-instant channel zapping
 */
public final class LocalStreamProxy {

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_MANIFEST_BYTES = 2_000_000;
    private static final int MAX_PREWARM_SEG_BYTES = 3 * 1024 * 1024;
    private static final int MAX_RAM_CACHE_BYTES = 14 * 1024 * 1024;
    private static final long MASTER_TTL_MS = 25_000L;
    private static final long DYNAMIC_MASTER_TTL_MS = 10_000L;
    private static final long MEDIA_TTL_MS = 5_000L;
    private static final long SEGMENT_TTL_MS = 18_000L;
    private static final long FAST_START_MAX_BPS = 2_500_000L;

    static {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }
    }

    private static final class CachedEntry {
        final String contentType;
        final byte[] body;
        final long expiresAt;
        final boolean oneShot;
        final long insertedAt;

        CachedEntry(String contentType, byte[] body, long expiresAt, boolean oneShot, long insertedAt) {
            this.contentType = contentType;
            this.body = body;
            this.expiresAt = expiresAt;
            this.oneShot = oneShot;
            this.insertedAt = insertedAt;
        }
    }

    private ServerSocket serverSocket;
    private volatile int port = 0;
    private volatile boolean running = false;

    private final Map<String, StreamProbe.StreamHeaders> headersByUrl = new ConcurrentHashMap<>();
    private final Map<String, StreamProbe.StreamHeaders> headersByKey = new ConcurrentHashMap<>();
    private final Map<String, String> sessionAliases = new ConcurrentHashMap<>();
    private final Map<String, CachedEntry> streamCache = new LinkedHashMap<>(64);
    private int streamCacheBytes = 0;
    private final Set<String> inFlightPrewarm = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Semaphore prewarmSem = new Semaphore(2);

    private final ExecutorService connPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "tarango-proxy");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService prewarmPool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "tarango-prewarm");
        t.setDaemon(true);
        return t;
    });

    public synchronized int start() throws IOException {
        if (running && port > 0) return port;
        serverSocket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        port = serverSocket.getLocalPort();
        running = true;
        Thread acceptThread = new Thread(this::acceptLoop, "tarango-proxy-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return port;
    }

    public int getPort() {
        return port;
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }

    public void registerHeaders(String url, StreamProbe.StreamHeaders headers) {
        if (url == null || url.isEmpty() || headers == null || headers.isEmpty()) return;
        String key = CustomSources.fnv1aHex(url);
        headersByUrl.put(url, headers);
        headersByKey.put(key, headers);
    }

    public String buildStreamUrl(String upstreamUrl, boolean fresh) {
        if (port <= 0 || upstreamUrl == null || upstreamUrl.isEmpty()) return upstreamUrl;
        String endpoint = "/stream";
        String lower = upstreamUrl.toLowerCase(Locale.ROOT);
        String p = pathOf(upstreamUrl).toLowerCase(Locale.ROOT);
        if (p.endsWith(".m3u8") || p.endsWith(".m3u") || lower.contains(".m3u8") || lower.contains("format=m3u8")) {
            endpoint = "/stream.m3u8";
        } else if (p.endsWith(".mpd") || lower.contains(".mpd") || lower.contains("format=mpd")) {
            endpoint = "/stream.mpd";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("http://127.0.0.1:").append(port).append(endpoint).append("?url=").append(pctEncode(upstreamUrl));
        StreamProbe.StreamHeaders h = headersByUrl.get(upstreamUrl);
        if (h != null && !h.isEmpty()) {
            sb.append("&hk=").append(CustomSources.fnv1aHex(upstreamUrl));
        }
        if (fresh) {
            sb.append("&fresh=1");
        }
        return sb.toString();
    }

    public static String initialMimeHint(String upstreamUrl) {
        if (upstreamUrl == null || upstreamUrl.isEmpty()) return null;
        String lower = upstreamUrl.toLowerCase(Locale.ROOT);
        String p = pathOf(upstreamUrl).toLowerCase(Locale.ROOT);
        if (p.endsWith(".m3u8") || p.endsWith(".m3u") || lower.contains(".m3u8") || lower.contains("format=m3u8")) {
            return "application/x-mpegURL";
        }
        if (p.endsWith(".mpd") || lower.contains(".mpd") || lower.contains("format=mpd")) {
            return "application/dash+xml";
        }
        if (p.endsWith(".ts") || p.endsWith(".mp4") || p.endsWith(".mkv")
            || p.endsWith(".flv") || p.endsWith(".mp3") || p.endsWith(".aac")
            || p.endsWith(".ogg") || p.endsWith(".webm")) {
            return null; // Progressive container
        }
        // Most extensionless IPTV URLs (e.g. /live/stream.php or /channel/123) serve HLS
        return "application/x-mpegURL";
    }

    public void prewarmChannels(List<String> urls) {
        if (!running || port <= 0 || urls == null || urls.isEmpty()) return;
        int limit = Math.min(urls.size(), 2);
        for (int i = 0; i < limit; i++) {
            final String url = urls.get(i);
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) continue;
            if (!inFlightPrewarm.add(url)) continue;
            prewarmPool.execute(() -> {
                try {
                    if (!prewarmSem.tryAcquire()) return;
                    try {
                        prewarmSingleHls(url);
                    } finally {
                        prewarmSem.release();
                    }
                } finally {
                    inFlightPrewarm.remove(url);
                }
            });
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(30_000);
                connPool.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 4096);
            BufferedOutputStream out = new BufferedOutputStream(s.getOutputStream(), 16384);

            String requestLine = readAsciiLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            String rangeHeader = null;
            String headerLine;
            while ((headerLine = readAsciiLine(in)) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    String name = headerLine.substring(0, colon).trim();
                    if ("Range".equalsIgnoreCase(name)) {
                        rangeHeader = headerLine.substring(colon + 1).trim();
                    }
                }
            }

            String[] parts = requestLine.split("\\s+");
            if (parts.length < 2) {
                writeSimple(out, "400 Bad Request", "text/plain", "Bad Request".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String method = parts[0];
            String target = parts[1];
            boolean headOnly = "HEAD".equalsIgnoreCase(method);
            if (!"GET".equalsIgnoreCase(method) && !headOnly) {
                writeSimple(out, "405 Method Not Allowed", "text/plain", new byte[0]);
                return;
            }

            String path = target;
            String query = "";
            int qIdx = target.indexOf('?');
            if (qIdx >= 0) {
                path = target.substring(0, qIdx);
                query = target.substring(qIdx + 1);
            }

            if (path.startsWith("/dash/")) {
                handleDashAsset(out, path, query, rangeHeader, headOnly);
                return;
            }

            if (!"/stream".equals(path) && !"/stream.m3u8".equals(path) && !"/stream.mpd".equals(path)) {
                writeSimple(out, "404 Not Found", "text/plain", new byte[0]);
                return;
            }

            Map<String, String> params = parseQuery(query);
            String upstreamUrl = params.get("url");
            if (upstreamUrl == null || !(upstreamUrl.startsWith("http://") || upstreamUrl.startsWith("https://"))) {
                writeSimple(out, "400 Bad Request", "text/plain", new byte[0]);
                return;
            }
            String masterUrl = params.get("master");
            String slot = params.get("slot");
            String hk = params.get("hk");
            boolean fresh = "1".equals(params.get("fresh")) || "true".equalsIgnoreCase(params.get("fresh"));

            handleStream(out, upstreamUrl, masterUrl, slot, hk, fresh, rangeHeader, headOnly);
        } catch (IOException ignored) {
            // Client closed connection cleanly during zap or seek
        }
    }

    private void handleDashAsset(
        OutputStream out,
        String path,
        String query,
        String rangeHeader,
        boolean headOnly
    ) throws IOException {
        String rest = path.substring("/dash/".length());
        int s1 = rest.indexOf('/');
        if (s1 <= 0) {
            writeSimple(out, "400 Bad Request", "text/plain", new byte[0]);
            return;
        }
        String hkSeg = rest.substring(0, s1);
        String afterHk = rest.substring(s1 + 1);
        int s2 = afterHk.indexOf('/');
        if (s2 <= 0) {
            writeSimple(out, "400 Bad Request", "text/plain", new byte[0]);
            return;
        }
        String b64Dir = afterHk.substring(0, s2);
        String tail = afterHk.substring(s2 + 1);
        byte[] decoded = b64UrlDecode(b64Dir);
        if (decoded == null) {
            writeSimple(out, "400 Bad Request", "text/plain", new byte[0]);
            return;
        }
        String baseDir = new String(decoded, StandardCharsets.UTF_8);
        String relWithQuery = query.isEmpty() ? tail : (tail + "?" + query);
        String upstream = StreamProbe.resolveUrl(baseDir, relWithQuery);
        if (upstream == null) {
            writeSimple(out, "400 Bad Request", "text/plain", new byte[0]);
            return;
        }

        StreamProbe.StreamHeaders hdrs = resolveHeaders(upstream, hkSeg, null).headers;
        HttpResult res = openUpstream(upstream, hdrs, rangeHeader);
        if (res == null) {
            writeSimple(out, "502 Bad Gateway", "text/plain", new byte[0]);
            return;
        }
        try {
            if (res.status < 200 || res.status >= 300) {
                writeSimple(out, res.status + " Error", "text/plain", new byte[0]);
                return;
            }
            relayDirect(out, res, null, headOnly);
        } finally {
            res.close();
        }
    }

    private void handleStream(
        OutputStream out,
        String url,
        String masterUrl,
        String slot,
        String hk,
        boolean fresh,
        String rangeHeader,
        boolean headOnly
    ) throws IOException {
        if (fresh) {
            clearSessionAliasesFor(url);
            if (masterUrl != null) clearSessionAliasesFor(masterUrl);
        }

        ResolvedHeaders rh = resolveHeaders(url, hk, masterUrl);
        StreamProbe.StreamHeaders hdrs = rh.headers;
        String effectiveHk = rh.key;

        String effectiveUrl = url;
        if (!fresh && masterUrl != null && slot != null) {
            String alias = getSessionAlias(masterUrl, slot);
            if (alias != null) effectiveUrl = alias;
        }

        // Instant RAM cache hit for pre-warmed manifests / segments
        if (!fresh && rangeHeader == null) {
            CachedEntry hit = cacheGet(effectiveUrl);
            if (hit != null) {
                writeSimple(out, "200 OK", hit.contentType, headOnly ? new byte[0] : hit.body);
                return;
            }
        }

        HttpResult res = openUpstream(effectiveUrl, hdrs, rangeHeader);
        boolean shouldRenew = (res == null)
            || (res.status == 401 || res.status == 403 || res.status == 404 || res.status == 410);
        if (shouldRenew && masterUrl != null && slot != null) {
            if (res != null) res.close();
            String renewed = refreshMasterSlot(hdrs, masterUrl, slot);
            if (renewed != null) {
                effectiveUrl = renewed;
                res = openUpstream(effectiveUrl, hdrs, rangeHeader);
            } else {
                res = null;
            }
        }

        if (res == null) {
            writeSimple(out, "502 Bad Gateway", "text/plain", new byte[0]);
            return;
        }

        try {
            if (res.status < 200 || res.status >= 300) {
                writeSimple(out, res.status + " Error", "text/plain", new byte[0]);
                return;
            }

            String ctLower = res.contentType.toLowerCase(Locale.ROOT);
            String pathLower = pathOf(res.finalUrl).toLowerCase(Locale.ROOT);
            boolean looksHls = ctLower.contains("mpegurl")
                || pathLower.endsWith(".m3u8")
                || pathLower.endsWith(".m3u");
            boolean looksDash = ctLower.contains("dash+xml") || pathLower.endsWith(".mpd");

            if (looksHls) {
                byte[] body = ChannelCache.readAllBytes(res.conn.getInputStream(), MAX_MANIFEST_BYTES);
                writeMaybeHls(out, url, res.finalUrl, res.contentType, body, effectiveHk, headOnly);
                return;
            }

            if (looksDash) {
                byte[] body = ChannelCache.readAllBytes(res.conn.getInputStream(), MAX_MANIFEST_BYTES);
                writeDash(out, res.finalUrl, body, effectiveHk, headOnly);
                return;
            }

            boolean maybeSniff = !headOnly
                && rangeHeader == null
                && !ctLower.startsWith("video/")
                && !ctLower.startsWith("audio/")
                && (res.contentLength < 0 || res.contentLength <= 1_500_000L);

            if (maybeSniff) {
                InputStream is = res.conn.getInputStream();
                byte[] firstBuf = new byte[4096];
                int n = is.read(firstBuf);
                if (n <= 0) {
                    writeSimple(out, "200 OK", res.contentType, new byte[0]);
                    return;
                }
                String head = new String(firstBuf, 0, Math.min(n, 256), StandardCharsets.UTF_8).trim();
                if (head.startsWith("#EXTM3U") || head.contains("<MPD")) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(n + 8192);
                    baos.write(firstBuf, 0, n);
                    byte[] rest = ChannelCache.readAllBytes(is, MAX_MANIFEST_BYTES - n);
                    baos.write(rest);
                    byte[] full = baos.toByteArray();
                    if (head.startsWith("#EXTM3U")) {
                        writeMaybeHls(out, url, res.finalUrl, res.contentType, full, effectiveHk, false);
                    } else {
                        writeDash(out, res.finalUrl, full, effectiveHk, false);
                    }
                    return;
                }
                byte[] prefix = java.util.Arrays.copyOf(firstBuf, n);
                relayDirect(out, res, prefix, false);
                return;
            }

            relayDirect(out, res, null, headOnly);
        } finally {
            res.close();
        }
    }

    private void writeMaybeHls(
        OutputStream out,
        String originalUrl,
        String finalUrl,
        String contentType,
        byte[] bytes,
        String hk,
        boolean headOnly
    ) throws IOException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.trim().startsWith("#EXTM3U")) {
            boolean isMaster = text.contains("#EXT-X-STREAM-INF");
            boolean dynamicSession = isMaster && hasDynamicSessionToken(text);
            String rewritten = rewriteHlsManifestWithContext(
                text, finalUrl, port, isMaster ? originalUrl : null, hk
            );
            byte[] outBytes = rewritten.getBytes(StandardCharsets.UTF_8);
            if (isMaster && !dynamicSession) {
                cachePut(originalUrl, "application/vnd.apple.mpegurl", outBytes, MASTER_TTL_MS, false);
            }
            writeSimple(out, "200 OK", "application/vnd.apple.mpegurl", headOnly ? new byte[0] : outBytes);
            return;
        }
        writeSimple(out, "200 OK", contentType, headOnly ? new byte[0] : bytes);
    }

    private void writeDash(
        OutputStream out,
        String finalUrl,
        byte[] bytes,
        String hk,
        boolean headOnly
    ) throws IOException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        String rewritten = rewriteDashManifest(text, finalUrl, port, hk);
        byte[] outBytes = rewritten.getBytes(StandardCharsets.UTF_8);
        writeSimple(out, "200 OK", "application/dash+xml", headOnly ? new byte[0] : outBytes);
    }

    private void relayDirect(OutputStream out, HttpResult res, byte[] alreadyRead, boolean headOnly) throws IOException {
        StringBuilder hdr = new StringBuilder(256);
        hdr.append("HTTP/1.1 ").append(res.status).append(" OK\r\n");
        hdr.append("Content-Type: ").append(res.contentType).append("\r\n");
        if (res.contentEncoding == null && res.contentLength >= 0) {
            hdr.append("Content-Length: ").append(res.contentLength).append("\r\n");
        }
        if (res.contentRange != null) {
            hdr.append("Content-Range: ").append(res.contentRange).append("\r\n");
        }
        hdr.append("Access-Control-Allow-Origin: *\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (headOnly) return;

        if (alreadyRead != null && alreadyRead.length > 0) {
            out.write(alreadyRead);
            out.flush();
        }
        InputStream is = res.conn.getInputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) >= 0) {
            if (n > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        }
    }

    private String refreshMasterSlot(StreamProbe.StreamHeaders hdrs, String masterUrl, String slot) {
        HttpResult res = openUpstream(masterUrl, hdrs, null);
        if (res == null) return null;
        try {
            if (res.status < 200 || res.status >= 300) return null;
            byte[] bytes = ChannelCache.readAllBytes(res.conn.getInputStream(), MAX_MANIFEST_BYTES);
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (!text.trim().startsWith("#EXTM3U")) return null;
            String freshUrl = extractMasterSlotUrl(text, res.finalUrl, slot);
            if (freshUrl != null) {
                setSessionAlias(masterUrl, slot, freshUrl);
            }
            return freshUrl;
        } catch (IOException e) {
            return null;
        } finally {
            res.close();
        }
    }

    private void prewarmSingleHls(String channelUrl) {
        ResolvedHeaders rh = resolveHeaders(channelUrl, null, null);
        HttpResult res = openUpstream(channelUrl, rh.headers, null);
        if (res == null) return;
        String finalUrl;
        String text;
        try {
            if (res.status < 200 || res.status >= 300) return;
            String ct = res.contentType.toLowerCase(Locale.ROOT);
            String pl = pathOf(res.finalUrl).toLowerCase(Locale.ROOT);
            if (!(ct.contains("mpegurl") || pl.endsWith(".m3u8") || pl.endsWith(".m3u"))) return;
            byte[] bytes = ChannelCache.readAllBytes(res.conn.getInputStream(), 1_000_000);
            text = new String(bytes, StandardCharsets.UTF_8);
            if (!text.trim().startsWith("#EXTM3U")) return;
            finalUrl = res.finalUrl;
        } catch (IOException e) {
            return;
        } finally {
            res.close();
        }

        boolean isMaster = text.contains("#EXT-X-STREAM-INF");
        boolean dynamicSession = isMaster && hasDynamicSessionToken(text);
        String rewritten = rewriteHlsManifestWithContext(
            text, finalUrl, port, isMaster ? channelUrl : null, rh.key
        );
        cachePut(
            channelUrl,
            "application/vnd.apple.mpegurl",
            rewritten.getBytes(StandardCharsets.UTF_8),
            !isMaster ? MEDIA_TTL_MS : (dynamicSession ? DYNAMIC_MASTER_TTL_MS : MASTER_TTL_MS),
            !isMaster || dynamicSession
        );

        if (isMaster) {
            String variant = pickFastStartVariant(text, finalUrl);
            if (variant != null) {
                prewarmMediaPlaylist(variant, rh.headers, rh.key);
            }
        } else {
            prewarmLiveEdgeSegments(text, finalUrl, rh.headers);
        }
    }

    private void prewarmMediaPlaylist(String mediaUrl, StreamProbe.StreamHeaders hdrs, String hk) {
        HttpResult res = openUpstream(mediaUrl, hdrs, null);
        if (res == null) return;
        String finalUrl;
        String text;
        try {
            if (res.status < 200 || res.status >= 300) return;
            byte[] bytes = ChannelCache.readAllBytes(res.conn.getInputStream(), 1_000_000);
            text = new String(bytes, StandardCharsets.UTF_8);
            if (!text.trim().startsWith("#EXTM3U")) return;
            finalUrl = res.finalUrl;
        } catch (IOException e) {
            return;
        } finally {
            res.close();
        }
        String rewritten = rewriteHlsManifestWithContext(text, finalUrl, port, null, hk);
        cachePut(
            mediaUrl,
            "application/vnd.apple.mpegurl",
            rewritten.getBytes(StandardCharsets.UTF_8),
            MEDIA_TTL_MS,
            true
        );
        prewarmLiveEdgeSegments(text, finalUrl, hdrs);
    }

    private void prewarmLiveEdgeSegments(String mediaText, String baseUrl, StreamProbe.StreamHeaders hdrs) {
        List<String> segs = new ArrayList<>();
        String initUri = null;
        boolean expect = false;
        boolean gap = false;
        for (String raw : mediaText.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-MAP:")) {
                String u = StreamProbe.extractQuotedAttr(line, "URI");
                if (u != null) initUri = StreamProbe.resolveUrl(baseUrl, u);
            } else if ("#EXT-X-GAP".equals(line)) {
                gap = true;
            } else if (line.startsWith("#EXTINF:")) {
                expect = true;
            } else if (!line.startsWith("#") && expect) {
                expect = false;
                if (!gap) {
                    String r = StreamProbe.resolveUrl(baseUrl, line);
                    if (r != null) segs.add(r);
                }
                gap = false;
            }
        }
        List<String> targets = new ArrayList<>(3);
        if (initUri != null) targets.add(initUri);
        for (int i = segs.size() - 1; i >= 0 && targets.size() < 3; i--) {
            String u = segs.get(i);
            if (!targets.contains(u)) targets.add(u);
        }
        for (String t : targets) {
            if (cacheHasFresh(t)) continue;
            HttpResult r = openUpstream(t, hdrs, null);
            if (r == null) continue;
            try {
                if (r.status >= 200 && r.status < 300) {
                    byte[] body = ChannelCache.readAllBytes(r.conn.getInputStream(), MAX_PREWARM_SEG_BYTES + 1);
                    if (body.length > 0 && body.length <= MAX_PREWARM_SEG_BYTES) {
                        cachePut(t, r.contentType, body, SEGMENT_TTL_MS, false);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                r.close();
            }
        }
    }

    private static String pickFastStartVariant(String master, String baseUrl) {
        String bestUnderCap = null;
        long bestUnderCapBw = -1;
        String lowestAny = null;
        long lowestAnyBw = Long.MAX_VALUE;
        long pendingBw = -1;
        boolean pendingVideo = true;

        for (String raw : master.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                long bw = extractNumericAttr(line, "AVERAGE-BANDWIDTH");
                if (bw <= 0) bw = extractNumericAttr(line, "BANDWIDTH");
                if (bw <= 0) bw = 1_500_000L;
                String lower = line.toLowerCase(Locale.ROOT);
                boolean audioOnly = lower.contains("codecs=\"mp4a")
                    && !lower.contains("avc") && !lower.contains("hev")
                    && !lower.contains("hvc") && !lower.contains("resolution=");
                pendingBw = bw;
                pendingVideo = !audioOnly;
            } else if (!line.startsWith("#") && pendingBw > 0) {
                String resolved = StreamProbe.resolveUrl(baseUrl, line);
                if (resolved != null && pendingVideo) {
                    if (pendingBw <= FAST_START_MAX_BPS && pendingBw > bestUnderCapBw) {
                        bestUnderCapBw = pendingBw;
                        bestUnderCap = resolved;
                    }
                    if (pendingBw < lowestAnyBw) {
                        lowestAnyBw = pendingBw;
                        lowestAny = resolved;
                    }
                }
                pendingBw = -1;
            }
        }
        return bestUnderCap != null ? bestUnderCap : lowestAny;
    }

    private static long extractNumericAttr(String line, String attr) {
        String key = attr + "=";
        int start = line.indexOf(key);
        if (start < 0) return -1;
        start += key.length();
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        if (end == start) return -1;
        try {
            return Long.parseLong(line.substring(start, end));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---------- Static Rewriting Utilities (Unit-Tested) ----------

    public static boolean hasDynamicSessionToken(String manifest) {
        if (manifest == null) return false;
        String lower = manifest.toLowerCase(Locale.ROOT);
        return lower.contains("nimblesessionid=")
            || lower.contains("wmsauthsign=")
            || lower.contains("token=")
            || lower.contains("hdnts=")
            || lower.contains("sessionid=")
            || lower.contains("session=")
            || lower.contains("expires=");
    }

    public static String rewriteHlsManifestWithContext(
        String manifest,
        String baseUrl,
        int port,
        String masterUrl,
        String hk
    ) {
        StringBuilder out = new StringBuilder(manifest.length() + 512);
        boolean expectVariant = false;
        int variantIdx = 0;
        int mediaIdx = 0;

        for (String rawLine : manifest.split("\n", -1)) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                out.append('\n');
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
                    expectVariant = true;
                }
                if (trimmed.contains("URI=\"")) {
                    boolean isMedia = masterUrl != null && trimmed.startsWith("#EXT-X-MEDIA:");
                    String mSlot = isMedia ? ("m" + (mediaIdx++)) : null;
                    out.append(rewriteUriAttributes(
                        trimmed, baseUrl, port, isMedia ? masterUrl : null, mSlot, hk
                    ));
                } else {
                    out.append(trimmed);
                }
                out.append('\n');
                continue;
            }
            String resolved = StreamProbe.resolveUrl(baseUrl, trimmed);
            if (resolved != null) {
                if (expectVariant) {
                    expectVariant = false;
                    String vSlot = "v" + (variantIdx++);
                    out.append(proxyStreamUrlOpts(
                        port, resolved, masterUrl, masterUrl != null ? vSlot : null, hk
                    ));
                } else {
                    out.append(proxyStreamUrlOpts(port, resolved, null, null, hk));
                }
            } else {
                expectVariant = false;
                out.append(trimmed);
            }
            out.append('\n');
        }
        return out.toString();
    }

    public static String extractMasterSlotUrl(String manifest, String baseUrl, String wantedSlot) {
        boolean expectVariant = false;
        int variantIdx = 0;
        int mediaIdx = 0;
        String firstVariant = null;

        for (String rawLine : manifest.split("\n")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
                    expectVariant = true;
                } else if (trimmed.startsWith("#EXT-X-MEDIA:") && trimmed.contains("URI=\"")) {
                    String mSlot = "m" + (mediaIdx++);
                    if (mSlot.equals(wantedSlot)) {
                        String uri = StreamProbe.extractQuotedAttr(trimmed, "URI");
                        return uri != null ? StreamProbe.resolveUrl(baseUrl, uri) : null;
                    }
                }
                continue;
            }
            if (expectVariant) {
                expectVariant = false;
                String vSlot = "v" + (variantIdx++);
                String resolved = StreamProbe.resolveUrl(baseUrl, trimmed);
                if (resolved != null) {
                    if (firstVariant == null) firstVariant = resolved;
                    if (vSlot.equals(wantedSlot)) return resolved;
                }
            }
        }
        return (wantedSlot != null && wantedSlot.startsWith("v")) ? firstVariant : null;
    }

    private static String rewriteUriAttributes(
        String line,
        String baseUrl,
        int port,
        String masterUrl,
        String slot,
        String hk
    ) {
        StringBuilder out = new StringBuilder(line.length() + 64);
        int pos = 0;
        while (true) {
            int found = line.indexOf("URI=\"", pos);
            if (found < 0) {
                out.append(line.substring(pos));
                break;
            }
            int valStart = found + 5;
            out.append(line, pos, valStart);
            int valEnd = line.indexOf('"', valStart);
            if (valEnd < 0) {
                out.append(line.substring(valStart));
                break;
            }
            String uriVal = line.substring(valStart, valEnd);
            String resolved = StreamProbe.resolveUrl(baseUrl, uriVal);
            if (resolved != null) {
                out.append(proxyStreamUrlOpts(port, resolved, masterUrl, slot, hk));
            } else {
                out.append(uriVal);
            }
            out.append('"');
            pos = valEnd + 1;
        }
        return out.toString();
    }

    public static String rewriteDashManifest(String mpd, String finalUrl, int port, String hk) {
        String hkSeg = (hk != null && !hk.isEmpty()) ? hk : "0";
        String dirUrl = baseDirOf(finalUrl);
        String proxyBase = "http://127.0.0.1:" + port + "/dash/" + hkSeg + "/"
            + b64UrlEncode(dirUrl.getBytes(StandardCharsets.UTF_8)) + "/";

        int bs = mpd.indexOf("<BaseURL>");
        if (bs >= 0) {
            int be = mpd.indexOf("</BaseURL>", bs + 9);
            if (be > bs + 9) {
                String existing = mpd.substring(bs + 9, be).trim();
                String resolved = StreamProbe.resolveUrl(finalUrl, existing);
                if (resolved != null) {
                    if (!resolved.endsWith("/")) resolved += "/";
                    String proxied = "http://127.0.0.1:" + port + "/dash/" + hkSeg + "/"
                        + b64UrlEncode(resolved.getBytes(StandardCharsets.UTF_8)) + "/";
                    return mpd.substring(0, bs + 9) + proxied + mpd.substring(be);
                }
            }
        }

        int mpdPos = mpd.indexOf("<MPD");
        if (mpdPos >= 0) {
            int gt = mpd.indexOf('>', mpdPos);
            if (gt > mpdPos) {
                int insertAt = gt + 1;
                return mpd.substring(0, insertAt) + "<BaseURL>" + proxyBase + "</BaseURL>" + mpd.substring(insertAt);
            }
        }
        return mpd;
    }

    public static String proxyStreamUrlOpts(int port, String upstream, String masterUrl, String slot, String hk) {
        StringBuilder out = new StringBuilder(128);
        out.append("http://127.0.0.1:").append(port).append("/stream?url=").append(pctEncode(upstream));
        if (masterUrl != null && slot != null) {
            out.append("&master=").append(pctEncode(masterUrl)).append("&slot=").append(slot);
        }
        if (hk != null && !hk.isEmpty() && !"0".equals(hk)) {
            out.append("&hk=").append(hk);
        }
        return out.toString();
    }

    // ---------- Internal Helpers ----------

    private static final class ResolvedHeaders {
        final StreamProbe.StreamHeaders headers;
        final String key;

        ResolvedHeaders(StreamProbe.StreamHeaders headers, String key) {
            this.headers = headers;
            this.key = key;
        }
    }

    private ResolvedHeaders resolveHeaders(String url, String hk, String master) {
        if (hk != null && !hk.isEmpty() && !"0".equals(hk)) {
            StreamProbe.StreamHeaders h = headersByKey.get(hk);
            if (h != null) return new ResolvedHeaders(h, hk);
        }
        StreamProbe.StreamHeaders h = headersByUrl.get(url);
        if (h != null) return new ResolvedHeaders(h, CustomSources.fnv1aHex(url));
        if (master != null) {
            StreamProbe.StreamHeaders mh = headersByUrl.get(master);
            if (mh != null) return new ResolvedHeaders(mh, CustomSources.fnv1aHex(master));
        }
        return new ResolvedHeaders(null, null);
    }

    private String getSessionAlias(String master, String slot) {
        return sessionAliases.get(master + "\u0001" + slot);
    }

    private void setSessionAlias(String master, String slot, String freshUrl) {
        if (sessionAliases.size() > 256) sessionAliases.clear();
        sessionAliases.put(master + "\u0001" + slot, freshUrl);
    }

    private void clearSessionAliasesFor(String master) {
        String prefix = master + "\u0001";
        Iterator<String> it = sessionAliases.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) it.remove();
        }
    }

    private synchronized CachedEntry cacheGet(String url) {
        CachedEntry e = streamCache.get(url);
        if (e == null) return null;
        long now = System.currentTimeMillis();
        if (now >= e.expiresAt) {
            streamCache.remove(url);
            streamCacheBytes = Math.max(0, streamCacheBytes - e.body.length);
            return null;
        }
        if (e.oneShot) {
            streamCache.remove(url);
            streamCacheBytes = Math.max(0, streamCacheBytes - e.body.length);
        }
        return e;
    }

    private synchronized boolean cacheHasFresh(String url) {
        CachedEntry e = streamCache.get(url);
        return e != null && System.currentTimeMillis() < e.expiresAt;
    }

    private synchronized void cachePut(String url, String ct, byte[] body, long ttlMs, boolean oneShot) {
        if (body == null || body.length == 0 || body.length > MAX_PREWARM_SEG_BYTES) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, CachedEntry>> it = streamCache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, CachedEntry> en = it.next();
            if (now >= en.getValue().expiresAt) {
                streamCacheBytes = Math.max(0, streamCacheBytes - en.getValue().body.length);
                it.remove();
            }
        }
        CachedEntry prev = streamCache.remove(url);
        if (prev != null) streamCacheBytes = Math.max(0, streamCacheBytes - prev.body.length);

        while (streamCacheBytes + body.length > MAX_RAM_CACHE_BYTES && !streamCache.isEmpty()) {
            Iterator<Map.Entry<String, CachedEntry>> oldestIt = streamCache.entrySet().iterator();
            if (!oldestIt.hasNext()) break;
            Map.Entry<String, CachedEntry> oldest = oldestIt.next();
            streamCacheBytes = Math.max(0, streamCacheBytes - oldest.getValue().body.length);
            oldestIt.remove();
        }
        streamCache.put(url, new CachedEntry(ct, body, now + ttlMs, oneShot, now));
        streamCacheBytes += body.length;
    }

    private static final class HttpResult {
        final HttpURLConnection conn;
        final String finalUrl;
        final int status;
        final String contentType;
        final long contentLength;
        final String contentEncoding;
        final String contentRange;

        HttpResult(HttpURLConnection conn, String finalUrl, int status) {
            this.conn = conn;
            this.finalUrl = finalUrl;
            this.status = status;
            String ct = conn.getContentType();
            this.contentType = (ct != null && !ct.isEmpty()) ? ct : "application/octet-stream";
            this.contentLength = conn.getContentLengthLong();
            this.contentEncoding = conn.getContentEncoding();
            this.contentRange = conn.getHeaderField("Content-Range");
        }

        void close() {
            try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static HttpResult openUpstream(String url, StreamProbe.StreamHeaders hdrs, String rangeHeader) {
        String current = url;
        for (int hop = 0; hop <= 8; hop++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setInstanceFollowRedirects(false);
                // CRITICAL: Only connect + per-read stall timeouts, NEVER a total stream timeout!
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent",
                    (hdrs != null && hdrs.userAgent != null) ? hdrs.userAgent : StreamProbe.USER_AGENT);
                if (hdrs != null && hdrs.referer != null) {
                    conn.setRequestProperty("Referer", hdrs.referer);
                }
                if (rangeHeader != null && !rangeHeader.isEmpty()) {
                    conn.setRequestProperty("Range", rangeHeader);
                }
                conn.setRequestProperty("Accept", "*/*");

                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || loc.isEmpty()) return null;
                    String next = StreamProbe.resolveUrl(current, loc);
                    if (next == null) return null;
                    current = next;
                    continue;
                }
                return new HttpResult(conn, current, status);
            } catch (Exception e) {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
                return null;
            }
        }
        return null;
    }

    private static void writeSimple(OutputStream out, String status, String contentType, byte[] body) throws IOException {
        String header = "HTTP/1.1 " + status + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Content-Length: " + body.length + "\r\n"
            + "Access-Control-Allow-Origin: *\r\n"
            + "Cache-Control: no-cache\r\n"
            + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) out.write(body);
        out.flush();
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) return baos.size() == 0 ? null : baos.toString("ISO-8859-1");
            if (b == '\n') {
                byte[] arr = baos.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.ISO_8859_1);
            }
            baos.write(b);
            prev = b;
            if (baos.size() > 16384) return null;
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = pctDecode(pair.substring(0, eq));
                String v = pctDecode(pair.substring(eq + 1));
                map.put(k, v);
            }
        }
        return map;
    }

    private static String pathOf(String url) {
        try {
            String p = new URL(url).getPath();
            return p != null ? p : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String baseDirOf(String url) {
        int q = url.indexOf('?');
        String clean = q >= 0 ? url.substring(0, q) : url;
        int f = clean.indexOf('#');
        if (f >= 0) clean = clean.substring(0, f);
        int lastSlash = clean.lastIndexOf('/');
        if (lastSlash >= 8) {
            return clean.substring(0, lastSlash + 1);
        }
        return clean + "/";
    }

    public static String pctEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    private static String pctDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static final char[] B64_TABLE =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    public static String b64UrlEncode(byte[] input) {
        StringBuilder out = new StringBuilder(((input.length * 4) + 2) / 3);
        int i = 0;
        while (i < input.length) {
            int b0 = input[i] & 0xFF;
            int b1 = (i + 1 < input.length) ? (input[i + 1] & 0xFF) : 0;
            int b2 = (i + 2 < input.length) ? (input[i + 2] & 0xFF) : 0;
            int triple = (b0 << 16) | (b1 << 8) | b2;
            out.append(B64_TABLE[(triple >> 18) & 0x3F]);
            out.append(B64_TABLE[(triple >> 12) & 0x3F]);
            if (i + 1 < input.length) out.append(B64_TABLE[(triple >> 6) & 0x3F]);
            if (i + 2 < input.length) out.append(B64_TABLE[triple & 0x3F]);
            i += 3;
        }
        return out.toString();
    }

    public static byte[] b64UrlDecode(String input) {
        if (input == null) return null;
        int[] vals = new int[input.length()];
        int len = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '-') v = 62;
            else if (c == '_') v = 63;
            else if (c == '=') continue;
            else return null;
            vals[len++] = v;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((len * 3) / 4);
        int i = 0;
        while (i + 1 < len) {
            int a = vals[i];
            int b = vals[i + 1];
            out.write((a << 2) | (b >> 4));
            if (i + 2 < len) {
                int c = vals[i + 2];
                out.write(((b & 0x0F) << 4) | (c >> 2));
                if (i + 3 < len) {
                    int d = vals[i + 3];
                    out.write(((c & 0x03) << 6) | d);
                }
            }
            i += 4;
        }
        return out.toByteArray();
    }
}
