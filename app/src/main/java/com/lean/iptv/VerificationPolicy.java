package com.lean.iptv;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Stale-while-revalidate and false-negative protection policy.
 *
 * Core invariants:
 *  - Cache age determines WHEN to recheck a channel, NEVER whether it is visible.
 *  - Offline state or mass-failure outages suspend all removals immediately.
 *  - Removing a previously verified channel requires proven live connectivity
 *    (other channels succeeding recently) AND multiple independent failures
 *    spaced across time.
 *  - Mass-failure detection tracks DISTINCT previously-verified channels so
 *    retrying a few genuinely broken channels never falsely trips protection,
 *    while an outage affecting many distinct channels trips it immediately.
 *  - Unavailable channels are periodically retried with capped exponential backoff
 *    and restored as soon as they work again.
 */
final class VerificationPolicy {

    enum Action {
        VERIFIED_NEW,
        VERIFIED_RENEWED,
        VERIFIED_RESTORED,
        RETRY_LATER,
        MARKED_UNAVAILABLE,
        IGNORED_OFFLINE,
        SUSPENDED_MASS_FAILURE,
        UNVERIFIED_FAILED
    }

    static final class Decision {
        final Action action;
        final long retryDelayMs;

        Decision(Action action, long retryDelayMs) {
            this.action = action;
            this.retryDelayMs = retryDelayMs;
        }
    }

    static final long DEFAULT_REVALIDATE_INTERVAL_MS = 60 * 60 * 1000L; // 1 hour
    static final long DEFAULT_PLAYLIST_REFRESH_INTERVAL_MS = 30 * 60 * 1000L; // 30 minutes
    static final long DEFAULT_CONNECTIVITY_PROOF_WINDOW_MS = 3 * 60 * 1000L; // 3 minutes
    static final long DEFAULT_DEFINITE_RETRY_DELAY_MS = 30 * 1000L; // 30 seconds
    static final long DEFAULT_TRANSIENT_RETRY_DELAY_MS = 60 * 1000L; // 60 seconds
    static final long DEFAULT_DEFINITE_FAILURE_SPAN_MS = 60 * 1000L; // 60 seconds across 3 tries
    static final long DEFAULT_TRANSIENT_FAILURE_SPAN_MS = 150 * 1000L; // 2.5 min across 4 tries
    static final long DEFAULT_TOMBSTONE_PRUNE_MS = 14L * 24 * 60 * 60 * 1000L; // 14 days
    static final long[] DEFAULT_UNAVAILABLE_BACKOFF_MS = {
            15 * 60 * 1000L,     // 15 min
            30 * 60 * 1000L,     // 30 min
            60 * 60 * 1000L,     // 1 hour
            3 * 60 * 60 * 1000L, // 3 hours
            6 * 60 * 60 * 1000L  // 6 hours (cap)
    };

    static final int DEFINITE_FAILURES_TO_REMOVE = 3;
    static final int TRANSIENT_FAILURES_TO_REMOVE = 4;
    static final int MIN_PROOF_SUCCESSES = 3;

    // Mass-failure circuit breaker thresholds (tracked on DISTINCT previously-verified channels).
    static final int WINDOW_SIZE = 20;
    static final int WINDOW_MIN_SAMPLES = 10;
    static final double WINDOW_FAILURE_TRIP_RATIO = 0.40;
    static final double WINDOW_FAILURE_RECOVER_RATIO = 0.25;
    static final int CONSECUTIVE_FAILURE_TRIP = 6;
    static final int CONSECUTIVE_SUCCESS_RECOVER = 5;
    static final int MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL = 3;

    final long revalidateIntervalMs;
    final long playlistRefreshIntervalMs;
    final long connectivityProofWindowMs;
    final long definiteRetryDelayMs;
    final long transientRetryDelayMs;
    final long definiteFailureSpanMs;
    final long transientFailureSpanMs;
    final long tombstonePruneMs;
    final long[] unavailableBackoffMs;

    private final Set<String> sessionSuccessUrls = new HashSet<>();
    private final LinkedHashMap<String, Boolean> recentVerifiedByUrl = new LinkedHashMap<>();
    private final Set<String> consecutiveFailedVerifiedUrls = new HashSet<>();
    private final Set<String> consecutiveFreshFailedUrls = new HashSet<>();
    private int recentVerifiedFailures;
    private int consecutiveVerifiedSuccesses;
    private long lastSuccessAt;
    private boolean removalsSuspended;

    VerificationPolicy() {
        this(DEFAULT_REVALIDATE_INTERVAL_MS,
                DEFAULT_PLAYLIST_REFRESH_INTERVAL_MS,
                DEFAULT_CONNECTIVITY_PROOF_WINDOW_MS,
                DEFAULT_DEFINITE_RETRY_DELAY_MS,
                DEFAULT_TRANSIENT_RETRY_DELAY_MS,
                DEFAULT_DEFINITE_FAILURE_SPAN_MS,
                DEFAULT_TRANSIENT_FAILURE_SPAN_MS,
                DEFAULT_TOMBSTONE_PRUNE_MS,
                DEFAULT_UNAVAILABLE_BACKOFF_MS);
    }

    VerificationPolicy(long revalidateIntervalMs,
                       long playlistRefreshIntervalMs,
                       long connectivityProofWindowMs,
                       long definiteRetryDelayMs,
                       long transientRetryDelayMs,
                       long definiteFailureSpanMs,
                       long transientFailureSpanMs,
                       long tombstonePruneMs,
                       long[] unavailableBackoffMs) {
        this.revalidateIntervalMs = revalidateIntervalMs;
        this.playlistRefreshIntervalMs = playlistRefreshIntervalMs;
        this.connectivityProofWindowMs = connectivityProofWindowMs;
        this.definiteRetryDelayMs = definiteRetryDelayMs;
        this.transientRetryDelayMs = transientRetryDelayMs;
        this.definiteFailureSpanMs = definiteFailureSpanMs;
        this.transientFailureSpanMs = transientFailureSpanMs;
        this.tombstonePruneMs = tombstonePruneMs;
        this.unavailableBackoffMs = unavailableBackoffMs;
    }

    /** Resets session connectivity/mass-failure counters on network transitions or fresh runs. */
    void resetSessionHealth() {
        sessionSuccessUrls.clear();
        recentVerifiedByUrl.clear();
        consecutiveFailedVerifiedUrls.clear();
        consecutiveFreshFailedUrls.clear();
        recentVerifiedFailures = 0;
        consecutiveVerifiedSuccesses = 0;
        lastSuccessAt = 0L;
        removalsSuspended = false;
    }

    boolean isRemovalsSuspended() {
        return removalsSuspended;
    }

    long getLastSuccessAt() {
        return lastSuccessAt;
    }

    int getSessionSuccessCount() {
        return sessionSuccessUrls.size();
    }

    /**
     * Determines whether a channel should be rechecked in background during automatic refresh.
     * Note: returning true NEVER hides a verified channel; it only schedules background revalidation.
     */
    boolean needsBackgroundCheck(ChannelCache.Record r, long now) {
        if (r == null) return true; // Unverified channel
        if (r.isVerified()) {
            if (r.consecutiveFailures > 0) {
                return now >= r.nextRetryAt || now < r.lastFailureAt;
            }
            // Clock jump backward on boot or interval expired -> revalidate in background.
            return now < r.lastVerifiedAt || (now - r.lastVerifiedAt) >= revalidateIntervalMs;
        }
        if (r.isUnavailable()) {
            return now >= r.nextRetryAt || now < r.lastCheckedAt;
        }
        return true;
    }

    boolean isStaleVerified(ChannelCache.Record r, long now) {
        if (r == null || !r.isVerified()) return false;
        return r.consecutiveFailures > 0
                || now < r.lastVerifiedAt
                || (now - r.lastVerifiedAt) >= revalidateIntervalMs;
    }

    /** Returns true if a channel has been unavailable long enough and is no longer needed. */
    boolean shouldPruneUnavailable(ChannelCache.Record r, boolean inActivePlaylist,
                                   boolean isFavorite, long now) {
        if (r == null || !r.isUnavailable()) return false;
        if (inActivePlaylist || isFavorite) return false;
        long refTime = Math.max(r.lastVerifiedAt, r.lastFailureAt);
        return refTime > 0 && now > refTime && (now - refTime) >= tombstonePruneMs;
    }

    /** Records a successful stream verification or playback. */
    Decision onSuccess(ChannelCache.Record existing, boolean wasVerified, boolean wasUnavailable,
                       String url, long now) {
        lastSuccessAt = now;
        sessionSuccessUrls.add(url);
        if (wasVerified) {
            recordVerifiedOutcome(url, true, false);
        } else if (removalsSuspended) {
            // Restored or new working channels also confirm network recovery.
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
        if (wasUnavailable) return new Decision(Action.VERIFIED_RESTORED, 0L);
        if (wasVerified) return new Decision(Action.VERIFIED_RENEWED, 0L);
        return new Decision(Action.VERIFIED_NEW, 0L);
    }

    /**
     * Records a failed background probe and decides whether to retry later, suspend removals,
     * or confirm the channel as unavailable.
     */
    Decision onProbeFailure(ChannelCache.Record r, StreamProbe.Result result,
                            boolean online, int totalVerifiedCount, long now) {
        if (!online) {
            return new Decision(Action.IGNORED_OFFLINE, 0L);
        }
        if (r == null) {
            // Never-verified channel failed: do not pollute verified-channel mass-failure stats.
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

        // Previously VERIFIED channel failed.
        boolean wasHealthy = (r.consecutiveFailures == 0);
        recordVerifiedOutcome(r.url, false, wasHealthy);

        if (removalsSuspended) {
            r.lastCheckedAt = now;
            long delay = transientRetryDelayMs;
            r.nextRetryAt = now + delay;
            return new Decision(Action.SUSPENDED_MASS_FAILURE, delay);
        }

        boolean isTransient = (result == StreamProbe.Result.TRANSIENT_FAILURE);
        long spacing = isTransient ? transientRetryDelayMs : definiteRetryDelayMs;
        int requiredFailures = isTransient
                ? TRANSIENT_FAILURES_TO_REMOVE
                : DEFINITE_FAILURES_TO_REMOVE;
        long requiredSpan = isTransient
                ? transientFailureSpanMs
                : definiteFailureSpanMs;

        // Enforce spacing between independent failure counts so rapid retries can't burn attempts.
        boolean withinSpacing = r.lastFailureAt > 0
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

        long failureSpan = (r.firstFailureAt > 0 && now >= r.firstFailureAt)
                ? (now - r.firstFailureAt) : 0L;

        boolean enoughFailures = r.consecutiveFailures >= requiredFailures;
        boolean enoughSpan = failureSpan >= requiredSpan;
        boolean connectivityProven = hasConnectivityProof(r.url, totalVerifiedCount, now);

        if (enoughFailures && enoughSpan && connectivityProven && !removalsSuspended) {
            r.state = ChannelCache.STATE_UNAVAILABLE;
            long retryDelay = unavailableBackoff(r.consecutiveFailures);
            r.nextRetryAt = now + retryDelay;
            return new Decision(Action.MARKED_UNAVAILABLE, retryDelay);
        }

        long retryDelay = withinSpacing
                ? Math.max(1000L, spacing - (now - r.lastFailureAt))
                : spacing;
        r.nextRetryAt = now + retryDelay;
        return new Decision(Action.RETRY_LATER, retryDelay);
    }

    /**
     * Records a playback failure from PlayerActivity.
     * NEVER immediately hides/removes a channel: records at most one failure signal
     * (capped below removal threshold) so background verification confirms it independently.
     */
    boolean onPlaybackFailure(ChannelCache.Record r, boolean online, long now) {
        if (r == null || !r.isVerified() || !online || removalsSuspended) return false;
        boolean withinSpacing = r.lastFailureAt > 0
                && now >= r.lastFailureAt
                && (now - r.lastFailureAt) < definiteRetryDelayMs;
        if (!withinSpacing && r.consecutiveFailures < DEFINITE_FAILURES_TO_REMOVE - 1) {
            r.consecutiveFailures++;
            if (r.firstFailureAt == 0L || r.firstFailureAt > now) {
                r.firstFailureAt = now;
            }
            r.lastFailureAt = now;
            r.nextRetryAt = now + definiteRetryDelayMs;
        }
        return true;
    }

    boolean hasConnectivityProof(String excludeUrl, int totalVerifiedCount, long now) {
        if (lastSuccessAt <= 0L) return false;
        if (now < lastSuccessAt || (now - lastSuccessAt) > connectivityProofWindowMs) return false;
        // If multiple previously-healthy channels just failed back-to-back, wait for a fresh success.
        if (consecutiveFreshFailedUrls.size() > MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL) {
            return false;
        }
        int otherSuccesses = sessionSuccessUrls.size()
                - (sessionSuccessUrls.contains(excludeUrl) ? 1 : 0);
        int needed = Math.min(MIN_PROOF_SUCCESSES, Math.max(1, totalVerifiedCount - 1));
        return otherSuccesses >= needed;
    }

    long unavailableBackoff(int consecutiveFailures) {
        int idx = Math.max(0, consecutiveFailures - DEFINITE_FAILURES_TO_REMOVE);
        if (idx >= unavailableBackoffMs.length) idx = unavailableBackoffMs.length - 1;
        return unavailableBackoffMs[idx];
    }

    private void clearSuspensionAfterRecovery() {
        removalsSuspended = false;
        recentVerifiedByUrl.clear();
        recentVerifiedFailures = 0;
        consecutiveFailedVerifiedUrls.clear();
        consecutiveFreshFailedUrls.clear();
    }

    private void recordVerifiedOutcome(String url, boolean ok, boolean wasHealthyBeforeFailure) {
        Boolean prev = recentVerifiedByUrl.remove(url);
        if (prev != null && !prev) recentVerifiedFailures--;

        recentVerifiedByUrl.put(url, ok);
        if (!ok) recentVerifiedFailures++;

        while (recentVerifiedByUrl.size() > WINDOW_SIZE) {
            Iterator<Map.Entry<String, Boolean>> it = recentVerifiedByUrl.entrySet().iterator();
            Map.Entry<String, Boolean> eldest = it.next();
            it.remove();
            if (!eldest.getValue()) recentVerifiedFailures--;
        }

        if (ok) {
            consecutiveFailedVerifiedUrls.clear();
            consecutiveFreshFailedUrls.clear();
            consecutiveVerifiedSuccesses++;
            if (removalsSuspended && consecutiveVerifiedSuccesses >= CONSECUTIVE_SUCCESS_RECOVER) {
                double windowRatio = recentVerifiedByUrl.isEmpty()
                        ? 0.0
                        : (double) recentVerifiedFailures / recentVerifiedByUrl.size();
                if (windowRatio <= WINDOW_FAILURE_RECOVER_RATIO
                        || consecutiveVerifiedSuccesses >= CONSECUTIVE_SUCCESS_RECOVER) {
                    clearSuspensionAfterRecovery();
                }
            }
            return;
        }

        // Failure path only: evaluate mass-failure circuit breaker.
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
            if (recentVerifiedByUrl.size() >= WINDOW_MIN_SAMPLES) {
                double windowRatio = (double) recentVerifiedFailures / recentVerifiedByUrl.size();
                if (windowRatio >= WINDOW_FAILURE_TRIP_RATIO) {
                    removalsSuspended = true;
                }
            }
        }
    }
}
