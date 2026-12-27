use std::collections::{HashSet, VecDeque};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use reqwest::Client;
use serde::Serialize;
use url::Url;

use crate::probe;

#[derive(Debug, Clone, Serialize)]
pub struct RecordingStatus {
    pub active: bool,
    pub channel: String,
    pub path: String,
    pub elapsed_secs: u64,
    pub bytes_written: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct RecordingSummary {
    pub channel: String,
    pub path: String,
    pub elapsed_secs: u64,
    pub bytes_written: u64,
}

struct ActiveRecording {
    channel: String,
    path: PathBuf,
    started_at: Instant,
    bytes_written: Arc<Mutex<u64>>,
    cancel: Arc<AtomicBool>,
}

/// Zero-CPU live HLS / HTTP stream recorder writing directly to `~/Videos/Tarango/*.ts`.
#[derive(Clone)]
pub struct StreamRecorder {
    active: Arc<Mutex<Option<ActiveRecording>>>,
    client: Client,
}

impl StreamRecorder {
    pub fn new() -> Self {
        let client = Client::builder()
            .user_agent(probe::USER_AGENT)
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(20))
            .tcp_nodelay(true)
            .redirect(reqwest::redirect::Policy::limited(8))
            .build()
            .expect("failed to build recorder HTTP client");
        Self {
            active: Arc::new(Mutex::new(None)),
            client,
        }
    }

    pub fn status(&self) -> RecordingStatus {
        let guard = self.active.lock().unwrap();
        if let Some(rec) = guard.as_ref() {
            let bytes = *rec.bytes_written.lock().unwrap();
            RecordingStatus {
                active: !rec.cancel.load(Ordering::Relaxed),
                channel: rec.channel.clone(),
                path: rec.path.to_string_lossy().into_owned(),
                elapsed_secs: rec.started_at.elapsed().as_secs(),
                bytes_written: bytes,
            }
        } else {
            RecordingStatus {
                active: false,
                channel: String::new(),
                path: String::new(),
                elapsed_secs: 0,
                bytes_written: 0,
            }
        }
    }

    pub fn start(
        &self,
        handle: &tokio::runtime::Handle,
        url: String,
        channel: String,
        output_dir: PathBuf,
    ) -> Result<String, String> {
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            return Err("Invalid stream URL".to_string());
        }

        // Stop any previous recording cleanly before starting a new one
        let _ = self.stop();

        fs::create_dir_all(&output_dir).map_err(|e| format!("Cannot create folder: {}", e))?;
        let safe = sanitize_filename(&channel);
        let stamp = unix_timestamp_string();
        let file_path = output_dir.join(format!("Tarango_{}_{}.ts", safe, stamp));

        let file = File::create(&file_path).map_err(|e| format!("Cannot create file: {}", e))?;
        let cancel = Arc::new(AtomicBool::new(false));
        let bytes_written = Arc::new(Mutex::new(0u64));

        {
            let mut guard = self.active.lock().unwrap();
            *guard = Some(ActiveRecording {
                channel: channel.clone(),
                path: file_path.clone(),
                started_at: Instant::now(),
                bytes_written: Arc::clone(&bytes_written),
                cancel: Arc::clone(&cancel),
            });
        }

        let client = self.client.clone();
        let active_ref = Arc::clone(&self.active);
        let cancel_c = Arc::clone(&cancel);
        let bytes_c = Arc::clone(&bytes_written);
        let path_c = file_path.clone();

        handle.spawn(async move {
            record_loop(client, url, file, cancel_c.clone(), bytes_c).await;
            cancel_c.store(true, Ordering::Relaxed);
            // Clear active entry if it's still this recording
            if let Ok(mut guard) = active_ref.lock() {
                if guard.as_ref().map(|r| r.path == path_c).unwrap_or(false) {
                    *guard = None;
                }
            }
        });

        Ok(file_path.to_string_lossy().into_owned())
    }

    pub fn stop(&self) -> Option<RecordingSummary> {
        let mut guard = self.active.lock().unwrap();
        let rec = guard.take()?;
        rec.cancel.store(true, Ordering::Relaxed);
        let bytes = *rec.bytes_written.lock().unwrap();
        Some(RecordingSummary {
            channel: rec.channel,
            path: rec.path.to_string_lossy().into_owned(),
            elapsed_secs: rec.started_at.elapsed().as_secs(),
            bytes_written: bytes,
        })
    }
}

async fn record_loop(
    client: Client,
    root_url: String,
    mut file: File,
    cancel: Arc<AtomicBool>,
    bytes_written: Arc<Mutex<u64>>,
) {
    // 1. Inspect initial response: HLS master -> highest video variant, HLS media, or direct HTTP stream
    let mut media_url = root_url.clone();
    let initial = match client.get(&root_url).send().await {
        Ok(r) if r.status().is_success() => r,
        _ => return,
    };

    let final_url = initial.url().clone();
    let ct = initial
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_lowercase();
    let looks_hls = ct.contains("mpegurl")
        || final_url.path().to_lowercase().ends_with(".m3u8")
        || final_url.path().to_lowercase().ends_with(".m3u");

    if !looks_hls && (ct.starts_with("video/") || ct.starts_with("audio/")) {
        // Direct continuous stream: copy chunks until cancelled
        let mut resp = initial;
        while !cancel.load(Ordering::Relaxed) {
            match resp.chunk().await {
                Ok(Some(chunk)) => {
                    if file.write_all(&chunk).is_err() {
                        break;
                    }
                    if let Ok(mut b) = bytes_written.lock() {
                        *b += chunk.len() as u64;
                    }
                }
                _ => break,
            }
        }
        let _ = file.flush();
        return;
    }

    if let Ok(bytes) = initial.bytes().await {
        let text = String::from_utf8_lossy(&bytes);
        if text.trim_start().starts_with("#EXTM3U") {
            if text.contains("#EXT-X-STREAM-INF") {
                if let Some(best_variant) = pick_highest_video_variant(&text, &final_url) {
                    media_url = best_variant;
                }
            } else {
                media_url = final_url.to_string();
            }
        } else {
            // Non-HLS small body fallback
            let _ = file.write_all(&bytes);
            if let Ok(mut b) = bytes_written.lock() {
                *b += bytes.len() as u64;
            }
            let _ = file.flush();
            return;
        }
    }

    // 2. Continuous HLS media playlist recording loop
    let mut seen_set: HashSet<String> = HashSet::with_capacity(256);
    let mut seen_order: VecDeque<String> = VecDeque::with_capacity(256);
    let mut wrote_init = false;
    let mut first_poll = true;
    let mut consecutive_errors = 0u32;

    while !cancel.load(Ordering::Relaxed) {
        let resp = match client.get(&media_url).timeout(Duration::from_secs(8)).send().await {
            Ok(r) if r.status().is_success() => r,
            _ => {
                consecutive_errors += 1;
                if consecutive_errors >= 6 {
                    break;
                }
                tokio::time::sleep(Duration::from_secs(2)).await;
                continue;
            }
        };
        let base = resp.url().clone();
        let Ok(raw) = resp.bytes().await else {
            consecutive_errors += 1;
            tokio::time::sleep(Duration::from_secs(2)).await;
            continue;
        };
        consecutive_errors = 0;

        let text = String::from_utf8_lossy(&raw);
        let target_dur = parse_target_duration(&text).clamp(2, 10);
        let (init_uri, segments) = extract_media_segments(&text, &base);

        // Write optional fMP4 init segment once
        if !wrote_init {
            if let Some(init_u) = init_uri {
                if let Ok(ir) = client.get(&init_u).timeout(Duration::from_secs(6)).send().await {
                    if ir.status().is_success() {
                        if let Ok(ib) = ir.bytes().await {
                            if file.write_all(&ib).is_ok() {
                                wrote_init = true;
                                if let Ok(mut b) = bytes_written.lock() {
                                    *b += ib.len() as u64;
                                }
                            }
                        }
                    }
                }
            } else {
                wrote_init = true;
            }
        }

        // On first poll, start from the latest 2 live segments rather than old DVR backlog
        let to_process: Vec<String> = if first_poll && segments.len() > 2 {
            first_poll = false;
            let skip = segments.len() - 2;
            for old in &segments[..skip] {
                remember_seen(&mut seen_set, &mut seen_order, old.clone());
            }
            segments[skip..].to_vec()
        } else {
            first_poll = false;
            segments
        };

        let mut wrote_any = false;
        for seg_url in to_process {
            if cancel.load(Ordering::Relaxed) {
                break;
            }
            if seen_set.contains(&seg_url) {
                continue;
            }
            remember_seen(&mut seen_set, &mut seen_order, seg_url.clone());

            if let Ok(sr) = client.get(&seg_url).timeout(Duration::from_secs(10)).send().await {
                if sr.status().is_success() {
                    if let Ok(sb) = sr.bytes().await {
                        if !sb.is_empty() {
                            if file.write_all(&sb).is_err() {
                                let _ = file.flush();
                                return;
                            }
                            if let Ok(mut b) = bytes_written.lock() {
                                *b += sb.len() as u64;
                            }
                            wrote_any = true;
                        }
                    }
                }
            }
        }

        if wrote_any {
            let _ = file.flush();
        }

        if text.contains("#EXT-X-ENDLIST") {
            break;
        }

        let wait_ms = ((target_dur as u64) * 500).clamp(1000, 3500);
        let steps = wait_ms / 250;
        for _ in 0..steps {
            if cancel.load(Ordering::Relaxed) {
                break;
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
    }

    let _ = file.flush();
}

fn remember_seen(set: &mut HashSet<String>, order: &mut VecDeque<String>, url: String) {
    if set.insert(url.clone()) {
        order.push_back(url);
        while order.len() > 256 {
            if let Some(oldest) = order.pop_front() {
                set.remove(&oldest);
            }
        }
    }
}

fn parse_target_duration(manifest: &str) -> u32 {
    for line in manifest.lines() {
        let t = line.trim();
        if let Some(rest) = t.strip_prefix("#EXT-X-TARGETDURATION:") {
            if let Ok(v) = rest.trim().parse::<u32>() {
                return v;
            }
        }
    }
    4
}

fn extract_media_segments(manifest: &str, base: &Url) -> (Option<String>, Vec<String>) {
    let mut init_uri = None;
    let mut segs = Vec::new();
    let mut expect_seg = false;
    let mut next_gap = false;

    for raw in manifest.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-MAP:") {
            if let Some(uri) = probe::extract_quoted_attr(line, "URI") {
                if let Ok(resolved) = base.join(&uri) {
                    init_uri = Some(resolved.to_string());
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
                if let Ok(resolved) = base.join(line) {
                    segs.push(resolved.to_string());
                }
            }
            next_gap = false;
        }
    }
    (init_uri, segs)
}

fn pick_highest_video_variant(master: &str, base: &Url) -> Option<String> {
    let mut best: Option<(u64, String)> = None;
    let mut pending_bw: Option<(u64, bool)> = None;

    for raw in master.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF:") {
            let bw = extract_num(line, "BANDWIDTH").unwrap_or(1_000_000);
            let lower = line.to_lowercase();
            let audio_only = lower.contains("codecs=\"mp4a")
                && !lower.contains("avc")
                && !lower.contains("hev")
                && !lower.contains("hvc")
                && !lower.contains("resolution=");
            pending_bw = Some((bw, !audio_only));
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some((bw, is_video)) = pending_bw.take() {
            if !is_video {
                continue;
            }
            if let Ok(resolved) = base.join(line) {
                if best.as_ref().map(|(b, _)| bw > *b).unwrap_or(true) {
                    best = Some((bw, resolved.to_string()));
                }
            }
        }
    }
    best.map(|(_, u)| u)
}

fn extract_num(line: &str, attr: &str) -> Option<u64> {
    let key = format!("{}=", attr);
    let idx = line.find(&key)? + key.len();
    let digits: String = line[idx..].chars().take_while(|c| c.is_ascii_digit()).collect();
    digits.parse().ok()
}

pub fn save_png_snapshot(
    channel: &str,
    png_base64: &str,
    output_dir: &Path,
) -> Result<String, String> {
    let raw_b64 = png_base64
        .strip_prefix("data:image/png;base64,")
        .unwrap_or(png_base64);
    let bytes = decode_base64(raw_b64).ok_or_else(|| "Invalid PNG data".to_string())?;
    if bytes.len() < 8 || !bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        return Err("Invalid PNG header".to_string());
    }
    fs::create_dir_all(output_dir).map_err(|e| format!("Cannot create folder: {}", e))?;
    let safe = sanitize_filename(channel);
    let stamp = unix_timestamp_string();
    let path = output_dir.join(format!("Tarango_{}_{}.png", safe, stamp));
    fs::write(&path, &bytes).map_err(|e| format!("Cannot write snapshot: {}", e))?;
    Ok(path.to_string_lossy().into_owned())
}

pub fn sanitize_filename(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else if c.is_whitespace() {
                '_'
            } else {
                '_'
            }
        })
        .collect();
    let collapsed: String = cleaned
        .split('_')
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join("_");
    let trimmed: String = collapsed.chars().take(40).collect();
    if trimmed.is_empty() {
        "Channel".to_string()
    } else {
        trimmed
    }
}

fn unix_timestamp_string() -> String {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    format!("{}", secs)
}

fn decode_base64(input: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4);
    let mut buf: u32 = 0;
    let mut bits: u32 = 0;
    for b in input.bytes() {
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' | b'\r' | b'\n' | b' ' => continue,
            _ => return None,
        };
        buf = (buf << 6) | (val as u32);
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn sanitizes_filename_and_saves_png_snapshot() {
        assert_eq!("Somoy_TV_HD", &sanitize_filename("Somoy TV / HD (1080p)?*")[..11]);
        assert_eq!("Channel", sanitize_filename("বাংলা টিভি"));

        // Minimal valid PNG header bytes encoded in base64: \x89PNG\r\n\x1a\n + 4 bytes
        let dir = tempdir().unwrap();
        let saved = save_png_snapshot(
            "Test Channel",
            "data:image/png;base64,iVBORw0KGgoAAAA=",
            dir.path(),
        )
        .expect("snapshot save should succeed");
        let content = fs::read(&saved).unwrap();
        assert!(content.starts_with(b"\x89PNG\r\n\x1a\n"));
    }

    #[test]
    fn picks_highest_video_variant_for_recording() {
        let base = Url::parse("https://cdn.example.com/live/master.m3u8").unwrap();
        let master = "#EXTM3U\n\
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\n\
            audio.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n\
            360p.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080\n\
            1080p.m3u8\n";
        let picked = pick_highest_video_variant(master, &base).unwrap();
        assert_eq!("https://cdn.example.com/live/1080p.m3u8", picked);
    }
}
