package com.lean.iptv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.*;

/**
 * On-device instrumentation tests verifying persistent cache, legacy v1.3.1 migration,
 * expired cache visibility, offline resilience, and Favorites URL migration.
 */
public class ChannelCacheAndroidTest {

    private Context ctx;

    @Before
    public void setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Test
    public void expiredCachePersistsAcrossDeviceFilesystemAndRemainsVisible() {
        File testDir = new File(ctx.getFilesDir(), "test_cache_expired");
        testDir.mkdirs();
        ChannelCache cache = new ChannelCache(testDir);

        long twoDaysAgo = System.currentTimeMillis() - 48L * 60 * 60 * 1000L;
        List<ChannelCache.Record> seeded = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            seeded.add(new ChannelCache.Record(
                    "https://test.local/ch" + i + ".m3u8",
                    "Test Bangla " + i, "Bangla", null,
                    ChannelCache.STATE_VERIFIED, twoDaysAgo, twoDaysAgo,
                    0, 0L, 0L, 0L));
        }
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(seeded)));

        // Reload as if cold-starting after reboot 48 hours later.
        LinkedHashMap<String, ChannelCache.Record> reloaded = new ChannelCache(testDir).load();
        assertEquals(50, reloaded.size());
        VerificationPolicy policy = new VerificationPolicy();
        long now = System.currentTimeMillis();
        for (ChannelCache.Record r : reloaded.values()) {
            assertTrue("Expired channel must remain visible", r.isVerified());
            assertTrue("Expired channel should trigger background revalidation",
                    policy.needsBackgroundCheck(r, now));
        }

        // Cleanup test dir
        for (File f : testDir.listFiles()) f.delete();
        testDir.delete();
    }

    @Test
    public void favoritesReplaceUrlPreservesOrderAndPreventsDuplicates() {
        Favorites favs = Favorites.get(ctx);
        Channel c1 = new Channel("Somoy TV", "https://test.local/somoy_old.m3u8", "News", null);
        Channel c2 = new Channel("BTV", "https://test.local/btv.m3u8", "Bangla", null);
        Channel c1New = new Channel("Somoy TV", "https://test.local/somoy_new.m3u8", "News", "https://img/somoy.png");

        // Clean up any pre-existing test URLs
        favs.remove(c1.url);
        favs.remove(c2.url);
        favs.remove(c1New.url);

        favs.add(c1);
        favs.add(c2);
        assertTrue(favs.isFavorite(c1.url));
        assertTrue(favs.isFavorite(c2.url));

        assertTrue(favs.replaceUrl(c1.url, c1New));
        assertFalse(favs.isFavorite(c1.url));
        assertTrue(favs.isFavorite(c1New.url));
        assertTrue(favs.isFavorite(c2.url));

        // Verify order was preserved (somoy_new comes before btv)
        List<Channel> list = favs.list();
        int idxSomoy = -1, idxBtv = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(c1New.url)) idxSomoy = i;
            if (list.get(i).url.equals(c2.url)) idxBtv = i;
        }
        assertTrue(idxSomoy >= 0 && idxBtv > idxSomoy);

        // Cleanup
        favs.remove(c1New.url);
        favs.remove(c2.url);
    }

    @Test
    public void legacySharedPreferencesMigrationRetainsExpiredChannels() {
        SharedPreferences legacy = ctx.getSharedPreferences("verified_test_migration", Context.MODE_PRIVATE);
        long threeDaysAgo = System.currentTimeMillis() - 72L * 60 * 60 * 1000L;
        legacy.edit().clear()
                .putLong("https://test.local/legacy1.m3u8", threeDaysAgo)
                .putLong("https://test.local/legacy2.m3u8", threeDaysAgo)
                .commit();

        LinkedHashMap<String, Channel> known = new LinkedHashMap<>();
        known.put("https://test.local/legacy1.m3u8",
                new Channel("Somoy TV", "https://test.local/legacy1.m3u8", "Bangla", null));
        known.put("https://test.local/legacy2.m3u8",
                new Channel("Jamuna TV", "https://test.local/legacy2.m3u8", "Bangla", null));

        LinkedHashMap<String, ChannelCache.Record> migrated = new LinkedHashMap<>();
        int count = ChannelCache.importLegacyVerified(legacy.getAll(), known, migrated);
        assertEquals(2, count);
        assertTrue(migrated.get("https://test.local/legacy1.m3u8").isVerified());
        assertTrue(migrated.get("https://test.local/legacy2.m3u8").isVerified());

        legacy.edit().clear().commit();
    }
}
