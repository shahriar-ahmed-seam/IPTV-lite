use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};

use reqwest::Client;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::Semaphore;
use url::Url;

use crate::probe;

const MAX_LOGO_BYTES: usize = 1_500_000;
const MAX_RAM_LOGOS: usize = 2000;
const LOGO_MAGIC: &[u8; 8] = b"TRGLOGO1";
const LOGO_BIN_DIR: &str = ".logo_bin";

// Instant-zap pre-warm cache budgets & TTLs
const MAX_STREAM_CACHE_BYTES: usize = 28 * 1024 * 1024; // 28 MB RAM cap for neighbor segments
const MAX_PREWARM_SEG_BYTES: usize = 4 * 1024 * 1024;   // 4 MB max single prewarmed segment
const MASTER_TTL: Duration = Duration::from_secs(60);
const MEDIA_MANIFEST_TTL: Duration = Duration::from_secs(7);
const SEGMENT_TTL: Duration = Duration::from_secs(22);

#[derive(Clone)]
struct CachedLogo {
    mime_code: u8,
    bytes: Arc<Vec<u8>>,
}

struct LogoStore {
    bin_dir: PathBuf,
    client: Client,
    ram: RwLock<HashMap<String, CachedLogo>>,
    failed: RwLock<HashSet<String>>,
    prefetch_sem: Arc<Semaphore>,
}

impl LogoStore {
    fn new(data_dir: &Path) -> Arc<Self> {
        let bin_dir = data_dir.join(LOGO_BIN_DIR);
        let _ = fs::create_dir_all(&bin_dir);
        let _ = fs::write(bin_dir.join(".nomedia"), b"");

        let legacy_dir = data_dir.join("logos");
        if legacy_dir.exists() {
            let _ = fs::remove_dir_all(&legacy_dir);
        }

        let client = Client::builder()
            .user_agent("Mozilla/5.0")
            .connect_timeout(Duration::from_millis(2500))
            .timeout(Duration::from_secs(4))
            .tcp_nodelay(true)
            .pool_max_idle_per_host(16)
            .redirect(reqwest::redirect::Policy::limited(6))
            .build()
            .expect("failed to build logo client");

        Arc::new(Self {
            bin_dir,
            client,
            ram: RwLock::new(HashMap::with_capacity(256)),
            failed: RwLock::new(HashSet::new()),
            prefetch_sem: Arc::new(Semaphore::new(8)),
        })
    }

    async fn get_or_fetch(&self, url: &str) -> Option<CachedLogo> {
        let key = fnv1a_hex(url);

        if let Ok(ram) = self.ram.read() {
            if let Some(hit) = ram.get(&key) {
                return Some(hit.clone());
            }
        }
        if let Ok(failed) = self.failed.read() {
            if failed.contains(&key) {
                return None;
            }
        }

        let bin_path = self.bin_dir.join(format!("{}.tlg", key));
        if let Ok(raw_bin) = fs::read(&bin_path) {
            if let Some((mime_code, decoded)) = decode_logo_binary(&raw_bin) {
                let entry = CachedLogo {
                    mime_code,
                    bytes: Arc::new(decoded),
                };
                self.insert_ram(key, entry.clone());
                return Some(entry);
            }
        }

        let resp = match self.client.get(url).send().await {
            Ok(r) if r.status().is_success() => r,
            _ => {
                if let Ok(mut f) = self.failed.write() {
                    f.insert(key);
                }
                return None;
            }
        };

        let bytes = match resp.bytes().await {
            Ok(b) if !b.is_empty() && b.len() <= MAX_LOGO_BYTES => b.to_vec(),
            _ => {
                if let Ok(mut f) = self.failed.write() {
                    f.insert(key);
                }
                return None;
            }
        };

        let mime_code = sniff_mime_code(&bytes);
        if mime_code == 0 {
            if let Ok(mut f) = self.failed.write() {
                f.insert(key);
            }
            return None;
        }

        let encoded = encode_logo_binary(mime_code, &bytes);
        let tmp = self.bin_dir.join(format!("{}.tlg.tmp", key));
        if fs::write(&tmp, &encoded).is_ok() {
            if fs::rename(&tmp, &bin_path).is_err() {
                let _ = fs::remove_file(&bin_path);
                let _ = fs::rename(&tmp, &bin_path);
            }
        }

        let entry = CachedLogo {
            mime_code,
            bytes: Arc::new(bytes),
        };
        self.insert_ram(key, entry.clone());
        Some(entry)
    }

    fn insert_ram(&self, key: String, entry: CachedLogo) {
        if let Ok(mut ram) = self.ram.write() {
            if ram.len() >= MAX_RAM_LOGOS {
                let keys_to_drop: Vec<String> =
                    ram.keys().take(MAX_RAM_LOGOS / 4).cloned().collect();
                for k in keys_to_drop {
                    ram.remove(&k);
                }
            }
            ram.insert(key, entry);
        }
    }

    fn has_cached_or_failed(&self, url: &str) -> bool {
        let key = fnv1a_hex(url);
        if let Ok(ram) = self.ram.read() {
            if ram.contains_key(&key) {
                return true;
            }
        }
        if let Ok(failed) = self.failed.read() {
            if failed.contains(&key) {
                return true;
            }
        }
        false
    }
}

// ---------- Instant-Zap Stream Pre-Warm RAM Cache ----------

#[derive(Clone)]
struct CachedStreamEntry {
    content_type: String,
    body: Arc<Vec<u8>>,
    expires_at: Instant,
    one_shot: bool,
    inserted_at: Instant,
}

struct StreamCache {
    entries: RwLock<HashMap<String, CachedStreamEntry>>,
    master_plans: RwLock<HashMap<String, (String, Option<String>, Instant)>>,
    in_flight_prewarm: RwLock<HashSet<String>>,
    prewarm_sem: Arc<Semaphore>,
}

impl StreamCache {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            entries: RwLock::new(HashMap::with_capacity(96)),
            master_plans: RwLock::new(HashMap::with_capacity(32)),
            in_flight_prewarm: RwLock::new(HashSet::new()),
            prewarm_sem: Arc::new(Semaphore::new(4)),
        })
    }

    fn get_master_plan(&self, url: &str) -> Option<(String, Option<String>)> {
        let now = Instant::now();
        let map = self.master_plans.read().ok()?;
        let (variant, audio, exp) = map.get(url)?;
        if now < *exp {
            Some((variant.clone(), audio.clone()))
        } else {
            None
        }
    }

    fn put_master_plan(&self, url: String, variant: String, audio: Option<String>) {
        let now = Instant::now();
        if let Ok(mut map) = self.master_plans.write() {
            map.retain(|_, (_, _, exp)| now < *exp);
            map.insert(url, (variant, audio, now + MASTER_TTL));
        }
    }

    /// Takes a fresh cached entry (< TTL). One-shot media manifests are consumed on hit
    /// so subsequent live playlist refreshes by hls.js always fetch fresh upstream data.
    fn get(&self, url: &str) -> Option<(String, Arc<Vec<u8>>)> {
        let now = Instant::now();
        {
            let map = self.entries.read().ok()?;
            let entry = map.get(url)?;
            if now >= entry.expires_at {
                drop(map);
                if let Ok(mut w) = self.entries.write() {
                    w.remove(url);
                }
                return None;
            }
            if !entry.one_shot {
                return Some((entry.content_type.clone(), Arc::clone(&entry.body)));
            }
        }
        // One-shot consume path for live media manifests
        let mut w = self.entries.write().ok()?;
        let entry = w.remove(url)?;
        if now < entry.expires_at {
            Some((entry.content_type, entry.body))
        } else {
            None
        }
    }

    fn has_fresh(&self, url: &str) -> bool {
        let now = Instant::now();
        self.entries
            .read()
            .ok()
            .and_then(|m| m.get(url).map(|e| now < e.expires_at))
            .unwrap_or(false)
    }

    fn put(&self, url: String, content_type: String, body: Vec<u8>, ttl: Duration, one_shot: bool) {
        if body.is_empty() || body.len() > MAX_PREWARM_SEG_BYTES {
            return;
        }
        let now = Instant::now();
        let Ok(mut map) = self.entries.write() else { return };

        // Purge expired entries first
        map.retain(|_, v| now < v.expires_at);

        // Enforce 28 MB RAM budget by evicting oldest entries
        let mut total_bytes: usize = map.values().map(|v| v.body.len()).sum();
        while total_bytes + body.len() > MAX_STREAM_CACHE_BYTES && !map.is_empty() {
            let oldest_key = map
                .iter()
                .min_by_key(|(_, v)| v.inserted_at)
                .map(|(k, _)| k.clone());
            if let Some(k) = oldest_key {
                if let Some(removed) = map.remove(&k) {
                    total_bytes = total_bytes.saturating_sub(removed.body.len());
                }
            } else {
                break;
            }
        }

        map.insert(
            url,
            CachedStreamEntry {
                content_type,
                body: Arc::new(body),
                expires_at: now + ttl,
                one_shot,
                inserted_at: now,
            },
        );
    }
}

pub fn encode_logo_binary(mime_code: u8, raw_image: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(LOGO_MAGIC.len() + 1 + raw_image.len());
    out.extend_from_slice(LOGO_MAGIC);
    out.push(mime_code);
    for (i, &b) in raw_image.iter().enumerate() {
        let mask = 0xA5u8 ^ ((i.wrapping_mul(31)) & 0xFF) as u8;
        out.push(b ^ mask);
    }
    out
}

pub fn decode_logo_binary(encoded: &[u8]) -> Option<(u8, Vec<u8>)> {
    if encoded.len() <= LOGO_MAGIC.len() + 1 || &encoded[..LOGO_MAGIC.len()] != LOGO_MAGIC {
        return None;
    }
    let mime_code = encoded[LOGO_MAGIC.len()];
    if mime_code == 0 || mime_code > 5 {
        return None;
    }
    let payload = &encoded[LOGO_MAGIC.len() + 1..];
    let mut out = Vec::with_capacity(payload.len());
    for (i, &b) in payload.iter().enumerate() {
        let mask = 0xA5u8 ^ ((i.wrapping_mul(31)) & 0xFF) as u8;
        out.push(b ^ mask);
    }
    Some((mime_code, out))
}

fn sniff_mime_code(bytes: &[u8]) -> u8 {
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        1
    } else if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        2
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        3
    } else if bytes.starts_with(b"GIF8") {
        4
    } else {
        let head = String::from_utf8_lossy(&bytes[..bytes.len().min(128)]);
        if head.trim_start().starts_with("<svg") || head.contains("<svg") {
            5
        } else {
            0
        }
    }
}

fn mime_str(code: u8) -> &'static str {
    match code {
        1 => "image/png",
        2 => "image/jpeg",
        3 => "image/webp",
        4 => "image/gif",
        5 => "image/svg+xml",
        _ => "application/octet-stream",
    }
}

/// Lightweight localhost-only HTTP proxy for:
///  1. `/stream?url=...` — proxies IPTV HLS manifests & segments with ExoPlayer User-Agent,
///     CORS headers, HLS URI rewriting, and instant-zap RAM pre-warming for neighbor channels.
///  2. `/logo?url=...`   — RAM + opaque `.tlg` binary disk cache (invisible to OS galleries).
#[derive(Clone)]
pub struct LocalProxy {
    pub port: u16,
    logos: Arc<LogoStore>,
    streams: Arc<StreamCache>,
    stream_client: Client,
}

impl LocalProxy {
    pub async fn start(data_dir: PathBuf) -> std::io::Result<Self> {
        let logos = LogoStore::new(&data_dir);
        let streams = StreamCache::new();

        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let port = listener.local_addr()?.port();

        let stream_client = Client::builder()
            .user_agent(probe::USER_AGENT)
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(18))
            .tcp_nodelay(true)
            .pool_max_idle_per_host(32)
            .pool_idle_timeout(Duration::from_secs(90))
            .redirect(reqwest::redirect::Policy::limited(8))
            .build()
            .expect("failed to build proxy client");

        let shared_logos = Arc::clone(&logos);
        let shared_streams = Arc::clone(&streams);
        let client_loop = stream_client.clone();
        tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else { continue };
                let _ = stream.set_nodelay(true);
                let client = client_loop.clone();
                let logos_ref = Arc::clone(&shared_logos);
                let streams_ref = Arc::clone(&shared_streams);
                tokio::spawn(async move {
                    let _ = handle_connection(stream, port, client, logos_ref, streams_ref).await;
                });
            }
        });

        Ok(Self {
            port,
            logos,
            streams,
            stream_client,
        })
    }

    pub fn prefetch_logos(&self, handle: &tokio::runtime::Handle, urls: Vec<String>) {
        for url in urls.into_iter().take(48) {
            if url.is_empty() || self.logos.has_cached_or_failed(&url) {
                continue;
            }
            let store = Arc::clone(&self.logos);
            handle.spawn(async move {
                let Ok(_permit) = store.prefetch_sem.acquire().await else { return };
                let _ = store.get_or_fetch(&url).await;
            });
        }
    }

    /// Pre-warms neighbor HLS channels (master -> lowest video variant -> init/key + latest 2 segments)
    /// into RAM so pressing Up/Down arrows starts playback almost instantaneously (<300ms).
    pub fn prewarm_channels(&self, handle: &tokio::runtime::Handle, urls: Vec<String>) {
        for url in urls.into_iter().take(4) {
            if !(url.starts_with("http://") || url.starts_with("https://")) {
                continue;
            }
            {
                let Ok(mut in_flight) = self.streams.in_flight_prewarm.write() else { continue };
                if !in_flight.insert(url.clone()) {
                    continue;
                }
            }
            let client = self.stream_client.clone();
            let cache = Arc::clone(&self.streams);
            let port = self.port;
            handle.spawn(async move {
                let _guard = PrewarmGuard {
                    cache: Arc::clone(&cache),
                    url: url.clone(),
                };
                let Ok(_permit) = cache.prewarm_sem.acquire().await else { return };
                let _ = prewarm_single_hls(&client, &cache, port, &url).await;
            });
        }
    }
}

struct PrewarmGuard {
    cache: Arc<StreamCache>,
    url: String,
}

impl Drop for PrewarmGuard {
    fn drop(&mut self) {
        if let Ok(mut set) = self.cache.in_flight_prewarm.write() {
            set.remove(&self.url);
        }
    }
}

async fn prewarm_single_hls(
    client: &Client,
    cache: &StreamCache,
    port: u16,
    channel_url: &str,
) -> Option<()> {
    // Fast path: if master manifest + variant plan are already cached within 60s TTL,
    // refresh only the live media playlist(s) and any newest live-edge segments!
    if cache.has_fresh(channel_url) {
        if let Some((variant_url, audio_url)) = cache.get_master_plan(channel_url) {
            if let Some(a_url) = audio_url {
                let _ = tokio::join!(
                    prewarm_media_rendition(client, cache, port, &variant_url),
                    prewarm_media_rendition(client, cache, port, &a_url),
                );
            } else {
                prewarm_media_rendition(client, cache, port, &variant_url).await;
            }
            return Some(());
        }
    }

    // 1. Fetch & cache root manifest (master or media)
    let resp = client
        .get(channel_url)
        .timeout(Duration::from_secs(5))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let final_url = resp.url().clone();
    let content_type = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_lowercase();

    let looks_hls = content_type.contains("mpegurl")
        || final_url.path().to_lowercase().ends_with(".m3u8")
        || final_url.path().to_lowercase().ends_with(".m3u");
    if !looks_hls {
        return None;
    }

    let bytes = resp.bytes().await.ok()?;
    if bytes.len() > 1_000_000 {
        return None;
    }
    let text = String::from_utf8_lossy(&bytes);
    if !text.trim_start().starts_with("#EXTM3U") {
        return None;
    }

    let is_master = text.contains("#EXT-X-STREAM-INF");
    let rewritten = rewrite_hls_manifest(&text, &final_url, port);
    cache.put(
        channel_url.to_string(),
        "application/vnd.apple.mpegurl".to_string(),
        rewritten.into_bytes(),
        if is_master { MASTER_TTL } else { MEDIA_MANIFEST_TTL },
        !is_master,
    );

    // 2. If master playlist, pick exact variant matching hls.js `startLevel: 0` (+ default audio track)
    if is_master {
        let (variant_url, audio_group) = pick_fast_start_variant(&text, &final_url)?;
        let audio_url = audio_group
            .as_deref()
            .and_then(|g| pick_default_audio_rendition(&text, &final_url, g));
        cache.put_master_plan(channel_url.to_string(), variant_url.clone(), audio_url.clone());

        if let Some(a_url) = audio_url {
            let _ = tokio::join!(
                prewarm_media_rendition(client, cache, port, &variant_url),
                prewarm_media_rendition(client, cache, port, &a_url),
            );
        } else {
            prewarm_media_rendition(client, cache, port, &variant_url).await;
        }
    } else {
        prewarm_live_edge_assets(client, cache, &text, &final_url).await;
    }

    Some(())
}

async fn prewarm_media_rendition(
    client: &Client,
    cache: &StreamCache,
    port: u16,
    media_url: &str,
) -> Option<()> {
    let resp = client
        .get(media_url)
        .timeout(Duration::from_secs(5))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let final_url = resp.url().clone();
    let bytes = resp.bytes().await.ok()?;
    if bytes.len() > 1_000_000 {
        return None;
    }
    let text = String::from_utf8_lossy(&bytes);
    if !text.trim_start().starts_with("#EXTM3U") {
        return None;
    }
    let rewritten = rewrite_hls_manifest(&text, &final_url, port);
    cache.put(
        media_url.to_string(),
        "application/vnd.apple.mpegurl".to_string(),
        rewritten.into_bytes(),
        MEDIA_MANIFEST_TTL,
        true,
    );
    prewarm_live_edge_assets(client, cache, &text, &final_url).await;
    Some(())
}

async fn prewarm_live_edge_assets(
    client: &Client,
    cache: &StreamCache,
    media_text: &str,
    media_base: &Url,
) {
    let (init_uri, key_uri, seg_urls) = extract_live_edge_assets(media_text, media_base);

    let mut targets: Vec<String> = Vec::with_capacity(5);
    if let Some(u) = init_uri {
        targets.push(u);
    }
    if let Some(u) = key_uri {
        targets.push(u);
    }
    // Cache last 3 non-gap segments so hls.js `liveSyncDurationCount: 2` always hits RAM
    // even when actual segment durations are slightly shorter than EXT-X-TARGETDURATION.
    for u in seg_urls.into_iter().rev().take(3) {
        if !targets.contains(&u) {
            targets.push(u);
        }
    }

    let mut set = tokio::task::JoinSet::new();
    for seg_url in targets {
        if cache.has_fresh(&seg_url) {
            continue;
        }
        let client_c = client.clone();
        set.spawn(async move {
            let seg_resp = client_c
                .get(&seg_url)
                .timeout(Duration::from_secs(5))
                .send()
                .await
                .ok()?;
            if !seg_resp.status().is_success() {
                return None;
            }
            let ct = seg_resp
                .headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("video/mp2t")
                .to_string();
            let seg_bytes = seg_resp.bytes().await.ok()?;
            if seg_bytes.is_empty() || seg_bytes.len() > MAX_PREWARM_SEG_BYTES {
                return None;
            }
            Some((seg_url, ct, seg_bytes.to_vec()))
        });
    }

    while let Some(res) = set.join_next().await {
        if let Ok(Some((seg_url, ct, bytes))) = res {
            cache.put(seg_url, ct, bytes, SEGMENT_TTL, false);
        }
    }
}

/// Selects the variant matching `hls.js` `levels[0]` (`startLevel: 0`):
/// filters out audio-only renditions when video exists, then sorts by resolution height
/// ascending (when any variant specifies `RESOLUTION=`), breaking ties by bandwidth ascending.
/// Returns `(variant_url, optional_audio_group_id)`.
fn pick_fast_start_variant(master: &str, base_url: &Url) -> Option<(String, Option<String>)> {
    struct VariantInfo {
        height: u64,
        bandwidth: u64,
        has_video: bool,
        audio_group: Option<String>,
        url: String,
    }

    let mut variants: Vec<VariantInfo> = Vec::new();
    let mut pending: Option<(u64, u64, bool, Option<String>)> = None;

    for raw in master.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF:") {
            let bw = extract_numeric_attr(line, "AVERAGE-BANDWIDTH")
                .or_else(|| extract_numeric_attr(line, "BANDWIDTH"))
                .unwrap_or(1_000_000);
            let height = extract_resolution_height(line).unwrap_or(0);
            let audio_group = probe::extract_quoted_attr(line, "AUDIO");
            let lower = line.to_lowercase();
            let is_audio_only = lower.contains("codecs=\"mp4a")
                && !lower.contains("avc")
                && !lower.contains("hev")
                && !lower.contains("hvc")
                && !lower.contains("vp9")
                && !lower.contains("av01")
                && height == 0;
            pending = Some((height, bw, !is_audio_only, audio_group));
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some((height, bandwidth, has_video, audio_group)) = pending.take() {
            if let Ok(resolved) = base_url.join(line) {
                variants.push(VariantInfo {
                    height,
                    bandwidth,
                    has_video,
                    audio_group,
                    url: resolved.to_string(),
                });
            }
        }
    }

    if variants.is_empty() {
        return None;
    }
    let has_any_video = variants.iter().any(|v| v.has_video);
    if has_any_video {
        variants.retain(|v| v.has_video);
    }
    let has_any_height = variants.iter().any(|v| v.height > 0);
    variants.sort_by_key(|v| {
        if has_any_height {
            (v.height, v.bandwidth)
        } else {
            (0, v.bandwidth)
        }
    });
    let best = variants.into_iter().next()?;
    Some((best.url, best.audio_group))
}

fn pick_default_audio_rendition(master: &str, base_url: &Url, group_id: &str) -> Option<String> {
    let mut best: Option<(u8, String)> = None;
    for raw in master.lines() {
        let line = raw.trim();
        if !line.starts_with("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO") {
            continue;
        }
        let Some(gid) = probe::extract_quoted_attr(line, "GROUP-ID") else { continue };
        if gid != group_id {
            continue;
        }
        let Some(uri) = probe::extract_quoted_attr(line, "URI") else { continue };
        let Ok(resolved) = base_url.join(&uri) else { continue };
        let priority = if line.contains("DEFAULT=YES") {
            0
        } else if line.contains("AUTOSELECT=YES") {
            1
        } else {
            2
        };
        if best.as_ref().map(|(p, _)| priority < *p).unwrap_or(true) {
            best = Some((priority, resolved.to_string()));
        }
    }
    best.map(|(_, u)| u)
}

fn extract_resolution_height(line: &str) -> Option<u64> {
    let key = "RESOLUTION=";
    let start = line.find(key)? + key.len();
    let rest = &line[start..];
    let token: String = rest
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == 'x' || *c == 'X')
        .collect();
    let (_, h) = token.split_once(['x', 'X'])?;
    h.parse().ok()
}

fn extract_numeric_attr(line: &str, attr: &str) -> Option<u64> {
    let key = format!("{}=", attr);
    let start = line.find(&key)? + key.len();
    let digits: String = line[start..]
        .chars()
        .take_while(|c| c.is_ascii_digit())
        .collect();
    digits.parse().ok()
}

fn extract_live_edge_assets(
    manifest: &str,
    base_url: &Url,
) -> (Option<String>, Option<String>, Vec<String>) {
    let mut init_uri: Option<String> = None;
    let mut key_uri: Option<String> = None;
    let mut segments: Vec<String> = Vec::new();
    let mut expect_seg = false;
    let mut next_gap = false;

    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-MAP:") {
            if let Some(uri) = probe::extract_quoted_attr(line, "URI") {
                if let Ok(resolved) = base_url.join(&uri) {
                    init_uri = Some(resolved.to_string());
                }
            }
            continue;
        }
        if line.starts_with("#EXT-X-KEY:") {
            if line.contains("METHOD=NONE") {
                key_uri = None;
            } else if let Some(uri) = probe::extract_quoted_attr(line, "URI") {
                if let Ok(resolved) = base_url.join(&uri) {
                    key_uri = Some(resolved.to_string());
                }
            }
            continue;
        }
        if line == "#EXT-X-GAP" {
            next_gap = true;
            continue;
        }
        if line.starts_with("#EXTINF:") {
            expect_seg = true;
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if expect_seg {
            expect_seg = false;
            if !next_gap {
                if let Ok(resolved) = base_url.join(line) {
                    segments.push(resolved.to_string());
                }
            }
            next_gap = false;
        }
    }

    (init_uri, key_uri, segments)
}

async fn handle_connection(
    stream: TcpStream,
    port: u16,
    client: Client,
    logos: Arc<LogoStore>,
    streams: Arc<StreamCache>,
) -> std::io::Result<()> {
    let (reader, mut writer) = stream.into_split();
    let mut buf_reader = BufReader::new(reader);

    let mut request_line = String::new();
    if buf_reader.read_line(&mut request_line).await? == 0 {
        return Ok(());
    }

    let mut range_header: Option<String> = None;
    loop {
        let mut line = String::new();
        let n = buf_reader.read_line(&mut line).await?;
        if n == 0 || line == "\r\n" || line == "\n" {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            if k.eq_ignore_ascii_case("range") {
                range_header = Some(v.trim().to_string());
            }
        }
    }

    let parts: Vec<&str> = request_line.split_whitespace().collect();
    if parts.len() < 2 {
        write_simple(&mut writer, "400 Bad Request", "text/plain", b"Bad Request").await?;
        return Ok(());
    }
    let method = parts[0];
    let target = parts[1];

    if method == "OPTIONS" {
        let resp = "HTTP/1.1 204 No Content\r\n\
                    Access-Control-Allow-Origin: *\r\n\
                    Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n\
                    Access-Control-Allow-Headers: Range, Content-Type\r\n\
                    Connection: close\r\n\r\n";
        writer.write_all(resp.as_bytes()).await?;
        return Ok(());
    }

    if method != "GET" && method != "HEAD" {
        write_simple(&mut writer, "405 Method Not Allowed", "text/plain", b"Method Not Allowed").await?;
        return Ok(());
    }

    let parsed_req = match Url::parse(&format!("http://127.0.0.1{}", target)) {
        Ok(u) => u,
        Err(_) => {
            write_simple(&mut writer, "400 Bad Request", "text/plain", b"Bad URL").await?;
            return Ok(());
        }
    };

    let upstream_url = parsed_req
        .query_pairs()
        .find(|(k, _)| k == "url")
        .map(|(_, v)| v.into_owned())
        .unwrap_or_default();

    if !(upstream_url.starts_with("http://") || upstream_url.starts_with("https://")) {
        write_simple(&mut writer, "400 Bad Request", "text/plain", b"Invalid upstream URL").await?;
        return Ok(());
    }

    match parsed_req.path() {
        "/logo" => handle_logo(&mut writer, &logos, &upstream_url, method == "HEAD").await,
        "/stream" => {
            handle_stream(
                &mut writer,
                &client,
                &streams,
                port,
                &upstream_url,
                range_header.as_deref(),
                method == "HEAD",
            )
            .await
        }
        _ => write_simple(&mut writer, "404 Not Found", "text/plain", b"Not Found").await,
    }
}

async fn handle_logo(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    logos: &LogoStore,
    url: &str,
    head_only: bool,
) -> std::io::Result<()> {
    let Some(entry) = logos.get_or_fetch(url).await else {
        return write_simple(writer, "404 Not Found", "text/plain", b"").await;
    };

    let header = format!(
        "HTTP/1.1 200 OK\r\n\
         Content-Type: {}\r\n\
         Content-Length: {}\r\n\
         Cache-Control: no-store, no-cache\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Connection: close\r\n\r\n",
        mime_str(entry.mime_code),
        entry.bytes.len()
    );
    writer.write_all(header.as_bytes()).await?;
    if !head_only {
        writer.write_all(&entry.bytes).await?;
    }
    Ok(())
}

async fn handle_stream(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    client: &Client,
    streams: &StreamCache,
    port: u16,
    url: &str,
    range: Option<&str>,
    head_only: bool,
) -> std::io::Result<()> {
    // Instant RAM cache hit for pre-warmed master manifests, media manifests, keys, & live segments!
    if range.is_none() {
        if let Some((ct, cached_body)) = streams.get(url) {
            let header = format!(
                "HTTP/1.1 200 OK\r\n\
                 Content-Type: {}\r\n\
                 Content-Length: {}\r\n\
                 Access-Control-Allow-Origin: *\r\n\
                 Cache-Control: no-cache\r\n\
                 Connection: close\r\n\r\n",
                ct,
                cached_body.len()
            );
            writer.write_all(header.as_bytes()).await?;
            if !head_only {
                writer.write_all(&cached_body).await?;
            }
            return Ok(());
        }
    }

    let mut req = client.get(url);
    if let Some(r) = range {
        req = req.header("Range", r);
    }

    let mut resp = match req.send().await {
        Ok(r) => r,
        Err(_) => {
            return write_simple(writer, "502 Bad Gateway", "text/plain", b"Upstream error").await;
        }
    };

    let status = resp.status();
    let final_url = resp.url().clone();
    let content_type = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("application/octet-stream")
        .to_string();

    if !status.is_success() {
        let status_line = format!(
            "{} {}",
            status.as_u16(),
            status.canonical_reason().unwrap_or("Error")
        );
        return write_simple(writer, &status_line, "text/plain", b"").await;
    }

    let looks_like_hls = content_type.to_lowercase().contains("mpegurl")
        || final_url.path().to_lowercase().ends_with(".m3u8")
        || final_url.path().to_lowercase().ends_with(".m3u");

    if looks_like_hls {
        let bytes = match resp.bytes().await {
            Ok(b) if b.len() <= 2_000_000 => b,
            _ => return write_simple(writer, "502 Bad Gateway", "text/plain", b"").await,
        };
        let text = String::from_utf8_lossy(&bytes);
        if text.trim_start().starts_with("#EXTM3U") {
            let is_master = text.contains("#EXT-X-STREAM-INF");
            let rewritten = rewrite_hls_manifest(&text, &final_url, port);
            let out = rewritten.as_bytes();
            // Cache master manifests for 60s so zapping back and forth is instant!
            if is_master {
                streams.put(
                    url.to_string(),
                    "application/vnd.apple.mpegurl".to_string(),
                    out.to_vec(),
                    MASTER_TTL,
                    false,
                );
            }
            let header = format!(
                "HTTP/1.1 200 OK\r\n\
                 Content-Type: application/vnd.apple.mpegurl\r\n\
                 Content-Length: {}\r\n\
                 Access-Control-Allow-Origin: *\r\n\
                 Cache-Control: no-cache\r\n\
                 Connection: close\r\n\r\n",
                out.len()
            );
            writer.write_all(header.as_bytes()).await?;
            if !head_only {
                writer.write_all(out).await?;
            }
            return Ok(());
        }
        let header = format!(
            "HTTP/1.1 200 OK\r\n\
             Content-Type: {}\r\n\
             Content-Length: {}\r\n\
             Access-Control-Allow-Origin: *\r\n\
             Connection: close\r\n\r\n",
            content_type,
            bytes.len()
        );
        writer.write_all(header.as_bytes()).await?;
        if !head_only {
            writer.write_all(&bytes).await?;
        }
        return Ok(());
    }

    let status_line = format!(
        "HTTP/1.1 {} {}\r\n",
        status.as_u16(),
        status.canonical_reason().unwrap_or("OK")
    );
    let mut header = status_line;
    header.push_str(&format!("Content-Type: {}\r\n", content_type));
    if let Some(cl) = resp.headers().get("content-length").and_then(|v| v.to_str().ok()) {
        header.push_str(&format!("Content-Length: {}\r\n", cl));
    }
    if let Some(cr) = resp.headers().get("content-range").and_then(|v| v.to_str().ok()) {
        header.push_str(&format!("Content-Range: {}\r\n", cr));
    }
    header.push_str("Access-Control-Allow-Origin: *\r\n");
    header.push_str("Connection: close\r\n\r\n");
    writer.write_all(header.as_bytes()).await?;

    if head_only {
        return Ok(());
    }

    while let Ok(Some(chunk)) = resp.chunk().await {
        if writer.write_all(&chunk).await.is_err() {
            break;
        }
    }
    Ok(())
}

pub fn rewrite_hls_manifest(manifest: &str, base_url: &Url, port: u16) -> String {
    let mut out = String::with_capacity(manifest.len() + 512);
    for raw_line in manifest.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            out.push('\n');
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.contains("URI=\"") {
                out.push_str(&rewrite_uri_attribute(trimmed, base_url, port));
            } else {
                out.push_str(trimmed);
            }
            out.push('\n');
            continue;
        }
        if let Ok(resolved) = base_url.join(trimmed) {
            out.push_str(&proxy_stream_url(port, resolved.as_str()));
        } else {
            out.push_str(trimmed);
        }
        out.push('\n');
    }
    out
}

fn rewrite_uri_attribute(line: &str, base_url: &Url, port: u16) -> String {
    let Some(start_key) = line.find("URI=\"") else {
        return line.to_string();
    };
    let val_start = start_key + 5;
    let Some(rel_end) = line[val_start..].find('"') else {
        return line.to_string();
    };
    let val_end = val_start + rel_end;
    let uri_val = &line[val_start..val_end];
    let Ok(resolved) = base_url.join(uri_val) else {
        return line.to_string();
    };
    let proxied = proxy_stream_url(port, resolved.as_str());
    format!("{}{}{}", &line[..val_start], proxied, &line[val_end..])
}

pub fn proxy_stream_url(port: u16, upstream: &str) -> String {
    format!("http://127.0.0.1:{}/stream?url={}", port, percent_encode(upstream))
}

fn percent_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 2);
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char);
            }
            _ => {
                out.push_str(&format!("%{:02X}", b));
            }
        }
    }
    out
}

fn fnv1a_hex(s: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in s.as_bytes() {
        hash ^= *b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", hash)
}

async fn write_simple(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> std::io::Result<()> {
    let header = format!(
        "HTTP/1.1 {}\r\n\
         Content-Type: {}\r\n\
         Content-Length: {}\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Connection: close\r\n\r\n",
        status,
        content_type,
        body.len()
    );
    writer.write_all(header.as_bytes()).await?;
    writer.write_all(body).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn rewrites_relative_segments_and_encryption_keys() {
        let base = Url::parse("https://cdn.example.com/live/ch1/index.m3u8").unwrap();
        let manifest = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:6,\nseg01.ts\n";
        let out = rewrite_hls_manifest(manifest, &base, 45678);
        assert!(out.contains("http://127.0.0.1:45678/stream?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fch1%2Fkey.bin"));
        assert!(out.contains("http://127.0.0.1:45678/stream?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fch1%2Fseg01.ts"));
    }

    #[test]
    fn logo_binary_obfuscates_png_magic_and_roundtrips() {
        let fake_png = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDRsample_logo_payload";
        assert_eq!(1, sniff_mime_code(fake_png));

        let encoded = encode_logo_binary(1, fake_png);
        assert!(encoded.starts_with(b"TRGLOGO1"));
        assert!(!encoded.windows(8).any(|w| w == b"\x89PNG\r\n\x1a\n"));

        let (mime, decoded) = decode_logo_binary(&encoded).expect("should decode");
        assert_eq!(1, mime);
        assert_eq!(fake_png.as_slice(), decoded.as_slice());
    }

    #[test]
    fn logo_store_cleans_legacy_folder_and_writes_nomedia() {
        let dir = tempdir().unwrap();
        let legacy = dir.path().join("logos");
        fs::create_dir_all(&legacy).unwrap();
        fs::write(legacy.join("old.img"), b"\x89PNG\r\n\x1a\n").unwrap();

        let _store = LogoStore::new(dir.path());
        assert!(!legacy.exists());
        assert!(dir.path().join(LOGO_BIN_DIR).join(".nomedia").exists());
    }

    #[test]
    fn picks_lowest_video_variant_and_default_audio_matching_hlsjs() {
        let base = Url::parse("https://cdn.example.com/live/master.m3u8").unwrap();
        let master = "#EXTM3U\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Alt\",URI=\"audio_alt.m3u8\"\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Main\",DEFAULT=YES,URI=\"audio_main.m3u8\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\n\
            audio_only.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,AUDIO=\"aud\"\n\
            1080p.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,AUDIO=\"aud\"\n\
            360p.m3u8\n";
        let (picked, audio_group) = pick_fast_start_variant(master, &base).unwrap();
        assert_eq!("https://cdn.example.com/live/360p.m3u8", picked);
        assert_eq!(Some("aud".to_string()), audio_group);
        let audio = pick_default_audio_rendition(master, &base, "aud").unwrap();
        assert_eq!("https://cdn.example.com/live/audio_main.m3u8", audio);
    }

    #[test]
    fn stream_cache_one_shot_consumes_media_manifest_but_keeps_segments() {
        let cache = StreamCache::new();
        cache.put(
            "http://x/live.m3u8".into(),
            "application/vnd.apple.mpegurl".into(),
            b"#EXTM3U".to_vec(),
            MEDIA_MANIFEST_TTL,
            true,
        );
        cache.put(
            "http://x/seg1.ts".into(),
            "video/mp2t".into(),
            vec![0x47; 188],
            SEGMENT_TTL,
            false,
        );

        assert!(cache.get("http://x/live.m3u8").is_some());
        assert!(cache.get("http://x/live.m3u8").is_none()); // consumed!
        assert!(cache.get("http://x/seg1.ts").is_some());
        assert!(cache.get("http://x/seg1.ts").is_some()); // retained until TTL!
    }
}
