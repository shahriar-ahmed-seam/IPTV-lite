use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

use crate::cache::write_atomic;

const CUSTOM_SOURCES_FILE: &str = "custom_sources.dat";
const SEP: char = '\u{0001}';

pub const BUNDLED_IPTV_M3U8: &str = include_str!("../assets/iptv.m3u8");
pub const BUNDLED_SPORTS_M3U8: &str = include_str!("../assets/sports.m3u8");
pub const BUNDLED_MYLIST_M3U8: &str = include_str!("../assets/mylist.m3u8");

#[derive(Debug, Clone)]
pub struct PlaylistSource {
    pub name: String,
    pub url: Option<String>,
    pub cache_file: String,
    pub bundled_content: Option<&'static str>,
}

impl PlaylistSource {
    /// Exact same 4 built-in sources as Android PlaylistSource.java.
    pub fn built_in() -> Vec<Self> {
        vec![
            Self {
                name: "Source 1".into(),
                url: Some("https://iptv-org.github.io/iptv/countries/bd.m3u".into()),
                cache_file: "cache_bd.m3u8".into(),
                bundled_content: None,
            },
            Self {
                name: "বাংলা".into(),
                url: None,
                cache_file: "cache_bangla.m3u8".into(),
                bundled_content: Some(BUNDLED_IPTV_M3U8),
            },
            Self {
                name: "Source 2".into(),
                url: Some("https://raw.githubusercontent.com/ashik4u/mrgify-clean/main/playlist.m3u".into()),
                cache_file: "cache_sports.m3u8".into(),
                bundled_content: Some(BUNDLED_SPORTS_M3U8),
            },
            Self {
                name: "My List".into(),
                url: Some("https://raw.githubusercontent.com/shahriar-ahmed-seam/IPTV-lite/main/playlist.m3u".into()),
                cache_file: "cache_mylist.m3u8".into(),
                bundled_content: Some(BUNDLED_MYLIST_M3U8),
            },
        ]
    }

    /// Global IPTV source from https://github.com/iptv-org/iptv (all worldwide channels).
    pub fn global() -> Vec<Self> {
        vec![Self {
            name: "Global IPTV (iptv-org)".into(),
            url: Some("https://iptv-org.github.io/iptv/index.m3u".into()),
            cache_file: "cache_global_iptv_org.m3u8".into(),
            bundled_content: None,
        }]
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct CustomSourceEntry {
    pub name: String,
    pub url: String,
}

#[derive(Debug, Clone)]
pub struct CustomSources {
    file: PathBuf,
    entries: Vec<CustomSourceEntry>,
}

impl CustomSources {
    pub fn load(dir: &Path) -> Self {
        let file = dir.join(CUSTOM_SOURCES_FILE);
        let mut entries = Vec::new();
        if let Ok(raw) = fs::read_to_string(&file) {
            for line in raw.lines() {
                if line.trim().is_empty() {
                    continue;
                }
                if let Some((name, url)) = line.split_once(SEP) {
                    let url = url.trim();
                    if !url.is_empty() {
                        entries.push(CustomSourceEntry {
                            name: name.to_string(),
                            url: url.to_string(),
                        });
                    }
                }
            }
        }
        Self { file, entries }
    }

    pub fn entries(&self) -> Vec<CustomSourceEntry> {
        self.entries.clone()
    }

    pub fn exists(&self, url: &str) -> bool {
        self.entries.iter().any(|e| e.url == url)
    }

    pub fn add(&mut self, name: &str, url: &str) -> bool {
        let cleaned_name = name.trim().replace(SEP, " ").replace(['\n', '\r'], " ");
        let final_name = if cleaned_name.is_empty() {
            "আমার তালিকা".to_string()
        } else {
            cleaned_name
        };
        let url = url.trim();
        if url.is_empty() || !(url.starts_with("http://") || url.starts_with("https://")) {
            return false;
        }
        if self.exists(url) {
            return false;
        }
        self.entries.push(CustomSourceEntry {
            name: final_name,
            url: url.to_string(),
        });
        self.persist();
        true
    }

    pub fn remove(&mut self, url: &str) -> Option<String> {
        if let Some(pos) = self.entries.iter().position(|e| e.url == url) {
            let removed = self.entries.remove(pos);
            self.persist();
            Some(cache_filename_for_custom_url(&removed.url))
        } else {
            None
        }
    }

    pub fn as_sources(&self) -> Vec<PlaylistSource> {
        self.entries
            .iter()
            .map(|e| PlaylistSource {
                name: e.name.clone(),
                url: Some(e.url.clone()),
                cache_file: cache_filename_for_custom_url(&e.url),
                bundled_content: None,
            })
            .collect()
    }

    fn persist(&self) {
        let mut sb = String::new();
        for e in &self.entries {
            sb.push_str(&e.name);
            sb.push(SEP);
            sb.push_str(&e.url);
            sb.push('\n');
        }
        write_atomic(&self.file, &sb);
    }
}

pub fn cache_filename_for_custom_url(url: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in url.as_bytes() {
        hash ^= *b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("cache_custom_{:016x}.m3u8", hash)
}
