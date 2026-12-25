use std::time::{Duration, Instant};
use reqwest::Client;
use url::Url;

pub const USER_AGENT: &str = "Mozilla/5.0 (Linux; Android 7.1; TV) ExoPlayer";
const MAX_MANIFEST_BYTES: usize = 256 * 1024;
const CHUNK_BYTES: usize = 1024;
const DEADLINE: Duration = Duration::from_secs(7);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProbeResult {
    Ok,
    TransientFailure,
    DefiniteFailure,
}

pub fn build_client() -> Client {
    Client::builder()
        .user_agent(USER_AGENT)
        .connect_timeout(Duration::from_millis(3500))
        .timeout(Duration::from_secs(8))
        .pool_max_idle_per_host(16)
        .redirect(reqwest::redirect::Policy::limited(8))
        .build()
        .expect("failed to build reqwest client")
}

/// Exact port of StreamProbe.java: probes direct media, HLS multivariant/media, and DASH MPD.
pub async fn probe(client: &Client, url: &str) -> ProbeResult {
    let sample = match read_sample(client, url, false).await {
        Ok(s) => s,
        Err(r) => return r,
    };

    if sample.is_media() {
        return ProbeResult::Ok;
    }

    let prefix = sample.prefix();
    if prefix.contains("<MPD") {
        return probe_dash(client, &sample).await;
    }

    if !prefix.contains("#EXTM3U") {
        return ProbeResult::DefiniteFailure;
    }

    let body = String::from_utf8_lossy(&sample.bytes);
    if body.contains("#EXT-X-STREAM-INF") {
        // HLS Multivariant playlist: try up to 2 variants.
        let variants = extract_hls_variants(&body, &sample.final_url);
        let mut saw_transient = false;
        for variant_url in variants.into_iter().take(2) {
            match read_sample(client, &variant_url, false).await {
                Ok(var_sample) => {
                    let var_body = String::from_utf8_lossy(&var_sample.bytes);
                    match probe_hls_segments(client, &var_body, &var_sample.final_url).await {
                        ProbeResult::Ok => return ProbeResult::Ok,
                        ProbeResult::TransientFailure => saw_transient = true,
                        ProbeResult::DefiniteFailure => {}
                    }
                }
                Err(ProbeResult::TransientFailure) => saw_transient = true,
                Err(_) => {}
            }
        }
        return if saw_transient {
            ProbeResult::TransientFailure
        } else {
            ProbeResult::DefiniteFailure
        };
    }

    probe_hls_segments(client, &body, &sample.final_url).await
}

struct HlsSegment {
    url: String,
    key_uri: Option<String>,
    has_gap: bool,
}

async fn probe_hls_segments(client: &Client, manifest: &str, base_url: &Url) -> ProbeResult {
    let segments = extract_hls_segments(manifest, base_url);
    if segments.is_empty() {
        return ProbeResult::DefiniteFailure;
    }

    let mut tried = 0;
    let mut saw_transient = false;
    for seg in segments.iter().rev() {
        if seg.has_gap {
            continue;
        }
        if tried >= 2 {
            break;
        }
        tried += 1;

        if let Some(ref key_uri) = seg.key_uri {
            match read_sample(client, key_uri, true).await {
                Ok(key_sample) if key_sample.bytes.len() == 16 => {}
                Ok(_) => continue,
                Err(ProbeResult::TransientFailure) => {
                    saw_transient = true;
                    continue;
                }
                Err(_) => continue,
            }
        }

        match read_sample(client, &seg.url, true).await {
            Ok(data) => {
                if data.is_media()
                    || (seg.key_uri.is_some()
                        && data.bytes.len() >= CHUNK_BYTES
                        && !data.prefix().trim_start().starts_with('<'))
                {
                    return ProbeResult::Ok;
                }
            }
            Err(ProbeResult::TransientFailure) => saw_transient = true,
            Err(_) => {}
        }
    }

    if saw_transient {
        ProbeResult::TransientFailure
    } else {
        ProbeResult::DefiniteFailure
    }
}

async fn probe_dash(client: &Client, sample: &Sample) -> ProbeResult {
    let text = String::from_utf8_lossy(&sample.bytes);
    // Reject DRM-protected DASH streams (same rule as Android).
    if text.contains("ContentProtection") && text.contains("cenc") {
        return ProbeResult::DefiniteFailure;
    }
    // Check if an explicit BaseURL or initialization URL is reachable & media.
    if let Some(base_start) = text.find("<BaseURL>") {
        let rest = &text[base_start + 9..];
        if let Some(end) = rest.find("</BaseURL>") {
            let candidate = rest[..end].trim();
            if let Ok(resolved) = sample.final_url.join(candidate) {
                if let Ok(seg) = read_sample(client, resolved.as_str(), true).await {
                    if seg.is_media() {
                        return ProbeResult::Ok;
                    }
                }
            }
        }
    }
    // Clear DASH manifests with SegmentTemplate and video AdaptationSet are valid if non-DRM.
    if text.contains("SegmentTemplate")
        && (text.contains("mimeType=\"video") || text.contains("contentType=\"video"))
    {
        return ProbeResult::Ok;
    }
    ProbeResult::DefiniteFailure
}

fn extract_hls_variants(manifest: &str, base_url: &Url) -> Vec<String> {
    let mut out = Vec::new();
    let mut expect_uri = false;
    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF") {
            expect_uri = true;
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if expect_uri {
            expect_uri = false;
            if let Ok(resolved) = base_url.join(line) {
                out.push(resolved.to_string());
            }
        }
    }
    out
}

fn extract_hls_segments(manifest: &str, base_url: &Url) -> Vec<HlsSegment> {
    let mut out = Vec::new();
    let mut current_key: Option<String> = None;
    let mut next_is_gap = false;
    let mut expect_seg = false;

    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-KEY:") {
            if line.contains("METHOD=NONE") {
                current_key = None;
            } else if let Some(uri) = extract_quoted_attr(line, "URI") {
                current_key = base_url.join(&uri).ok().map(|u| u.to_string());
            }
            continue;
        }
        if line == "#EXT-X-GAP" {
            next_is_gap = true;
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
            if let Ok(resolved) = base_url.join(line) {
                out.push(HlsSegment {
                    url: resolved.to_string(),
                    key_uri: current_key.clone(),
                    has_gap: next_is_gap,
                });
            }
            next_is_gap = false;
        }
    }
    out
}

pub fn extract_quoted_attr(line: &str, attr: &str) -> Option<String> {
    let key = format!("{}=\"", attr);
    let start = line.find(&key)? + key.len();
    let end = line[start..].find('"')? + start;
    Some(line[start..end].to_string())
}

struct Sample {
    final_url: Url,
    bytes: Vec<u8>,
}

impl Sample {
    fn prefix(&self) -> String {
        let len = self.bytes.len().min(512);
        String::from_utf8_lossy(&self.bytes[..len]).into_owned()
    }

    fn is_media(&self) -> bool {
        let b = &self.bytes;
        if b.len() < 512 {
            return false;
        }
        for i in 0..188 {
            if i + 376 < b.len() && b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47 {
                return true;
            }
        }
        if b.len() >= 8 {
            let box_type = &b[4..8];
            if box_type == b"ftyp"
                || box_type == b"styp"
                || box_type == b"moof"
                || box_type == b"sidx"
            {
                return true;
            }
        }
        if b.starts_with(b"ID3") {
            return true;
        }
        b[0] == 0xFF && (b[1] & 0xE0) == 0xE0
    }
}

async fn read_sample(client: &Client, url: &str, chunk_only: bool) -> Result<Sample, ProbeResult> {
    let deadline = Instant::now() + DEADLINE;
    let mut resp = client
        .get(url)
        .send()
        .await
        .map_err(classify_reqwest_error)?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(if status == 408 || status == 429 || status >= 500 {
            ProbeResult::TransientFailure
        } else {
            ProbeResult::DefiniteFailure
        });
    }

    let final_url = resp.url().clone();
    let mut bytes = Vec::with_capacity(if chunk_only { CHUNK_BYTES } else { 8192 });
    let limit = if chunk_only { CHUNK_BYTES } else { MAX_MANIFEST_BYTES };

    while let Some(chunk_res) = tokio::time::timeout_at(
        tokio::time::Instant::from_std(deadline),
        resp.chunk(),
    )
    .await
    .map_err(|_| ProbeResult::TransientFailure)?
    .transpose()
    {
        let chunk = chunk_res.map_err(classify_reqwest_error)?;
        let take = chunk.len().min(limit.saturating_sub(bytes.len()));
        bytes.extend_from_slice(&chunk[..take]);
        if bytes.len() >= limit {
            break;
        }
        if !chunk_only && bytes.len() >= CHUNK_BYTES && bytes.len() < 2048 {
            let probe_sample = Sample {
                final_url: final_url.clone(),
                bytes: bytes.clone(),
            };
            if probe_sample.is_media() {
                break;
            }
        }
    }

    Ok(Sample { final_url, bytes })
}

fn classify_reqwest_error(err: reqwest::Error) -> ProbeResult {
    if err.is_timeout() || err.is_connect() || err.is_request() || err.is_body() {
        ProbeResult::TransientFailure
    } else if let Some(status) = err.status() {
        let code = status.as_u16();
        if code == 408 || code == 429 || code >= 500 {
            ProbeResult::TransientFailure
        } else {
            ProbeResult::DefiniteFailure
        }
    } else {
        ProbeResult::DefiniteFailure
    }
}
