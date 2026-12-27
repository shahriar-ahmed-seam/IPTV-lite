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

use crate::probe::{self, StreamHeaders};

const MAX_LOGO_BYTES: usize = 1_500_000;
const MAX_RAM_LOGOS: usize = 2000;
const LOGO_MAGIC: &[u8; 8] = b"TRGLOGO1";
const LOGO_BIN_DIR: &str = ".logo_bin";

// Instant-zap pre-warm cache budgets & TTLs
const MAX_STREAM_CACHE_BYTES: usize = 26 * 1024 * 1024; // 26 MB RAM cap for neighbor segments
const MAX_PREWARM_SEG_BYTES: usize = 4 * 1024 * 1024;   // 4 MB max single prewarmed segment
const MASTER_TTL: Duration = Duration::from_secs(25);
const DYNAMIC_MASTER_TTL: Duration = Duration::from_secs(10); // Short one-shot TTL for session-tokenized masters
const MEDIA_MANIFEST_TTL: Duration = Duration::from_secs(5);
const SEGMENT_TTL: Duration = Duration::from_secs(20);
const FAST_START_MAX_BPS: u64 = 2_500_000; // Exact match for hls.js firstAutoLevel (abrEwmaDefaultEstimate = 2_500_000)

struct HeaderStore {
    by_url: RwLock<HashMap<String, StreamHeaders>>,
    by_key: RwLock<HashMap<String, StreamHeaders>>,
}

impl HeaderStore {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            by_url: RwLock::new(HashMap::with_capacity(128)),
            by_key: RwLock::new(HashMap::with_capacity(128)),
        })
    }

    fn register(&self, url: &str, headers: StreamHeaders) {
        if url.is_empty() || headers.is_empty() {
            return;
        }
        let key = fnv1a_hex(url);
        if let Ok(mut map) = self.by_url.write() {
            map.insert(url.to_string(), headers.clone());
        }
        if let Ok(mut kmap) = self.by_key.write() {
            kmap.insert(key, headers);
        }
    }

    fn resolve(
        &self,
        url: &str,
        hk: Option<&str>,
        master: Option<&str>,
    ) -> (Option<StreamHeaders>, Option<String>) {
        if let Some(k) = hk {
            if !k.is_empty() && k != "0" {
                if let Ok(kmap) = self.by_key.read() {
                    if let Some(h) = kmap.get(k) {
                        return (Some(h.clone()), Some(k.to_string()));
                    }
                }
            }
        }
        if let Ok(map) = self.by_url.read() {
            if let Some(h) = map.get(url) {
                return (Some(h.clone()), Some(fnv1a_hex(url)));
            }
            if let Some(m) = master {
                if let Some(h) = map.get(m) {
                    return (Some(h.clone()), Some(fnv1a_hex(m)));
                }
            }
        }
        (None, None)
    }
}

fn apply_headers(
    mut req: reqwest::RequestBuilder,
    headers: Option<&StreamHeaders>,
) -> reqwest::RequestBuilder {
    if let Some(h) = headers {
        if let Some(ref ua) = h.user_agent {
            req = req.header("User-Agent", ua);
        }
        if let Some(ref referer) = h.referer {
            req = req.header("Referer", referer);
        }
    }
    req
}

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
    session_aliases: RwLock<HashMap<String, String>>,
    in_flight_prewarm: RwLock<HashSet<String>>,
    prewarm_sem: Arc<Semaphore>,
}

impl StreamCache {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            entries: RwLock::new(HashMap::with_capacity(80)),
            master_plans: RwLock::new(HashMap::with_capacity(32)),
            session_aliases: RwLock::new(HashMap::with_capacity(32)),
            in_flight_prewarm: RwLock::new(HashSet::new()),
            prewarm_sem: Arc::new(Semaphore::new(3)),
        })
    }

    fn get_session_alias(&self, master: &str, slot: &str) -> Option<String> {
        let key = format!("{}\x01{}", master, slot);
        self.session_aliases.read().ok()?.get(&key).cloned()
    }

    fn set_session_alias(&self, master: &str, slot: &str, fresh_url: String) {
        let key = format!("{}\x01{}", master, slot);
        if let Ok(mut map) = self.session_aliases.write() {
            if map.len() > 256 {
                map.clear();
            }
            map.insert(key, fresh_url);
        }
    }

    fn clear_session_aliases_for(&self, master: &str) {
        let prefix = format!("{}\x01", master);
        if let Ok(mut map) = self.session_aliases.write() {
            map.retain(|k, _| !k.starts_with(&prefix));
        }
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
///  1. `/stream?url=...` — proxies IPTV HLS/DASH/direct streams with custom `#EXTVLCOPT`
///     User-Agent/Referer headers, cookie persistence, seamless HLS session auto-renewal
///     (e.g. expiring `?nimblesessionid=`/`?token=`), instant non-HLS 415 handoff, and
///     zero-timeout infinite streaming for live MPEG-TS/radio channels.
///  2. `/dash/<hk>/<b64_dir>/<tail>` — relative asset proxy for native GStreamer DASH `.mpd`.
///  3. `/logo?url=...` — RAM + opaque `.tlg` binary disk cache (invisible to OS galleries).
#[derive(Clone)]
pub struct LocalProxy {
    pub port: u16,
    logos: Arc<LogoStore>,
    streams: Arc<StreamCache>,
    headers: Arc<HeaderStore>,
    stream_client: Client,
}

impl LocalProxy {
    pub async fn start(data_dir: PathBuf) -> std::io::Result<Self> {
        let logos = LogoStore::new(&data_dir);
        let streams = StreamCache::new();
        let headers = HeaderStore::new();

        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let port = listener.local_addr()?.port();

        // CRITICAL: Never set a global `.timeout(...)` on `stream_client`!
        // Total request timeout hard-kills continuous live `.ts`/`.mp3`/HTTP streams after N seconds.
        // Use `.read_timeout(...)` (per-chunk stall timeout) + `.cookie_store(true)` instead.
        let stream_client = Client::builder()
            .user_agent(probe::USER_AGENT)
            .cookie_store(true)
            .connect_timeout(Duration::from_secs(6))
            .read_timeout(Duration::from_secs(20))
            .tcp_nodelay(true)
            .pool_max_idle_per_host(32)
            .pool_idle_timeout(Duration::from_secs(90))
            .redirect(reqwest::redirect::Policy::limited(8))
            .build()
            .expect("failed to build proxy client");

        let shared_logos = Arc::clone(&logos);
        let shared_streams = Arc::clone(&streams);
        let shared_headers = Arc::clone(&headers);
        let client_loop = stream_client.clone();
        tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else { continue };
                let _ = stream.set_nodelay(true);
                let client = client_loop.clone();
                let logos_ref = Arc::clone(&shared_logos);
                let streams_ref = Arc::clone(&shared_streams);
                let headers_ref = Arc::clone(&shared_headers);
                tokio::spawn(async move {
                    let _ = handle_connection(stream, port, client, logos_ref, streams_ref, headers_ref).await;
                });
            }
        });

        Ok(Self {
            port,
            logos,
            streams,
            headers,
            stream_client,
        })
    }

    pub fn register_headers(&self, url: &str, headers: StreamHeaders) {
        self.headers.register(url, headers);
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

    /// Pre-warms neighbor HLS channels (+1, -1, +2) into RAM for instant Up/Down zapping.
    pub fn prewarm_channels(&self, handle: &tokio::runtime::Handle, urls: Vec<String>) {
        for url in urls.into_iter().take(3) {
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
            let headers = Arc::clone(&self.headers);
            let port = self.port;
            handle.spawn(async move {
                let _guard = PrewarmGuard {
                    cache: Arc::clone(&cache),
                    url: url.clone(),
                };
                let Ok(_permit) = cache.prewarm_sem.acquire().await else { return };
                let _ = prewarm_single_hls(&client, &cache, &headers, port, &url).await;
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
    headers_store: &HeaderStore,
    port: u16,
    channel_url: &str,
) -> Option<()> {
    let (hdrs, hk) = headers_store.resolve(channel_url, None, None);

    // Fast path: if static master manifest + variant plan are already cached within TTL,
    // refresh only the live media playlist(s) and newest live-edge segments!
    if cache.has_fresh(channel_url) {
        if let Some((variant_url, audio_url)) = cache.get_master_plan(channel_url) {
            if let Some(a_url) = audio_url {
                let _ = tokio::join!(
                    prewarm_media_rendition(client, cache, port, &variant_url, hdrs.as_ref(), hk.as_deref()),
                    prewarm_media_rendition(client, cache, port, &a_url, hdrs.as_ref(), hk.as_deref()),
                );
            } else {
                prewarm_media_rendition(client, cache, port, &variant_url, hdrs.as_ref(), hk.as_deref()).await;
            }
            return Some(());
        }
    }

    // 1. Fetch & cache root manifest (master or media)
    let resp = apply_headers(client.get(channel_url), hdrs.as_ref())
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
    let dynamic_session = is_master && has_dynamic_session_token(&text);
    let rewritten = rewrite_hls_manifest_with_context(
        &text,
        &final_url,
        port,
        if is_master { Some(channel_url) } else { None },
        hk.as_deref(),
    );
    cache.put(
        channel_url.to_string(),
        "application/vnd.apple.mpegurl".to_string(),
        rewritten.into_bytes(),
        if !is_master {
            MEDIA_MANIFEST_TTL
        } else if dynamic_session {
            DYNAMIC_MASTER_TTL
        } else {
            MASTER_TTL
        },
        !is_master || dynamic_session,
    );

    // 2. If master playlist, pick sweet-spot variant (+ default audio track)
    if is_master {
        let (variant_url, audio_group) = pick_fast_start_variant(&text, &final_url)?;
        let audio_url = audio_group
            .as_deref()
            .and_then(|g| pick_default_audio_rendition(&text, &final_url, g));
        if !dynamic_session {
            cache.put_master_plan(channel_url.to_string(), variant_url.clone(), audio_url.clone());
        }

        if let Some(a_url) = audio_url {
            let _ = tokio::join!(
                prewarm_media_rendition(client, cache, port, &variant_url, hdrs.as_ref(), hk.as_deref()),
                prewarm_media_rendition(client, cache, port, &a_url, hdrs.as_ref(), hk.as_deref()),
            );
        } else {
            prewarm_media_rendition(client, cache, port, &variant_url, hdrs.as_ref(), hk.as_deref()).await;
        }
    } else {
        prewarm_live_edge_assets(client, cache, &text, &final_url, hdrs.as_ref()).await;
    }

    Some(())
}

async fn prewarm_media_rendition(
    client: &Client,
    cache: &StreamCache,
    port: u16,
    media_url: &str,
    hdrs: Option<&StreamHeaders>,
    hk: Option<&str>,
) -> Option<()> {
    let resp = apply_headers(client.get(media_url), hdrs)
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
    let rewritten = rewrite_hls_manifest_with_context(&text, &final_url, port, None, hk);
    cache.put(
        media_url.to_string(),
        "application/vnd.apple.mpegurl".to_string(),
        rewritten.into_bytes(),
        MEDIA_MANIFEST_TTL,
        true,
    );
    prewarm_live_edge_assets(client, cache, &text, &final_url, hdrs).await;
    Some(())
}

async fn prewarm_live_edge_assets(
    client: &Client,
    cache: &StreamCache,
    media_text: &str,
    media_base: &Url,
    hdrs: Option<&StreamHeaders>,
) {
    let (init_uri, key_uris, seg_urls) = extract_live_edge_assets(media_text, media_base);

    let mut targets: Vec<String> = Vec::with_capacity(6);
    if let Some(u) = init_uri {
        targets.push(u);
    }
    for u in key_uris {
        if !targets.contains(&u) {
            targets.push(u);
        }
    }
    for u in seg_urls {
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
        let hdrs_c = hdrs.cloned();
        set.spawn(async move {
            let seg_resp = apply_headers(client_c.get(&seg_url), hdrs_c.as_ref())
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

/// Selects the balanced sweet-spot video variant matching `hls.js` (`startLevel: -1`,
/// `abrEwmaDefaultEstimate: 2_500_000`): filters out audio-only renditions when video exists,
/// prefers the highest-quality video variant <= `FAST_START_MAX_BPS` (~720p/1080p) to prevent
/// jarring 240p->1080p resolution-reset flickers, falling back to the lowest video variant.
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
                .unwrap_or(1_500_000);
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

    // Prefer the highest-bandwidth video variant within FAST_START_MAX_BPS (~2.8 Mbps);
    // otherwise pick the lowest-bandwidth video variant so startup stays fast and glitch-free.
    let under_cap = variants
        .iter()
        .filter(|v| v.bandwidth <= FAST_START_MAX_BPS)
        .max_by_key(|v| (v.bandwidth, v.height));
    let best = match under_cap {
        Some(v) => v,
        None => variants.iter().min_by_key(|v| (v.bandwidth, v.height))?,
    };
    Some((best.url.clone(), best.audio_group.clone()))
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
) -> (Option<String>, Vec<String>, Vec<String>) {
    let mut init_uri: Option<String> = None;
    let mut current_key: Option<String> = None;
    let mut target_dur: f64 = 4.0;
    let mut segments: Vec<(f64, String, Option<String>)> = Vec::new();
    let mut pending_dur: Option<f64> = None;
    let mut next_gap = false;

    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXT-X-TARGETDURATION:") {
            if let Ok(v) = rest.trim().parse::<f64>() {
                if v > 0.0 {
                    target_dur = v;
                }
            }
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
                current_key = None;
            } else if let Some(uri) = probe::extract_quoted_attr(line, "URI") {
                if let Ok(resolved) = base_url.join(&uri) {
                    current_key = Some(resolved.to_string());
                }
            }
            continue;
        }
        if line == "#EXT-X-GAP" {
            next_gap = true;
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTINF:") {
            let dur_str = rest.split(',').next().unwrap_or("").trim();
            let dur = dur_str.parse::<f64>().ok().filter(|v| *v > 0.0).unwrap_or(target_dur);
            pending_dur = Some(dur);
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some(dur) = pending_dur.take() {
            if !next_gap {
                if let Ok(resolved) = base_url.join(line) {
                    segments.push((dur, resolved.to_string(), current_key.clone()));
                }
            }
            next_gap = false;
        }
    }

    let mut key_uris: Vec<String> = Vec::new();
    let mut picked_segs: Vec<String> = Vec::new();
    if segments.is_empty() {
        if let Some(k) = current_key {
            key_uris.push(k);
        }
        return (init_uri, key_uris, picked_segs);
    }

    // Mirror app.js `clampSmoothWindowLatency` so pre-warmed segments hit RAM immediately
    // in BOTH Smooth mode (default) AND Live mode!
    let total_dur: f64 = segments.iter().map(|(d, _, _)| *d).sum();
    let td = target_dur.max(2.0);
    let eviction_safety = (td * 2.0).max(6.0);
    let min_floor = (td * 1.5).min(total_dur * 0.5);
    let desired_sync = (total_dur - eviction_safety).max(min_floor).min(20.0);

    let mut acc = 0.0;
    let mut smooth_idx = 0usize;
    for (idx, (dur, _, _)) in segments.iter().enumerate().rev() {
        acc += *dur;
        smooth_idx = idx;
        if acc >= desired_sync {
            break;
        }
    }

    let live_idx = segments.len().saturating_sub(2);
    let candidate_indices = [
        smooth_idx,
        (smooth_idx + 1).min(segments.len() - 1),
        live_idx,
    ];
    for idx in candidate_indices {
        let (_, ref seg_url, ref seg_key) = segments[idx];
        if let Some(k) = seg_key {
            if !key_uris.contains(k) {
                key_uris.push(k.clone());
            }
        }
        if !picked_segs.contains(seg_url) {
            picked_segs.push(seg_url.clone());
        }
    }

    (init_uri, key_uris, picked_segs)
}

async fn handle_connection(
    stream: TcpStream,
    port: u16,
    client: Client,
    logos: Arc<LogoStore>,
    streams: Arc<StreamCache>,
    headers_store: Arc<HeaderStore>,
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

    if parsed_req.path().starts_with("/dash/") {
        return handle_dash_asset(
            &mut writer,
            &client,
            &headers_store,
            &parsed_req,
            range_header.as_deref(),
            method == "HEAD",
        )
        .await;
    }

    let mut upstream_url = String::new();
    let mut master_url: Option<String> = None;
    let mut slot: Option<String> = None;
    let mut hk: Option<String> = None;
    let mut fresh = false;
    let mut hls_mode = false;

    for (k, v) in parsed_req.query_pairs() {
        match k.as_ref() {
            "url" => upstream_url = v.into_owned(),
            "master" => master_url = Some(v.into_owned()),
            "slot" => slot = Some(v.into_owned()),
            "hk" => hk = Some(v.into_owned()),
            "fresh" => fresh = v == "1" || v == "true",
            "mode" => hls_mode = v == "hls",
            _ => {}
        }
    }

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
                &headers_store,
                port,
                &upstream_url,
                master_url.as_deref(),
                slot.as_deref(),
                hk.as_deref(),
                fresh,
                hls_mode,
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

async fn handle_dash_asset(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    client: &Client,
    headers_store: &HeaderStore,
    parsed_req: &Url,
    range: Option<&str>,
    head_only: bool,
) -> std::io::Result<()> {
    // Route: /dash/<hk_or_0>/<b64_base_dir>/<relative_tail>[?query]
    let rest = parsed_req.path().trim_start_matches("/dash/");
    let Some((hk_seg, after_hk)) = rest.split_once('/') else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad DASH route").await;
    };
    let Some((b64_dir, tail)) = after_hk.split_once('/') else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad DASH base").await;
    };
    let Some(base_bytes) = b64url_decode(b64_dir) else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad base64").await;
    };
    let Ok(base_str) = String::from_utf8(base_bytes) else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad UTF-8").await;
    };
    let Ok(base_url) = Url::parse(&base_str) else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad base URL").await;
    };
    let rel_with_query = match parsed_req.query() {
        Some(q) if !q.is_empty() => format!("{}?{}", tail, q),
        _ => tail.to_string(),
    };
    let Ok(upstream) = base_url.join(&rel_with_query) else {
        return write_simple(writer, "400 Bad Request", "text/plain", b"Bad join").await;
    };

    let (hdrs, _) = headers_store.resolve(upstream.as_str(), Some(hk_seg), None);
    let mut req = apply_headers(client.get(upstream.as_str()), hdrs.as_ref());
    if let Some(r) = range {
        req = req.header("Range", r);
    }
    let mut resp = match req.send().await {
        Ok(r) => r,
        Err(_) => return write_simple(writer, "502 Bad Gateway", "text/plain", b"Upstream error").await,
    };
    let status = resp.status();
    if !status.is_success() {
        let status_line = format!("{} {}", status.as_u16(), status.canonical_reason().unwrap_or("Error"));
        return write_simple(writer, &status_line, "text/plain", b"").await;
    }
    let ct = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("application/octet-stream")
        .to_string();
    let mut header = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: {}\r\n",
        status.as_u16(),
        status.canonical_reason().unwrap_or("OK"),
        ct
    );
    if !resp.headers().contains_key("content-encoding") {
        if let Some(cl) = resp.content_length() {
            header.push_str(&format!("Content-Length: {}\r\n", cl));
        }
    }
    if let Some(cr) = resp.headers().get("content-range").and_then(|v| v.to_str().ok()) {
        header.push_str(&format!("Content-Range: {}\r\n", cr));
    }
    header.push_str("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n");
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

#[allow(clippy::too_many_arguments)]
async fn handle_stream(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    client: &Client,
    streams: &Arc<StreamCache>,
    headers_store: &HeaderStore,
    port: u16,
    url: &str,
    master_url: Option<&str>,
    slot: Option<&str>,
    hk: Option<&str>,
    fresh: bool,
    hls_mode: bool,
    range: Option<&str>,
    head_only: bool,
) -> std::io::Result<()> {
    if fresh {
        streams.clear_session_aliases_for(url);
        if let Some(m) = master_url {
            streams.clear_session_aliases_for(m);
        }
    }

    let (hdrs, mut effective_hk) = headers_store.resolve(url, hk, master_url);

    // Resolve active refreshed session URL if this media playlist belongs to a master with expiring tokens
    let mut effective_url = if !fresh {
        match (master_url, slot) {
            (Some(m), Some(s)) => streams.get_session_alias(m, s).unwrap_or_else(|| url.to_string()),
            _ => url.to_string(),
        }
    } else {
        url.to_string()
    };

    // Instant RAM cache hit for pre-warmed master manifests, media manifests, keys, & live segments!
    if !fresh && range.is_none() {
        if let Some((ct, cached_body)) = streams.get(&effective_url) {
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

    let send_upstream = |target_url: &str, req_hdrs: Option<&StreamHeaders>| {
        let mut req = apply_headers(client.get(target_url), req_hdrs);
        if let Some(r) = range {
            req = req.header("Range", r);
        }
        req.send()
    };

    let mut resp_res = send_upstream(&effective_url, hdrs.as_ref()).await;

    // SEAMLESS SESSION AUTO-RENEWAL:
    // If a variant/media playlist (e.g. Nimble `?nimblesessionid=...`, Flussonic `?token=...`,
    // Wowza `chunklist_w...`) expired with 401/403/404/410 or dropped connection, transparently
    // re-fetch the parent master playlist upstream, extract the brand-new session URL for this
    // exact variant slot, cache the alias, and retry seamlessly — hls.js never even drops a frame!
    let should_renew_session = match &resp_res {
        Err(_) => true,
        Ok(r) => matches!(r.status().as_u16(), 401 | 403 | 404 | 410),
    };
    if should_renew_session {
        if let (Some(m_url), Some(s_id)) = (master_url, slot) {
            if let Some(renewed_url) =
                refresh_master_slot(client, streams, hdrs.as_ref(), m_url, s_id).await
            {
                effective_url = renewed_url;
                resp_res = send_upstream(&effective_url, hdrs.as_ref()).await;
            }
        }
    }

    // Live browser User-Agent fallback (matching probe.rs) when a server blocks ExoPlayer UA
    // with 401/403/406 and no explicit custom UA was registered.
    let should_try_browser_ua = hdrs.as_ref().and_then(|h| h.user_agent.as_ref()).is_none()
        && matches!(&resp_res, Ok(r) if matches!(r.status().as_u16(), 401 | 403 | 406));
    if should_try_browser_ua {
        let fallback = StreamHeaders {
            user_agent: Some(probe::BROWSER_USER_AGENT.to_string()),
            referer: hdrs.as_ref().and_then(|h| h.referer.clone()),
        };
        if let Ok(fb_resp) = send_upstream(&effective_url, Some(&fallback)).await {
            if fb_resp.status().is_success() {
                headers_store.register(url, fallback.clone());
                if let Some(m) = master_url {
                    headers_store.register(m, fallback.clone());
                }
                effective_hk = Some(fnv1a_hex(url));
                resp_res = Ok(fb_resp);
            }
        }
    }

    let mut resp = match resp_res {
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

    // CRITICAL: Capture original Content-Length & Content-Range BEFORE any `resp.chunk().await`!
    // In reqwest/hyper, `resp.content_length()` returns the REMAINING unread body size, so reading
    // a sniff chunk shrinks it (e.g. to `0` for 16-byte AES-128 keys or `total - first_chunk.len()`
    // for binary segments served with `application/octet-stream` or `text/plain`).
    let orig_content_length = if resp.headers().contains_key("content-encoding") {
        None
    } else {
        resp.content_length()
    };
    let content_range = resp
        .headers()
        .get("content-range")
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);

    let ct_lower = content_type.to_lowercase();
    let path_lower = final_url.path().to_lowercase();
    let looks_like_hls = ct_lower.contains("mpegurl")
        || path_lower.ends_with(".m3u8")
        || path_lower.ends_with(".m3u");
    let looks_like_dash = ct_lower.contains("dash+xml") || path_lower.ends_with(".mpd");
    let known_binary_asset = is_known_non_manifest_path(&path_lower)
        || orig_content_length == Some(16);

    // Fast-fail for hls.js root manifest probe (`&mode=hls`): never let hls.js hang for 8s
    // downloading an infinite live `.ts`/`.mp3` or `.mpd` stream as text!
    if hls_mode && !looks_like_hls && (looks_like_dash || ct_lower.starts_with("video/") || ct_lower.starts_with("audio/")) {
        return write_simple(writer, "415 Unsupported Media Type", "text/plain", b"Not HLS").await;
    }

    if looks_like_dash && !hls_mode {
        let bytes = match resp.bytes().await {
            Ok(b) if b.len() <= 2_000_000 => b,
            _ => return write_simple(writer, "502 Bad Gateway", "text/plain", b"").await,
        };
        return write_dash_response(writer, port, &final_url, &bytes, effective_hk.as_deref(), head_only).await;
    }

    // Also sniff extensionless/text-typed responses (e.g. /live/stream.php) for #EXTM3U or <MPD
    // so relative URIs are rewritten cleanly instead of 404ing against localhost.
    // Never sniff known media/key/subtitle assets (`.key`, `.ts`, `.m4s`, 16-byte AES keys).
    let maybe_sniff = !looks_like_hls
        && !looks_like_dash
        && !known_binary_asset
        && !head_only
        && range.is_none()
        && !ct_lower.starts_with("video/")
        && !ct_lower.starts_with("audio/")
        && orig_content_length.map(|n| n <= 1_500_000).unwrap_or(true);

    if looks_like_hls {
        let bytes = match resp.bytes().await {
            Ok(b) if b.len() <= 2_000_000 => b,
            _ => return write_simple(writer, "502 Bad Gateway", "text/plain", b"").await,
        };
        return write_maybe_hls_response(
            writer,
            client,
            streams,
            port,
            url,
            &final_url,
            &content_type,
            &bytes,
            hdrs.as_ref(),
            effective_hk.as_deref(),
            hls_mode,
            head_only,
        )
        .await;
    }

    if maybe_sniff {
        match resp.chunk().await {
            Ok(Some(first_chunk)) => {
                let trimmed_start = first_chunk
                    .iter()
                    .position(|b| !b.is_ascii_whitespace())
                    .map(|i| &first_chunk[i..])
                    .unwrap_or(&[]);
                let head_str = String::from_utf8_lossy(&trimmed_start[..trimmed_start.len().min(256)]);

                if trimmed_start.starts_with(b"#EXTM3U") {
                    let mut buf = Vec::with_capacity(first_chunk.len() + 8192);
                    buf.extend_from_slice(&first_chunk);
                    while let Ok(Some(chunk)) = resp.chunk().await {
                        if buf.len() + chunk.len() > 2_000_000 {
                            break;
                        }
                        buf.extend_from_slice(&chunk);
                    }
                    return write_maybe_hls_response(
                        writer,
                        client,
                        streams,
                        port,
                        url,
                        &final_url,
                        &content_type,
                        &buf,
                        hdrs.as_ref(),
                        effective_hk.as_deref(),
                        hls_mode,
                        false,
                    )
                    .await;
                }

                if hls_mode {
                    return write_simple(writer, "415 Unsupported Media Type", "text/plain", b"Not HLS").await;
                }

                if head_str.contains("<MPD") {
                    let mut buf = Vec::with_capacity(first_chunk.len() + 8192);
                    buf.extend_from_slice(&first_chunk);
                    while let Ok(Some(chunk)) = resp.chunk().await {
                        if buf.len() + chunk.len() > 2_000_000 {
                            break;
                        }
                        buf.extend_from_slice(&chunk);
                    }
                    return write_dash_response(writer, port, &final_url, &buf, effective_hk.as_deref(), false).await;
                }

                // Direct non-HLS stream — write the ORIGINAL pre-read Content-Length,
                // then stream the already-read first chunk + remaining chunks cleanly.
                let mut header = format!(
                    "HTTP/1.1 {} {}\r\nContent-Type: {}\r\n",
                    status.as_u16(),
                    status.canonical_reason().unwrap_or("OK"),
                    content_type
                );
                if let Some(cl) = orig_content_length {
                    header.push_str(&format!("Content-Length: {}\r\n", cl));
                }
                if let Some(ref cr) = content_range {
                    header.push_str(&format!("Content-Range: {}\r\n", cr));
                }
                header.push_str("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n");
                writer.write_all(header.as_bytes()).await?;
                if writer.write_all(&first_chunk).await.is_ok() {
                    while let Ok(Some(chunk)) = resp.chunk().await {
                        if writer.write_all(&chunk).await.is_err() {
                            break;
                        }
                    }
                }
                return Ok(());
            }
            Ok(None) => {
                if hls_mode {
                    return write_simple(writer, "415 Unsupported Media Type", "text/plain", b"Not HLS").await;
                }
                let status_line = format!(
                    "{} {}",
                    status.as_u16(),
                    status.canonical_reason().unwrap_or("OK")
                );
                return write_simple(writer, &status_line, &content_type, b"").await;
            }
            Err(_) => {
                return write_simple(writer, "502 Bad Gateway", "text/plain", b"Upstream read error").await;
            }
        }
    }

    if hls_mode {
        return write_simple(writer, "415 Unsupported Media Type", "text/plain", b"Not HLS").await;
    }

    let status_line = format!(
        "HTTP/1.1 {} {}\r\n",
        status.as_u16(),
        status.canonical_reason().unwrap_or("OK")
    );
    let mut header = status_line;
    header.push_str(&format!("Content-Type: {}\r\n", content_type));
    // Never forward upstream Content-Length if response was compressed/decoded transparently
    if let Some(cl) = orig_content_length {
        header.push_str(&format!("Content-Length: {}\r\n", cl));
    }
    if let Some(ref cr) = content_range {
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

fn is_known_non_manifest_path(path_lower: &str) -> bool {
    const EXTS: &[&str] = &[
        ".key", ".ts", ".m2ts", ".m4s", ".mp4", ".m4v", ".m4a",
        ".aac", ".mp3", ".ogg", ".webm", ".vtt", ".srt",
        ".jpg", ".jpeg", ".png", ".webp",
    ];
    EXTS.iter().any(|ext| path_lower.ends_with(ext))
}

async fn refresh_master_slot(
    client: &Client,
    streams: &StreamCache,
    hdrs: Option<&StreamHeaders>,
    master_url: &str,
    slot: &str,
) -> Option<String> {
    let resp = apply_headers(client.get(master_url), hdrs)
        .timeout(Duration::from_secs(7))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let final_url = resp.url().clone();
    let bytes = resp.bytes().await.ok()?;
    if bytes.len() > 1_500_000 {
        return None;
    }
    let text = String::from_utf8_lossy(&bytes);
    if !text.trim_start().starts_with("#EXTM3U") {
        return None;
    }
    let fresh_url = extract_master_slot_url(&text, &final_url, slot)?;
    streams.set_session_alias(master_url, slot, fresh_url.clone());
    Some(fresh_url)
}

#[allow(clippy::too_many_arguments)]
async fn write_maybe_hls_response(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    client: &Client,
    streams: &Arc<StreamCache>,
    port: u16,
    url: &str,
    final_url: &Url,
    content_type: &str,
    bytes: &[u8],
    hdrs: Option<&StreamHeaders>,
    hk: Option<&str>,
    hls_mode: bool,
    head_only: bool,
) -> std::io::Result<()> {
    let text = String::from_utf8_lossy(bytes);
    if text.trim_start().starts_with("#EXTM3U") {
        let is_master = text.contains("#EXT-X-STREAM-INF");
        let dynamic_session = is_master && has_dynamic_session_token(&text);
        let rewritten = rewrite_hls_manifest_with_context(
            &text,
            final_url,
            port,
            if is_master { Some(url) } else { None },
            hk,
        );
        let out = rewritten.as_bytes();
        // Never cache dynamic-session master playlists (`nimblesessionid=`, `token=`, etc.)
        // on live requests so reconnects always receive fresh tokens.
        if is_master && !dynamic_session {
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
            // Speculative zero-latency overlap while hls.js parses this manifest:
            //  - Master playlist -> prefetch sweet-spot video + default audio media playlists
            //  - Media playlist  -> prefetch tiny AES-128 keys & fMP4 init maps (16 B – 2 KB)
            if is_master {
                if let Some((variant_url, audio_group)) = pick_fast_start_variant(&text, final_url) {
                    let audio_url = audio_group
                        .as_deref()
                        .and_then(|g| pick_default_audio_rendition(&text, final_url, g));
                    let client_c = client.clone();
                    let cache_c = Arc::clone(streams);
                    let hdrs_c = hdrs.cloned();
                    let hk_c = hk.map(str::to_string);
                    tokio::spawn(async move {
                        let prefetch_pl = |u: String| {
                            let cl = client_c.clone();
                            let ca = Arc::clone(&cache_c);
                            let h = hdrs_c.clone();
                            let hkv = hk_c.clone();
                            async move {
                                if ca.has_fresh(&u) {
                                    return;
                                }
                                let Ok(r) = apply_headers(cl.get(&u), h.as_ref())
                                    .timeout(Duration::from_secs(5))
                                    .send()
                                    .await else { return };
                                if !r.status().is_success() {
                                    return;
                                }
                                let fu = r.url().clone();
                                let Ok(b) = r.bytes().await else { return };
                                if b.len() > 1_000_000 {
                                    return;
                                }
                                let t = String::from_utf8_lossy(&b);
                                if !t.trim_start().starts_with("#EXTM3U") {
                                    return;
                                }
                                let rew = rewrite_hls_manifest_with_context(&t, &fu, port, None, hkv.as_deref());
                                ca.put(u, "application/vnd.apple.mpegurl".to_string(), rew.into_bytes(), MEDIA_MANIFEST_TTL, true);
                                // Also prefetch tiny keys/init maps for instant decrypt on first segment!
                                let (init_u, key_us, _) = extract_live_edge_assets(&t, &fu);
                                prefetch_small_assets(&cl, &ca, h.as_ref(), init_u, key_us).await;
                            }
                        };
                        if let Some(a_url) = audio_url {
                            let _ = tokio::join!(prefetch_pl(variant_url), prefetch_pl(a_url));
                        } else {
                            prefetch_pl(variant_url).await;
                        }
                    });
                }
            } else {
                let (init_uri, key_uris, _) = extract_live_edge_assets(&text, final_url);
                if init_uri.is_some() || !key_uris.is_empty() {
                    let client_c = client.clone();
                    let cache_c = Arc::clone(streams);
                    let hdrs_c = hdrs.cloned();
                    tokio::spawn(async move {
                        prefetch_small_assets(&client_c, &cache_c, hdrs_c.as_ref(), init_uri, key_uris).await;
                    });
                }
            }
        }
        return Ok(());
    }
    if hls_mode {
        return write_simple(writer, "415 Unsupported Media Type", "text/plain", b"Not HLS").await;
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
        writer.write_all(bytes).await?;
    }
    Ok(())
}

async fn prefetch_small_assets(
    client: &Client,
    cache: &StreamCache,
    hdrs: Option<&StreamHeaders>,
    init_uri: Option<String>,
    key_uris: Vec<String>,
) {
    let mut urls: Vec<String> = Vec::with_capacity(3);
    if let Some(u) = init_uri {
        urls.push(u);
    }
    for k in key_uris.into_iter().take(2) {
        if !urls.contains(&k) {
            urls.push(k);
        }
    }
    let mut set = tokio::task::JoinSet::new();
    for u in urls {
        if cache.has_fresh(&u) {
            continue;
        }
        let cl = client.clone();
        let h = hdrs.cloned();
        set.spawn(async move {
            let resp = apply_headers(cl.get(&u), h.as_ref())
                .timeout(Duration::from_secs(4))
                .send()
                .await
                .ok()?;
            if !resp.status().is_success() {
                return None;
            }
            let ct = resp
                .headers()
                .get("content-type")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("application/octet-stream")
                .to_string();
            let b = resp.bytes().await.ok()?;
            if b.is_empty() || b.len() > 256 * 1024 {
                return None;
            }
            Some((u, ct, b.to_vec()))
        });
    }
    while let Some(res) = set.join_next().await {
        if let Ok(Some((u, ct, bytes))) = res {
            cache.put(u, ct, bytes, SEGMENT_TTL, false);
        }
    }
}

async fn write_dash_response(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    port: u16,
    final_url: &Url,
    bytes: &[u8],
    hk: Option<&str>,
    head_only: bool,
) -> std::io::Result<()> {
    let text = String::from_utf8_lossy(bytes);
    let rewritten = rewrite_dash_manifest(&text, final_url, port, hk);
    let out = rewritten.as_bytes();
    let header = format!(
        "HTTP/1.1 200 OK\r\n\
         Content-Type: application/dash+xml\r\n\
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
    Ok(())
}

pub fn has_dynamic_session_token(manifest: &str) -> bool {
    let lower = manifest.to_ascii_lowercase();
    lower.contains("nimblesessionid=")
        || lower.contains("wmsauthsign=")
        || lower.contains("token=")
        || lower.contains("tkn=")
        || lower.contains("hdnts=")
        || lower.contains("sessionid=")
        || lower.contains("session=")
        || lower.contains("sid=")
        || lower.contains("jwt=")
        || lower.contains("auth=")
        || lower.contains("sig=")
        || lower.contains("signature=")
        || lower.contains("hmac=")
        || lower.contains("policy=")
        || lower.contains("expires=")
}

pub fn rewrite_hls_manifest(manifest: &str, base_url: &Url, port: u16) -> String {
    rewrite_hls_manifest_with_context(manifest, base_url, port, None, None)
}

pub fn rewrite_hls_manifest_with_context(
    manifest: &str,
    base_url: &Url,
    port: u16,
    master_url: Option<&str>,
    hk: Option<&str>,
) -> String {
    let mut out = String::with_capacity(manifest.len() + 512);
    let mut expect_variant_uri = false;
    let mut variant_idx: usize = 0;
    let mut media_idx: usize = 0;

    for raw_line in manifest.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            out.push('\n');
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.starts_with("#EXT-X-STREAM-INF") {
                expect_variant_uri = true;
            }
            if trimmed.contains("URI=\"") {
                let is_media_tag = master_url.is_some() && trimmed.starts_with("#EXT-X-MEDIA:");
                let media_slot = if is_media_tag {
                    let s = format!("m{}", media_idx);
                    media_idx += 1;
                    Some(s)
                } else {
                    None
                };
                out.push_str(&rewrite_uri_attributes(
                    trimmed,
                    base_url,
                    port,
                    if is_media_tag { master_url } else { None },
                    media_slot.as_deref(),
                    hk,
                ));
            } else {
                out.push_str(trimmed);
            }
            out.push('\n');
            continue;
        }
        if let Ok(resolved) = base_url.join(trimmed) {
            if expect_variant_uri {
                expect_variant_uri = false;
                let v_slot = format!("v{}", variant_idx);
                variant_idx += 1;
                out.push_str(&proxy_stream_url_opts(
                    port,
                    resolved.as_str(),
                    master_url,
                    master_url.map(|_| v_slot.as_str()),
                    hk,
                ));
            } else {
                out.push_str(&proxy_stream_url_opts(port, resolved.as_str(), None, None, hk));
            }
        } else {
            expect_variant_uri = false;
            out.push_str(trimmed);
        }
        out.push('\n');
    }
    out
}

pub fn extract_master_slot_url(manifest: &str, base_url: &Url, wanted_slot: &str) -> Option<String> {
    let mut expect_variant_uri = false;
    let mut variant_idx: usize = 0;
    let mut media_idx: usize = 0;
    let mut first_variant: Option<String> = None;

    for raw_line in manifest.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.starts_with("#EXT-X-STREAM-INF") {
                expect_variant_uri = true;
            } else if trimmed.starts_with("#EXT-X-MEDIA:") && trimmed.contains("URI=\"") {
                let slot_name = format!("m{}", media_idx);
                media_idx += 1;
                if slot_name == wanted_slot {
                    if let Some(uri) = probe::extract_quoted_attr(trimmed, "URI") {
                        return base_url.join(&uri).ok().map(|u| u.to_string());
                    }
                }
            }
            continue;
        }
        if expect_variant_uri {
            expect_variant_uri = false;
            let slot_name = format!("v{}", variant_idx);
            variant_idx += 1;
            if let Ok(resolved) = base_url.join(trimmed) {
                let s = resolved.to_string();
                if first_variant.is_none() {
                    first_variant = Some(s.clone());
                }
                if slot_name == wanted_slot {
                    return Some(s);
                }
            }
        }
    }
    if wanted_slot.starts_with('v') {
        first_variant
    } else {
        None
    }
}

fn rewrite_uri_attributes(
    line: &str,
    base_url: &Url,
    port: u16,
    master_url: Option<&str>,
    slot: Option<&str>,
    hk: Option<&str>,
) -> String {
    let mut out = String::with_capacity(line.len() + 64);
    let mut rest = line;
    while let Some(pos) = rest.find("URI=\"") {
        let val_start = pos + 5;
        out.push_str(&rest[..val_start]);
        let after = &rest[val_start..];
        let Some(rel_end) = after.find('"') else {
            out.push_str(after);
            return out;
        };
        let uri_val = &after[..rel_end];
        if let Ok(resolved) = base_url.join(uri_val) {
            out.push_str(&proxy_stream_url_opts(
                port,
                resolved.as_str(),
                master_url,
                slot,
                hk,
            ));
        } else {
            out.push_str(uri_val);
        }
        out.push('"');
        rest = &after[rel_end + 1..];
    }
    out.push_str(rest);
    out
}

pub fn rewrite_dash_manifest(mpd: &str, final_url: &Url, port: u16, hk: Option<&str>) -> String {
    let hk_seg = hk.filter(|s| !s.is_empty()).unwrap_or("0");
    let mut dir_url = final_url.clone();
    dir_url.set_query(None);
    dir_url.set_fragment(None);
    if let Ok(joined) = dir_url.join("./") {
        dir_url = joined;
    }
    let proxy_base = format!(
        "http://127.0.0.1:{}/dash/{}/{}/",
        port,
        hk_seg,
        b64url_encode(dir_url.as_str().as_bytes())
    );

    // If manifest already has an absolute http(s) <BaseURL>, proxy it; otherwise inject <BaseURL>
    // right after <MPD ...> so GStreamer's dashdemux2 resolves relative segments via localhost proxy.
    if let Some(start) = mpd.find("<BaseURL>") {
        if let Some(rel_end) = mpd[start + 9..].find("</BaseURL>") {
            let existing = mpd[start + 9..start + 9 + rel_end].trim();
            if let Ok(resolved) = final_url.join(existing) {
                let mut r_str = resolved.to_string();
                if !r_str.ends_with('/') {
                    r_str.push('/');
                }
                let proxied = format!(
                    "http://127.0.0.1:{}/dash/{}/{}/",
                    port,
                    hk_seg,
                    b64url_encode(r_str.as_bytes())
                );
                let mut out = String::with_capacity(mpd.len() + 128);
                out.push_str(&mpd[..start + 9]);
                out.push_str(&proxied);
                out.push_str(&mpd[start + 9 + rel_end..]);
                return out;
            }
        }
    }

    if let Some(mpd_pos) = mpd.find("<MPD") {
        if let Some(gt_rel) = mpd[mpd_pos..].find('>') {
            let insert_at = mpd_pos + gt_rel + 1;
            let mut out = String::with_capacity(mpd.len() + proxy_base.len() + 32);
            out.push_str(&mpd[..insert_at]);
            out.push_str("<BaseURL>");
            out.push_str(&proxy_base);
            out.push_str("</BaseURL>");
            out.push_str(&mpd[insert_at..]);
            return out;
        }
    }
    mpd.to_string()
}

pub fn proxy_stream_url(port: u16, upstream: &str) -> String {
    proxy_stream_url_opts(port, upstream, None, None, None)
}

fn proxy_stream_url_opts(
    port: u16,
    upstream: &str,
    master_url: Option<&str>,
    slot: Option<&str>,
    hk: Option<&str>,
) -> String {
    let mut out = format!("http://127.0.0.1:{}/stream?url={}", port, percent_encode(upstream));
    if let (Some(m), Some(s)) = (master_url, slot) {
        out.push_str("&master=");
        out.push_str(&percent_encode(m));
        out.push_str("&slot=");
        out.push_str(s);
    }
    if let Some(k) = hk {
        if !k.is_empty() && k != "0" {
            out.push_str("&hk=");
            out.push_str(k);
        }
    }
    out
}

fn b64url_encode(input: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut out = String::with_capacity((input.len() * 4).div_ceil(3));
    let mut i = 0;
    while i < input.len() {
        let b0 = input[i] as u32;
        let b1 = if i + 1 < input.len() { input[i + 1] as u32 } else { 0 };
        let b2 = if i + 2 < input.len() { input[i + 2] as u32 } else { 0 };
        let triple = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((triple >> 18) & 0x3F) as usize] as char);
        out.push(TABLE[((triple >> 12) & 0x3F) as usize] as char);
        if i + 1 < input.len() {
            out.push(TABLE[((triple >> 6) & 0x3F) as usize] as char);
        }
        if i + 2 < input.len() {
            out.push(TABLE[(triple & 0x3F) as usize] as char);
        }
        i += 3;
    }
    out
}

fn b64url_decode(input: &str) -> Option<Vec<u8>> {
    let mut vals = Vec::with_capacity(input.len());
    for b in input.bytes() {
        let v = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'-' => 62,
            b'_' => 63,
            b'=' => continue,
            _ => return None,
        };
        vals.push(v);
    }
    let mut out = Vec::with_capacity((vals.len() * 3) / 4);
    let mut i = 0;
    while i + 1 < vals.len() {
        let a = vals[i] as u32;
        let b = vals[i + 1] as u32;
        out.push(((a << 2) | (b >> 4)) as u8);
        if i + 2 < vals.len() {
            let c = vals[i + 2] as u32;
            out.push((((b & 0x0F) << 4) | (c >> 2)) as u8);
            if i + 3 < vals.len() {
                let d = vals[i + 3] as u32;
                out.push((((c & 0x03) << 6) | d) as u8);
            }
        }
        i += 4;
    }
    Some(out)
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
    fn picks_sweet_spot_video_variant_and_default_audio_matching_hlsjs() {
        let base = Url::parse("https://cdn.example.com/live/master.m3u8").unwrap();
        let master = "#EXTM3U\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Alt\",URI=\"audio_alt.m3u8\"\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Main\",DEFAULT=YES,URI=\"audio_main.m3u8\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\n\
            audio_only.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=3840x2160,AUDIO=\"aud\"\n\
            4k.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,AUDIO=\"aud\"\n\
            1080p.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,AUDIO=\"aud\"\n\
            360p.m3u8\n";
        let (picked, audio_group) = pick_fast_start_variant(master, &base).unwrap();
        // Picks 1080p (<= 2.8 Mbps sweet spot) rather than blurry 360p or heavy 4K!
        assert_eq!("https://cdn.example.com/live/1080p.m3u8", picked);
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

    #[test]
    fn master_rewrite_tags_session_slots_and_extracts_refreshed_variant() {
        let master_url = "https://app.ncare.live/ch/playlist.m3u8";
        let base = Url::parse(master_url).unwrap();
        let m1 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nchunks.m3u8?nimblesessionid=111\n";
        assert!(has_dynamic_session_token(m1));
        let rewritten = rewrite_hls_manifest_with_context(m1, &base, 45678, Some(master_url), Some("abcd1234"));
        assert!(rewritten.contains("&master=https%3A%2F%2Fapp.ncare.live%2Fch%2Fplaylist.m3u8&slot=v0&hk=abcd1234"));

        let m2 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nchunks.m3u8?nimblesessionid=222\n";
        let fresh = extract_master_slot_url(m2, &base, "v0").unwrap();
        assert_eq!("https://app.ncare.live/ch/chunks.m3u8?nimblesessionid=222", fresh);
    }

    #[test]
    fn dash_mpd_injects_proxy_base_url_and_base64_roundtrips() {
        let mpd = "<?xml version=\"1.0\"?><MPD type=\"dynamic\"><Period><AdaptationSet/></Period></MPD>";
        let url = Url::parse("https://cdn.example.com/live/ch1/manifest.mpd?auth=1").unwrap();
        let out = rewrite_dash_manifest(mpd, &url, 45678, None);
        assert!(out.contains("<BaseURL>http://127.0.0.1:45678/dash/0/"));
        let start = out.find("/dash/0/").unwrap() + 8;
        let end = out[start..].find('/').unwrap() + start;
        let decoded = String::from_utf8(b64url_decode(&out[start..end]).unwrap()).unwrap();
        assert_eq!("https://cdn.example.com/live/ch1/", decoded);
    }

    #[test]
    fn dynamic_session_tokens_cover_pluto_jwt_sid_and_tkn() {
        assert!(has_dynamic_session_token("playlist.m3u8?sid=abc&jwt=xyz"));
        assert!(has_dynamic_session_token("0_1/index.m3u8?tkn=2898507491"));
        assert!(has_dynamic_session_token("live.m3u8?hmac=deadbeef"));
        assert!(!has_dynamic_session_token("1080p/index.m3u8"));
    }

    #[test]
    fn smooth_prewarm_selects_clamped_start_segment_and_live_edge() {
        let base = Url::parse("https://cdn.example.com/live/media.m3u8").unwrap();
        // Pluto TV anatomy: 5 x 5s = 25s window -> smooth sync clamps to 15s -> seg[2]!
        let pluto = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n\
            #EXT-X-KEY:METHOD=AES-128,URI=\"k0.key\"\n#EXTINF:5,\ns0.ts\n\
            #EXTINF:5,\ns1.ts\n\
            #EXT-X-KEY:METHOD=AES-128,URI=\"k2.key\"\n#EXTINF:5,\ns2.ts\n\
            #EXTINF:5,\ns3.ts\n\
            #EXTINF:5,\ns4.ts\n";
        let (_, keys, segs) = extract_live_edge_assets(pluto, &base);
        assert_eq!("https://cdn.example.com/live/s2.ts", segs[0]);
        assert!(segs.contains(&"https://cdn.example.com/live/s3.ts".to_string()));
        assert!(keys.contains(&"https://cdn.example.com/live/k2.key".to_string()));
    }

    #[tokio::test]
    async fn proxy_preserves_full_content_length_for_aes_keys_and_sniffed_binary_segments() {
        // Mock upstream server serving:
        //  - /aes.key         -> 16-byte AES-128 key as application/octet-stream
        //  - /getkey          -> extensionless 16-byte AES-128 key as application/octet-stream
        //  - /rawblob         -> extensionless 40960-byte binary payload as text/plain (forces maybe_sniff!)
        //  - /seg.ts          -> 40960-byte TS segment as text/plain; charset=utf-8 (Telewebion CDN case)
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_port = listener.local_addr().unwrap().port();
        let key_bytes: Vec<u8> = (0u8..16).collect();
        let seg_bytes: Vec<u8> = (0..40960).map(|i| ((i * 13 + 7) & 0xFF) as u8).collect();
        let key_c = key_bytes.clone();
        let seg_c = seg_bytes.clone();

        tokio::spawn(async move {
            loop {
                let Ok((mut sock, _)) = listener.accept().await else { break };
                let key_r = key_c.clone();
                let seg_r = seg_c.clone();
                tokio::spawn(async move {
                    let mut br = BufReader::new(&mut sock);
                    let mut req_line = String::new();
                    if br.read_line(&mut req_line).await.unwrap_or(0) == 0 {
                        return;
                    }
                    loop {
                        let mut h = String::new();
                        let n = br.read_line(&mut h).await.unwrap_or(0);
                        if n == 0 || h == "\r\n" || h == "\n" {
                            break;
                        }
                    }
                    let path = req_line.split_whitespace().nth(1).unwrap_or("/");
                    let (ct, body): (&str, &[u8]) = match path {
                        "/aes.key" | "/getkey" => ("application/octet-stream", &key_r),
                        "/rawblob" | "/seg.ts" => ("text/plain; charset=utf-8", &seg_r),
                        _ => ("text/plain", b"not found"),
                    };
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: {}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        ct,
                        body.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(body).await;
                });
            }
        });

        let dir = tempdir().unwrap();
        let proxy = LocalProxy::start(dir.path().to_path_buf()).await.unwrap();
        let client = Client::new();

        for (path, expected) in [
            ("/aes.key", &key_bytes),
            ("/getkey", &key_bytes),
            ("/rawblob", &seg_bytes),
            ("/seg.ts", &seg_bytes),
        ] {
            let upstream = format!("http://127.0.0.1:{}{}", mock_port, path);
            let proxied = proxy_stream_url(proxy.port, &upstream);
            let resp = client.get(&proxied).send().await.unwrap();
            assert_eq!(200, resp.status().as_u16(), "path {}", path);
            assert_eq!(
                Some(expected.len() as u64),
                resp.content_length(),
                "wrong Content-Length for {}",
                path
            );
            let got = resp.bytes().await.unwrap();
            assert_eq!(expected.as_slice(), got.as_ref(), "body mismatch for {}", path);
        }
    }
}
