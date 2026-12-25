use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use crate::cache::write_atomic;
use crate::channel::Channel;

const FAVORITES_FILE: &str = "favorites.dat";
const SEP: char = '\u{0001}';

/// Exact port of Favorites.java with `replace_url` for automatic URL migration.
#[derive(Debug, Clone)]
pub struct Favorites {
    file: PathBuf,
    lines: Vec<String>,
    urls: HashSet<String>,
}

impl Favorites {
    pub fn load(dir: &Path) -> Self {
        let file = dir.join(FAVORITES_FILE);
        let mut favs = Self {
            file,
            lines: Vec::new(),
            urls: HashSet::new(),
        };
        if let Ok(raw) = fs::read_to_string(&favs.file) {
            for line in raw.lines() {
                if !line.trim().is_empty() {
                    favs.add_line(line.to_string());
                }
            }
        }
        favs
    }

    fn add_line(&mut self, line: String) {
        let url = url_of(&line).to_string();
        if !url.is_empty() && self.urls.insert(url) {
            self.lines.push(line);
        }
    }

    pub fn is_favorite(&self, url: &str) -> bool {
        self.urls.contains(url)
    }

    pub fn is_empty(&self) -> bool {
        self.lines.is_empty()
    }

    pub fn add(&mut self, c: &Channel) -> bool {
        if c.url.is_empty() || self.is_favorite(&c.url) {
            return false;
        }
        let line = format!(
            "{}{SEP}{}{SEP}{}{SEP}{}",
            safe(&c.url),
            safe(&c.name),
            safe(&c.group),
            safe(c.logo.as_deref().unwrap_or(""))
        );
        self.lines.push(line);
        self.urls.insert(c.url.clone());
        self.persist();
        true
    }

    pub fn remove(&mut self, url: &str) -> bool {
        if let Some(pos) = self.lines.iter().position(|l| url_of(l) == url) {
            self.lines.remove(pos);
            self.urls.remove(url);
            self.persist();
            true
        } else {
            false
        }
    }

    pub fn replace_url(&mut self, old_url: &str, replacement: &Channel) -> bool {
        if old_url.is_empty() || replacement.url.is_empty() || old_url == replacement.url {
            return false;
        }
        if !self.is_favorite(old_url) {
            return false;
        }
        let already_has_replacement = self.is_favorite(&replacement.url);
        let mut updated = Vec::with_capacity(self.lines.len());
        for line in &self.lines {
            if url_of(line) == old_url {
                if !already_has_replacement {
                    let parts: Vec<&str> = line.split(SEP).collect();
                    let name = if !replacement.name.is_empty() {
                        replacement.name.as_str()
                    } else {
                        parts.get(1).copied().unwrap_or("")
                    };
                    let group = if !replacement.group.is_empty() {
                        replacement.group.as_str()
                    } else {
                        parts.get(2).copied().unwrap_or("Favorites")
                    };
                    let logo = replacement
                        .logo
                        .as_deref()
                        .unwrap_or_else(|| parts.get(3).copied().unwrap_or(""));
                    updated.push(format!(
                        "{}{SEP}{}{SEP}{}{SEP}{}",
                        safe(&replacement.url),
                        safe(name),
                        safe(group),
                        safe(logo)
                    ));
                }
            } else {
                updated.push(line.clone());
            }
        }
        self.lines = updated;
        self.urls.remove(old_url);
        self.urls.insert(replacement.url.clone());
        self.persist();
        true
    }

    pub fn list(&self) -> Vec<Channel> {
        self.lines
            .iter()
            .filter_map(|line| {
                let parts: Vec<&str> = line.split(SEP).collect();
                let url = parts.first().copied().unwrap_or("");
                if url.is_empty() {
                    return None;
                }
                let name = parts.get(1).copied().filter(|s| !s.is_empty()).unwrap_or(url);
                let group = parts.get(2).copied().filter(|s| !s.is_empty()).unwrap_or("Favorites");
                let logo = parts.get(3).copied().filter(|s| !s.is_empty()).map(|s| s.to_string());
                Some(Channel::new(name, url, group, logo))
            })
            .collect()
    }

    fn persist(&self) {
        let mut sb = String::new();
        for line in &self.lines {
            sb.push_str(line);
            sb.push('\n');
        }
        write_atomic(&self.file, &sb);
    }
}

fn url_of(line: &str) -> &str {
    line.split_once(SEP).map(|(u, _)| u).unwrap_or(line)
}

fn safe(s: &str) -> String {
    s.replace(SEP, " ").replace(['\n', '\r'], " ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn add_replace_and_reload_preserve_order() {
        let dir = tempdir().unwrap();
        let mut favs = Favorites::load(dir.path());
        let c1 = Channel::new("Somoy TV", "http://x/old.m3u8", "News", None);
        let c2 = Channel::new("BTV", "http://x/btv.m3u8", "Bangla", None);
        let c1_new = Channel::new("Somoy TV", "http://x/new.m3u8", "News", Some("http://img/s.png".into()));

        assert!(favs.add(&c1));
        assert!(favs.add(&c2));
        assert!(favs.replace_url(&c1.url, &c1_new));

        let reloaded = Favorites::load(dir.path());
        let list = reloaded.list();
        assert_eq!(2, list.len());
        assert_eq!("http://x/new.m3u8", list[0].url);
        assert_eq!("http://x/btv.m3u8", list[1].url);
    }
}
