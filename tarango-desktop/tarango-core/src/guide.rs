use std::collections::HashMap;
use std::sync::OnceLock;
use regex::Regex;
use crate::channel::Channel;

pub const ALL: &str = "সব চ্যানেল";
pub const BANGLA: &str = "বাংলা";
pub const FAV: &str = "পছন্দের";
pub const NEWS: &str = "খবর";
pub const SPORTS: &str = "খেলা";
pub const MOVIES: &str = "সিনেমা";
pub const KIDS: &str = "শিশু";
pub const MUSIC: &str = "গান";
pub const FAITH: &str = "ধর্ম";
pub const OTHER: &str = "অন্যান্য";

pub const TABS: [&str; 10] = [
    ALL, BANGLA, FAV, NEWS, SPORTS, MOVIES, KIDS, MUSIC, FAITH, OTHER,
];

// Global-specific categories derived from full iptv-org/iptv (11,478 channels) analysis.
pub const G_GENERAL: &str = "সাধারণ";
pub const G_ENTERTAINMENT: &str = "বিনোদন";
pub const G_NEWS_BIZ: &str = "খবর ও ব্যবসা";
pub const G_SERIES: &str = "সিরিজ ও নাটক";
pub const G_KIDS_ANIM: &str = "শিশু ও কার্টুন";
pub const G_DOCUMENTARY: &str = "তথ্যচিত্র";
pub const G_EDU_CULTURE: &str = "শিক্ষা ও সংস্কৃতি";
pub const G_LIFESTYLE: &str = "ভ্রমণ ও লাইফস্টাইল";

pub const GLOBAL_TABS: [&str; 15] = [
    ALL,
    FAV,
    G_GENERAL,
    G_ENTERTAINMENT,
    G_NEWS_BIZ,
    MOVIES,
    G_SERIES,
    SPORTS,
    G_KIDS_ANIM,
    MUSIC,
    G_DOCUMENTARY,
    G_EDU_CULTURE,
    G_LIFESTYLE,
    FAITH,
    OTHER,
];

fn station_names() -> &'static HashMap<&'static str, &'static str> {
    static NAMES: OnceLock<HashMap<&'static str, &'static str>> = OnceLock::new();
    NAMES.get_or_init(|| {
        let stations = [
            "btv|btvnational|বিটিভি", "btvctg|btvchattogram|বিটিভি চট্টগ্রাম",
            "btvworld|বিটিভি ওয়ার্ল্ড", "btvnews|বিটিভি নিউজ", "btvsangsad|সংসদ টিভি",
            "somoytv|somoynewstv|সময় টিভি", "ekattortv|ekattor71|একাত্তর টিভি",
            "channel24|চ্যানেল ২৪", "independenttv|ইন্ডিপেন্ডেন্ট টিভি",
            "jamunatv|jumunatv|যমুনা টিভি", "atnnews|এটিএন নিউজ", "atnbangla|এটিএন বাংলা",
            "ntv|এনটিভি", "banglavision|বাংলাভিশন", "ekusheytv|etv|একুশে টিভি",
            "channeli|চ্যানেল আই", "deeptotv|diptotv|দীপ্ত টিভি", "gazitv|গাজী টিভি",
            "maasrangatv|maasranga|মাছরাঙা টিভি", "satv|এসএ টিভি", "channel9|চ্যানেল ৯",
            "greentv|গ্রিন টিভি", "news24|নিউজ ২৪", "dbcnews|ডিবিসি নিউজ",
            "tsports|টি স্পোর্টস", "mohonatv|মোহনা টিভি", "deshtv|দেশ টিভি",
            "rtv|আরটিভি", "boishakhitv|বৈশাখী টিভি", "asiantv|এশিয়ান টিভি",
            "durontotv|দুরন্ত টিভি", "banglatv|বাংলা টিভি", "anandatv|আনন্দ টিভি",
            "mytv|মাই টিভি", "globaltv|গ্লোবাল টিভি", "bijoytv|বিজয় টিভি",
            "nexustv|নেক্সাস টিভি", "ekhontv|এখন টিভি", "rajdhanitv|রাজধানী টিভি",
            "starjalsha|স্টার জলসা", "zeebangla|জি বাংলা", "sonyaath|সনি আট",
            "sunbangla|সান বাংলা", "colorsbangla|কালার্স বাংলা", "zeebanglacinema|জি বাংলা সিনেমা",
            "ddbangla|ডিডি বাংলা", "abpananda|এবিপি আনন্দ", "zee24ghanta|জি ২৪ ঘণ্টা",
            "tv9bangla|টিভি নাইন বাংলা", "kolkatatv|কলকাতা টিভি", "sangeetbangla|সংগীত বাংলা",
            "peacetvbangla|পিস টিভি বাংলা", "channels|চ্যানেল এস", "moviebangla|মুভি বাংলা",
            "enter10bangla|এন্টার টেন বাংলা", "news18bangla|নিউজ ১৮ বাংলা", "atnbanglauk|এটিএন বাংলা ইউকে",
            "banglajago|বাংলা জাগো", "rplusnews|আর প্লাস নিউজ", "rplusgold|আর প্লাস গোল্ড",
            "aakashaath|আকাশ আট", "dhoommusic|ধুম মিউজিক", "republicbangla|রিপাবলিক বাংলা",
            "newstimebangla|নিউজ টাইম বাংলা", "calcuttanews|কলকাতা নিউজ", "colorsbanglacinema|কালার্স বাংলা সিনেমা",
            "madanichannelbangla|মাদানি চ্যানেল বাংলা", "news21banglatv|নিউজ ২১ বাংলা",
            "probashitvnews|প্রবাসী টিভি নিউজ", "rupashibanglatv|রূপসী বাংলা টিভি",
            "matribhumitv|মাতৃভূমি টিভি", "nantv|নান টিভি", "voktatv|ভোক্তা টিভি",
            "banglatveurope|বাংলা টিভি ইউরোপ", "khushboobangla|খুশবু বাংলা",
            "atnmusic|এটিএন মিউজিক", "drama24|ড্রামা ২৪", "musicbangla|মিউজিক বাংলা",
        ];
        let mut map = HashMap::new();
        for row in stations {
            let parts: Vec<&str> = row.split('|').collect();
            if let Some(&canonical) = parts.last() {
                for key in parts {
                    map.insert(key, canonical);
                }
            }
        }
        map
    })
}

fn quality_prefix_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)^\[bd\]\s*").unwrap())
}

fn quality_token_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    // Equivalent to Java's \s+(hd|backup|\(\d+p\)|\(bangladesh\))(?=\s|$)
    RE.get_or_init(|| Regex::new(r"(?i)\s+(hd|backup|\(\d+p\)|\(bangladesh\))(\s|$)").unwrap())
}

fn topic_patterns() -> &'static [(Regex, &'static str); 6] {
    static PATS: OnceLock<[(Regex, &'static str); 6]> = OnceLock::new();
    PATS.get_or_init(|| {
        [
            (Regex::new(r"news|somoy|ekattor|jamuna|channel 24|independent|abp ananda|ghanta|tv9|খবর|নিউজ").unwrap(), NEWS),
            (Regex::new(r"sport|cricket|football|খেলা").unwrap(), SPORTS),
            (Regex::new(r"movie|cinema|সিনেমা").unwrap(), MOVIES),
            (Regex::new(r"kid|cartoon|duronto|শিশু").unwrap(), KIDS),
            (Regex::new(r"music|sangeet|গান").unwrap(), MUSIC),
            (Regex::new(r"relig|islam|peace tv|ধর্ম").unwrap(), FAITH),
        ]
    })
}

/// Convert integer to Bengali digits (০-৯).
pub fn digits(n: usize) -> String {
    n.to_string()
        .chars()
        .map(|ch| {
            if ch.is_ascii_digit() {
                char::from_u32('০' as u32 + (ch as u32 - '0' as u32)).unwrap_or(ch)
            } else {
                ch
            }
        })
        .collect()
}

/// Match both Bengali and Latin numerals, regardless of whitespace in playlist names.
pub fn search_key(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.to_lowercase().chars() {
        let mapped = if ('০'..='৯').contains(&c) {
            char::from_u32('0' as u32 + (c as u32 - '০' as u32)).unwrap_or(c)
        } else {
            c
        };
        if !mapped.is_whitespace() {
            out.push(mapped);
        }
    }
    out
}

pub fn title(name: &str) -> String {
    let mut cleaned = quality_prefix_re().replace(name, "").into_owned();
    // Apply repeatedly because consecutive tokens like "HD (720p)" share whitespace boundaries.
    loop {
        let next = quality_token_re().replace_all(&cleaned, "$2").into_owned();
        if next == cleaned {
            break;
        }
        cleaned = next;
    }
    let key = cleaned.replace(' ', "").to_lowercase();
    if let Some(&label) = station_names().get(key.as_str()) {
        label.to_string()
    } else {
        name.to_string()
    }
}

pub fn is_bangla(name: &str, group: &str, canonical_title: &str) -> bool {
    if canonical_title != name {
        return true;
    }
    let combined = format!("{} {}", group, name).to_lowercase();
    combined.contains("bangla")
        || combined.contains("bengali")
        || combined.chars().any(|c| ('\u{0980}'..='\u{09ff}').contains(&c))
}

pub fn topic(name: &str, group: &str) -> &'static str {
    let combined = format!("{} {}", group, name).to_lowercase();
    for (re, label) in topic_patterns() {
        if re.is_match(&combined) {
            return label;
        }
    }
    OTHER
}

fn global_fallback_patterns() -> &'static [(Regex, &'static str); 11] {
    static PATS: OnceLock<[(Regex, &'static str); 11]> = OnceLock::new();
    PATS.get_or_init(|| {
        [
            (Regex::new(r"(?i)\b(news|cnn|bbc|cnbc|bloomberg|weather|parliament|business|finance)\b").unwrap(), G_NEWS_BIZ),
            (Regex::new(r"(?i)\b(sport|sports|cricket|football|soccer|espn|bein|golf|tennis|racing|fight|ufc|wwe)\b").unwrap(), SPORTS),
            (Regex::new(r"(?i)\b(movie|movies|cinema|film|cine|action|horror|thriller)\b").unwrap(), MOVIES),
            (Regex::new(r"(?i)\b(series|drama|novela|telenovela|sitcom)\b").unwrap(), G_SERIES),
            (Regex::new(r"(?i)\b(kid|kids|cartoon|anime|animation|junior|toon|baby|disney)\b").unwrap(), G_KIDS_ANIM),
            (Regex::new(r"(?i)\b(music|mtv|hits|rock|jazz|pop|concert|vh1|radio)\b").unwrap(), MUSIC),
            (Regex::new(r"(?i)\b(doc|documentary|history|nature|science|wild|discovery|nat geo)\b").unwrap(), G_DOCUMENTARY),
            (Regex::new(r"(?i)\b(edu|education|university|school|learn|culture|art|arte)\b").unwrap(), G_EDU_CULTURE),
            (Regex::new(r"(?i)\b(travel|cook|cooking|food|kitchen|lifestyle|fashion|auto|motor|hunt|fish|outdoor|relax)\b").unwrap(), G_LIFESTYLE),
            (Regex::new(r"(?i)\b(quran|islam|church|gospel|jesus|catholic|bible|faith|god|religion|ewtn|tbn|peace tv|madani)\b").unwrap(), FAITH),
            (Regex::new(r"(?i)\b(comedy|humor|entertain|entertainment|classic|retro|family)\b").unwrap(), G_ENTERTAINMENT),
        ]
    })
}

/// Maps semicolon-separated iptv-org `group-title` tags (with name fallback for Undefined)
/// into the dedicated Global category taxonomy. Supports multi-genre channels cleanly.
pub fn global_topics(name: &str, group: &str) -> Vec<&'static str> {
    let mut topics: Vec<&'static str> = Vec::new();
    let push_unique = |list: &mut Vec<&'static str>, label: &'static str| {
        if !list.contains(&label) {
            list.push(label);
        }
    };

    for raw_token in group.split(';') {
        match raw_token.trim().to_lowercase().as_str() {
            "general" | "public" => push_unique(&mut topics, G_GENERAL),
            "entertainment" | "comedy" | "family" | "classic" => push_unique(&mut topics, G_ENTERTAINMENT),
            "news" | "business" | "weather" | "legislative" => push_unique(&mut topics, G_NEWS_BIZ),
            "movies" => push_unique(&mut topics, MOVIES),
            "series" => push_unique(&mut topics, G_SERIES),
            "sports" => push_unique(&mut topics, SPORTS),
            "kids" | "animation" => push_unique(&mut topics, G_KIDS_ANIM),
            "music" => push_unique(&mut topics, MUSIC),
            "documentary" | "science" => push_unique(&mut topics, G_DOCUMENTARY),
            "education" | "culture" => push_unique(&mut topics, G_EDU_CULTURE),
            "lifestyle" | "travel" | "cooking" | "outdoor" | "auto" | "relax" => {
                push_unique(&mut topics, G_LIFESTYLE)
            }
            "religious" => push_unique(&mut topics, FAITH),
            _ => {}
        }
    }

    if topics.is_empty() {
        for (re, label) in global_fallback_patterns() {
            if re.is_match(name) {
                push_unique(&mut topics, label);
                break;
            }
        }
    }

    if topics.is_empty() {
        topics.push(OTHER);
    }
    topics
}

pub fn matches_tab(ch: &Channel, tab: &str) -> bool {
    tab == ALL || (tab == BANGLA && ch.bangla) || ch.topic == tab
}

pub fn matches_global_tab(ch: &Channel, tab: &str) -> bool {
    tab == ALL || ch.global_topics.iter().any(|t| t == tab)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_names_and_categories_match_android() {
        let c = Channel::new("[BD] Somoy TV HD (720p)", "http://x", "General", None);
        assert_eq!("সময় টিভি", c.title);
        assert!(c.matches(NEWS));
        assert!(c.matches(BANGLA));
        assert_eq!("১০২", digits(102));
        assert_eq!(title("Enter10 Bangla"), title("Enter 10 Bangla"));
    }

    #[test]
    fn search_accepts_both_numeral_systems() {
        let c = Channel::new("Channel 24", "http://x", "Bangla", None);
        assert!(c.search.contains(&search_key("চ্যানেল 24")));
        assert!(c.search.contains(&search_key("channel২৪")));
        assert!(c.search.contains(&search_key("চ্যানেল২৪")));
    }

    #[test]
    fn global_categories_map_multitag_and_undefined_channels() {
        let multi = Channel::new("Action Flicks", "http://x/1", "Movies;Series", None);
        assert!(multi.matches_for_mode(MOVIES, true));
        assert!(multi.matches_for_mode(G_SERIES, true));
        assert!(!multi.matches_for_mode(OTHER, true));

        let doc = Channel::new("Wild Earth", "http://x/2", "Documentary;Science", None);
        assert!(doc.matches_for_mode(G_DOCUMENTARY, true));

        let undef_news = Channel::new("World News 24", "http://x/3", "Undefined", None);
        assert!(undef_news.matches_for_mode(G_NEWS_BIZ, true));

        let truly_other = Channel::new("Home Shopping 1", "http://x/4", "Shop", None);
        assert!(truly_other.matches_for_mode(OTHER, true));
    }
}
