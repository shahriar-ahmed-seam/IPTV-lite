use crate::channel::Channel;
use crate::guide;

/// M3U parser with `tvg-id` country extraction + `#EXTVLCOPT` (`http-user-agent`, `http-referrer`)
/// and Kodi pipe-header (`url|User-Agent=...&Referer=...`) support so protected working links are never missed.
pub fn parse(raw: &str) -> Vec<Channel> {
    let mut out = Vec::new();
    let mut pending_name: Option<String> = None;
    let mut pending_group = String::from("Other");
    let mut pending_logo: Option<String> = None;
    let mut pending_country = String::new();
    let mut pending_ua: Option<String> = None;
    let mut pending_referer: Option<String> = None;

    for line_raw in raw.lines() {
        let line = line_raw.trim().trim_start_matches('\u{feff}');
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

            pending_ua = None;
            pending_referer = None;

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

        if line.starts_with("#EXTVLCOPT:") {
            let opt = &line["#EXTVLCOPT:".len()..];
            if let Some((k, v)) = opt.split_once('=') {
                let key = k.trim().to_ascii_lowercase();
                let val = v.trim();
                if !val.is_empty() {
                    if key == "http-user-agent" {
                        pending_ua = Some(val.to_string());
                    } else if key == "http-referrer" || key == "http-referer" {
                        pending_referer = Some(val.to_string());
                    }
                }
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
            let (clean_url, pipe_ua, pipe_ref) = split_pipe_headers(line);
            let ua = pending_ua.take().or(pipe_ua);
            let referer = pending_referer.take().or(pipe_ref);
            if !name.is_empty() && is_playable_url(clean_url) {
                out.push(Channel::new_full(
                    name,
                    clean_url,
                    std::mem::take(&mut pending_group),
                    pending_logo.take(),
                    std::mem::take(&mut pending_country),
                    ua,
                    referer,
                ));
            }
        }
        pending_group = String::from("Other");
        pending_logo = None;
        pending_country.clear();
        pending_ua = None;
        pending_referer = None;
    }

    out
}

fn split_pipe_headers(raw_url: &str) -> (&str, Option<String>, Option<String>) {
    let Some((base, rest)) = raw_url.split_once('|') else {
        return (raw_url, None, None);
    };
    let mut ua = None;
    let mut referer = None;
    for pair in rest.split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            let key = k.trim().to_ascii_lowercase();
            let val = v.trim().trim_matches('"');
            if val.is_empty() {
                continue;
            }
            if key == "user-agent" {
                ua = Some(val.to_string());
            } else if key == "referer" || key == "referrer" {
                referer = Some(val.to_string());
            }
        }
    }
    (base.trim(), ua, referer)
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
    fn parses_channels_country_headers_and_skips_drm() {
        let sample = r#"#EXTM3U
#EXTINF:-1 tvg-id="SomoyTV.bd@HD" tvg-logo="https://example.com/a.png" group-title="Bangla",Somoy TV
#EXTVLCOPT:http-user-agent=CustomAgent/2.0
#EXTVLCOPT:http-referrer=https://origin.example.com/
https://example.com/somoy.m3u8
#EXTINF:-1 group-title="Sports",DRM Stream
#KODIPROP:inputstream.adaptive.license_key=abc
https://example.com/drm.mpd
#EXTINF:-1 tvg-id="CNN.us@SD" tvg-logo="invalid" group-title="",CNN
http://example.com/cnn.m3u8|User-Agent=PipeUA&Referer=https://ref.example.com/
"#;
        let parsed = parse(sample);
        assert_eq!(2, parsed.len());
        assert_eq!("Somoy TV", parsed[0].name);
        assert_eq!("BD", parsed[0].country);
        assert_eq!("south_asia", parsed[0].region);
        assert_eq!(Some("CustomAgent/2.0"), parsed[0].user_agent.as_deref());
        assert_eq!(Some("https://origin.example.com/"), parsed[0].referer.as_deref());
        assert_eq!("US", parsed[1].country);
        assert_eq!("http://example.com/cnn.m3u8", parsed[1].url);
        assert_eq!(Some("PipeUA"), parsed[1].user_agent.as_deref());
        assert_eq!(Some("https://ref.example.com/"), parsed[1].referer.as_deref());
    }
}
