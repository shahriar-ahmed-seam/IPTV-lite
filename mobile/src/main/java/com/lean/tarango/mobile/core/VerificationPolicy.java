package com.lean.tarango.mobile.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Stale-while-revalidate verification policy with connectivity proof, multi-attempt
 * spacing, mass-failure protection, and automatic recovery.
 * Exact 1:1 port of Tarango Desktop policy.rs.
 */
public final class VerificationPolicy {

    public enum Action {
        VERIFIED_NEW,
        VERIFIED_RENEWED,
        VERIFIED_RESTORED,
        RETRY_LATER,
        MARKED_UNAVAILABLE,
        IGNORED_OFFLINE,
        SUSPENDED_MASS_FAILURE,
        UNVERIFIED_FAILED
    }

    public static final class Decision {
        public final Action action;
        public final long retryDelayMs;

        public Decision(Action action, long retryDelayMs) {
            this.action = action;
            this.retryDelayMs = retryDelayMs;
        }
    }

    private static final class Outcome {
        final String url;
        final boolean ok;

        Outcome(String url, boolean ok) {
            this.url = url;
            this.ok = ok;
        }
    }

    public static final long REVALIDATE_INTERVAL_MS = 60L * 60L * 1000L;      // 1 hour
    public static final long PLAYLIST_REFRESH_INTERVAL_MS = 30L * 60L * 1000L; // 30 minutes
    public static final long CONNECTIVITY_PROOF_WINDOW_MS = 3L * 60L * 1000L;  // 3 minutes
    public static final long DEFINITE_RETRY_DELAY_MS = 30L * 1000L;            // 30 seconds
    public static final long TRANSIENT_RETRY_DELAY_MS = 60L * 1000L;           // 60 seconds
    public static final long DEFINITE_FAILURE_SPAN_MS = 60L * 1000L;           // 60 seconds
    public static final long TRANSIENT_FAILURE_SPAN_MS = 150L * 1000L;         // 2.5 minutes
    public static final long TOMBSTONE_PRUNE_MS = 14L * 24L * 60L * 60L * 1000L; // 14 days
    public static final long[] UNAVAILABLE_BACKOFF_MS = {
        15L * 60L * 1000L,
        30L * 60L * 1000L,
        60L * 60L * 1000L,
        3L * 60L * 60L * 1000L,
        6L * 60L * 60L * 1000L
    };

    public static final int DEFINITE_FAILURES_TO_REMOVE = 3;
    public static final int TRANSIENT_FAILURES_TO_REMOVE = 4;
    public static final int MIN_PROOF_SUCCESSES = 3;

    public static final int WINDOW_SIZE = 20;
    public static final int WINDOW_MIN_SAMPLES = 10;
    public static final double WINDOW_FAILURE_TRIP_RATIO = 0.40;
    public static final double WINDOW_FAILURE_RECOVER_RATIO = 0.25;
    public static final int CONSECUTIVE_FAILURE_TRIP = 6;
    public static final int CONSECUTIVE_SUCCESS_RECOVER = 5;
    public static final int MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL = 3;

    private final Set<String> sessionSuccessUrls = new HashSet<>();
    private final Deque<Outcome> recentVerifiedOrder = new ArrayDeque<>();
    private final Set<String> consecutiveFailedVerifiedUrls = new HashSet<>();
    private final Set<String> consecutiveFreshFailedUrls = new HashSet<>();
    private int recentVerifiedFailures = 0;
    private int consecutiveVerifiedSuccesses = 0;
    private long lastSuccessAt = 0L;
    private boolean removalsSuspended = false;

    public void resetSessionHealth() {
        sessionSuccessUrls.clear();
        recentVerifiedOrder.clear();
        consecutiveFailedVerifiedUrls.clear();
        consecutiveFreshFailedUrls.clear();
        recentVerifiedFailures = 0;
        consecutiveVerifiedSuccesses = 0;
        lastSuccessAt = 0L;
        removalsSuspended = false;
    }

    public boolean isRemovalsSuspended() {
        return removalsSuspended;
    }

    public boolean needsBackgroundCheck(ChannelCache.Record r, long now) {
        if (r == null) return true;
        if (r.isVerified()) {
            if (r.consecutiveFailures > 0) {
                return now >= r.nextRetryAt || now < r.lastFailureAt;
            }
            return now < r.lastVerifiedAt || (now - r.lastVerifiedAt) >= REVALIDATE_INTERVAL_MS;
        }
        if (r.isUnavailable()) {
            return now >= r.nextRetryAt || now < r.lastCheckedAt;
        }
        return true;
    }

    public boolean shouldPruneUnavailable(
        ChannelCache.Record r,
        boolean inActivePlaylist,
        boolean isFavorite,
        long now
    ) {
        if (r == null || !r.isUnavailable() || inActivePlaylist || isFavorite) {
            return false;
        }
        long refTime = Math.max(r.lastVerifiedAt, r.lastFailureAt);
        return refTime > 0L && now > refTime && (now - refTime) >= TOMBSTONE_PRUNE_MS;
    }

    public Decision onSuccess(
        ChannelCache.Record existing,
        boolean wasVerified,
        boolean wasUnavailable,
        String url,
        long now
    ) {
        lastSuccessAt = now;
        sessionSuccessUrls.add(url);

        if (wasVerified) {
            recordVerifiedOutcome(url, true, false);
        } else if (removalsSuspended) {
            consecutiveFailedVerifiedUrls.clear();
            consecutiveFreshFailedUrls.clear();
            consecutiveVerifiedSuccesses++;
            if (consecutiveVerifiedSuccesses >= CONSECUTIVE_SUCCESS_RECOVER) {
                clearSuspensionAfterRecovery();
            }
        }

        if (existing != null) {
            existing.state = ChannelCache.STATE_VERIFIED;
            existing.lastVerifiedAt = now;
            existing.lastCheckedAt = now;
            existing.consecutiveFailures = 0;
            existing.firstFailureAt = 0L;
            existing.lastFailureAt = 0L;
            existing.nextRetryAt = 0L;
        }

        Action action = wasUnavailable
            ? Action.VERIFIED_RESTORED
            : (wasVerified ? Action.VERIFIED_RENEWED : Action.VERIFIED_NEW);
        return new Decision(action, 0L);
    }

    public Decision onProbeFailure(
        ChannelCache.Record r,
        StreamProbe.ProbeResult result,
        boolean online,
        int totalVerifiedCount,
        long now
    ) {
        if (!online) {
            return new Decision(Action.IGNORED_OFFLINE, 0L);
        }
        if (r == null) {
            return new Decision(Action.UNVERIFIED_FAILED, 0L);
        }

        if (r.isUnavailable()) {
            r.lastCheckedAt = now;
            r.lastFailureAt = now;
            r.consecutiveFailures++;
            long delay = unavailableBackoff(r.consecutiveFailures);
            r.nextRetryAt = now + delay;
            return new Decision(Action.RETRY_LATER, delay);
        }

        boolean wasHealthy = r.consecutiveFailures == 0;
        recordVerifiedOutcome(r.url, false, wasHealthy);

        if (removalsSuspended) {
            r.lastCheckedAt = now;
            r.nextRetryAt = now + TRANSIENT_RETRY_DELAY_MS;
            return new Decision(Action.SUSPENDED_MASS_FAILURE, TRANSIENT_RETRY_DELAY_MS);
        }

        boolean isTransient = result == StreamProbe.ProbeResult.TRANSIENT_FAILURE;
        long spacing = isTransient ? TRANSIENT_RETRY_DELAY_MS : DEFINITE_RETRY_DELAY_MS;
        int requiredFailures = isTransient ? TRANSIENT_FAILURES_TO_REMOVE : DEFINITE_FAILURES_TO_REMOVE;
        long requiredSpan = isTransient ? TRANSIENT_FAILURE_SPAN_MS : DEFINITE_FAILURE_SPAN_MS;

        boolean withinSpacing = r.lastFailureAt > 0L
            && now >= r.lastFailureAt
            && (now - r.lastFailureAt) < spacing;

        r.lastCheckedAt = now;
        if (!withinSpacing) {
            r.consecutiveFailures++;
            if (r.firstFailureAt == 0L || r.firstFailureAt > now) {
                r.firstFailureAt = now;
            }
            r.lastFailureAt = now;
        }

        long failureSpan = (r.firstFailureAt > 0L && now >= r.firstFailureAt)
            ? (now - r.firstFailureAt) : 0L;

        boolean enoughFailures = r.consecutiveFailures >= requiredFailures;
        boolean enoughSpan = failureSpan >= requiredSpan;
        boolean connectivityProven = hasConnectivityProof(r.url, totalVerifiedCount, now);

        if (enoughFailures && enoughSpan && connectivityProven && !removalsSuspended) {
            r.state = ChannelCache.STATE_UNAVAILABLE;
            long delay = unavailableBackoff(r.consecutiveFailures);
            r.nextRetryAt = now + delay;
            return new Decision(Action.MARKED_UNAVAILABLE, delay);
        }

        long retryDelay = withinSpacing
            ? Math.max(1000L, spacing - (now - r.lastFailureAt))
            : spacing;
        r.nextRetryAt = now + retryDelay;
        return new Decision(Action.RETRY_LATER, retryDelay);
    }

    public boolean onPlaybackFailure(ChannelCache.Record r, boolean online, long now) {
        if (r == null || !r.isVerified() || !online || removalsSuspended) {
            return false;
        }
        boolean withinSpacing = r.lastFailureAt > 0L
            && now >= r.lastFailureAt
            && (now - r.lastFailureAt) < DEFINITE_RETRY_DELAY_MS;
        if (!withinSpacing && r.consecutiveFailures < DEFINITE_FAILURES_TO_REMOVE - 1) {
            r.consecutiveFailures++;
            if (r.firstFailureAt == 0L || r.firstFailureAt > now) {
                r.firstFailureAt = now;
            }
            r.lastFailureAt = now;
            r.nextRetryAt = now + DEFINITE_RETRY_DELAY_MS;
        }
        return true;
    }

    public boolean hasConnectivityProof(String excludeUrl, int totalVerifiedCount, long now) {
        if (lastSuccessAt <= 0L) return false;
        if (now < lastSuccessAt || (now - lastSuccessAt) > CONNECTIVITY_PROOF_WINDOW_MS) {
            return false;
        }
        if (consecutiveFreshFailedUrls.size() > MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL) {
            return false;
        }
        int otherSuccesses = sessionSuccessUrls.size() - (sessionSuccessUrls.contains(excludeUrl) ? 1 : 0);
        int needed = Math.min(MIN_PROOF_SUCCESSES, Math.max(1, totalVerifiedCount - 1));
        return otherSuccesses >= needed;
    }

    public long unavailableBackoff(int consecutiveFailures) {
        int idx = Math.max(0, consecutiveFailures - DEFINITE_FAILURES_TO_REMOVE);
        return UNAVAILABLE_BACKOFF_MS[Math.min(idx, UNAVAILABLE_BACKOFF_MS.length - 1)];
    }

    private void clearSuspensionAfterRecovery() {
        removalsSuspended = false;
        recentVerifiedOrder.clear();
        recentVerifiedFailures = 0;
        consecutiveFailedVerifiedUrls.clear();
        consecutiveFreshFailedUrls.clear();
    }

    private void recordVerifiedOutcome(String url, boolean ok, boolean wasHealthyBeforeFailure) {
        Iterator<Outcome> it = recentVerifiedOrder.iterator();
        while (it.hasNext()) {
            Outcome prev = it.next();
            if (prev.url.equals(url)) {
                it.remove();
                if (!prev.ok && recentVerifiedFailures > 0) {
                    recentVerifiedFailures--;
                }
                break;
            }
        }
        recentVerifiedOrder.addLast(new Outcome(url, ok));
        if (!ok) recentVerifiedFailures++;
        while (recentVerifiedOrder.size() > WINDOW_SIZE) {
            Outcome evicted = recentVerifiedOrder.removeFirst();
            if (!evicted.ok && recentVerifiedFailures > 0) {
                recentVerifiedFailures--;
            }
        }

        if (ok) {
            consecutiveFailedVerifiedUrls.clear();
            consecutiveFreshFailedUrls.clear();
            consecutiveVerifiedSuccesses++;
            if (removalsSuspended && consecutiveVerifiedSuccesses >= CONSECUTIVE_SUCCESS_RECOVER) {
                double ratio = recentVerifiedOrder.isEmpty()
                    ? 0.0
                    : (double) recentVerifiedFailures / recentVerifiedOrder.size();
                if (ratio <= WINDOW_FAILURE_RECOVER_RATIO
                    || consecutiveVerifiedSuccesses >= CONSECUTIVE_SUCCESS_RECOVER) {
                    clearSuspensionAfterRecovery();
                }
            }
            return;
        }

        consecutiveVerifiedSuccesses = 0;
        consecutiveFailedVerifiedUrls.add(url);
        if (wasHealthyBeforeFailure) {
            consecutiveFreshFailedUrls.add(url);
        }

        if (!removalsSuspended) {
            if (consecutiveFailedVerifiedUrls.size() >= CONSECUTIVE_FAILURE_TRIP) {
                removalsSuspended = true;
                return;
            }
            if (recentVerifiedOrder.size() >= WINDOW_MIN_SAMPLES) {
                double ratio = (double) recentVerifiedFailures / recentVerifiedOrder.size();
                if (ratio >= WINDOW_FAILURE_TRIP_RATIO) {
                    removalsSuspended = true;
                }
            }
        }
    }
}
