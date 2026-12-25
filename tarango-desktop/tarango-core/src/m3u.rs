use crate::channel::Channel;

/// Exact port of M3UParser.java.
pub fn parse(raw: &str) -> Vec<Channel> {
    let mut out = Vec::new();
    let mut pending_name: Option<String> = None;
    let mut pending_group = String::from("Other");
    let mut pending_logo: Option<String> = None;

    for line_raw in raw.lines() {
        let line = line_raw.trim();
        if line.is_empty() {
            continue;
        }

        if line.starts_with("#EXTINF") {
            pending_group = extract_attr(line, "group-title")
                .filter(|g| !g.is_empty())
                .unwrap_or_else(|| "Other".to_string());

            pending_logo = extract_attr(line, "tvg-logo")
                .map(|s| s.trim().to_string())
                .filter(|s| s.starts_with("http"));

            let name = match line.rfind(',') {
                Some(idx) if idx + 1 < line.len() => line[idx + 1..].trim().to_string(),
                _ => String::new(),
            };

            if name.starts_with("#KODIPROP") || name.contains("license_key") {
                pending_name = None;
            } else {
                pending_name = Some(name);
            }
            continue;
        }

        if line.starts_with('#') {
            if line.contains("license_key") || line.starts_with("#KODIPROP") {
                pending_name = None;
            }
            continue;
        }

        if let Some(name) = pending_name.take() {
            if !name.is_empty() && is_playable_url(line) {
                out.push(Channel::new(
                    name,
                    line,
                    std::mem::take(&mut pending_group),
                    pending_logo.take(),
                ));
            }
        }
        pending_group = String::from("Other");
        pending_logo = None;
    }

    out
}

fn is_playable_url(url: &str) -> bool {
    url.starts_with("http://") || url.starts_with("https://")
}

fn extract_attr(line: &str, attr: &str) -> Option<String> {
    let key = format!("{}=\"", attr);
    let start = line.find(&key)? + key.len();
    let end = line[start..].find('"')? + start;
    Some(line[start..end].trim().to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_channels_and_skips_drm() {
        let sample = r#"#EXTM3U
#EXTINF:-1 tvg-logo="https://example.com/a.png" group-title="Bangla",Somoy TV
https://example.com/somoy.m3u8
#EXTINF:-1 group-title="Sports",DRM Stream
#KODIPROP:inputstream.adaptive.license_key=abc
https://example.com/drm.mpd
#EXTINF:-1 tvg-logo="invalid" group-title="",BTV
http://example.com/btv.m3u8
"#;
        let parsed = parse(sample);
        assert_eq!(2, parsed.len());
        assert_eq!("Somoy TV", parsed[0].name);
        assert_eq!(Some("https://example.com/a.png".to_string()), parsed[0].logo);
        assert_eq!("BTV", parsed[1].name);
        assert_eq!("Other", parsed[1].group);
        assert_eq!(None, parsed[1].logo);
    }
}
