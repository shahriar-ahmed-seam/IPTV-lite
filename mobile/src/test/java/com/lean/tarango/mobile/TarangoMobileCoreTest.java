package com.lean.tarango.mobile;

import com.lean.tarango.mobile.core.Channel;
import com.lean.tarango.mobile.core.ChannelCache;
import com.lean.tarango.mobile.core.Guide;
import com.lean.tarango.mobile.core.LocalStreamProxy;
import com.lean.tarango.mobile.core.LogoCache;
import com.lean.tarango.mobile.core.M3UParser;
import com.lean.tarango.mobile.core.StreamProbe;
import com.lean.tarango.mobile.core.VerificationPolicy;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class TarangoMobileCoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void guideTaxonomyDualScriptAndDisplayParsing() {
        Channel somoy = new Channel("[BD] Somoy TV HD (720p)", "http://x/1", "General", null);
        assertEquals("সময় টিভি", somoy.title);
        assertTrue(somoy.matches(Guide.NEWS));
        assertTrue(somoy.matches(Guide.BANGLA));
        assertEquals("১০২", Guide.digits(102));

        Channel ch24 = new Channel("Channel 24", "http://x/2", "Bangla", null);
        assertTrue(ch24.search.contains(Guide.searchKey("চ্যানেল 24")));
        assertTrue(ch24.search.contains(Guide.searchKey("channel২৪")));

        Channel multi = new Channel("Action Flicks", "http://x/3", "Movies;Series", null);
        assertTrue(multi.matchesForMode(Guide.MOVIES, true));
        assertTrue(multi.matchesForMode(Guide.G_SERIES, true));

        Channel regional = new Channel("BR Fernsehen Sud (1080p)", "http://x/4", "Undefined", null);
        assertTrue(regional.matchesForMode(Guide.G_REGIONAL, true));

        assertEquals("US", Guide.extractCountryFromTvgId("00sReplay.us@SD"));
        assertEquals("UK", Guide.extractCountryFromTvgId("BBCNews.gb@HD"));
        assertEquals("south_asia", Guide.regionForCountry("BD"));

        Guide.DisplayInfo di = Guide.parseDisplay("1+1 International (1080p) [Not 24/7]");
        assertEquals("1+1 International", di.cleanTitle);
        assertEquals("1080p", di.quality);
        assertEquals("Not 24/7", di.note);

        // Dedicated Anime category matches real anime channels in both Local & Global
        Channel crunchy = new Channel("Crunchyroll (720p)", "http://x/a1", "Animation", null, "US");
        assertTrue(crunchy.matchesForMode(Guide.ANIME, true));
        assertTrue(crunchy.matchesForMode(Guide.ANIME, false));

        Channel naruto = new Channel("Naruto Shippuden", "http://x/a2", "Animation", null, "US");
        assertTrue(naruto.matchesForMode(Guide.ANIME, true));

        Channel mangas = new Channel("Mangas (720p)", "http://x/a3", "Animation", null, "FR");
        assertTrue(mangas.matchesForMode(Guide.ANIME, true));

        Channel notAnime = new Channel("Mangalmay TV (576p)", "http://x/a4", "Religious", null, "IN");
        assertFalse(notAnime.matchesForMode(Guide.ANIME, true));
    }

    @Test
    public void m3uParserHeadersCountryAndDrmSkip() {
        String sample = "#EXTM3U\n"
            + "#EXTINF:-1 tvg-id=\"SomoyTV.bd@HD\" tvg-logo=\"https://ex.com/a.png\" group-title=\"Bangla\",Somoy TV\n"
            + "#EXTVLCOPT:http-user-agent=CustomAgent/2.0\n"
            + "#EXTVLCOPT:http-referrer=https://origin.ex.com/\n"
            + "https://ex.com/somoy.m3u8\n"
            + "#EXTINF:-1 group-title=\"Sports\",DRM Stream\n"
            + "#KODIPROP:inputstream.adaptive.license_key=abc\n"
            + "https://ex.com/drm.mpd\n"
            + "#EXTINF:-1 tvg-id=\"CNN.us@SD\" tvg-logo=\"bad\" group-title=\"\",CNN\n"
            + "http://ex.com/cnn.m3u8|User-Agent=PipeUA&Referer=https://ref.ex.com/\n";

        List<Channel> parsed = M3UParser.parse(sample);
        assertEquals(2, parsed.size());
        assertEquals("BD", parsed.get(0).country);
        assertEquals("CustomAgent/2.0", parsed.get(0).userAgent);
        assertEquals("https://origin.ex.com/", parsed.get(0).referer);
        assertEquals("US", parsed.get(1).country);
        assertEquals("http://ex.com/cnn.m3u8", parsed.get(1).url);
        assertEquals("PipeUA", parsed.get(1).userAgent);
        assertEquals("https://ref.ex.com/", parsed.get(1).referer);
    }

    @Test
    public void cacheRoundTripBackupRecoveryAndConcurrency() throws Exception {
        File dir = tmp.newFolder();
        ChannelCache cache = new ChannelCache(dir, ChannelCache.FILE_NAME);

        List<ChannelCache.Record> v1 = new ArrayList<>();
        v1.add(new ChannelCache.Record(
            "https://ex.com/somoy.m3u8", "Somoy TV", "News", "https://img/a.png", "BD",
            "CustomUA/1.0", "https://ref.ex.com/",
            ChannelCache.STATE_VERIFIED, 1000L, 1000L, 0, 0L, 0L, 0L
        ));
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(v1)));

        List<ChannelCache.Record> v2 = new ArrayList<>(v1);
        v2.add(new ChannelCache.Record(
            "https://ex.com/btv.m3u8", "BTV", "Bangla", null, "BD", null, null,
            ChannelCache.STATE_UNAVAILABLE, 500L, 2000L, 4, 1500L, 2000L, 902000L
        ));
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(v2)));

        List<ChannelCache.Record> loaded = cache.load();
        assertEquals(2, loaded.size());
        assertEquals("CustomUA/1.0", loaded.get(0).userAgent);
        assertEquals("https://ref.ex.com/", loaded.get(0).referer);
        assertTrue(loaded.get(1).isUnavailable());

        // Corrupt primary -> must seamlessly recover v1 from .bak
        try (FileOutputStream fos = new FileOutputStream(new File(dir, ChannelCache.FILE_NAME))) {
            fos.write("TARANGO_CACHE_V1\n1\u0001BROKEN".getBytes(StandardCharsets.UTF_8));
        }
        List<ChannelCache.Record> recovered = cache.load();
        assertEquals(1, recovered.size());
        assertEquals("https://ex.com/somoy.m3u8", recovered.get(0).url);

        // Concurrent write safety across 8 threads
        List<ChannelCache.Record> bulk = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            bulk.add(new ChannelCache.Record(
                "https://ex.com/ch" + i + ".m3u8", "Ch " + i, "Bangla", null, "BD", null, null,
                ChannelCache.STATE_VERIFIED, 1000L + i, 1000L + i, 0, 0L, 0L, 0L
            ));
        }
        final String snap = ChannelCache.serialize(bulk);
        final CountDownLatch latch = new CountDownLatch(8);
        final AtomicBoolean anyFail = new AtomicBoolean(false);
        for (int t = 0; t < 8; t++) {
            new Thread(() -> {
                try {
                    for (int k = 0; k < 8; k++) {
                        if (!cache.writeSnapshot(snap)) anyFail.set(true);
                    }
                } finally {
                    latch.countDown();
                }
            }).start();
        }
        latch.await();
        assertFalse(anyFail.get());
        assertEquals(40, cache.load().size());
    }

    @Test
    public void policyStaleWhileRevalidateAndMassFailureProtection() {
        VerificationPolicy policy = new VerificationPolicy();
        long yesterday = 100_000_000L;
        long today = yesterday + 24L * 60L * 60L * 1000L;

        Map<String, ChannelCache.Record> store = new HashMap<>();
        for (int i = 1; i <= 250; i++) {
            String u = "http://ch/" + i;
            store.put(u, new ChannelCache.Record(
                u, "Ch " + i, "Bangla", null, "BD", null, null,
                ChannelCache.STATE_VERIFIED, yesterday, yesterday, 0, 0L, 0L, 0L
            ));
        }
        assertTrue(policy.needsBackgroundCheck(store.get("http://ch/1"), today));

        long clock = today;
        for (int i = 1; i <= 245; i++) {
            String u = "http://ch/" + i;
            policy.onSuccess(store.get(u), true, false, u, clock);
            clock += 200;
        }
        // Mass-failure trip protection
        VerificationPolicy massPolicy = new VerificationPolicy();
        long t = 20_000_000L;
        for (int i = 1; i <= 5; i++) {
            massPolicy.onSuccess(null, true, false, "http://ok/" + i, t);
        }
        for (int i = 1; i <= 8; i++) {
            ChannelCache.Record r = new ChannelCache.Record(
                "http://out/" + i, "Out " + i, "Bangla", null, "", null, null,
                ChannelCache.STATE_VERIFIED, t - 86_400_000L, t - 86_400_000L,
                2, t - 120_000L, t - 60_000L, 0L
            );
            VerificationPolicy.Decision d = massPolicy.onProbeFailure(
                r, StreamProbe.ProbeResult.TRANSIENT_FAILURE, true, 250, t + i * 1000L
            );
            assertNotEquals(VerificationPolicy.Action.MARKED_UNAVAILABLE, d.action);
            assertTrue(r.isVerified());
        }
        assertTrue(massPolicy.isRemovalsSuspended());
    }

    @Test
    public void streamProbeDrmAndCmafEbmlDetection() {
        String drm = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"\n#EXTINF:6,\nseg.ts\n";
        assertTrue(StreamProbe.isHlsDrmProtected(drm));

        String aes = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"http://host/key.bin\"\n#EXTINF:4,\nseg.ts\n";
        assertFalse(StreamProbe.isHlsDrmProtected(aes));

        byte[] prft = new byte[256];
        prft[4] = 'p'; prft[5] = 'r'; prft[6] = 'f'; prft[7] = 't';
        assertTrue(StreamProbe.isMediaBytes(prft));

        byte[] mkv = new byte[256];
        mkv[0] = 0x1A; mkv[1] = 0x45; mkv[2] = (byte) 0xDF; mkv[3] = (byte) 0xA3;
        assertTrue(StreamProbe.isMediaBytes(mkv));
    }

    @Test
    public void proxySessionRenewalDashRewriteAndLogoObfuscation() {
        String masterUrl = "https://app.ncare.live/ch/playlist.m3u8";
        String m1 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nchunks.m3u8?nimblesessionid=111\n";
        assertTrue(LocalStreamProxy.hasDynamicSessionToken(m1));

        String rewritten = LocalStreamProxy.rewriteHlsManifestWithContext(m1, masterUrl, 45678, masterUrl, "abcd1234");
        assertTrue(rewritten.contains("&slot=v0&hk=abcd1234"));

        String m2 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nchunks.m3u8?nimblesessionid=222\n";
        assertEquals(
            "https://app.ncare.live/ch/chunks.m3u8?nimblesessionid=222",
            LocalStreamProxy.extractMasterSlotUrl(m2, masterUrl, "v0")
        );

        String mpd = "<?xml version=\"1.0\"?><MPD type=\"dynamic\"><Period/></MPD>";
        String mpdOut = LocalStreamProxy.rewriteDashManifest(mpd, "https://cdn.ex.com/live/ch1/manifest.mpd", 45678, null);
        assertTrue(mpdOut.contains("<BaseURL>http://127.0.0.1:45678/dash/0/"));

        byte[] fakePng = new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3, 4};
        assertEquals(1, LogoCache.sniffMimeCode(fakePng));
        byte[] encoded = LogoCache.encodeLogoBinary((byte) 1, fakePng);
        assertArrayEquals(fakePng, LogoCache.decodeLogoBinary(encoded));

        assertEquals("application/x-mpegURL", LocalStreamProxy.initialMimeHint("https://x.com/live/ch.m3u8"));
        assertEquals("application/dash+xml", LocalStreamProxy.initialMimeHint("https://x.com/live/ch.mpd"));
        assertNull(LocalStreamProxy.initialMimeHint("https://x.com/live/stream.ts"));
    }
}
