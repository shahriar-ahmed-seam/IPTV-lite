use std::fs;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use reqwest::Client;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use url::Url;

use crate::probe;

const MAX_LOGO_BYTES: usize = 1_500_000;

/// Lightweight localhost-only HTTP proxy for:
///  1. `/stream?url=...` — proxies IPTV HLS manifests & segments with ExoPlayer User-Agent,
///     CORS headers, and automatic HLS URI rewriting so every stream working on Android plays smoothly.
///  2. `/logo?url=...`   — disk-cached channel logo proxy (matching Android LogoLoader.java).
pub struct LocalProxy {
    pub port: u16,
}

impl LocalProxy {
    pub async fn start(data_dir: PathBuf) -> std::io::Result<Self> {
        let logos_dir = data_dir.join("logos");
        let _ = fs::create_dir_all(&logos_dir);

        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let port = listener.local_addr()?.port();

        let client = Client::builder()
            .user_agent(probe::USER_AGENT)
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(20))
            .redirect(reqwest::redirect::Policy::limited(8))
            .build()
            .expect("failed to build proxy client");

        let shared_logos = Arc::new(logos_dir);
        tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else { continue };
                let client = client.clone();
                let logos = Arc::clone(&shared_logos);
                tokio::spawn(async move {
                    let _ = handle_connection(stream, port, client, logos).await;
                });
            }
        });

        Ok(Self { port })
    }
}

async fn handle_connection(
    stream: TcpStream,
    port: u16,
    client: Client,
    logos_dir: Arc<PathBuf>,
) -> std::io::Result<()> {
    let (reader, mut writer) = stream.into_split();
    let mut buf_reader = BufReader::new(reader);

    let mut request_line = String::new();
    if buf_reader.read_line(&mut request_line).await? == 0 {
        return Ok(());
    }

    // Drain headers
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
        "/logo" => handle_logo(&mut writer, &client, &logos_dir, &upstream_url).await,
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
    client: &Client,
    logos_dir: &PathBuf,
    url: &str,
) -> std::io::Result<()> {
    let key = fnv1a_hex(url);
    let file_path = logos_dir.join(format!("{}.img", key));
    if let Ok(bytes) = fs::read(&file_path) {
        if !bytes.is_empty() {
            let ct = sniff_image_mime(&bytes);
            return write_cached(writer, ct, &bytes).await;
        }
    }

    let resp = match client.get(url).timeout(Duration::from_secs(8)).send().await {
        Ok(r) if r.status().is_success() => r,
        _ => return write_simple(writer, "404 Not Found", "text/plain", b"").await,
    };

    let bytes = match resp.bytes().await {
        Ok(b) if !b.is_empty() && b.len() <= MAX_LOGO_BYTES => b,
        _ => return write_simple(writer, "404 Not Found", "text/plain", b"").await,
    };

    let tmp = logos_dir.join(format!("{}.img.tmp", key));
    if fs::write(&tmp, &bytes).is_ok() {
        if fs::rename(&tmp, &file_path).is_err() {
            let _ = fs::remove_file(&file_path);
            let _ = fs::rename(&tmp, &file_path);
        }
    }

    let ct = sniff_image_mime(&bytes);
    write_cached(writer, ct, &bytes).await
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
        // Not actually text manifest despite extension (e.g., direct MPEG-TS). Serve raw bytes.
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

    // Stream binary media chunks directly without buffering entire segment/live TS in memory.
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

fn sniff_image_mime(bytes: &[u8]) -> &'static str {
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        "image/jpeg"
    } else if bytes.starts_with(b"GIF8") {
        "image/gif"
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.starts_with(b"<svg") || bytes.starts_with(b"<?xml") {
        "image/svg+xml"
    } else {
        "application/octet-stream"
    }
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

async fn write_cached(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    content_type: &str,
    body: &[u8],
) -> std::io::Result<()> {
    let header = format!(
        "HTTP/1.1 200 OK\r\n\
         Content-Type: {}\r\n\
         Content-Length: {}\r\n\
         Cache-Control: public, max-age=86400\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Connection: close\r\n\r\n",
        content_type,
        body.len()
    );
    writer.write_all(header.as_bytes()).await?;
    writer.write_all(body).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rewrites_relative_segments_and_encryption_keys() {
        let base = Url::parse("https://cdn.example.com/live/ch1/index.m3u8").unwrap();
        let manifest = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:6,\nseg01.ts\n";
        let out = rewrite_hls_manifest(manifest, &base, 45678);
        assert!(out.contains("http://127.0.0.1:45678/stream?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fch1%2Fkey.bin"));
        assert!(out.contains("http://127.0.0.1:45678/stream?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fch1%2Fseg01.ts"));
    }
}
