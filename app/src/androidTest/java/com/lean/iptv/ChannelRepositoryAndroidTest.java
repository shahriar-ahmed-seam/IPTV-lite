package com.lean.iptv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * End-to-end Android instrumentation tests for ChannelRepository stale-while-revalidate:
 * cold starts with expired cache, offline startup, manual refresh, playback pause,
 * and station URL rotation with Favorites preservation.
 */
public class ChannelRepositoryAndroidTest {

    private Context ctx;
    private Handler main;

    @Before
    public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        main = new Handler(Looper.getMainLooper());
        runOnMain(() -> ChannelRepository.get().resetForTest());
        ChannelRepository.get().flushDiskForTest();
        deleteCacheFiles();
    }

    @After
    public void tearDown() throws Exception {
        runOnMain(() -> {
            ChannelRepository.get().stop();
            ChannelRepository.get().resetForTest();
        });
        ChannelRepository.get().flushDiskForTest();
        deleteCacheFiles();
    }

    private void deleteCacheFiles() {
        File dir = ctx.getFilesDir();
        new File(dir, ChannelCache.FILE_NAME).delete();
        new File(dir, ChannelCache.FILE_NAME + ".bak").delete();
        new File(dir, ChannelCache.FILE_NAME + ".tmp").delete();
    }

    private void runOnMain(Runnable task) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Throwable[] err = new Throwable[1];
        main.post(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                err[0] = t;
            } finally {
                latch.countDown();
            }
        });
        assertTrue("Main thread task timed out", latch.await(10, TimeUnit.SECONDS));
        if (err[0] != null) throw new AssertionError(err[0]);
    }

    private void seedExpiredCache(int count, long ageMs) {
        long verifiedAt = System.currentTimeMillis() - ageMs;
        List<ChannelCache.Record> list = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            list.add(new ChannelCache.Record(
                    "http://127.0.0.1:1/ch" + i + ".m3u8",
                    "Test Channel " + i, "Bangla", null,
                    ChannelCache.STATE_VERIFIED, verifiedAt, verifiedAt,
                    0, 0L, 0L, 0L));
        }
        ChannelCache cache = new ChannelCache(ctx.getFilesDir());
        assertTrue(cache.writeSnapshot(ChannelCache.serialize(list)));
    }

    @Test
    public void coldStartWith24hExpiredCacheDisplaysAllChannelsImmediately() throws Exception {
        seedExpiredCache(250, 24L * 60 * 60 * 1000L);

        AtomicInteger immediateCount = new AtomicInteger(-1);
        runOnMain(() -> {
            ChannelRepository repo = ChannelRepository.get();
            // Simulate offline so background workers don't hit external network during assertion.
            repo.setOffline(true);
            repo.start(ctx, () -> {
                if (immediateCount.get() == -1) {
                    List<Channel> visible = repo.visible(Guide.ALL, "", false, Favorites.get(ctx));
                    immediateCount.set(visible.size());
                }
            }, false);
        });

        assertEquals("All 250 expired verified channels must appear immediately on cold start",
                250, immediateCount.get());
    }

    @Test
    public void offlineStartupAndManualRefreshNeverClearDisplayedChannels() throws Exception {
        seedExpiredCache(120, 48L * 60 * 60 * 1000L);

        AtomicInteger minObserved = new AtomicInteger(Integer.MAX_VALUE);
        runOnMain(() -> {
            ChannelRepository repo = ChannelRepository.get();
            Favorites favs = Favorites.get(ctx);
            Runnable check = () -> {
                int count = repo.visible(Guide.ALL, "", false, favs).size();
                minObserved.set(Math.min(minObserved.get(), count));
            };
            repo.start(ctx, check, false);
            repo.onConnectivityTick(ctx, true); // offline!
            assertFalse("Offline should pause scanning", repo.scanning());

            // Manual refresh while offline must never clear the cached list.
            repo.manualRefresh(ctx, check);
            assertEquals(120, repo.visible(Guide.ALL, "", false, favs).size());
        });

        assertEquals("Displayed list must never drop below 120 during startup or manual refresh",
                120, minObserved.get());
    }

    @Test
    public void playbackPausesVerificationAndResumesOnReturn() throws Exception {
        seedExpiredCache(10, 24L * 60 * 60 * 1000L);

        runOnMain(() -> {
            ChannelRepository repo = ChannelRepository.get();
            repo.start(ctx, () -> {}, false);
            repo.setPlaybackActive(true);
            assertFalse("Verification must pause during active playback", repo.scanning());

            // Playback error must NOT immediately hide a verified channel.
            Channel ch1 = new Channel("Test Channel 1", "http://127.0.0.1:1/ch1.m3u8", "Bangla", null);
            repo.onPlaybackFailure(ch1);
            assertTrue("Single playback failure must not immediately hide channel", repo.active(ch1));

            repo.setPlaybackActive(false);
        });
    }

    @Test
    public void stationUrlChangeDeduplicatesAndProvidesBackup() throws Exception {
        runOnMain(() -> {
            ChannelRepository repo = ChannelRepository.get();
            Favorites favs = Favorites.get(ctx);
            repo.setOffline(true);
            repo.start(ctx, () -> {}, false);

            Channel oldUrl = new Channel("Somoy TV", "http://127.0.0.1:1/somoy_v1.m3u8", "News", null);
            Channel newUrl = new Channel("Somoy TV HD", "http://127.0.0.1:1/somoy_v2.m3u8", "News", "https://img/somoy.png");

            repo.onPlaybackSuccess(oldUrl);
            repo.onPlaybackSuccess(newUrl);

            // Both have the same station key ("সময় টিভি"), so grid shows 1 deduplicated tile.
            List<Channel> visible = repo.visible(Guide.ALL, "", false, favs);
            int somoyCount = 0;
            for (Channel c : visible) {
                if (c.key.equals(oldUrl.key)) somoyCount++;
            }
            assertEquals("Same station with two working URLs should deduplicate to 1 tile", 1, somoyCount);

            // Backup lookup returns the alternate working stream.
            List<Channel> backups = repo.backups(oldUrl);
            assertEquals(1, backups.size());
            assertEquals(newUrl.url, backups.get(0).url);
        });
    }
}
