use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use reqwest::Client;
use serde::Serialize;
use tokio::sync::Notify;

use crate::cache::{ChannelCache, Record, FILE_NAME, GLOBAL_FILE_NAME, STATE_VERIFIED};
use crate::channel::Channel;
use crate::favorites::Favorites;
use crate::guide;
use crate::m3u;
use crate::policy::{Action, VerificationPolicy, DEFINITE_RETRY_DELAY_MS, PLAYLIST_REFRESH_INTERVAL_MS};
use crate::probe::{self, ProbeResult, StreamHeaders};
use crate::sources::{CustomSourceEntry, CustomSources, PlaylistSource};

pub const PC_LOCAL_WORKERS: usize = 24;
pub const PC_GLOBAL_WORKERS: usize = 32;
const SAVE_THROTTLE_MS: i64 = 8_000;
const SAVE_BATCH_SIZE: usize = 50;
const MANUAL_RECHECK_COOLDOWN_MS: i64 = 30_000;
const MAX_PLAYLIST_BYTES: usize = 25_000_000;

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Clone)]
pub struct RepoConfig {
    pub is_global: bool,
    pub cache_file: String,
    pub built_in_sources: Vec<PlaylistSource>,
    pub include_custom_sources: bool,
    pub max_workers: usize,
    pub start_paused: bool,
    pub default_priority: String,
}

impl RepoConfig {
    pub fn local_pc() -> Self {
        Self {
            is_global: false,
            cache_file: FILE_NAME.to_string(),
            built_in_sources: PlaylistSource::built_in(),
            include_custom_sources: true,
            max_workers: PC_LOCAL_WORKERS,
            start_paused: false,
            default_priority: guide::BANGLA.to_string(),
        }
    }

    pub fn global_pc() -> Self {
        Self {
            is_global: true,
            cache_file: GLOBAL_FILE_NAME.to_string(),
            built_in_sources: PlaylistSource::global(),
            include_custom_sources: false,
            max_workers: PC_GLOBAL_WORKERS,
            start_paused: true,
            default_priority: guide::ALL.to_string(),
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct VisibleChannel {
    pub name: String,
    pub url: String,
    pub group: String,
    pub logo: Option<String>,
    pub country: String,
    pub title: String,
    pub key: String,
    pub topic: String,
    pub bangla: bool,
    pub favorite: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct RegionFacet {
    pub id: String,
    pub label: String,
    pub count: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct CountryFacet {
    pub code: String,
    pub label: String,
    pub count: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct GlobalFacets {
    pub category_counts: HashMap<String, usize>,
    pub regions: Vec<RegionFacet>,
    pub countries: Vec<CountryFacet>,
}

#[derive(Debug, Clone, Serialize)]
pub struct RepoStatus {
    pub is_global: bool,
    pub scanning: bool,
    pub loading_playlists: bool,
    pub offline: bool,
    pub paused: bool,
    pub progress: usize,
    pub total_catalog: usize,
    pub verified_count: usize,
    pub active_workers: usize,
    pub max_workers: usize,
    pub last_checked_name: String,
    pub last_checked_ok: Option<bool>,
    pub log_line: String,
    pub favorites_empty: bool,
    pub removals_suspended: bool,
}

struct RepoInner {
    data_dir: PathBuf,
    config: RepoConfig,
    cache: ChannelCache,
    favorites: Arc<Mutex<Favorites>>,
    custom_sources: CustomSources,
    policy: VerificationPolicy,

    catalog_order: Vec<String>,
    catalog: HashMap<String, Channel>,
    records: HashMap<String, Record>,
    current_playlist_urls: HashSet<String>,
    checked_this_run: HashSet<String>,
    busy: HashSet<String>,
    pending_urls: HashSet<String>,
    scheduled_retries: HashSet<String>,
    transient_retried: HashSet<String>,
    pending: VecDeque<Channel>,
    source_channel_counts: HashMap<String, usize>,

    fetch_generation: u64,
    local_loaded: bool,
    loading_playlists: bool,
    paused: bool,
    playback_active: bool,
    offline: bool,
    dirty: bool,
    dirty_updates: usize,
    last_playlist_fetch_at: i64,
    last_save_at: i64,
    priority: String,
    publish_scheduled: bool,
    last_checked_name: String,
    last_checked_ok: Option<bool>,
}

impl RepoInner {
    fn new(data_dir: PathBuf, config: RepoConfig, favorites: Arc<Mutex<Favorites>>) -> Self {
        let _ = fs::create_dir_all(&data_dir);
        let cache = ChannelCache::with_filename(&data_dir, &config.cache_file);
        let custom_sources = CustomSources::load(&data_dir);

        let mut catalog_order = Vec::new();
        let mut catalog = HashMap::new();
        let mut records = HashMap::new();

        // Instant synchronous load of all persisted channels (stale-while-revalidate).
        for rec in cache.load() {
            let ch = rec.to_channel();
            let url = rec.url.clone();
            catalog_order.push(url.clone());
            catalog.insert(url.clone(), ch);
            records.insert(url, rec);
        }

        let start_paused = config.start_paused;
        let default_priority = config.default_priority.clone();

        Self {
            data_dir,
            config,
            cache,
            favorites,
            custom_sources,
            policy: VerificationPolicy::new(),
            catalog_order,
            catalog,
            records,
            current_playlist_urls: HashSet::new(),
            checked_this_run: HashSet::new(),
            busy: HashSet::new(),
            pending_urls: HashSet::new(),
            scheduled_retries: HashSet::new(),
            transient_retried: HashSet::new(),
            pending: VecDeque::new(),
            source_channel_counts: HashMap::new(),
            fetch_generation: 0,
            local_loaded: false,
            loading_playlists: false,
            paused: start_paused,
            playback_active: false,
            offline: false,
            dirty: false,
            dirty_updates: 0,
            last_playlist_fetch_at: 0,
            last_save_at: 0,
            priority: default_priority,
            publish_scheduled: false,
            last_checked_name: String::new(),
            last_checked_ok: None,
        }
    }

    fn build_log_line(&self) -> String {
        let verified = self.count_verified();
        let total = self.catalog.len();
        let checked = self.checked_this_run.len();
        let prefix = if self.config.is_global { "বিশ্ব" } else { "স্থানীয়" };

        if self.offline {
            return format!(
                "ইন্টারনেট নেই · ক্যাশ থেকে {}টি {} চ্যানেল দেখানো হচ্ছে",
                guide::digits(verified),
                prefix
            );
        }
        if self.policy.is_removals_suspended() {
            return format!(
                "নেটওয়ার্ক সমস্যা — চ্যানেল সরানো স্থগিত · সচল {}টি",
                guide::digits(verified)
            );
        }
        if self.playback_active {
            return format!(
                "প্লেব্যাক চলছে — ব্যাকগ্রাউন্ড যাচাই সাময়িক বিরতিতে · সচল {}টি",
                guide::digits(verified)
            );
        }
        if self.loading_playlists && total == 0 {
            return if self.config.is_global {
                "বিশ্ব তালিকা (iptv-org) ডাউনলোড হচ্ছে…".to_string()
            } else {
                "চ্যানেল তালিকা লোড হচ্ছে…".to_string()
            };
        }
        if self.scanning() {
            let tail = if !self.last_checked_name.is_empty() {
                let mark = match self.last_checked_ok {
                    Some(true) => "✓",
                    Some(false) => "×",
                    None => "…",
                };
                format!(" · {} {}", mark, self.last_checked_name)
            } else {
                String::new()
            };
            let denom = total.max(checked);
            return format!(
                "যাচাই চলছে ({}x) · {}/{} · সচল {}টি{}",
                guide::digits(self.config.max_workers),
                guide::digits(checked),
                guide::digits(denom),
                guide::digits(verified),
                tail
            );
        }
        format!(
            "{} যাচাই সম্পন্ন · সচল {}টি (মোট {}টি)",
            prefix,
            guide::digits(verified),
            guide::digits(total)
        )
    }

    fn active(&self, url: &str) -> bool {
        self.records.get(url).map(|r| r.is_verified()).unwrap_or(false)
    }

    fn count_verified(&self) -> usize {
        self.records.values().filter(|r| r.is_verified()).count()
    }

    fn scanning(&self) -> bool {
        !self.offline
            && !self.playback_active
            && !self.paused
            && (self.loading_playlists || !self.pending.is_empty() || !self.busy.is_empty())
    }

    fn should_refresh_playlists(&self, now: i64) -> bool {
        if self.last_playlist_fetch_at == 0 {
            return true;
        }
        let elapsed = now - self.last_playlist_fetch_at;
        elapsed < 0 || elapsed >= PLAYLIST_REFRESH_INTERVAL_MS
    }

    fn mark_dirty(&mut self) {
        self.dirty = true;
        self.dirty_updates += 1;
    }

    fn merge_channels(
        &mut self,
        incoming: Vec<Channel>,
        from_active_playlist: bool,
        force_recheck: bool,
    ) {
        for c in incoming {
            if c.url.is_empty() {
                continue;
            }
            if from_active_playlist {
                self.current_playlist_urls.insert(c.url.clone());
            }
            if let Some(existing) = self.catalog.get(&c.url) {
                if let Some(merged) = existing.merge_metadata(&c) {
                    if let Some(rec) = self.records.get_mut(&c.url) {
                        if rec.update_metadata(&merged) {
                            self.dirty = true;
                            self.dirty_updates += 1;
                        }
                    }
                    self.catalog.insert(c.url.clone(), merged);
                }
            } else {
                self.catalog_order.push(c.url.clone());
                self.catalog.insert(c.url.clone(), c);
            }
        }
        self.enqueue_eligible(force_recheck, now_ms());
    }

    fn enqueue_eligible(&mut self, force_recheck: bool, now: i64) {
        let mut priority_front = Vec::new();
        let mut normal_active = Vec::new();
        let mut unavailable_retries = Vec::new();

        for url in &self.catalog_order {
            if self.busy.contains(url) || self.pending_urls.contains(url) {
                continue;
            }
            let Some(ch) = self.catalog.get(url) else { continue };
            let rec = self.records.get(url);

            let eligible = if force_recheck {
                if self.checked_this_run.contains(url) {
                    false
                } else if let Some(r) = rec {
                    !(r.last_checked_at > 0
                        && now >= r.last_checked_at
                        && (now - r.last_checked_at) < MANUAL_RECHECK_COOLDOWN_MS
                        && r.consecutive_failures == 0)
                } else {
                    true
                }
            } else if let Some(r) = rec {
                self.policy.needs_background_check(Some(r), now)
            } else {
                !self.checked_this_run.contains(url)
            };

            if !eligible {
                continue;
            }

            if rec.map(|r| r.is_unavailable()).unwrap_or(false) {
                unavailable_retries.push(ch.clone());
            } else if ch.matches_for_mode(&self.priority, self.config.is_global) {
                priority_front.push(ch.clone());
            } else {
                normal_active.push(ch.clone());
            }
        }

        for ch in priority_front.into_iter().rev() {
            self.pending_urls.insert(ch.url.clone());
            self.pending.push_front(ch);
        }
        for ch in normal_active {
            self.pending_urls.insert(ch.url.clone());
            self.pending.push_back(ch);
        }
        for ch in unavailable_retries {
            self.pending_urls.insert(ch.url.clone());
            self.pending.push_back(ch);
        }
    }

    fn prioritize(&mut self, tab: &str) {
        self.priority = if tab == guide::ALL {
            self.config.default_priority.clone()
        } else {
            tab.to_string()
        };
        if self.pending.is_empty() {
            return;
        }
        let mut first = Vec::new();
        let mut rest = VecDeque::with_capacity(self.pending.len());
        while let Some(c) = self.pending.pop_front() {
            let is_unavail = self.records.get(&c.url).map(|r| r.is_unavailable()).unwrap_or(false);
            if c.matches_for_mode(&self.priority, self.config.is_global) && !is_unavail {
                first.push(c);
            } else {
                rest.push_back(c);
            }
        }
        for c in first.into_iter().rev() {
            rest.push_front(c);
        }
        self.pending = rest;
    }

    fn visible_filtered(
        &self,
        tab: &str,
        raw_query: &str,
        recovery: bool,
        region_filter: &str,
        country_filter: &str,
    ) -> Vec<VisibleChannel> {
        let query = guide::search_key(raw_query);
        let effective_tab = if query.is_empty() { tab } else { guide::ALL };
        let region_f = region_filter.trim();
        let country_f = country_filter.trim().to_uppercase();
        let favs = self.favorites.lock().unwrap();

        let mut row_order: Vec<String> = Vec::new();
        let mut rows: HashMap<String, &Channel> = HashMap::new();

        for url in &self.catalog_order {
            let Some(c) = self.catalog.get(url) else { continue };
            if recovery == self.active(&c.url) {
                continue;
            }
            if !country_f.is_empty() {
                if c.country != country_f {
                    continue;
                }
            } else if !region_f.is_empty() && c.region != region_f {
                continue;
            }
            let tab_ok = if effective_tab == guide::FAV {
                favs.is_favorite(&c.url)
            } else {
                c.matches_for_mode(effective_tab, self.config.is_global)
            };
            if !tab_ok {
                continue;
            }
            if !query.is_empty() && !c.search.contains(&query) {
                continue;
            }

            let dedupe_key = if recovery || effective_tab == guide::FAV {
                c.url.clone()
            } else {
                c.key.clone()
            };

            if let Some(&existing) = rows.get(&dedupe_key) {
                if self.prefer_candidate(c, existing, &favs) {
                    rows.insert(dedupe_key, c);
                }
            } else {
                row_order.push(dedupe_key.clone());
                rows.insert(dedupe_key, c);
            }
        }

        let mut out: Vec<VisibleChannel> = row_order
            .into_iter()
            .filter_map(|k| rows.get(&k).copied())
            .map(|c| VisibleChannel {
                name: c.name.clone(),
                url: c.url.clone(),
                group: c.group.clone(),
                logo: c.logo.clone(),
                country: c.country.clone(),
                title: c.title.clone(),
                key: c.key.clone(),
                topic: c.topic.clone(),
                bangla: c.bangla,
                favorite: favs.is_favorite(&c.url),
            })
            .collect();

        if !self.config.is_global {
            out.sort_by(|a, b| b.bangla.cmp(&a.bangla));
        }
        out
    }

    fn global_facets(
        &self,
        region_filter: &str,
        country_filter: &str,
        raw_query: &str,
        recovery: bool,
    ) -> GlobalFacets {
        let query = guide::search_key(raw_query);
        let region_f = region_filter.trim();
        let country_f = country_filter.trim().to_uppercase();
        let favs = self.favorites.lock().unwrap();

        let mut seen_keys: HashSet<String> = HashSet::new();
        let mut region_counts: HashMap<&str, usize> = HashMap::new();
        let mut country_counts: HashMap<String, usize> = HashMap::new();
        let mut category_counts: HashMap<String, usize> = HashMap::new();
        let mut total_matching_query = 0usize;

        for url in &self.catalog_order {
            let Some(c) = self.catalog.get(url) else { continue };
            if recovery == self.active(&c.url) {
                continue;
            }
            if !query.is_empty() && !c.search.contains(&query) {
                continue;
            }
            let dk = if recovery { c.url.clone() } else { c.key.clone() };
            if !seen_keys.insert(dk) {
                continue;
            }

            total_matching_query += 1;
            if !c.region.is_empty() {
                *region_counts.entry(guide::region_for_country(&c.country)).or_insert(0) += 1;
            }
            if !c.country.is_empty() && (region_f.is_empty() || c.region == region_f) {
                *country_counts.entry(c.country.clone()).or_insert(0) += 1;
            }

            let geo_ok = if !country_f.is_empty() {
                c.country == country_f
            } else if !region_f.is_empty() {
                c.region == region_f
            } else {
                true
            };
            if geo_ok {
                *category_counts.entry(guide::ALL.to_string()).or_insert(0) += 1;
                if favs.is_favorite(&c.url) {
                    *category_counts.entry(guide::FAV.to_string()).or_insert(0) += 1;
                }
                for tp in &c.global_topics {
                    *category_counts.entry(tp.clone()).or_insert(0) += 1;
                }
            }
        }

        let regions: Vec<RegionFacet> = guide::GLOBAL_REGIONS
            .iter()
            .map(|&(id, label)| RegionFacet {
                id: id.to_string(),
                label: label.to_string(),
                count: if id.is_empty() {
                    total_matching_query
                } else {
                    *region_counts.get(id).unwrap_or(&0)
                },
            })
            .collect();

        let mut countries: Vec<CountryFacet> = country_counts
            .into_iter()
            .map(|(code, count)| CountryFacet {
                label: guide::country_display_label(&code),
                code,
                count,
            })
            .collect();
        countries.sort_by(|a, b| b.count.cmp(&a.count).then_with(|| a.code.cmp(&b.code)));

        GlobalFacets {
            category_counts,
            regions,
            countries,
        }
    }

    fn prefer_candidate(&self, candidate: &Channel, existing: &Channel, favs: &Favorites) -> bool {
        let cand_fails = self.records.get(&candidate.url).map(|r| r.consecutive_failures).unwrap_or(0);
        let exist_fails = self.records.get(&existing.url).map(|r| r.consecutive_failures).unwrap_or(0);
        if cand_fails == 0 && exist_fails > 0 {
            return true;
        }
        if exist_fails == 0 && cand_fails > 0 {
            return false;
        }
        favs.is_favorite(&candidate.url) && !favs.is_favorite(&existing.url)
    }

    fn backups(&self, selected_url: &str, selected_key: &str) -> Vec<VisibleChannel> {
        let favs = self.favorites.lock().unwrap();
        let mut candidates: Vec<&Channel> = self
            .catalog_order
            .iter()
            .filter_map(|u| self.catalog.get(u))
            .filter(|c| c.url != selected_url && c.key == selected_key && self.active(&c.url))
            .collect();

        candidates.sort_by(|a, b| {
            let ra = self.records.get(&a.url);
            let rb = self.records.get(&b.url);
            let fa = ra.map(|r| r.consecutive_failures).unwrap_or(0);
            let fb = rb.map(|r| r.consecutive_failures).unwrap_or(0);
            fa.cmp(&fb).then_with(|| {
                let ta = ra.map(|r| r.last_verified_at).unwrap_or(0);
                let tb = rb.map(|r| r.last_verified_at).unwrap_or(0);
                tb.cmp(&ta)
            })
        });

        candidates
            .into_iter()
            .map(|c| VisibleChannel {
                name: c.name.clone(),
                url: c.url.clone(),
                group: c.group.clone(),
                logo: c.logo.clone(),
                country: c.country.clone(),
                title: c.title.clone(),
                key: c.key.clone(),
                topic: c.topic.clone(),
                bangla: c.bangla,
                favorite: favs.is_favorite(&c.url),
            })
            .collect()
    }

    fn migrate_favorite_if_replaced(&mut self, broken: &Channel) {
        let is_fav = self.favorites.lock().unwrap().is_favorite(&broken.url);
        if !is_fav {
            return;
        }
        if let Some(replacement) = self.find_best_verified_by_key(&broken.key, &broken.url) {
            self.favorites.lock().unwrap().replace_url(&broken.url, &replacement);
        }
    }

    fn heal_favorites_for_verified_channel(&mut self, working: &Channel) {
        let favs_list = self.favorites.lock().unwrap().list();
        for fav in favs_list {
            if fav.url == working.url || fav.key != working.key {
                continue;
            }
            if self.records.get(&fav.url).map(|r| r.is_unavailable()).unwrap_or(false) {
                self.favorites.lock().unwrap().replace_url(&fav.url, working);
                break;
            }
        }
    }

    fn find_best_verified_by_key(&self, key: &str, exclude_url: &str) -> Option<Channel> {
        let mut best: Option<(&Channel, &Record)> = None;
        for url in &self.catalog_order {
            let Some(c) = self.catalog.get(url) else { continue };
            if c.url == exclude_url || c.key != key {
                continue;
            }
            let Some(r) = self.records.get(url) else { continue };
            if !r.is_verified() {
                continue;
            }
            let replace = match best {
                None => true,
                Some((_, br)) => {
                    r.consecutive_failures < br.consecutive_failures
                        || (r.consecutive_failures == br.consecutive_failures
                            && r.last_verified_at > br.last_verified_at)
                }
            };
            if replace {
                best = Some((c, r));
            }
        }
        best.map(|(c, _)| c.clone())
    }

    fn record_success_for(&mut self, channel: &Channel, now: i64) -> bool {
        let (was_verified, was_unavailable) = self
            .records
            .get(&channel.url)
            .map(|r| (r.is_verified(), r.is_unavailable()))
            .unwrap_or((false, false));

        let mut rec = self
            .records
            .remove(&channel.url)
            .unwrap_or_else(|| Record::from_channel(channel, STATE_VERIFIED, now));
        rec.update_metadata(channel);
        self.policy
            .on_success(Some(&mut rec), was_verified, was_unavailable, &channel.url, now);
        self.records.insert(channel.url.clone(), rec);
        self.mark_dirty();
        !was_verified
    }

    fn prepare_snapshot(&mut self, force: bool) -> Option<(ChannelCache, String)> {
        if !self.dirty {
            return None;
        }
        let now = now_ms();
        if !force
            && self.dirty_updates < SAVE_BATCH_SIZE
            && (now - self.last_save_at) < SAVE_THROTTLE_MS
        {
            return None;
        }

        if self.local_loaded && !self.loading_playlists {
            let favs = self.favorites.lock().unwrap();
            let to_prune: Vec<String> = self
                .records
                .iter()
                .filter(|(url, r)| {
                    let in_pl = self.current_playlist_urls.contains(*url);
                    let is_fav = favs.is_favorite(url);
                    self.policy.should_prune_unavailable(r, in_pl, is_fav, now)
                })
                .map(|(u, _)| u.clone())
                .collect();
            drop(favs);
            for url in to_prune {
                self.records.remove(&url);
                self.catalog.remove(&url);
                self.catalog_order.retain(|u| u != &url);
            }
        }

        let mut ordered: Vec<&Record> = Vec::with_capacity(self.records.len());
        let mut seen = HashSet::with_capacity(self.records.len());
        for url in &self.catalog_order {
            if let Some(r) = self.records.get(url) {
                ordered.push(r);
                seen.insert(url.as_str());
            }
        }
        for r in self.records.values() {
            if !seen.contains(r.url.as_str()) {
                ordered.push(r);
            }
        }

        let snapshot = ChannelCache::serialize(ordered);
        self.dirty = false;
        self.dirty_updates = 0;
        self.last_save_at = now;
        Some((self.cache.clone(), snapshot))
    }
}

pub type UpdateCallback = Arc<dyn Fn() + Send + Sync>;
pub type HeaderSink = Arc<dyn Fn(&str, StreamHeaders) + Send + Sync>;

pub struct ChannelRepository {
    inner: Arc<Mutex<RepoInner>>,
    client: Client,
    wake_workers: Arc<Notify>,
    on_update: Mutex<Option<UpdateCallback>>,
    header_sink: Mutex<Option<HeaderSink>>,
    max_workers: usize,
}

impl ChannelRepository {
    pub fn new(data_dir: PathBuf) -> Arc<Self> {
        let favs = Arc::new(Mutex::new(Favorites::load(&data_dir)));
        Self::with_config(data_dir, RepoConfig::local_pc(), favs)
    }

    pub fn with_config(
        data_dir: PathBuf,
        config: RepoConfig,
        favorites: Arc<Mutex<Favorites>>,
    ) -> Arc<Self> {
        let max_workers = config.max_workers.max(1);
        Arc::new(Self {
            inner: Arc::new(Mutex::new(RepoInner::new(data_dir, config, favorites))),
            client: probe::build_client(),
            wake_workers: Arc::new(Notify::new()),
            on_update: Mutex::new(None),
            header_sink: Mutex::new(None),
            max_workers,
        })
    }

    pub fn set_on_update(&self, cb: UpdateCallback) {
        if let Ok(mut guard) = self.on_update.lock() {
            *guard = Some(cb);
        }
    }

    pub fn set_header_sink(&self, sink: HeaderSink) {
        let initial_headers: Vec<(String, StreamHeaders)> = {
            let st = self.inner.lock().unwrap();
            st.catalog
                .values()
                .filter(|c| c.user_agent.is_some() || c.referer.is_some())
                .map(|c| {
                    (
                        c.url.clone(),
                        StreamHeaders {
                            user_agent: c.user_agent.clone(),
                            referer: c.referer.clone(),
                        },
                    )
                })
                .collect()
        };
        for (url, hdrs) in initial_headers {
            sink(&url, hdrs);
        }
        if let Ok(mut guard) = self.header_sink.lock() {
            *guard = Some(sink);
        }
    }

    fn emit_headers_for(&self, channels: &[Channel]) {
        let sink = self.header_sink.lock().ok().and_then(|g| g.clone());
        let Some(sink) = sink else { return };
        for ch in channels {
            if ch.user_agent.is_some() || ch.referer.is_some() {
                sink(
                    &ch.url,
                    StreamHeaders {
                        user_agent: ch.user_agent.clone(),
                        referer: ch.referer.clone(),
                    },
                );
            }
        }
    }

    /// Starts the parallel worker pool and maintenance timer.
    /// If `config.start_paused == false`, also triggers initial playlist load immediately.
    pub fn start_background(self: &Arc<Self>, handle: &tokio::runtime::Handle) {
        for _ in 0..self.max_workers {
            let repo = Arc::clone(self);
            handle.spawn(async move {
                repo.worker_loop().await;
            });
        }

        let repo_tick = Arc::clone(self);
        let rt_tick = handle.clone();
        handle.spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_secs(10));
            interval.tick().await;
            loop {
                interval.tick().await;
                repo_tick.maintenance_tick(&rt_tick);
            }
        });

        let start_paused = self.inner.lock().unwrap().paused;
        if !start_paused {
            self.trigger_refresh(handle, false);
        }
    }

    /// Pauses or resumes this repository (used when switching between Local and Global views).
    pub fn set_paused(self: &Arc<Self>, handle: &tokio::runtime::Handle, paused: bool) {
        let (should_refresh, snapshot_opt) = {
            let mut st = self.inner.lock().unwrap();
            st.paused = paused;
            if paused {
                (false, st.prepare_snapshot(true))
            } else {
                let now = now_ms();
                let need_fetch = !st.local_loaded
                    || (!st.offline && !st.playback_active && st.should_refresh_playlists(now));
                if !need_fetch && !st.offline && !st.playback_active {
                    st.enqueue_eligible(false, now);
                }
                (need_fetch, None)
            }
        };

        if let Some((cache, snapshot)) = snapshot_opt {
            handle.spawn_blocking(move || {
                cache.write_snapshot(&snapshot);
            });
        }

        if !paused {
            if should_refresh {
                self.trigger_refresh(handle, false);
            } else {
                self.wake_workers.notify_waiters();
            }
        }
    }

    pub fn manual_refresh(self: &Arc<Self>, handle: &tokio::runtime::Handle) {
        self.trigger_refresh(handle, true);
    }

    pub fn trigger_refresh(self: &Arc<Self>, handle: &tokio::runtime::Handle, manual: bool) {
        let (run, data_dir, sources, fav_channels, need_local, need_remote) = {
            let mut st = self.inner.lock().unwrap();
            st.fetch_generation += 1;
            let run = st.fetch_generation;
            st.loading_playlists = true;
            if manual {
                st.checked_this_run.clear();
                st.transient_retried.clear();
            }
            let mut sources = st.config.built_in_sources.clone();
            if st.config.include_custom_sources {
                sources.extend(st.custom_sources.as_sources());
            }
            let favs = if st.config.include_custom_sources {
                st.favorites.lock().unwrap().list()
            } else {
                Vec::new()
            };
            let need_local = !st.local_loaded || manual;
            let need_remote = !st.offline
                && !st.playback_active
                && (manual || st.should_refresh_playlists(now_ms()));
            (run, st.data_dir.clone(), sources, favs, need_local, need_remote)
        };

        let repo = Arc::clone(self);
        let rt = handle.clone();
        handle.spawn(async move {
            if need_local {
                let mut local = Vec::new();
                let mut counts = HashMap::new();
                for s in &sources {
                    let cache_path = data_dir.join(&s.cache_file);
                    if let Ok(raw) = fs::read_to_string(&cache_path) {
                        let parsed = m3u::parse(&raw);
                        if !parsed.is_empty() {
                            counts.insert(s.cache_file.clone(), parsed.len());
                            local.extend(parsed);
                        }
                    }
                    if let Some(bundled) = s.bundled_content {
                        let parsed = m3u::parse(bundled);
                        if !counts.contains_key(&s.cache_file) && !parsed.is_empty() {
                            counts.insert(s.cache_file.clone(), parsed.len());
                        }
                        local.extend(parsed);
                    }
                }
                local.extend(fav_channels);
                repo.emit_headers_for(&local);

                let applied = {
                    let mut st = repo.inner.lock().unwrap();
                    if st.fetch_generation != run {
                        false
                    } else {
                        st.source_channel_counts.extend(counts);
                        st.local_loaded = true;
                        st.merge_channels(local, true, manual);
                        true
                    }
                };
                if !applied {
                    return;
                }
                repo.wake_workers.notify_waiters();
                repo.schedule_publish(&rt);
            }

            let mut fetched_any_remote = false;
            let mut attempted_remote = 0usize;
            if need_remote {
                for s in &sources {
                    let abort = {
                        let st = repo.inner.lock().unwrap();
                        st.fetch_generation != run || st.offline || st.playback_active || st.paused
                    };
                    if abort {
                        break;
                    }
                    let Some(ref url) = s.url else { continue };
                    attempted_remote += 1;
                    if let Some(raw) = fetch_playlist(&repo.client, url).await {
                        let fresh = m3u::parse(&raw);
                        if fresh.is_empty() {
                            continue;
                        }
                        fetched_any_remote = true;
                        let prev_count = cached_source_count(&data_dir, s);
                        let suspiciously_truncated =
                            prev_count >= 20 && fresh.len() < prev_count / 5;
                        if !suspiciously_truncated {
                            crate::cache::write_atomic(&data_dir.join(&s.cache_file), &raw);
                        }
                        let fresh_len = fresh.len();
                        repo.emit_headers_for(&fresh);
                        let applied = {
                            let mut st = repo.inner.lock().unwrap();
                            if st.fetch_generation != run {
                                false
                            } else {
                                if !suspiciously_truncated {
                                    st.source_channel_counts
                                        .insert(s.cache_file.clone(), fresh_len);
                                }
                                st.merge_channels(fresh, true, manual);
                                true
                            }
                        };
                        if !applied {
                            return;
                        }
                        repo.wake_workers.notify_waiters();
                        repo.schedule_publish(&rt);
                    }
                }
            }

            let all_remote_failed = need_remote && attempted_remote > 0 && !fetched_any_remote;
            let should_check_connectivity = {
                let mut st = repo.inner.lock().unwrap();
                if st.fetch_generation != run {
                    return;
                }
                st.loading_playlists = false;
                if fetched_any_remote {
                    if st.offline {
                        st.offline = false;
                        st.policy.reset_session_health();
                    }
                    st.last_playlist_fetch_at = now_ms();
                    st.enqueue_eligible(manual, now_ms());
                    false
                } else if all_remote_failed {
                    true
                } else {
                    st.enqueue_eligible(manual, now_ms());
                    false
                }
            };

            if should_check_connectivity {
                let online = check_connectivity(&repo.client).await;
                let mut st = repo.inner.lock().unwrap();
                if !online && !st.offline {
                    st.offline = true;
                    st.policy.reset_session_health();
                }
                st.enqueue_eligible(manual, now_ms());
            }

            repo.wake_workers.notify_waiters();
            repo.schedule_publish(&rt);
        });
    }

    fn maintenance_tick(self: &Arc<Self>, handle: &tokio::runtime::Handle) {
        let (paused, was_offline, need_refresh, playback_active) = {
            let mut st = self.inner.lock().unwrap();
            if st.paused {
                return;
            }
            let now = now_ms();
            if !st.offline && !st.playback_active {
                st.enqueue_eligible(false, now);
            }
            (
                st.paused,
                st.offline,
                !st.loading_playlists && st.should_refresh_playlists(now),
                st.playback_active,
            )
        };

        if paused {
            return;
        }

        if was_offline {
            let repo = Arc::clone(self);
            let rt = handle.clone();
            handle.spawn(async move {
                if check_connectivity(&repo.client).await {
                    {
                        let mut st = repo.inner.lock().unwrap();
                        if st.offline {
                            st.offline = false;
                            st.policy.reset_session_health();
                            st.enqueue_eligible(false, now_ms());
                        }
                    }
                    repo.wake_workers.notify_waiters();
                    repo.trigger_refresh(&rt, false);
                    repo.schedule_publish(&rt);
                }
            });
            return;
        }

        if !playback_active && need_refresh {
            self.trigger_refresh(handle, false);
        } else {
            self.wake_workers.notify_waiters();
        }
    }

    async fn worker_loop(self: Arc<Self>) {
        let handle = tokio::runtime::Handle::current();
        loop {
            let next = {
                let mut st = self.inner.lock().unwrap();
                if st.offline || st.playback_active || st.paused {
                    None
                } else {
                    let mut picked = None;
                    while let Some(c) = st.pending.pop_front() {
                        st.pending_urls.remove(&c.url);
                        if st.catalog.contains_key(&c.url) && !st.busy.contains(&c.url) {
                            st.busy.insert(c.url.clone());
                            picked = Some(c);
                            break;
                        }
                    }
                    picked
                }
            };

            let Some(channel) = next else {
                self.wake_workers.notified().await;
                continue;
            };

            let req_headers = StreamHeaders {
                user_agent: channel.user_agent.clone(),
                referer: channel.referer.clone(),
            };
            let (result, rescued_headers) =
                probe::probe_with_headers(&self.client, &channel.url, &req_headers).await;
            self.handle_probe_result(&handle, channel, result, rescued_headers).await;
        }
    }

    async fn handle_probe_result(
        self: &Arc<Self>,
        handle: &tokio::runtime::Handle,
        mut channel: Channel,
        result: ProbeResult,
        rescued_headers: Option<StreamHeaders>,
    ) {
        if let Some(ref rh) = rescued_headers {
            channel.user_agent = rh.user_agent.clone();
            channel.referer = rh.referer.clone();
            self.emit_headers_for(std::slice::from_ref(&channel));
        }

        let mut retry_delay: Option<i64> = None;
        let mut check_net_needed = false;

        let snapshot_to_write = {
            let mut st = self.inner.lock().unwrap();
            st.busy.remove(&channel.url);
            let now = now_ms();
            st.checked_this_run.insert(channel.url.clone());
            st.last_checked_name = channel.title.clone();
            st.last_checked_ok = Some(result == ProbeResult::Ok);

            if result == ProbeResult::Ok {
                if rescued_headers.is_some() {
                    st.catalog.insert(channel.url.clone(), channel.clone());
                }
                if st.offline {
                    st.offline = false;
                    st.policy.reset_session_health();
                }
                let became_verified = st.record_success_for(&channel, now);
                if became_verified {
                    st.heal_favorites_for_verified_channel(&channel);
                }
            } else {
                let online = !st.offline;
                let total_verified = st.count_verified();
                let mut rec_opt = st.records.remove(&channel.url);
                let decision = st.policy.on_probe_failure(
                    rec_opt.as_mut(),
                    result,
                    online,
                    total_verified,
                    now,
                );
                let is_verified_now = rec_opt.as_ref().map(|r| r.is_verified()).unwrap_or(false);
                let had_record = rec_opt.is_some();
                if let Some(r) = rec_opt {
                    st.records.insert(channel.url.clone(), r);
                }

                match decision.action {
                    Action::IgnoredOffline => {
                        st.checked_this_run.remove(&channel.url);
                        if !st.pending_urls.contains(&channel.url) {
                            st.pending_urls.insert(channel.url.clone());
                            st.pending.push_front(channel.clone());
                        }
                    }
                    Action::UnverifiedFailed => {
                        // Never drop a working unverified channel because of a single transient
                        // burst timeout during high-concurrency scanning — retry once 20s later!
                        if result == ProbeResult::TransientFailure
                            && st.transient_retried.insert(channel.url.clone())
                        {
                            st.checked_this_run.remove(&channel.url);
                            retry_delay = Some(20_000);
                        }
                    }
                    Action::RetryLater | Action::SuspendedMassFailure => {
                        if had_record {
                            st.mark_dirty();
                            if is_verified_now && decision.retry_delay_ms > 0 {
                                retry_delay = Some(decision.retry_delay_ms);
                            }
                        }
                        if decision.action == Action::SuspendedMassFailure {
                            check_net_needed = true;
                        }
                    }
                    Action::MarkedUnavailable => {
                        st.mark_dirty();
                        st.migrate_favorite_if_replaced(&channel);
                    }
                    _ => {}
                }
            }

            let force_save = !st.scanning();
            st.prepare_snapshot(force_save)
        };

        if let Some((cache, snapshot)) = snapshot_to_write {
            handle.spawn_blocking(move || {
                cache.write_snapshot(&snapshot);
            });
        }

        if let Some(delay_ms) = retry_delay {
            self.schedule_delayed_retry(handle, channel, delay_ms);
        }

        if check_net_needed {
            let repo = Arc::clone(self);
            let rt = handle.clone();
            handle.spawn(async move {
                if !check_connectivity(&repo.client).await {
                    {
                        let mut st = repo.inner.lock().unwrap();
                        if !st.offline {
                            st.offline = true;
                            st.policy.reset_session_health();
                        }
                    }
                    repo.schedule_publish(&rt);
                }
            });
        }

        // Always trigger throttled UI/log update so checking progress and logs stream live.
        self.schedule_publish(handle);
    }

    fn schedule_delayed_retry(
        self: &Arc<Self>,
        handle: &tokio::runtime::Handle,
        channel: Channel,
        delay_ms: i64,
    ) {
        {
            let mut st = self.inner.lock().unwrap();
            if !st.scheduled_retries.insert(channel.url.clone()) {
                return;
            }
        }
        let repo = Arc::clone(self);
        handle.spawn(async move {
            tokio::time::sleep(Duration::from_millis(delay_ms.max(1000) as u64)).await;
            let wake = {
                let mut st = repo.inner.lock().unwrap();
                st.scheduled_retries.remove(&channel.url);
                if st.catalog.contains_key(&channel.url)
                    && !st.busy.contains(&channel.url)
                    && !st.pending_urls.contains(&channel.url)
                {
                    st.pending_urls.insert(channel.url.clone());
                    st.pending.push_front(channel);
                    true
                } else {
                    false
                }
            };
            if wake {
                repo.wake_workers.notify_waiters();
            }
        });
    }

    fn schedule_publish(self: &Arc<Self>, handle: &tokio::runtime::Handle) {
        {
            let mut st = self.inner.lock().unwrap();
            if st.publish_scheduled {
                return;
            }
            st.publish_scheduled = true;
        }
        let repo = Arc::clone(self);
        let rt = handle.clone();
        handle.spawn(async move {
            tokio::time::sleep(Duration::from_millis(450)).await;
            let snapshot_opt = {
                let mut st = repo.inner.lock().unwrap();
                st.publish_scheduled = false;
                if !st.scanning() {
                    st.prepare_snapshot(true)
                } else {
                    None
                }
            };
            if let Some((cache, snapshot)) = snapshot_opt {
                rt.spawn_blocking(move || {
                    cache.write_snapshot(&snapshot);
                });
            }
            let cb = repo.on_update.lock().ok().and_then(|g| g.clone());
            if let Some(cb) = cb {
                cb();
            }
        });
    }

    // ---------- Public synchronous API for UI commands ----------

    pub fn visible(&self, tab: &str, query: &str, recovery: bool) -> Vec<VisibleChannel> {
        let st = self.inner.lock().unwrap();
        st.visible_filtered(tab, query, recovery, "", "")
    }

    pub fn visible_filtered(
        &self,
        tab: &str,
        query: &str,
        recovery: bool,
        region: &str,
        country: &str,
    ) -> Vec<VisibleChannel> {
        let st = self.inner.lock().unwrap();
        st.visible_filtered(tab, query, recovery, region, country)
    }

    pub fn global_facets(
        &self,
        region: &str,
        country: &str,
        query: &str,
        recovery: bool,
    ) -> GlobalFacets {
        let st = self.inner.lock().unwrap();
        st.global_facets(region, country, query, recovery)
    }

    pub fn status(&self) -> RepoStatus {
        let st = self.inner.lock().unwrap();
        let fav_empty = st.favorites.lock().unwrap().is_empty();
        RepoStatus {
            is_global: st.config.is_global,
            scanning: st.scanning(),
            loading_playlists: st.loading_playlists,
            offline: st.offline,
            paused: st.paused,
            progress: st.checked_this_run.len(),
            total_catalog: st.catalog.len(),
            verified_count: st.count_verified(),
            active_workers: st.busy.len(),
            max_workers: st.config.max_workers,
            last_checked_name: st.last_checked_name.clone(),
            last_checked_ok: st.last_checked_ok,
            log_line: st.build_log_line(),
            favorites_empty: fav_empty,
            removals_suspended: st.policy.is_removals_suspended(),
        }
    }

    pub fn prioritize(&self, tab: &str) {
        let mut st = self.inner.lock().unwrap();
        st.prioritize(tab);
        drop(st);
        self.wake_workers.notify_waiters();
    }

    pub fn set_playback_active(&self, active: bool) {
        let snapshot_opt = {
            let mut st = self.inner.lock().unwrap();
            let changed = st.playback_active != active;
            st.playback_active = active;
            if active {
                st.prepare_snapshot(true)
            } else {
                if changed && !st.offline && !st.paused {
                    st.enqueue_eligible(false, now_ms());
                }
                None
            }
        };
        if let Some((cache, snapshot)) = snapshot_opt {
            cache.write_snapshot(&snapshot);
        }
        if !active {
            self.wake_workers.notify_waiters();
        }
    }

    pub fn on_playback_success(&self, url: &str) {
        let snapshot_opt = {
            let mut st = self.inner.lock().unwrap();
            let Some(channel) = st.catalog.get(url).cloned() else { return };
            let now = now_ms();
            let became_verified = st.record_success_for(&channel, now);
            if became_verified {
                st.heal_favorites_for_verified_channel(&channel);
            }
            st.prepare_snapshot(true)
        };
        if let Some((cache, snapshot)) = snapshot_opt {
            cache.write_snapshot(&snapshot);
        }
    }

    pub fn on_playback_failure(&self, url: &str) {
        let snapshot_opt = {
            let mut st = self.inner.lock().unwrap();
            let online = !st.offline;
            let now = now_ms();
            let mut rec_opt = st.records.remove(url);
            let updated = st.policy.on_playback_failure(rec_opt.as_mut(), online, now);
            if let Some(r) = rec_opt {
                st.records.insert(url.to_string(), r);
            }
            if updated {
                st.mark_dirty();
                st.prepare_snapshot(false)
            } else {
                None
            }
        };
        if let Some((cache, snapshot)) = snapshot_opt {
            cache.write_snapshot(&snapshot);
        }
    }

    pub fn on_playback_failure_with_retry(
        self: &Arc<Self>,
        handle: &tokio::runtime::Handle,
        url: &str,
    ) {
        self.on_playback_failure(url);
        let ch_opt = {
            let st = self.inner.lock().unwrap();
            st.catalog.get(url).cloned()
        };
        if let Some(ch) = ch_opt {
            // Schedule re-probe right after DEFINITE_RETRY_DELAY_MS so genuinely dead channels
            // that failed playback are confirmed and cleanly removed once playback stops.
            self.schedule_delayed_retry(handle, ch, DEFINITE_RETRY_DELAY_MS + 1000);
        }
    }

    pub fn backups(&self, url: &str, key: &str) -> Vec<VisibleChannel> {
        let st = self.inner.lock().unwrap();
        st.backups(url, key)
    }

    pub fn toggle_favorite(&self, url: &str) -> bool {
        let st = self.inner.lock().unwrap();
        let mut favs = st.favorites.lock().unwrap();
        if favs.is_favorite(url) {
            favs.remove(url);
            false
        } else if let Some(ch) = st.catalog.get(url) {
            favs.add(ch);
            true
        } else {
            false
        }
    }

    pub fn custom_sources(&self) -> Vec<CustomSourceEntry> {
        let st = self.inner.lock().unwrap();
        st.custom_sources.entries()
    }

    pub fn add_custom_source(
        self: &Arc<Self>,
        handle: &tokio::runtime::Handle,
        name: &str,
        url: &str,
    ) -> Result<(), &'static str> {
        let url_trimmed = url.trim();
        if url_trimmed.is_empty()
            || !(url_trimmed.starts_with("http://") || url_trimmed.starts_with("https://"))
        {
            return Err("সঠিক লিংক দিন (http বা https)");
        }
        {
            let mut st = self.inner.lock().unwrap();
            if st.custom_sources.exists(url_trimmed) {
                return Err("তালিকাটি আগে থেকেই আছে");
            }
            st.custom_sources.add(name, url_trimmed);
        }
        self.trigger_refresh(handle, true);
        Ok(())
    }

    pub fn remove_custom_source(
        self: &Arc<Self>,
        handle: &tokio::runtime::Handle,
        url: &str,
    ) -> bool {
        let removed_cache = {
            let mut st = self.inner.lock().unwrap();
            let cache_name = st.custom_sources.remove(url);
            if let Some(ref fname) = cache_name {
                let _ = fs::remove_file(st.data_dir.join(fname));
                st.source_channel_counts.remove(fname);
            }
            cache_name.is_some()
        };
        if removed_cache {
            self.trigger_refresh(handle, true);
        }
        removed_cache
    }

    pub fn flush_cache(&self) {
        let snapshot_opt = {
            let mut st = self.inner.lock().unwrap();
            st.prepare_snapshot(true)
        };
        if let Some((cache, snapshot)) = snapshot_opt {
            cache.write_snapshot(&snapshot);
        }
    }
}

fn cached_source_count(data_dir: &Path, s: &PlaylistSource) -> usize {
    if let Ok(raw) = fs::read_to_string(data_dir.join(&s.cache_file)) {
        let n = m3u::parse(&raw).len();
        if n > 0 {
            return n;
        }
    }
    if let Some(bundled) = s.bundled_content {
        return m3u::parse(bundled).len();
    }
    0
}

async fn fetch_playlist(client: &Client, url: &str) -> Option<String> {
    let resp = client
        .get(url)
        .timeout(Duration::from_secs(20))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let bytes = resp.bytes().await.ok()?;
    if bytes.len() > MAX_PLAYLIST_BYTES {
        return None;
    }
    Some(String::from_utf8_lossy(&bytes).into_owned())
}

async fn check_connectivity(client: &Client) -> bool {
    for url in [
        "https://iptv-org.github.io/iptv/countries/bd.m3u",
        "https://raw.githubusercontent.com/shahriar-ahmed-seam/IPTV-lite/main/playlist.m3u",
    ] {
        if let Ok(resp) = client
            .head(url)
            .timeout(Duration::from_secs(4))
            .send()
            .await
        {
            if resp.status().as_u16() < 500 {
                return true;
            }
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn cold_start_with_48h_expired_cache_shows_all_channels_immediately() {
        let dir = tempdir().unwrap();
        let cache = ChannelCache::new(dir.path());
        let old_ts = now_ms() - 48 * 60 * 60 * 1000;
        let recs: Vec<Record> = (1..=120)
            .map(|i| Record {
                url: format!("http://127.0.0.1:1/ch{}.m3u8", i),
                name: format!("Bangla Test {}", i),
                group: "Bangla".into(),
                logo: None,
                country: "BD".into(),
                user_agent: None,
                referer: None,
                state: STATE_VERIFIED,
                last_verified_at: old_ts,
                last_checked_at: old_ts,
                consecutive_failures: 0,
                first_failure_at: 0,
                last_failure_at: 0,
                next_retry_at: 0,
            })
            .collect();
        assert!(cache.write_snapshot(&ChannelCache::serialize(&recs)));

        let repo = ChannelRepository::new(dir.path().to_path_buf());
        let visible = repo.visible(guide::ALL, "", false);
        assert_eq!(120, visible.len());
    }

    #[test]
    fn global_and_local_caches_stay_independent_with_shared_favorites() {
        let dir = tempdir().unwrap();
        let favs = Arc::new(Mutex::new(Favorites::load(dir.path())));

        let local_cache = ChannelCache::with_filename(dir.path(), FILE_NAME);
        let global_cache = ChannelCache::with_filename(dir.path(), GLOBAL_FILE_NAME);
        let ts = now_ms() - 86_400_000;

        assert!(local_cache.write_snapshot(&ChannelCache::serialize(&[Record {
            url: "http://local/somoy.m3u8".into(),
            name: "Somoy TV".into(),
            group: "Bangla".into(),
            logo: None,
            country: "BD".into(),
            user_agent: None,
            referer: None,
            state: STATE_VERIFIED,
            last_verified_at: ts,
            last_checked_at: ts,
            consecutive_failures: 0,
            first_failure_at: 0,
            last_failure_at: 0,
            next_retry_at: 0,
        }])));
        assert!(global_cache.write_snapshot(&ChannelCache::serialize(&[Record {
            url: "http://global/bbc.m3u8".into(),
            name: "BBC News".into(),
            group: "News".into(),
            logo: None,
            country: "UK".into(),
            user_agent: None,
            referer: None,
            state: STATE_VERIFIED,
            last_verified_at: ts,
            last_checked_at: ts,
            consecutive_failures: 0,
            first_failure_at: 0,
            last_failure_at: 0,
            next_retry_at: 0,
        }])));

        let local_repo = ChannelRepository::with_config(
            dir.path().to_path_buf(),
            RepoConfig::local_pc(),
            Arc::clone(&favs),
        );
        let global_repo = ChannelRepository::with_config(
            dir.path().to_path_buf(),
            RepoConfig::global_pc(),
            Arc::clone(&favs),
        );

        assert_eq!(1, local_repo.visible(guide::ALL, "", false).len());
        assert_eq!(1, global_repo.visible(guide::ALL, "", false).len());
        assert_eq!("সময় টিভি", local_repo.visible(guide::ALL, "", false)[0].title);
        assert_eq!("BBC News", global_repo.visible(guide::ALL, "", false)[0].title);

        assert!(global_repo.toggle_favorite("http://global/bbc.m3u8"));
        assert!(global_repo.visible(guide::FAV, "", false).len() == 1);
    }

    #[test]
    fn set_paused_from_sync_non_tokio_thread_does_not_panic() {
        let dir = tempdir().unwrap();
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .build()
            .unwrap();
        let handle = rt.handle().clone();

        let repo = ChannelRepository::new(dir.path().to_path_buf());
        // Mark repo dirty so set_paused(true) triggers spawn_blocking snapshot write.
        {
            let mut st = repo.inner.lock().unwrap();
            let ch = Channel::new("Somoy TV", "http://127.0.0.1:1/somoy.m3u8", "News", None);
            st.merge_channels(vec![ch.clone()], true, false);
            st.record_success_for(&ch, now_ms());
        }

        // Call set_paused from a plain std::thread (identical to a sync Tauri command thread!)
        let repo_clone = Arc::clone(&repo);
        let handle_clone = handle.clone();
        std::thread::spawn(move || {
            repo_clone.set_paused(&handle_clone, true);
            repo_clone.set_paused(&handle_clone, false);
        })
        .join()
        .expect("set_paused panicked outside Tokio runtime context!");
    }

    #[test]
    fn global_facets_and_region_country_filtering_work_together() {
        let dir = tempdir().unwrap();
        let favs = Arc::new(Mutex::new(Favorites::load(dir.path())));
        let global_cache = ChannelCache::with_filename(dir.path(), GLOBAL_FILE_NAME);
        let ts = now_ms();
        let recs = vec![
            Record {
                url: "http://g/us_sports".into(),
                name: "ESPN Live".into(),
                group: "Sports".into(),
                logo: None,
                country: "US".into(),
                user_agent: None,
                referer: None,
                state: STATE_VERIFIED,
                last_verified_at: ts,
                last_checked_at: ts,
                consecutive_failures: 0,
                first_failure_at: 0,
                last_failure_at: 0,
                next_retry_at: 0,
            },
            Record {
                url: "http://g/in_movie".into(),
                name: "Bollywood Cinema".into(),
                group: "Movies".into(),
                logo: None,
                country: "IN".into(),
                user_agent: None,
                referer: None,
                state: STATE_VERIFIED,
                last_verified_at: ts,
                last_checked_at: ts,
                consecutive_failures: 0,
                first_failure_at: 0,
                last_failure_at: 0,
                next_retry_at: 0,
            },
            Record {
                url: "http://g/de_shop".into(),
                name: "QVC Germany".into(),
                group: "Shop".into(),
                logo: None,
                country: "DE".into(),
                user_agent: None,
                referer: None,
                state: STATE_VERIFIED,
                last_verified_at: ts,
                last_checked_at: ts,
                consecutive_failures: 0,
                first_failure_at: 0,
                last_failure_at: 0,
                next_retry_at: 0,
            },
        ];
        assert!(global_cache.write_snapshot(&ChannelCache::serialize(&recs)));

        let repo = ChannelRepository::with_config(
            dir.path().to_path_buf(),
            RepoConfig::global_pc(),
            favs,
        );

        assert_eq!(1, repo.visible_filtered(guide::ALL, "", false, "south_asia", "").len());
        assert_eq!(1, repo.visible_filtered(guide::SPORTS, "", false, "north_america", "").len());
        assert_eq!(1, repo.visible_filtered(guide::G_SHOP, "", false, "", "DE").len());
        assert_eq!(0, repo.visible_filtered(guide::OTHER, "", false, "", "").len());

        let facets = repo.global_facets("south_asia", "", "", false);
        assert_eq!(Some(&1), facets.category_counts.get(guide::MOVIES));
        assert_eq!(None, facets.category_counts.get(guide::SPORTS));
        assert_eq!(1, facets.countries.len());
        assert_eq!("IN", facets.countries[0].code);
    }
}
