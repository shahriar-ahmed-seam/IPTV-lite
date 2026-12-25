use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};
use std::time::Duration;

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
        // Prevent any media indexer (Android/Linux/KDE/GNOME) from scanning this directory.
        let _ = fs::write(bin_dir.join(".nomedia"), b"");

        // Clean up any legacy raw image files in `data_dir/logos` so they never show in desktop gallery.
        let legacy_dir = data_dir.join("logos");
        if legacy_dir.exists() {
            let _ = fs::remove_dir_all(&legacy_dir);
        }

        let client = Client::builder()
            .user_agent("Mozilla/5.0")
            .connect_timeout(Duration::from_millis(2500))
            .timeout(Duration::from_secs(4))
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

        // Tier 1: RAM cache (<0.05 ms)
        if let Ok(ram) = self.ram.read() {
            if let Some(hit) = ram.get(&key) {
                return Some(hit.clone());
            }
        }

        // Fast-fail known broken logo URLs for this session (<0.05 ms)
        if let Ok(failed) = self.failed.read() {
            if failed.contains(&key) {
                return None;
            }
        }

        // Tier 2: Opaque `.tlg` binary file on disk (<0.2 ms)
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

        // Tier 3: Fast async network fetch -> encode to `.tlg` opaque binary -> store in RAM + disk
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
            // Not a valid image (e.g., HTML error page)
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
                // Evict ~25% cleanly to keep RAM bounded on long sessions.
                let keys_to_drop: Vec<String> = ram.keys().take(MAX_RAM_LOGOS / 4).cloned().collect();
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

/// Encodes image bytes into Tarango's opaque `.tlg` binary format (`TRGLOGO1` + mime + XOR mask)
/// so desktop/OS photo galleries & file indexers never recognize cached logos as gallery images.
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
        1 // image/png
    } else if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        2 // image/jpeg
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        3 // image/webp
    } else if bytes.starts_with(b"GIF8") {
        4 // image/gif
    } else {
        let head = String::from_utf8_lossy(&bytes[..bytes.len().min(128)]);
        if head.trim_start().starts_with("<svg") || head.contains("<svg") {
            5 // image/svg+xml
        } else {
            0 // unknown / HTML error page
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
///     CORS headers, and automatic HLS URI rewriting.
///  2. `/logo?url=...`   — blazing-fast RAM + opaque `.tlg` binary disk cache (invisible to OS galleries).
#[derive(Clone)]
pub struct LocalProxy {
    pub port: u16,
    logos: Arc<LogoStore>,
}

impl LocalProxy {
    pub async fn start(data_dir: PathBuf) -> std::io::Result<Self> {
        let logos = LogoStore::new(&data_dir);

        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let port = listener.local_addr()?.port();

        let stream_client = Client::builder()
            .user_agent(probe::USER_AGENT)
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(20))
            .pool_max_idle_per_host(16)
            .redirect(reqwest::redirect::Policy::limited(8))
            .build()
            .expect("failed to build proxy client");

        let shared_logos = Arc::clone(&logos);
        tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else { continue };
                let client = stream_client.clone();
                let logos_ref = Arc::clone(&shared_logos);
                tokio::spawn(async move {
                    let _ = handle_connection(stream, port, client, logos_ref).await;
                });
            }
        });

        Ok(Self { port, logos })
    }

    /// Pre-warms logos into RAM & opaque `.tlg` binary cache in parallel without blocking UI.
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
}

async fn handle_connection(
    stream: TcpStream,
    port: u16,
    client: Client,
    logos: Arc<LogoStore>,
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

    // Send `Cache-Control: no-store` so WebKitGTK never dumps raw PNG/JPEG copies into WebKitCache;
    // Tarango's own Rust RAM + `.tlg` binary disk cache serves repeats in <0.1ms!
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
    port: u16,
    url: &str,
    range: Option<&str>,
    head_only: bool,
) -> std::io::Result<()> {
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
            let rewritten = rewrite_hls_manifest(&text, &final_url, port);
            let out = rewritten.as_bytes();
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
}
