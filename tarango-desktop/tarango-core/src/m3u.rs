use crate::channel::Channel;
use crate::guide;

/// Exact port of M3UParser.java + `tvg-id` country extraction for Global exploration.
pub fn parse(raw: &str) -> Vec<Channel> {
    let mut out = Vec::new();
    let mut pending_name: Option<String> = None;
    let mut pending_group = String::from("Other");
    let mut pending_logo: Option<String> = None;
    let mut pending_country = String::new();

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

            pending_country = extract_attr(line, "tvg-id")
                .map(|id| guide::extract_country_from_tvg_id(&id))
                .unwrap_or_default();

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
                out.push(Channel::new_with_country(
                    name,
                    line,
                    std::mem::take(&mut pending_group),
                    pending_logo.take(),
                    std::mem::take(&mut pending_country),
                ));
            }
        }
        pending_group = String::from("Other");
        pending_logo = None;
        pending_country.clear();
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
    fn parses_channels_country_and_skips_drm() {
        let sample = r#"#EXTM3U
#EXTINF:-1 tvg-id="SomoyTV.bd@HD" tvg-logo="https://example.com/a.png" group-title="Bangla",Somoy TV
https://example.com/somoy.m3u8
#EXTINF:-1 group-title="Sports",DRM Stream
#KODIPROP:inputstream.adaptive.license_key=abc
https://example.com/drm.mpd
#EXTINF:-1 tvg-id="CNN.us@SD" tvg-logo="invalid" group-title="",CNN
http://example.com/cnn.m3u8
"#;
        let parsed = parse(sample);
        assert_eq!(2, parsed.len());
        assert_eq!("Somoy TV", parsed[0].name);
        assert_eq!("BD", parsed[0].country);
        assert_eq!("south_asia", parsed[0].region);
        assert_eq!("US", parsed[1].country);
        assert_eq!("north_america", parsed[1].region);
    }
}
