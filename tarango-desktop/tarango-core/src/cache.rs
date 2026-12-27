use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use crate::channel::Channel;

pub const STATE_VERIFIED: i32 = 1;
pub const STATE_UNAVAILABLE: i32 = 2;

pub const FILE_NAME: &str = "verified_channels.dat";
pub const GLOBAL_FILE_NAME: &str = "verified_global_channels.dat";
const HEADER: &str = "TARANGO_CACHE_V1";
const FOOTER: &str = "#END";
const SEP: char = '\u{0001}';

static TMP_SEQ: AtomicU64 = AtomicU64::new(1);

#[derive(Debug, Clone)]
pub struct Record {
    pub url: String,
    pub name: String,
    pub group: String,
    pub logo: Option<String>,
    pub country: String,
    pub user_agent: Option<String>,
    pub referer: Option<String>,
    pub state: i32,
    pub last_verified_at: i64,
    pub last_checked_at: i64,
    pub consecutive_failures: i32,
    pub first_failure_at: i64,
    pub last_failure_at: i64,
    pub next_retry_at: i64,
}

impl Record {
    pub fn from_channel(c: &Channel, state: i32, now: i64) -> Self {
        Self {
            url: c.url.clone(),
            name: c.name.clone(),
            group: c.group.clone(),
            logo: c.logo.clone(),
            country: c.country.clone(),
            user_agent: c.user_agent.clone(),
            referer: c.referer.clone(),
            state,
            last_verified_at: if state == STATE_VERIFIED { now } else { 0 },
            last_checked_at: now,
            consecutive_failures: 0,
            first_failure_at: 0,
            last_failure_at: 0,
            next_retry_at: 0,
        }
    }

    pub fn is_verified(&self) -> bool {
        self.state == STATE_VERIFIED
    }

    pub fn is_unavailable(&self) -> bool {
        self.state == STATE_UNAVAILABLE
    }

    pub fn to_channel(&self) -> Channel {
        Channel::new_full(
            &self.name,
            &self.url,
            &self.group,
            self.logo.clone(),
            &self.country,
            self.user_agent.clone(),
            self.referer.clone(),
        )
    }

    pub fn update_metadata(&mut self, c: &Channel) -> bool {
        if self.url != c.url {
            return false;
        }
        let current = self.to_channel();
        if let Some(merged) = current.merge_metadata(c) {
            self.name = merged.name;
            self.group = merged.group;
            self.logo = merged.logo;
            self.country = merged.country;
            self.user_agent = merged.user_agent;
            self.referer = merged.referer;
            true
        } else {
            false
        }
    }
}

/// Lightweight, thread-safe atomic persistent store for channel verification state and metadata.
/// Serializes writes with an internal lock and unique temp filenames so concurrent saves can
/// never race or corrupt primary/backup snapshots.
#[derive(Debug, Clone)]
pub struct ChannelCache {
    file: PathBuf,
    backup_file: PathBuf,
    write_lock: Arc<Mutex<()>>,
}

impl ChannelCache {
    pub fn new(dir: &Path) -> Self {
        Self::with_filename(dir, FILE_NAME)
    }

    pub fn with_filename(dir: &Path, file_name: &str) -> Self {
        Self {
            file: dir.join(file_name),
            backup_file: dir.join(format!("{}.bak", file_name)),
            write_lock: Arc::new(Mutex::new(())),
        }
    }

    pub fn exists(&self) -> bool {
        self.file.exists() || self.backup_file.exists()
    }

    /// Loads persisted records in original insertion order. Falls back to `.bak` if primary is corrupted.
    pub fn load(&self) -> Vec<Record> {
        if let Some(primary) = read_file(&self.file) {
            return primary;
        }
        if let Some(backup) = read_file(&self.backup_file) {
            return backup;
        }
        Vec::new()
    }

    pub fn serialize<'a>(records: impl IntoIterator<Item = &'a Record>) -> String {
        let mut out = String::with_capacity(8192);
        out.push_str(HEADER);
        out.push('\n');
        for r in records {
            if r.url.is_empty() || (r.state != STATE_VERIFIED && r.state != STATE_UNAVAILABLE) {
                continue;
            }
            out.push_str(&format!(
                "{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}{SEP}{}\n",
                r.state,
                r.last_verified_at,
                r.last_checked_at,
                r.consecutive_failures,
                r.first_failure_at,
                r.last_failure_at,
                r.next_retry_at,
                clean(&r.url),
                clean(&r.name),
                clean(&r.group),
                clean(r.logo.as_deref().unwrap_or("")),
                clean(&r.country),
                clean(r.user_agent.as_deref().unwrap_or("")),
                clean(r.referer.as_deref().unwrap_or("")),
            ));
        }
        out.push_str(FOOTER);
        out.push('\n');
        out
    }

    pub fn write_snapshot(&self, snapshot: &str) -> bool {
        let _guard = self.write_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(parent) = self.file.parent() {
            let _ = fs::create_dir_all(parent);
        }
        // Only promote primary to `.bak` if primary is valid and complete
        if self.file.exists() && is_valid_snapshot_file(&self.file) {
            let _ = copy_atomic(&self.file, &self.backup_file);
        }
        write_atomic(&self.file, snapshot)
    }
}

fn is_valid_snapshot_file(path: &Path) -> bool {
    let Ok(raw) = fs::read_to_string(path) else { return false };
    let mut lines = raw.lines();
    let Some(first) = lines.next() else { return false };
    if first != HEADER {
        return false;
    }
    raw.lines().rev().find(|l| !l.is_empty()) == Some(FOOTER)
}

fn read_file(path: &Path) -> Option<Vec<Record>> {
    let file = File::open(path).ok()?;
    let reader = BufReader::new(file);
    let mut lines = reader.lines();
    let header = lines.next()?.ok()?;
    if header != HEADER {
        return None;
    }

    let mut out = Vec::new();
    let mut seen: HashMap<String, usize> = HashMap::new();
    let mut saw_footer = false;

    for line_res in lines {
        let line = line_res.ok()?;
        if line == FOOTER {
            saw_footer = true;
            break;
        }
        if line.is_empty() {
            continue;
        }
        let p: Vec<&str> = line.split(SEP).collect();
        if p.len() < 11 {
            continue;
        }
        let Ok(state) = p[0].parse::<i32>() else { continue };
        if state != STATE_VERIFIED && state != STATE_UNAVAILABLE {
            continue;
        }
        let Ok(last_verified_at) = p[1].parse::<i64>() else { continue };
        let Ok(last_checked_at) = p[2].parse::<i64>() else { continue };
        let Ok(consecutive_failures) = p[3].parse::<i32>() else { continue };
        let Ok(first_failure_at) = p[4].parse::<i64>() else { continue };
        let Ok(last_failure_at) = p[5].parse::<i64>() else { continue };
        let Ok(next_retry_at) = p[6].parse::<i64>() else { continue };
        let url = p[7].to_string();
        if url.is_empty() {
            continue;
        }
        let name = p[8].to_string();
        let group = if p[9].is_empty() { "Other".to_string() } else { p[9].to_string() };
        let logo = if p[10].is_empty() { None } else { Some(p[10].to_string()) };
        let country = p.get(11).copied().unwrap_or("").to_string();
        let user_agent = p
            .get(12)
            .copied()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(String::from);
        let referer = p
            .get(13)
            .copied()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(String::from);

        let rec = Record {
            url: url.clone(),
            name,
            group,
            logo,
            country,
            user_agent,
            referer,
            state,
            last_verified_at,
            last_checked_at,
            consecutive_failures,
            first_failure_at,
            last_failure_at,
            next_retry_at,
        };
        if let Some(&idx) = seen.get(&url) {
            out[idx] = rec;
        } else {
            seen.insert(url, out.len());
            out.push(rec);
        }
    }

    if saw_footer { Some(out) } else { None }
}

fn unique_tmp_path(target: &Path) -> PathBuf {
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    PathBuf::from(format!("{}.tmp.{}.{}", target.display(), std::process::id(), seq))
}

pub fn write_atomic(target: &Path, content: &str) -> bool {
    if let Some(parent) = target.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let tmp = unique_tmp_path(target);
    let write_res = (|| -> std::io::Result<()> {
        let mut f = File::create(&tmp)?;
        f.write_all(content.as_bytes())?;
        f.flush()?;
        let _ = f.sync_all();
        Ok(())
    })();
    if write_res.is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    if fs::rename(&tmp, target).is_ok() {
        return true;
    }
    // Windows fallback when destination already exists
    let _ = fs::remove_file(target);
    if fs::rename(&tmp, target).is_ok() {
        return true;
    }
    let _ = fs::remove_file(&tmp);
    false
}

fn copy_atomic(src: &Path, dst: &Path) -> bool {
    let Ok(bytes) = fs::read(src) else { return false };
    let tmp = unique_tmp_path(dst);
    let ok = (|| -> std::io::Result<()> {
        let mut f = File::create(&tmp)?;
        f.write_all(&bytes)?;
        f.flush()?;
        let _ = f.sync_all();
        Ok(())
    })().is_ok();
    if !ok {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    if fs::rename(&tmp, dst).is_ok() {
        return true;
    }
    let _ = fs::remove_file(dst);
    fs::rename(&tmp, dst).is_ok()
}

fn clean(s: &str) -> String {
    s.replace(SEP, " ").replace(['\n', '\r'], " ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn round_trip_and_corrupt_backup_fallback() {
        let dir = tempdir().unwrap();
        let cache = ChannelCache::new(dir.path());

        let v1 = vec![Record {
            url: "https://example.com/somoy.m3u8".into(),
            name: "Somoy TV".into(),
            group: "News".into(),
            logo: Some("https://img/somoy.png".into()),
            country: "BD".into(),
            user_agent: Some("CustomUA/1.0".into()),
            referer: Some("https://ref.example.com/".into()),
            state: STATE_VERIFIED,
            last_verified_at: 1000,
            last_checked_at: 1000,
            consecutive_failures: 0,
            first_failure_at: 0,
            last_failure_at: 0,
            next_retry_at: 0,
        }];
        assert!(cache.write_snapshot(&ChannelCache::serialize(&v1)));

        let mut v2 = v1.clone();
        v2.push(Record {
            url: "https://example.com/btv.m3u8".into(),
            name: "BTV".into(),
            group: "Bangla".into(),
            logo: None,
            country: "BD".into(),
            user_agent: None,
            referer: None,
            state: STATE_UNAVAILABLE,
            last_verified_at: 500,
            last_checked_at: 2000,
            consecutive_failures: 4,
            first_failure_at: 1500,
            last_failure_at: 2000,
            next_retry_at: 902000,
        });
        assert!(cache.write_snapshot(&ChannelCache::serialize(&v2)));

        let loaded = cache.load();
        assert_eq!(2, loaded.len());
        assert_eq!("https://example.com/somoy.m3u8", loaded[0].url);
        assert_eq!(Some("CustomUA/1.0"), loaded[0].user_agent.as_deref());
        assert_eq!(Some("https://ref.example.com/"), loaded[0].referer.as_deref());
        assert!(loaded[1].is_unavailable());

        // Corrupt primary file -> must recover v1 from .bak
        fs::write(dir.path().join(FILE_NAME), "TARANGO_CACHE_V1\n1\u{0001}CORRUPT").unwrap();
        let recovered = cache.load();
        assert_eq!(1, recovered.len());
        assert_eq!("https://example.com/somoy.m3u8", recovered[0].url);
    }

    #[test]
    fn concurrent_snapshot_writes_never_corrupt_cache() {
        let dir = tempdir().unwrap();
        let cache = ChannelCache::new(dir.path());
        let recs: Vec<Record> = (0..50)
            .map(|i| Record {
                url: format!("https://example.com/ch{}.m3u8", i),
                name: format!("Channel {}", i),
                group: "Bangla".into(),
                logo: None,
                country: "BD".into(),
                user_agent: None,
                referer: None,
                state: STATE_VERIFIED,
                last_verified_at: 1000 + i,
                last_checked_at: 1000 + i,
                consecutive_failures: 0,
                first_failure_at: 0,
                last_failure_at: 0,
                next_retry_at: 0,
            })
            .collect();
        let snap = ChannelCache::serialize(&recs);

        let handles: Vec<_> = (0..8)
            .map(|_| {
                let c = cache.clone();
                let s = snap.clone();
                std::thread::spawn(move || {
                    for _ in 0..10 {
                        assert!(c.write_snapshot(&s));
                    }
                })
            })
            .collect();
        for h in handles {
            h.join().unwrap();
        }
        let loaded = cache.load();
        assert_eq!(50, loaded.len());
    }
}
