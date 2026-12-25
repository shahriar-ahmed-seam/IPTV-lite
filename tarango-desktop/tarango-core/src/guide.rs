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

pub fn matches_tab(ch: &Channel, tab: &str) -> bool {
    tab == ALL || (tab == BANGLA && ch.bangla) || ch.topic == tab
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
}
