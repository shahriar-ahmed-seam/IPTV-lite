use std::time::{Duration, Instant};
use reqwest::Client;
use url::Url;

pub const USER_AGENT: &str = "Mozilla/5.0 (Linux; Android 7.1; TV) ExoPlayer";
pub const BROWSER_USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

const MAX_MANIFEST_BYTES: usize = 256 * 1024;
const CHUNK_BYTES: usize = 1024;
const DEADLINE: Duration = Duration::from_secs(10);

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct StreamHeaders {
    pub user_agent: Option<String>,
    pub referer: Option<String>,
}

impl StreamHeaders {
    pub fn is_empty(&self) -> bool {
        self.user_agent.is_none() && self.referer.is_none()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProbeResult {
    Ok,
    TransientFailure,
    DefiniteFailure,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SampleErr {
    Transient,
    AuthOrBlocked,
    Definite,
}

impl From<SampleErr> for ProbeResult {
    fn from(e: SampleErr) -> Self {
        match e {
            SampleErr::Transient => ProbeResult::TransientFailure,
            SampleErr::AuthOrBlocked | SampleErr::Definite => ProbeResult::DefiniteFailure,
        }
    }
}

pub fn build_client() -> Client {
    Client::builder()
        .user_agent(USER_AGENT)
        .cookie_store(true)
        .connect_timeout(Duration::from_secs(5))
        .read_timeout(Duration::from_secs(9))
        .pool_max_idle_per_host(16)
        .redirect(reqwest::redirect::Policy::limited(8))
        .build()
        .expect("failed to build reqwest client")
}

/// Probes direct media, HLS multivariant/media, and DASH MPD using default headers.
pub async fn probe(client: &Client, url: &str) -> ProbeResult {
    probe_with_headers(client, url, &StreamHeaders::default()).await.0
}

/// Probes a stream honoring playlist `#EXTVLCOPT` headers (`User-Agent`, `Referer`),
/// and automatically falls back once to a desktop browser User-Agent if the server blocks
/// `ExoPlayer` (HTTP 401/403/404/406) so working channels are never missed.
/// Returns `(result, Some(winning_headers))` if a fallback User-Agent rescued the stream.
pub async fn probe_with_headers(
    client: &Client,
    url: &str,
    headers: &StreamHeaders,
) -> (ProbeResult, Option<StreamHeaders>) {
    match probe_inner(client, url, headers).await {
        Ok(()) => (ProbeResult::Ok, None),
        Err(SampleErr::AuthOrBlocked) if headers.user_agent.is_none() => {
            let fallback = StreamHeaders {
                user_agent: Some(BROWSER_USER_AGENT.to_string()),
                referer: headers.referer.clone(),
            };
            match probe_inner(client, url, &fallback).await {
                Ok(()) => (ProbeResult::Ok, Some(fallback)),
                Err(e) => (e.into(), None),
            }
        }
        Err(e) => (e.into(), None),
    }
}

async fn probe_inner(
    client: &Client,
    url: &str,
    headers: &StreamHeaders,
) -> Result<(), SampleErr> {
    let sample = read_sample(client, url, false, headers).await?;

    if sample.is_media() {
        return Ok(());
    }

    let prefix = sample.prefix();
    if prefix.contains("<MPD") {
        return probe_dash(client, &sample, headers).await;
    }

    if !prefix.contains("#EXTM3U") {
        return Err(SampleErr::Definite);
    }

    let body = String::from_utf8_lossy(&sample.bytes);
    if is_hls_drm_protected(&body) {
        return Err(SampleErr::Definite);
    }

    if body.contains("#EXT-X-STREAM-INF") {
        // Prioritize video variants over audio-only variants and test up to 3 variants.
        let variants = extract_hls_variants(&body, &sample.final_url);
        let mut saw_transient = false;
        let mut saw_auth_blocked = false;
        for variant_url in variants.into_iter().take(3) {
            match read_sample(client, &variant_url, false, headers).await {
                Ok(var_sample) => {
                    let var_body = String::from_utf8_lossy(&var_sample.bytes);
                    match probe_hls_segments(client, &var_body, &var_sample.final_url, headers).await {
                        Ok(()) => return Ok(()),
                        Err(SampleErr::Transient) => saw_transient = true,
                        Err(SampleErr::AuthOrBlocked) => saw_auth_blocked = true,
                        Err(SampleErr::Definite) => {}
                    }
                }
                Err(SampleErr::Transient) => saw_transient = true,
                Err(SampleErr::AuthOrBlocked) => saw_auth_blocked = true,
                Err(SampleErr::Definite) => {}
            }
        }
        return if saw_transient {
            Err(SampleErr::Transient)
        } else if saw_auth_blocked {
            Err(SampleErr::AuthOrBlocked)
        } else {
            Err(SampleErr::Definite)
        };
    }

    probe_hls_segments(client, &body, &sample.final_url, headers).await
}

fn is_hls_drm_protected(manifest: &str) -> bool {
    for raw in manifest.lines() {
        let line = raw.trim();
        if line.starts_with("#EXT-X-SESSION-KEY:") {
            return true;
        }
        if line.starts_with("#EXT-X-KEY:") {
            let upper = line.to_ascii_uppercase();
            if upper.contains("METHOD=SAMPLE-AES")
                || upper.contains("FAIRPLAY")
                || upper.contains("WIDEVINE")
                || upper.contains("PLAYREADY")
                || upper.contains("COM.APPLE.STREAMINGKEYDELIVERY")
                || upper.contains("EDEF8BA9-79D6-4ACE-A3C8-27DCD51D21ED")
                || upper.contains("URI=\"SKD://")
            {
                return true;
            }
        }
    }
    false
}

struct HlsSegment {
    url: String,
    key_uri: Option<String>,
    map_uri: Option<String>,
    has_gap: bool,
}

async fn probe_hls_segments(
    client: &Client,
    manifest: &str,
    base_url: &Url,
    headers: &StreamHeaders,
) -> Result<(), SampleErr> {
    if is_hls_drm_protected(manifest) {
        return Err(SampleErr::Definite);
    }

    let segments = extract_hls_segments(manifest, base_url);
    if segments.is_empty() {
        return Err(SampleErr::Definite);
    }

    let mut tried = 0;
    let mut saw_transient = false;
    let mut saw_auth_blocked = false;
    for seg in segments.iter().rev() {
        if seg.has_gap {
            continue;
        }
        if tried >= 2 {
            break;
        }
        tried += 1;

        if let Some(ref key_uri) = seg.key_uri {
            match read_sample(client, key_uri, true, headers).await {
                Ok(key_sample) if key_sample.bytes.len() == 16 => {}
                Ok(_) => continue,
                Err(SampleErr::Transient) => {
                    saw_transient = true;
                    continue;
                }
                Err(SampleErr::AuthOrBlocked) => {
                    saw_auth_blocked = true;
                    continue;
                }
                Err(SampleErr::Definite) => continue,
            }
        }

        // For fMP4/CMAF HLS, verify `#EXT-X-MAP` init segment is actually fetchable
        if let Some(ref map_uri) = seg.map_uri {
            match read_sample(client, map_uri, true, headers).await {
                Ok(init_sample) if !init_sample.bytes.is_empty() && !init_sample.prefix().trim_start().starts_with('<') => {}
                Ok(_) => continue,
                Err(SampleErr::Transient) => {
                    saw_transient = true;
                    continue;
                }
                Err(SampleErr::AuthOrBlocked) => {
                    saw_auth_blocked = true;
                    continue;
                }
                Err(SampleErr::Definite) => continue,
            }
        }

        match read_sample(client, &seg.url, true, headers).await {
            Ok(data) => {
                if data.is_media()
                    || (seg.key_uri.is_some()
                        && data.bytes.len() >= CHUNK_BYTES
                        && !data.prefix().trim_start().starts_with('<'))
                {
                    return Ok(());
                }
            }
            Err(SampleErr::Transient) => saw_transient = true,
            Err(SampleErr::AuthOrBlocked) => saw_auth_blocked = true,
            Err(SampleErr::Definite) => {}
        }
    }

    if saw_transient {
        Err(SampleErr::Transient)
    } else if saw_auth_blocked {
        Err(SampleErr::AuthOrBlocked)
    } else {
        Err(SampleErr::Definite)
    }
}

async fn probe_dash(
    client: &Client,
    sample: &Sample,
    headers: &StreamHeaders,
) -> Result<(), SampleErr> {
    let text = String::from_utf8_lossy(&sample.bytes);
    let lower = text.to_ascii_lowercase();
    // Reject DRM-protected DASH streams (Widevine, PlayReady, CENC)
    if lower.contains("contentprotection")
        && (lower.contains("cenc")
            || lower.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
            || lower.contains("9a04f079-9840-4286-ab92-e65be0885f95")
            || lower.contains("clearkey"))
    {
        return Err(SampleErr::Definite);
    }

    // Resolve optional <BaseURL>
    let mut base_url = sample.final_url.clone();
    if let Some(base_start) = text.find("<BaseURL>") {
        let rest = &text[base_start + 9..];
        if let Some(end) = rest.find("</BaseURL>") {
            let candidate = rest[..end].trim();
            if let Ok(resolved) = sample.final_url.join(candidate) {
                if candidate.ends_with(".mp4") || candidate.ends_with(".m4s") {
                    let seg = read_sample(client, resolved.as_str(), true, headers).await?;
                    return if seg.is_media() {
                        Ok(())
                    } else {
                        Err(SampleErr::Definite)
                    };
                }
                base_url = resolved;
            }
        }
    }

    // If a static initialization URL exists (no `$RepresentationID$` template token), verify it!
    if let Some(init_attr) = extract_quoted_attr(&text, "initialization") {
        if !init_attr.contains('$') {
            if let Ok(init_url) = base_url.join(&init_attr) {
                let seg = read_sample(client, init_url.as_str(), true, headers).await?;
                return if seg.is_media() {
                    Ok(())
                } else {
                    Err(SampleErr::Definite)
                };
            }
        }
    }

    // Clear DASH manifests with SegmentTemplate and video AdaptationSet are valid if non-DRM.
    if text.contains("SegmentTemplate")
        && (lower.contains("mimetype=\"video") || lower.contains("contenttype=\"video"))
    {
        return Ok(());
    }
    Err(SampleErr::Definite)
}

fn extract_hls_variants(manifest: &str, base_url: &Url) -> Vec<String> {
    let mut video_variants = Vec::new();
    let mut audio_variants = Vec::new();
    let mut pending_audio_only: Option<bool> = None;

    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF") {
            let lower = line.to_ascii_lowercase();
            let is_audio_only = lower.contains("codecs=\"mp4a")
                && !lower.contains("avc")
                && !lower.contains("hev")
                && !lower.contains("hvc")
                && !lower.contains("vp9")
                && !lower.contains("av01")
                && !lower.contains("resolution=");
            pending_audio_only = Some(is_audio_only);
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some(is_audio_only) = pending_audio_only.take() {
            if let Ok(resolved) = base_url.join(line) {
                if is_audio_only {
                    audio_variants.push(resolved.to_string());
                } else {
                    video_variants.push(resolved.to_string());
                }
            }
        }
    }
    video_variants.extend(audio_variants);
    video_variants
}

fn extract_hls_segments(manifest: &str, base_url: &Url) -> Vec<HlsSegment> {
    let mut out = Vec::new();
    let mut current_key: Option<String> = None;
    let mut current_map: Option<String> = None;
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
        if line.starts_with("#EXT-X-MAP:") {
            if let Some(uri) = extract_quoted_attr(line, "URI") {
                current_map = base_url.join(&uri).ok().map(|u| u.to_string());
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
                    map_uri: current_map.clone(),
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
        is_media_bytes(&self.bytes)
    }
}

pub fn is_media_bytes(b: &[u8]) -> bool {
    if b.len() < 128 {
        return false;
    }
    // MPEG-TS (0x47 sync byte repeated at 188-byte stride)
    if b.len() >= 512 {
        for i in 0..188 {
            if i + 376 < b.len() && b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47 {
                return true;
            }
        }
    }
    // ISO-BMFF / MP4 / CMAF / fMP4 boxes (including prft/emsg/mdat/free leading boxes)
    if b.len() >= 8 {
        let box_type = &b[4..8];
        if matches!(
            box_type,
            b"ftyp" | b"styp" | b"moof" | b"sidx" | b"prft" | b"emsg" | b"mdat" | b"free"
        ) {
            return true;
        }
    }
    // Matroska / WebM EBML header
    if b.starts_with(&[0x1A, 0x45, 0xDF, 0xA3]) {
        return true;
    }
    // FLV / Ogg / ID3 (HLS raw AAC / MP3)
    if b.starts_with(b"FLV\x01") || b.starts_with(b"OggS") || b.starts_with(b"ID3") {
        return true;
    }
    // ADTS AAC / MP3 frame sync (require at least 512 bytes to avoid random short noise)
    b.len() >= 512 && b[0] == 0xFF && (b[1] & 0xE0) == 0xE0
}

async fn read_sample(
    client: &Client,
    url: &str,
    chunk_only: bool,
    headers: &StreamHeaders,
) -> Result<Sample, SampleErr> {
    let deadline = Instant::now() + DEADLINE;
    let mut req = client.get(url);
    if let Some(ref ua) = headers.user_agent {
        req = req.header("User-Agent", ua);
    }
    if let Some(ref referer) = headers.referer {
        req = req.header("Referer", referer);
    }

    let mut resp = tokio::time::timeout_at(
        tokio::time::Instant::from_std(deadline),
        req.send(),
    )
    .await
    .map_err(|_| SampleErr::Transient)?
    .map_err(classify_reqwest_error)?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(if status == 408 || status == 429 || status >= 500 {
            SampleErr::Transient
        } else if matches!(status, 401 | 403 | 404 | 406) {
            SampleErr::AuthOrBlocked
        } else {
            SampleErr::Definite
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
    .map_err(|_| SampleErr::Transient)?
    .transpose()
    {
        let chunk = chunk_res.map_err(classify_reqwest_error)?;
        let take = chunk.len().min(limit.saturating_sub(bytes.len()));
        bytes.extend_from_slice(&chunk[..take]);
        if bytes.len() >= limit {
            break;
        }
        if !chunk_only && bytes.len() >= CHUNK_BYTES && bytes.len() < 2048 {
            if is_media_bytes(&bytes) {
                break;
            }
        }
    }

    Ok(Sample { final_url, bytes })
}

fn classify_reqwest_error(err: reqwest::Error) -> SampleErr {
    if err.is_timeout() || err.is_connect() || err.is_request() || err.is_body() {
        SampleErr::Transient
    } else if let Some(status) = err.status() {
        let code = status.as_u16();
        if code == 408 || code == 429 || code >= 500 {
            SampleErr::Transient
        } else if matches!(code, 401 | 403 | 404 | 406) {
            SampleErr::AuthOrBlocked
        } else {
            SampleErr::Definite
        }
    } else {
        SampleErr::Definite
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_hls_drm_but_allows_aes128() {
        let drm = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"\n#EXTINF:6,\nseg.ts\n";
        assert!(is_hls_drm_protected(drm));

        let session_drm = "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES-CTR,URI=\"skd://k\"\n";
        assert!(is_hls_drm_protected(session_drm));

        let clear_aes = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"http://host/key.bin\"\n#EXTINF:4,\nseg.ts\n";
        assert!(!is_hls_drm_protected(clear_aes));
    }

    #[test]
    fn recognizes_cmaf_prft_emsg_and_ebml_media_bytes() {
        let mut prft = vec![0u8; 256];
        prft[4..8].copy_from_slice(b"prft");
        assert!(is_media_bytes(&prft));

        let mut emsg = vec![0u8; 256];
        emsg[4..8].copy_from_slice(b"emsg");
        assert!(is_media_bytes(&emsg));

        let mut mkv = vec![0u8; 256];
        mkv[0..4].copy_from_slice(&[0x1A, 0x45, 0xDF, 0xA3]);
        assert!(is_media_bytes(&mkv));
    }

    #[test]
    fn prioritizes_video_variants_ahead_of_audio_only() {
        let base = Url::parse("https://cdn.example.com/master.m3u8").unwrap();
        let master = "#EXTM3U\n\
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\n\
            audio.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720,CODECS=\"avc1.4d001f,mp4a.40.2\"\n\
            video720.m3u8\n";
        let vars = extract_hls_variants(master, &base);
        assert_eq!("https://cdn.example.com/video720.m3u8", vars[0]);
        assert_eq!("https://cdn.example.com/audio.m3u8", vars[1]);
    }
}
