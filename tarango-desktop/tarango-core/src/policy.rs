use std::collections::{HashSet, VecDeque};

use crate::cache::{Record, STATE_UNAVAILABLE, STATE_VERIFIED};
use crate::probe::ProbeResult;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Action {
    VerifiedNew,
    VerifiedRenewed,
    VerifiedRestored,
    RetryLater,
    MarkedUnavailable,
    IgnoredOffline,
    SuspendedMassFailure,
    UnverifiedFailed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Decision {
    pub action: Action,
    pub retry_delay_ms: i64,
}

pub const REVALIDATE_INTERVAL_MS: i64 = 60 * 60 * 1000; // 1 hour
pub const PLAYLIST_REFRESH_INTERVAL_MS: i64 = 30 * 60 * 1000; // 30 minutes
pub const CONNECTIVITY_PROOF_WINDOW_MS: i64 = 3 * 60 * 1000; // 3 minutes
pub const DEFINITE_RETRY_DELAY_MS: i64 = 30 * 1000; // 30 seconds
pub const TRANSIENT_RETRY_DELAY_MS: i64 = 60 * 1000; // 60 seconds
pub const DEFINITE_FAILURE_SPAN_MS: i64 = 60 * 1000; // 60 seconds
pub const TRANSIENT_FAILURE_SPAN_MS: i64 = 150 * 1000; // 2.5 minutes
pub const TOMBSTONE_PRUNE_MS: i64 = 14 * 24 * 60 * 60 * 1000; // 14 days
pub const UNAVAILABLE_BACKOFF_MS: [i64; 5] = [
    15 * 60 * 1000,      // 15 min
    30 * 60 * 1000,      // 30 min
    60 * 60 * 1000,      // 1 hour
    3 * 60 * 60 * 1000,  // 3 hours
    6 * 60 * 60 * 1000,  // 6 hours
];

pub const DEFINITE_FAILURES_TO_REMOVE: i32 = 3;
pub const TRANSIENT_FAILURES_TO_REMOVE: i32 = 4;
pub const MIN_PROOF_SUCCESSES: usize = 3;

pub const WINDOW_SIZE: usize = 20;
pub const WINDOW_MIN_SAMPLES: usize = 10;
pub const WINDOW_FAILURE_TRIP_RATIO: f64 = 0.40;
pub const WINDOW_FAILURE_RECOVER_RATIO: f64 = 0.25;
pub const CONSECUTIVE_FAILURE_TRIP: usize = 6;
pub const CONSECUTIVE_SUCCESS_RECOVER: usize = 5;
pub const MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL: usize = 3;

/// Exact port of VerificationPolicy.java: stale-while-revalidate + false-negative protection.
#[derive(Debug, Default)]
pub struct VerificationPolicy {
    session_success_urls: HashSet<String>,
    recent_verified_order: VecDeque<(String, bool)>,
    consecutive_failed_verified_urls: HashSet<String>,
    consecutive_fresh_failed_urls: HashSet<String>,
    recent_verified_failures: usize,
    consecutive_verified_successes: usize,
    last_success_at: i64,
    removals_suspended: bool,
}

impl VerificationPolicy {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn reset_session_health(&mut self) {
        self.session_success_urls.clear();
        self.recent_verified_order.clear();
        self.consecutive_failed_verified_urls.clear();
        self.consecutive_fresh_failed_urls.clear();
        self.recent_verified_failures = 0;
        self.consecutive_verified_successes = 0;
        self.last_success_at = 0;
        self.removals_suspended = false;
    }

    pub fn is_removals_suspended(&self) -> bool {
        self.removals_suspended
    }

    pub fn needs_background_check(&self, r: Option<&Record>, now: i64) -> bool {
        let Some(r) = r else { return true };
        if r.is_verified() {
            if r.consecutive_failures > 0 {
                return now >= r.next_retry_at || now < r.last_failure_at;
            }
            return now < r.last_verified_at || (now - r.last_verified_at) >= REVALIDATE_INTERVAL_MS;
        }
        if r.is_unavailable() {
            return now >= r.next_retry_at || now < r.last_checked_at;
        }
        true
    }

    pub fn should_prune_unavailable(
        &self,
        r: &Record,
        in_active_playlist: bool,
        is_favorite: bool,
        now: i64,
    ) -> bool {
        if !r.is_unavailable() || in_active_playlist || is_favorite {
            return false;
        }
        let ref_time = r.last_verified_at.max(r.last_failure_at);
        ref_time > 0 && now > ref_time && (now - ref_time) >= TOMBSTONE_PRUNE_MS
    }

    pub fn on_success(
        &mut self,
        existing: Option<&mut Record>,
        was_verified: bool,
        was_unavailable: bool,
        url: &str,
        now: i64,
    ) -> Decision {
        self.last_success_at = now;
        self.session_success_urls.insert(url.to_string());

        if was_verified {
            self.record_verified_outcome(url, true, false);
        } else if self.removals_suspended {
            self.consecutive_failed_verified_urls.clear();
            self.consecutive_fresh_failed_urls.clear();
            self.consecutive_verified_successes += 1;
            if self.consecutive_verified_successes >= CONSECUTIVE_SUCCESS_RECOVER {
                self.clear_suspension_after_recovery();
            }
        }

        if let Some(r) = existing {
            r.state = STATE_VERIFIED;
            r.last_verified_at = now;
            r.last_checked_at = now;
            r.consecutive_failures = 0;
            r.first_failure_at = 0;
            r.last_failure_at = 0;
            r.next_retry_at = 0;
        }

        let action = if was_unavailable {
            Action::VerifiedRestored
        } else if was_verified {
            Action::VerifiedRenewed
        } else {
            Action::VerifiedNew
        };
        Decision { action, retry_delay_ms: 0 }
    }

    pub fn on_probe_failure(
        &mut self,
        r: Option<&mut Record>,
        result: ProbeResult,
        online: bool,
        total_verified_count: usize,
        now: i64,
    ) -> Decision {
        if !online {
            return Decision { action: Action::IgnoredOffline, retry_delay_ms: 0 };
        }
        let Some(r) = r else {
            return Decision { action: Action::UnverifiedFailed, retry_delay_ms: 0 };
        };

        if r.is_unavailable() {
            r.last_checked_at = now;
            r.last_failure_at = now;
            r.consecutive_failures += 1;
            let delay = self.unavailable_backoff(r.consecutive_failures);
            r.next_retry_at = now + delay;
            return Decision { action: Action::RetryLater, retry_delay_ms: delay };
        }

        let was_healthy = r.consecutive_failures == 0;
        self.record_verified_outcome(&r.url, false, was_healthy);

        if self.removals_suspended {
            r.last_checked_at = now;
            r.next_retry_at = now + TRANSIENT_RETRY_DELAY_MS;
            return Decision {
                action: Action::SuspendedMassFailure,
                retry_delay_ms: TRANSIENT_RETRY_DELAY_MS,
            };
        }

        let is_transient = result == ProbeResult::TransientFailure;
        let spacing = if is_transient { TRANSIENT_RETRY_DELAY_MS } else { DEFINITE_RETRY_DELAY_MS };
        let required_failures = if is_transient {
            TRANSIENT_FAILURES_TO_REMOVE
        } else {
            DEFINITE_FAILURES_TO_REMOVE
        };
        let required_span = if is_transient {
            TRANSIENT_FAILURE_SPAN_MS
        } else {
            DEFINITE_FAILURE_SPAN_MS
        };

        let within_spacing = r.last_failure_at > 0
            && now >= r.last_failure_at
            && (now - r.last_failure_at) < spacing;

        r.last_checked_at = now;
        if !within_spacing {
            r.consecutive_failures += 1;
            if r.first_failure_at == 0 || r.first_failure_at > now {
                r.first_failure_at = now;
            }
            r.last_failure_at = now;
        }

        let failure_span = if r.first_failure_at > 0 && now >= r.first_failure_at {
            now - r.first_failure_at
        } else {
            0
        };

        let enough_failures = r.consecutive_failures >= required_failures;
        let enough_span = failure_span >= required_span;
        let connectivity_proven = self.has_connectivity_proof(&r.url, total_verified_count, now);

        if enough_failures && enough_span && connectivity_proven && !self.removals_suspended {
            r.state = STATE_UNAVAILABLE;
            let delay = self.unavailable_backoff(r.consecutive_failures);
            r.next_retry_at = now + delay;
            return Decision { action: Action::MarkedUnavailable, retry_delay_ms: delay };
        }

        let retry_delay = if within_spacing {
            (spacing - (now - r.last_failure_at)).max(1000)
        } else {
            spacing
        };
        r.next_retry_at = now + retry_delay;
        Decision { action: Action::RetryLater, retry_delay_ms: retry_delay }
    }

    /// Never immediately removes a channel on a single playback error.
    pub fn on_playback_failure(&self, r: Option<&mut Record>, online: bool, now: i64) -> bool {
        let Some(r) = r else { return false };
        if !r.is_verified() || !online || self.removals_suspended {
            return false;
        }
        let within_spacing = r.last_failure_at > 0
            && now >= r.last_failure_at
            && (now - r.last_failure_at) < DEFINITE_RETRY_DELAY_MS;
        if !within_spacing && r.consecutive_failures < DEFINITE_FAILURES_TO_REMOVE - 1 {
            r.consecutive_failures += 1;
            if r.first_failure_at == 0 || r.first_failure_at > now {
                r.first_failure_at = now;
            }
            r.last_failure_at = now;
            r.next_retry_at = now + DEFINITE_RETRY_DELAY_MS;
        }
        true
    }

    pub fn has_connectivity_proof(
        &self,
        exclude_url: &str,
        total_verified_count: usize,
        now: i64,
    ) -> bool {
        if self.last_success_at <= 0 {
            return false;
        }
        if now < self.last_success_at || (now - self.last_success_at) > CONNECTIVITY_PROOF_WINDOW_MS {
            return false;
        }
        if self.consecutive_fresh_failed_urls.len() > MAX_CONSECUTIVE_FRESH_FAILURES_FOR_REMOVAL {
            return false;
        }
        let other_successes = self.session_success_urls.len()
            - usize::from(self.session_success_urls.contains(exclude_url));
        let needed = MIN_PROOF_SUCCESSES.min(total_verified_count.saturating_sub(1).max(1));
        other_successes >= needed
    }

    pub fn unavailable_backoff(&self, consecutive_failures: i32) -> i64 {
        let idx = (consecutive_failures - DEFINITE_FAILURES_TO_REMOVE).max(0) as usize;
        UNAVAILABLE_BACKOFF_MS[idx.min(UNAVAILABLE_BACKOFF_MS.len() - 1)]
    }

    fn clear_suspension_after_recovery(&mut self) {
        self.removals_suspended = false;
        self.recent_verified_order.clear();
        self.recent_verified_failures = 0;
        self.consecutive_failed_verified_urls.clear();
        self.consecutive_fresh_failed_urls.clear();
    }

    fn record_verified_outcome(&mut self, url: &str, ok: bool, was_healthy_before_failure: bool) {
        if let Some(pos) = self.recent_verified_order.iter().position(|(u, _)| u == url) {
            if let Some((_, prev_ok)) = self.recent_verified_order.remove(pos) {
                if !prev_ok {
                    self.recent_verified_failures = self.recent_verified_failures.saturating_sub(1);
                }
            }
        }
        self.recent_verified_order.push_back((url.to_string(), ok));
        if !ok {
            self.recent_verified_failures += 1;
        }
        while self.recent_verified_order.len() > WINDOW_SIZE {
            if let Some((_, evicted_ok)) = self.recent_verified_order.pop_front() {
                if !evicted_ok {
                    self.recent_verified_failures = self.recent_verified_failures.saturating_sub(1);
                }
            }
        }

        if ok {
            self.consecutive_failed_verified_urls.clear();
            self.consecutive_fresh_failed_urls.clear();
            self.consecutive_verified_successes += 1;
            if self.removals_suspended && self.consecutive_verified_successes >= CONSECUTIVE_SUCCESS_RECOVER {
                let ratio = if self.recent_verified_order.is_empty() {
                    0.0
                } else {
                    self.recent_verified_failures as f64 / self.recent_verified_order.len() as f64
                };
                if ratio <= WINDOW_FAILURE_RECOVER_RATIO
                    || self.consecutive_verified_successes >= CONSECUTIVE_SUCCESS_RECOVER
                {
                    self.clear_suspension_after_recovery();
                }
            }
            return;
        }

        self.consecutive_verified_successes = 0;
        self.consecutive_failed_verified_urls.insert(url.to_string());
        if was_healthy_before_failure {
            self.consecutive_fresh_failed_urls.insert(url.to_string());
        }

        if !self.removals_suspended {
            if self.consecutive_failed_verified_urls.len() >= CONSECUTIVE_FAILURE_TRIP {
                self.removals_suspended = true;
                return;
            }
            if self.recent_verified_order.len() >= WINDOW_MIN_SAMPLES {
                let ratio = self.recent_verified_failures as f64 / self.recent_verified_order.len() as f64;
                if ratio >= WINDOW_FAILURE_TRIP_RATIO {
                    self.removals_suspended = true;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    fn verified(url: &str, ts: i64) -> Record {
        Record {
            url: url.into(),
            name: format!("Ch {}", url),
            group: "Bangla".into(),
            logo: None,
            country: String::new(),
            user_agent: None,
            referer: None,
            state: STATE_VERIFIED,
            last_verified_at: ts,
            last_checked_at: ts,
            consecutive_failures: 0,
            first_failure_at: 0,
            last_failure_at: 0,
            next_retry_at: 0,
        }
    }

    #[test]
    fn expired_24h_stays_visible_and_250_to_260_never_drops_below_250() {
        let mut policy = VerificationPolicy::new();
        let yesterday = 100_000_000_i64;
        let today = yesterday + 24 * 60 * 60 * 1000;

        let mut store: HashMap<String, Record> = (1..=250)
            .map(|i| {
                let u = format!("http://ch/{}", i);
                (u.clone(), verified(&u, yesterday))
            })
            .collect();

        assert_eq!(250, store.values().filter(|r| r.is_verified()).count());
        assert!(policy.needs_background_check(store.get("http://ch/1"), today));

        let mut clock = today;
        for i in 1..=245 {
            let u = format!("http://ch/{}", i);
            policy.on_success(store.get_mut(&u), true, false, &u, clock);
            clock += 200;
        }
        for i in 246..=250 {
            let u = format!("http://ch/{}", i);
            let vc = store.values().filter(|r| r.is_verified()).count();
            policy.on_probe_failure(store.get_mut(&u), ProbeResult::DefiniteFailure, true, vc, clock);
            clock += 200;
        }
        for i in 251..=265 {
            let u = format!("http://ch/{}", i);
            store.insert(u.clone(), verified(&u, clock));
            policy.on_success(store.get_mut(&u), false, false, &u, clock);
            clock += 200;
        }
        assert_eq!(265, store.values().filter(|r| r.is_verified()).count());

        clock += 35_000;
        for i in 246..=250 {
            policy.on_success(store.get_mut("http://ch/1"), true, false, "http://ch/1", clock);
            let u = format!("http://ch/{}", i);
            let vc = store.values().filter(|r| r.is_verified()).count();
            policy.on_probe_failure(store.get_mut(&u), ProbeResult::DefiniteFailure, true, vc, clock);
            clock += 500;
        }
        assert_eq!(265, store.values().filter(|r| r.is_verified()).count());

        clock += 35_000;
        for i in 246..=250 {
            policy.on_success(store.get_mut("http://ch/2"), true, false, "http://ch/2", clock);
            let u = format!("http://ch/{}", i);
            let vc = store.values().filter(|r| r.is_verified()).count();
            let d = policy.on_probe_failure(store.get_mut(&u), ProbeResult::DefiniteFailure, true, vc, clock);
            assert_eq!(Action::MarkedUnavailable, d.action);
            clock += 500;
        }
        assert_eq!(260, store.values().filter(|r| r.is_verified()).count());
    }

    #[test]
    fn mass_failure_suspends_and_recovers() {
        let mut policy = VerificationPolicy::new();
        let t = 20_000_000_i64;
        for i in 1..=5 {
            let u = format!("http://ok/{}", i);
            policy.on_success(None, true, false, &u, t);
        }
        for i in 1..=8 {
            let mut r = verified(&format!("http://outage/{}", i), t - 86_400_000);
            r.consecutive_failures = 2;
            r.first_failure_at = t - 120_000;
            r.last_failure_at = t - 60_000;
            let d = policy.on_probe_failure(Some(&mut r), ProbeResult::TransientFailure, true, 250, t + i * 1000);
            assert_ne!(Action::MarkedUnavailable, d.action);
            assert!(r.is_verified());
        }
        assert!(policy.is_removals_suspended());

        for i in 1..=6 {
            let u = format!("http://rec/{}", i);
            policy.on_success(None, true, false, &u, t + 20_000 + i * 500);
        }
        assert!(!policy.is_removals_suspended());
    }
}
