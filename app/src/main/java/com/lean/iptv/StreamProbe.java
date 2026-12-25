package com.lean.iptv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.util.UriUtil;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.hls.playlist.*;
import androidx.media3.exoplayer.dash.DashSegmentIndex;
import androidx.media3.exoplayer.dash.manifest.*;
import java.io.*;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLException;

/** Sample media with the same HTTP stack and manifest parsers used for playback.
 * A negative result means unknown, never a permanent blacklist. */
final class StreamProbe {
    enum Result {
        OK,
        TRANSIENT_FAILURE,
        DEFINITE_FAILURE
    }

    static final String AGENT = "Mozilla/5.0 (Linux; Android 7.1; TV) ExoPlayer";
    private static final int LIMIT = 256 * 1024;

    static boolean check(String url) {
        return probe(url) == Result.OK;
    }

    static Result probe(String url) {
        try {
            Sample s = read(url, false);
            if (s.media()) return Result.OK;
            if (s.prefix().contains("<MPD")) return dash(s);
            HlsPlaylist playlist = s.hls();
            if (playlist instanceof HlsMultivariantPlaylist) {
                int attempts = 0;
                boolean sawTransient = false;
                for (HlsMultivariantPlaylist.Variant v : ((HlsMultivariantPlaylist) playlist).variants) {
                    try {
                        Result r = segments(read(v.url.toString(), false).hls());
                        if (r == Result.OK) return Result.OK;
                        if (r == Result.TRANSIENT_FAILURE) sawTransient = true;
                    } catch (Exception e) {
                        if (classify(e) == Result.TRANSIENT_FAILURE) sawTransient = true;
                    }
                    if (++attempts == 2) break;
                }
                return sawTransient ? Result.TRANSIENT_FAILURE : Result.DEFINITE_FAILURE;
            }
            return segments(playlist);
        } catch (Exception e) {
            return classify(e);
        }
    }

    static Result classify(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) c).responseCode;
                if (code == 408 || code == 429 || code >= 500) {
                    return Result.TRANSIENT_FAILURE;
                }
                return Result.DEFINITE_FAILURE;
            }
            if (c instanceof UnknownHostException
                    || c instanceof SocketTimeoutException
                    || c instanceof ConnectException
                    || c instanceof NoRouteToHostException
                    || c instanceof SocketException
                    || c instanceof InterruptedIOException
                    || c instanceof SSLException) {
                return Result.TRANSIENT_FAILURE;
            }
        }
        return Result.DEFINITE_FAILURE;
    }

    private static Result segments(HlsPlaylist p) {
        if (!(p instanceof HlsMediaPlaylist)) return Result.DEFINITE_FAILURE;
        HlsMediaPlaylist media = (HlsMediaPlaylist) p;
        int tried = 0;
        boolean sawTransient = false;
        for (int i = media.segments.size() - 1; i >= 0 && tried < 2; i--) {
            HlsMediaPlaylist.Segment seg = media.segments.get(i);
            if (seg.hasGapTag) continue;
            tried++;
            try {
                if (seg.fullSegmentEncryptionKeyUri != null) {
                    String key = UriUtil.resolve(p.baseUri, seg.fullSegmentEncryptionKeyUri);
                    if (read(key, true).bytes.length != 16) continue;
                }
                Sample data = read(UriUtil.resolve(p.baseUri, seg.url), true);
                if (data.media() || (seg.fullSegmentEncryptionKeyUri != null
                        && data.bytes.length == 1024 && !data.prefix().trim().startsWith("<"))) {
                    return Result.OK;
                }
            } catch (IOException e) {
                if (classify(e) == Result.TRANSIENT_FAILURE) sawTransient = true;
            }
        }
        return sawTransient ? Result.TRANSIENT_FAILURE : Result.DEFINITE_FAILURE;
    }

    private static Result dash(Sample s) throws IOException {
        DashManifest m = new DashManifestParser().parse(s.uri, new ByteArrayInputStream(s.bytes));
        int last = m.getPeriodCount() - 1;
        long duration = m.getPeriodDurationUs(last);
        for (AdaptationSet set : m.getPeriod(last).adaptationSets) {
            if (set.type != C.TRACK_TYPE_VIDEO) continue;
            for (Representation rep : set.representations) {
                DashSegmentIndex idx = rep.getIndex();
                if (idx == null || rep.format.drmInitData != null) continue;
                long now = System.currentTimeMillis() * 1000;
                long first = idx.getFirstAvailableSegmentNum(duration, now);
                long count = idx.getAvailableSegmentCount(duration, now);
                long n = m.dynamic ? first + Math.max(0, count - 2) : first;
                String url = idx.getSegmentUrl(n).resolveUriString(rep.baseUrls.get(0).url);
                return read(url, true).media() ? Result.OK : Result.DEFINITE_FAILURE;
            }
        }
        return Result.DEFINITE_FAILURE;
    }

    private static Sample read(String url, boolean chunk) throws IOException {
        DefaultHttpDataSource http = new DefaultHttpDataSource.Factory().setUserAgent(AGENT)
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(4000)
                .setReadTimeoutMs(5000).createDataSource();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
        try (DataSourceInputStream in = new DataSourceInputStream(http, new DataSpec(Uri.parse(url)))) {
            int n;
            while ((n = in.read(buf, 0, chunk ? 1024 - out.size() : buf.length)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > LIMIT) throw new IOException("Response exceeds limit");
                if (android.os.SystemClock.elapsedRealtime() > deadline) {
                    throw new SocketTimeoutException("Probe deadline exceeded");
                }
                if (out.size() >= 1024 && (chunk || out.size() < 2048 &&
                        new Sample(http.getUri(), out.toByteArray()).media())) break;
            }
            return new Sample(http.getUri(), out.toByteArray());
        }
    }

    private static final class Sample {
        final Uri uri;
        final byte[] bytes;
        Sample(Uri uri, byte[] bytes) { this.uri = uri; this.bytes = bytes; }
        String prefix() { return new String(bytes, 0, Math.min(512, bytes.length), StandardCharsets.UTF_8); }
        HlsPlaylist hls() throws IOException {
            return new HlsPlaylistParser().parse(uri, new ByteArrayInputStream(bytes));
        }
        boolean media() {
            if (bytes.length < 512) return false;
            for (int i = 0; i < 188 && i + 376 < bytes.length; i++)
                if (bytes[i] == 71 && bytes[i+188] == 71 && bytes[i+376] == 71) return true;
            String box = new String(bytes, 4, 4, StandardCharsets.US_ASCII);
            return box.equals("ftyp") || box.equals("styp") || box.equals("moof")
                    || box.equals("sidx") || prefix().startsWith("ID3")
                    || (bytes[0] == -1 && (bytes[1] & 0xe0) == 0xe0);
        }
    }
}
