package com.lean.iptv;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ChannelCacheTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void roundTripPreservesOrderMetadataAndStates() throws Exception {
        File dir = tmp.newFolder("cache_rt");
        ChannelCache cache = new ChannelCache(dir);

        List<ChannelCache.Record> input = new ArrayList<>();
        input.add(new ChannelCache.Record(
                "https://example.com/somoy.m3u8", "Somoy TV", "News", "https://img/somoy.png",
                ChannelCache.STATE_VERIFIED, 1000L, 1000L, 0, 0L, 0L, 0L));
        input.add(new ChannelCache.Record(
                "https://example.com/btv.m3u8", "BTV", "Bangla", null,
                ChannelCache.STATE_VERIFIED, 2000L, 2500L, 1, 2500L, 2500L, 32500L));
        input.add(new ChannelCache.Record(
                "https://example.com/dead.m3u8", "Dead TV", "Other", "https://img/dead.png",
                ChannelCache.STATE_UNAVAILABLE, 500L, 5000L, 4, 3000L, 5000L, 905000L));

        assertTrue(cache.writeSnapshot(ChannelCache.serialize(input)));
        assertTrue(cache.exists());

        LinkedHashMap<String, ChannelCache.Record> loaded = cache.load();
        assertEquals(3, loaded.size());

        List<String> keys = new ArrayList<>(loaded.keySet());
        assertEquals("https://example.com/somoy.m3u8", keys.get(0));
        assertEquals("https://example.com/btv.m3u8", keys.get(1));
        assertEquals("https://example.com/dead.m3u8", keys.get(2));

        ChannelCache.Record r0 = loaded.get("https://example.com/somoy.m3u8");
        assertTrue(r0.isVerified());
        assertEquals("Somoy TV", r0.name);
        assertEquals("News", r0.group);
        assertEquals("https://img/somoy.png", r0.logo);
        assertEquals(1000L, r0.lastVerifiedAt);

        ChannelCache.Record r1 = loaded.get("https://example.com/btv.m3u8");
        assertTrue(r1.isVerified());
        assertNull(r1.logo);
        assertEquals(1, r1.consecutiveFailures);
        assertEquals(32500L, r1.nextRetryAt);

        ChannelCache.Record r2 = loaded.get("https://example.com/dead.m3u8");
        assertTrue(r2.isUnavailable());
        assertEquals(4, r2.consecutiveFailures);
        assertEquals(905000L, r2.nextRetryAt);
    }

    @Test
    public void corruptedPrimaryFileFallsBackToBackup() throws Exception {
        File dir = tmp.newFolder("cache_corrupt");
        ChannelCache cache = new ChannelCache(dir);

        // Write valid v1, then valid v2 so .bak holds v1.
        List<ChannelCache.Record> v1 = new ArrayList<>();
        v1.add(new ChannelCache.Record(
                "https://example.com/ch1.m3u8", "Channel 1", "Bangla", null,
                ChannelCache.STATE_VERIFIED, 1000L, 1000L, 0, 0L, 0L, 0L));
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(v1)));

        List<ChannelCache.Record> v2 = new ArrayList<>(v1);
        v2.add(new ChannelCache.Record(
                "https://example.com/ch2.m3u8", "Channel 2", "Sports", null,
                ChannelCache.STATE_VERIFIED, 2000L, 2000L, 0, 0L, 0L, 0L));
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(v2)));

        // Simulate abrupt power loss corrupting primary file (truncated without #END).
        File primary = new File(dir, ChannelCache.FILE_NAME);
        try (FileOutputStream fos = new FileOutputStream(primary)) {
            fos.write("TARANGO_CACHE_V1\n1\u0001BROKEN_TRUNCATED".getBytes(StandardCharsets.UTF_8));
        }

        LinkedHashMap<String, ChannelCache.Record> recovered = cache.load();
        assertEquals(1, recovered.size());
        assertTrue(recovered.containsKey("https://example.com/ch1.m3u8"));
        assertTrue(recovered.get("https://example.com/ch1.m3u8").isVerified());
    }

    @Test
    public void legacyMigrationImportsExpiredAndFutureTimestampsAsVerified() {
        long now = 1_700_000_000_000L;
        long thirtyDaysAgo = now - 30L * 24 * 60 * 60 * 1000L;
        long clockResetFuture = now + 365L * 24 * 60 * 60 * 1000L;

        Map<String, Object> legacyPrefs = new HashMap<>();
        legacyPrefs.put("https://example.com/old.m3u8", thirtyDaysAgo);
        legacyPrefs.put("https://example.com/future.m3u8", clockResetFuture);
        legacyPrefs.put("_migrated_v2", Boolean.TRUE); // non-Long value should be ignored

        Map<String, Channel> known = new LinkedHashMap<>();
        known.put("https://example.com/old.m3u8",
                new Channel("Somoy TV", "https://example.com/old.m3u8", "News", null));
        known.put("https://example.com/future.m3u8",
                new Channel("BTV", "https://example.com/future.m3u8", "Bangla", null));

        LinkedHashMap<String, ChannelCache.Record> target = new LinkedHashMap<>();
        int imported = ChannelCache.importLegacyVerified(legacyPrefs, known, target);

        assertEquals(2, imported);
        assertTrue(target.get("https://example.com/old.m3u8").isVerified());
        assertEquals(thirtyDaysAgo, target.get("https://example.com/old.m3u8").lastVerifiedAt);
        assertTrue(target.get("https://example.com/future.m3u8").isVerified());
    }
}
