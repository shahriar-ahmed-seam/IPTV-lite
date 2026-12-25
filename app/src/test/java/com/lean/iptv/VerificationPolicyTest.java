package com.lean.iptv;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class VerificationPolicyTest {

    private static ChannelCache.Record verifiedRecord(String url, long verifiedAt) {
        return new ChannelCache.Record(url, "Channel " + url, "Bangla", null,
                ChannelCache.STATE_VERIFIED, verifiedAt, verifiedAt, 0, 0L, 0L, 0L);
    }

    @Test
    public void expiredCacheTriggersRevalidationButNeverHidesChannel() {
        VerificationPolicy policy = new VerificationPolicy();
        long yesterday = 1_000_000_000L;
        long today = yesterday + 24L * 60 * 60 * 1000L;

        ChannelCache.Record r = verifiedRecord("http://ch/1", yesterday);
        // Channel remains VERIFIED (visible!) even after 24 hours.
        assertTrue(r.isVerified());
        // Expiry only triggers background revalidation.
        assertTrue(policy.needsBackgroundCheck(r, today));

        // Freshly verified channel does not need unnecessary background recheck.
        ChannelCache.Record fresh = verifiedRecord("http://ch/2", today - 5 * 60 * 1000L);
        assertTrue(fresh.isVerified());
        assertFalse(policy.needsBackgroundCheck(fresh, today));

        // Clock jumped backward on TV box boot: stays VERIFIED, triggers background check.
        ChannelCache.Record clockReset = verifiedRecord("http://ch/3", today + 10_000_000L);
        assertTrue(clockReset.isVerified());
        assertTrue(policy.needsBackgroundCheck(clockReset, today));
    }

    @Test
    public void offlineFailuresNeverRemoveOrIncrementFailureCount() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 1_000_000L;
        ChannelCache.Record r = verifiedRecord("http://ch/1", t - 86_400_000L);

        for (int i = 0; i < 10; i++) {
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    r, StreamProbe.Result.TRANSIENT_FAILURE, false, 250, t + i * 60_000L);
            assertEquals(VerificationPolicy.Action.IGNORED_OFFLINE, d.action);
            assertTrue(r.isVerified());
            assertEquals(0, r.consecutiveFailures);
        }
    }

    @Test
    public void definiteFailureRequiresMultipleIndependentAttemptsAndConnectivityProof() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 10_000_000L;
        ChannelCache.Record target = verifiedRecord("http://ch/bad", t - 86_400_000L);

        // Without connectivity proof (no other channels succeeded), even 5 spaced failures don't remove.
        for (int i = 0; i < 5; i++) {
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    target, StreamProbe.Result.DEFINITE_FAILURE, true, 10, t + i * 60_000L);
            assertNotEquals(VerificationPolicy.Action.MARKED_UNAVAILABLE, d.action);
            assertTrue(target.isVerified());
        }

        // Now reset and prove live connectivity with 3 other working channels.
        policy.resetSessionHealth();
        target = verifiedRecord("http://ch/bad", t - 86_400_000L);
        for (int i = 1; i <= 3; i++) {
            ChannelCache.Record ok = verifiedRecord("http://ch/good" + i, t - 86_400_000L);
            policy.onSuccess(ok, true, false, ok.url, t);
        }

        // Failure #1 at t+0 -> stays visible, schedules retry
        VerificationPolicy.Decision d1 = policy.onProbeFailure(
                target, StreamProbe.Result.DEFINITE_FAILURE, true, 10, t);
        assertEquals(VerificationPolicy.Action.RETRY_LATER, d1.action);
        assertTrue(target.isVerified());
        assertEquals(1, target.consecutiveFailures);

        // Rapid retry only 5s later -> ignored for counting, stays at 1 failure
        VerificationPolicy.Decision dRapid = policy.onProbeFailure(
                target, StreamProbe.Result.DEFINITE_FAILURE, true, 10, t + 5_000L);
        assertEquals(VerificationPolicy.Action.RETRY_LATER, dRapid.action);
        assertTrue(target.isVerified());
        assertEquals(1, target.consecutiveFailures);

        // Another channel succeeds (connectivity alive)
        policy.onSuccess(verifiedRecord("http://ch/good1", t), true, false, "http://ch/good1", t + 25_000L);

        // Failure #2 at t+35s -> still visible
        VerificationPolicy.Decision d2 = policy.onProbeFailure(
                target, StreamProbe.Result.DEFINITE_FAILURE, true, 10, t + 35_000L);
        assertEquals(VerificationPolicy.Action.RETRY_LATER, d2.action);
        assertTrue(target.isVerified());
        assertEquals(2, target.consecutiveFailures);

        // Another channel succeeds
        policy.onSuccess(verifiedRecord("http://ch/good2", t), true, false, "http://ch/good2", t + 65_000L);

        // Failure #3 at t+70s (3 independent attempts, span >= 60s, online, proven connectivity) -> removed!
        VerificationPolicy.Decision d3 = policy.onProbeFailure(
                target, StreamProbe.Result.DEFINITE_FAILURE, true, 10, t + 70_000L);
        assertEquals(VerificationPolicy.Action.MARKED_UNAVAILABLE, d3.action);
        assertTrue(target.isUnavailable());
        assertTrue(target.nextRetryAt > t + 70_000L);
    }

    @Test
    public void transientFailureIsMoreCautiousThanDefiniteFailure() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 10_000_000L;
        for (int i = 1; i <= 4; i++) {
            policy.onSuccess(verifiedRecord("http://ch/ok" + i, t), true, false, "http://ch/ok" + i, t);
        }
        ChannelCache.Record flaky = verifiedRecord("http://ch/flaky", t - 86_400_000L);

        // 3 transient timeouts across 120s should NOT remove it yet (needs 4 across >= 150s).
        for (int i = 0; i < 3; i++) {
            long now = t + i * 60_000L;
            policy.onSuccess(verifiedRecord("http://ch/ok1", now), true, false, "http://ch/ok1", now);
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    flaky, StreamProbe.Result.TRANSIENT_FAILURE, true, 20, now + 1_000L);
            assertEquals(VerificationPolicy.Action.RETRY_LATER, d.action);
            assertTrue(flaky.isVerified());
        }

        // A single success resets failure streak completely!
        policy.onSuccess(flaky, true, false, flaky.url, t + 150_000L);
        assertTrue(flaky.isVerified());
        assertEquals(0, flaky.consecutiveFailures);
        assertEquals(0L, flaky.firstFailureAt);
    }

    @Test
    public void massFailureProtectionSuspendsRemovalsAndRecovers() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 20_000_000L;

        // Establish healthy connectivity first with 5 working channels.
        for (int i = 1; i <= 5; i++) {
            policy.onSuccess(verifiedRecord("http://ch/ok" + i, t), true, false, "http://ch/ok" + i, t);
        }

        // Now simulate sudden ISP/DNS outage: 10 verified channels fail in a row!
        for (int i = 1; i <= 10; i++) {
            ChannelCache.Record r = verifiedRecord("http://ch/outage" + i, t - 86_400_000L);
            r.consecutiveFailures = 2; // Even channels already close to removal!
            r.firstFailureAt = t - 120_000L;
            r.lastFailureAt = t - 60_000L;
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    r, StreamProbe.Result.TRANSIENT_FAILURE, true, 250, t + i * 1_000L);
            assertNotEquals(VerificationPolicy.Action.MARKED_UNAVAILABLE, d.action);
            assertTrue(r.isVerified());
        }
        assertTrue(policy.isRemovalsSuspended());

        // Even a definite 404 channel must NOT be removed while mass-failure is active.
        ChannelCache.Record victim = verifiedRecord("http://ch/victim", t - 86_400_000L);
        victim.consecutiveFailures = 5;
        victim.firstFailureAt = t - 300_000L;
        victim.lastFailureAt = t - 120_000L;
        VerificationPolicy.Decision suspended = policy.onProbeFailure(
                victim, StreamProbe.Result.DEFINITE_FAILURE, true, 250, t + 20_000L);
        assertEquals(VerificationPolicy.Action.SUSPENDED_MASS_FAILURE, suspended.action);
        assertTrue(victim.isVerified());

        // Network recovers: consecutive verified channels succeed -> suspension lifts.
        for (int i = 1; i <= 12; i++) {
            ChannelCache.Record ok = verifiedRecord("http://ch/recover" + i, t);
            policy.onSuccess(ok, true, false, ok.url, t + 30_000L + i * 500L);
        }
        assertFalse(policy.isRemovalsSuspended());
    }

    @Test
    public void unverifiedPlaylistFailuresDoNotTripMassFailureProtection() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 30_000_000L;
        // 50 dead unverified playlist entries fail in a row.
        for (int i = 0; i < 50; i++) {
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    null, StreamProbe.Result.DEFINITE_FAILURE, true, 250, t + i * 500L);
            assertEquals(VerificationPolicy.Action.UNVERIFIED_FAILED, d.action);
        }
        assertFalse(policy.isRemovalsSuspended());
    }

    @Test
    public void unavailableChannelRetriesPeriodicallyAndRestoresWhenWorking() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 40_000_000L;
        ChannelCache.Record r = new ChannelCache.Record(
                "http://ch/recover", "Channel R", "Bangla", null,
                ChannelCache.STATE_UNAVAILABLE, t - 10_000_000L, t, 3,
                t - 120_000L, t, t + 15 * 60 * 1000L);

        // Before retry time: not due yet.
        assertFalse(policy.needsBackgroundCheck(r, t + 5 * 60 * 1000L));
        // After 15 min: due for automatic retry!
        long retry1 = t + 15 * 60 * 1000L;
        assertTrue(policy.needsBackgroundCheck(r, retry1));

        // If still broken, backs off to 30 min.
        VerificationPolicy.Decision stillDown = policy.onProbeFailure(
                r, StreamProbe.Result.DEFINITE_FAILURE, true, 250, retry1);
        assertEquals(VerificationPolicy.Action.RETRY_LATER, stillDown.action);
        assertEquals(30 * 60 * 1000L, stillDown.retryDelayMs);
        assertTrue(r.isUnavailable());

        // At next retry window, stream works again -> immediately restored!
        long retry2 = retry1 + 30 * 60 * 1000L;
        assertTrue(policy.needsBackgroundCheck(r, retry2));
        VerificationPolicy.Decision restored = policy.onSuccess(r, false, true, r.url, retry2);
        assertEquals(VerificationPolicy.Action.VERIFIED_RESTORED, restored.action);
        assertTrue(r.isVerified());
        assertEquals(0, r.consecutiveFailures);
        assertEquals(retry2, r.lastVerifiedAt);
    }

    @Test
    public void playbackFailureNeverImmediatelyHidesChannel() {
        VerificationPolicy policy = new VerificationPolicy();
        long t = 50_000_000L;
        ChannelCache.Record r = verifiedRecord("http://ch/play", t - 1000L);
        for (int i = 0; i < 5; i++) {
            policy.onPlaybackFailure(r, true, t + i * 60_000L);
            assertTrue(r.isVerified());
            assertTrue(r.consecutiveFailures < VerificationPolicy.DEFINITE_FAILURES_TO_REMOVE);
        }
    }

    @Test
    public void expectedScenario250To260WithoutEverDroppingToZero() {
        VerificationPolicy policy = new VerificationPolicy();
        long yesterday = 100_000_000L;
        long today = yesterday + 24L * 60 * 60 * 1000L;

        // Yesterday: 250 verified channels persisted.
        Map<String, ChannelCache.Record> store = new LinkedHashMap<>();
        for (int i = 1; i <= 250; i++) {
            String url = "http://ch/" + i;
            store.put(url, verifiedRecord(url, yesterday));
        }

        // Today (24h later): ALL 250 are immediately visible!
        assertEquals(250, countVerified(store));

        // Background revalidation: 245 old channels succeed, 5 old channels (246..250) are genuinely dead,
        // and 15 new channels (251..265) are discovered working!
        int minVisible = countVerified(store);
        long clock = today;

        // Pass 1: check all 250 old channels + 15 new channels
        for (int i = 1; i <= 245; i++) {
            ChannelCache.Record r = store.get("http://ch/" + i);
            policy.onSuccess(r, true, false, r.url, clock);
            clock += 200;
            minVisible = Math.min(minVisible, countVerified(store));
        }
        for (int i = 246; i <= 250; i++) {
            ChannelCache.Record r = store.get("http://ch/" + i);
            policy.onProbeFailure(r, StreamProbe.Result.DEFINITE_FAILURE, true, countVerified(store), clock);
            clock += 200;
            minVisible = Math.min(minVisible, countVerified(store));
        }
        for (int i = 251; i <= 265; i++) {
            String url = "http://ch/" + i;
            ChannelCache.Record r = new ChannelCache.Record(url, "New " + i, "Bangla", null,
                    ChannelCache.STATE_VERIFIED, clock, clock, 0, 0L, 0L, 0L);
            store.put(url, r);
            policy.onSuccess(r, false, false, url, clock);
            clock += 200;
            minVisible = Math.min(minVisible, countVerified(store));
        }
        // After pass 1, broken channels are still visible (only 1 failure so far): 250 + 15 = 265.
        assertEquals(265, countVerified(store));

        // Pass 2 (+35s) and Pass 3 (+70s): confirm the 5 broken channels individually.
        clock += 35_000L;
        for (int i = 246; i <= 250; i++) {
            policy.onSuccess(store.get("http://ch/1"), true, false, "http://ch/1", clock);
            ChannelCache.Record r = store.get("http://ch/" + i);
            policy.onProbeFailure(r, StreamProbe.Result.DEFINITE_FAILURE, true, countVerified(store), clock);
            clock += 500;
            minVisible = Math.min(minVisible, countVerified(store));
        }
        assertEquals(265, countVerified(store));

        clock += 35_000L;
        for (int i = 246; i <= 250; i++) {
            policy.onSuccess(store.get("http://ch/2"), true, false, "http://ch/2", clock);
            ChannelCache.Record r = store.get("http://ch/" + i);
            VerificationPolicy.Decision d = policy.onProbeFailure(
                    r, StreamProbe.Result.DEFINITE_FAILURE, true, countVerified(store), clock);
            assertEquals(VerificationPolicy.Action.MARKED_UNAVAILABLE, d.action);
            clock += 500;
            minVisible = Math.min(minVisible, countVerified(store));
        }

        // Final verified count is 260, and at NO point did it ever drop below 250!
        assertEquals(260, countVerified(store));
        assertEquals(250, minVisible);
    }

    private static int countVerified(Map<String, ChannelCache.Record> store) {
        int n = 0;
        for (ChannelCache.Record r : store.values()) {
            if (r.isVerified()) n++;
        }
        return n;
    }
}
