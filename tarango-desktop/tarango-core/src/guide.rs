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
pub const ANIME: &str = "অ্যানিমে";
pub const KIDS: &str = "শিশু";
pub const MUSIC: &str = "গান";
pub const FAITH: &str = "ধর্ম";
pub const OTHER: &str = "অন্যান্য";

pub const TABS: [&str; 11] = [
    ALL, BANGLA, FAV, NEWS, SPORTS, MOVIES, ANIME, KIDS, MUSIC, FAITH, OTHER,
];

// Dedicated 17-category Global IPTV taxonomy (discovery-first order)
pub const G_NEWS_BIZ: &str = "খবর ও ব্যবসা";
pub const G_SERIES: &str = "সিরিজ ও নাটক";
pub const G_ENTERTAINMENT: &str = "বিনোদন";
pub const G_KIDS_ANIM: &str = "শিশু ও কার্টুন";
pub const G_MUSIC: &str = "গান ও রেডিও";
pub const G_DOCUMENTARY: &str = "তথ্যচিত্র";
pub const G_EDU_CULTURE: &str = "শিক্ষা ও সংস্কৃতি";
pub const G_LIFESTYLE: &str = "ভ্রমণ ও লাইফস্টাইল";
pub const G_GENERAL: &str = "সাধারণ টিভি";
pub const G_REGIONAL: &str = "আঞ্চলিক টিভি";
pub const G_SHOP: &str = "শপিং";

pub const GLOBAL_TABS: [&str; 18] = [
    ALL,
    FAV,
    ANIME,
    G_NEWS_BIZ,
    SPORTS,
    MOVIES,
    G_SERIES,
    G_ENTERTAINMENT,
    G_KIDS_ANIM,
    G_MUSIC,
    G_DOCUMENTARY,
    G_EDU_CULTURE,
    G_LIFESTYLE,
    FAITH,
    G_GENERAL,
    G_REGIONAL,
    G_SHOP,
    OTHER,
];

pub const GLOBAL_REGIONS: [(&str, &str); 8] = [
    ("", "সব দেশ"),
    ("south_asia", "দক্ষিণ এশিয়া"),
    ("north_america", "উত্তর আমেরিকা"),
    ("europe", "ইউরোপ"),
    ("mena", "মধ্যপ্রাচ্য"),
    ("east_se_asia", "পূর্ব এশিয়া"),
    ("latam", "লাতিন আমেরিকা"),
    ("africa_oceania", "আফ্রিকা ও ওশেনিয়া"),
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
    RE.get_or_init(|| Regex::new(r"(?i)\s+(hd|backup|\(\d+p\)|\(bangladesh\))(\s|$)").unwrap())
}

fn anime_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)(anime|animax|aniplus|crunchyroll|funimation|hidive|retrocrush|toonami|naruto|one piece|dragon ball|yu-gi-oh|pok[eé]mon|lupin|inuyasha|bleach|sailor moon|saint seiya|detective conan|digimon|beyblade|gundam|otaku|shonen|ghibli|\bmangas?\b|doraemon|অ্যানিমে)").unwrap()
    })
}

fn topic_patterns() -> &'static [(Regex, &'static str); 7] {
    static PATS: OnceLock<[(Regex, &'static str); 7]> = OnceLock::new();
    PATS.get_or_init(|| {
        [
            (Regex::new(r"news|somoy|ekattor|jamuna|channel 24|independent|abp ananda|ghanta|tv9|খবর|নিউজ").unwrap(), NEWS),
            (Regex::new(r"sport|cricket|football|খেলা").unwrap(), SPORTS),
            (Regex::new(r"movie|cinema|সিনেমা").unwrap(), MOVIES),
            (Regex::new(r"(?i)(anime|animax|aniplus|crunchyroll|hidive|retrocrush|naruto|one piece|dragon ball|yu-gi-oh|pok[eé]mon|doraemon|\bmangas?\b|অ্যানিমে)").unwrap(), ANIME),
            (Regex::new(r"kid|cartoon|duronto|শিশু").unwrap(), KIDS),
            (Regex::new(r"music|sangeet|গান").unwrap(), MUSIC),
            (Regex::new(r"relig|islam|peace tv|ধর্ম").unwrap(), FAITH),
        ]
    })
}

fn global_multilingual_rules() -> &'static [(Regex, &'static str); 13] {
    static PATS: OnceLock<[(Regex, &'static str); 13]> = OnceLock::new();
    PATS.get_or_init(|| {
        [
            // Shopping / Teleshop
            (Regex::new(r"(?i)\b(shop|shopping|qvc|hse|hse24|teleshop|televentas|store|mall|jewelry|jtv|home shopping|channel 21|juwelo|mediashop|shoptv|tvshop)\b").unwrap(), G_SHOP),
            // News, Business, Weather, Parliament (multilingual)
            (Regex::new(r"(?i)(news|noticias|notícias|haber|nachrichten|nieuws|nyheter|wiadomości|wiadomosci|новости|вести|أخبار|اخبار|खबर|समाचार|নিউজ|খবর|\binfo\b|24h|24/7|cnn|bbc|cnbc|bloomberg|euronews|france 24|\bdw\b|\brt\b|al jazeera|sky news|fox news|msnbc|weather|meteo|météo|wetter|tiempo|parliament|senate|congress|c-span|business|finance|economy|economia|wirtschaft|bourse|tagesschau|welt|ntv|bfm|lci|tg24|tgcom|tvn24|polsat news|aaj tak|ndtv|abp|republic)").unwrap(), G_NEWS_BIZ),
            // Sports (multilingual)
            (Regex::new(r"(?i)(sport|sports|deporte|deportes|esporte|esportes|futbol|fútbol|football|soccer|cricket|espn|bein|dazn|eurosport|golf|tennis|racing|motor|f1|moto|bike|cycling|fight|boxing|ufc|wwe|nba|nfl|mlb|nhl|hockey|rugby|chess|satranc|match tv|матч|رياضة|رياضية|खेल|খেলা|atletic|stadium|arena sport|super ?sport|fox sports|sky sport|tyc|gol tv|ballcaster)").unwrap(), SPORTS),
            // Movies & Cinema (multilingual)
            (Regex::new(r"(?i)(movie|movies|cinema|cinéma|cine|film|films|película|peliculas|kino|кино|фильм|أفلام|افلام|সিনেমা|सिनेमा|मूवी|hbo|cinemax|starz|showtime|paramount|universal|sony pix|tcm|amc|hallmark|action|horror|thriller|sci-fi|western|bollywood|hollywood|tollywood|kollywood|filmy|flix|grjngo|golden|rakuten)").unwrap(), MOVIES),
            // Series & Drama (multilingual)
            (Regex::new(r"(?i)(series|série|serie|drama|dramas|novela|telenovela|sitcom|soap|crime|detective|mystery|\bcsi\b|сериал|دراما|مسلسلات|ড্রামা|নাটক|calle 13|axn|fox life|sony ent|star world|tvn fabula|story)").unwrap(), G_SERIES),
            // Kids & Animation (multilingual)
            (Regex::new(r"(?i)(kid|kids|cartoon|anime|animation|animación|niños|infantil|kinder|jeunesse|bambini|детск|мульт|أطفال|اطفال|बच्चों|শিশু|junior|toon|toons|baby|disney|nickelodeon|\bnick\b|boing|clan|gulli|kika|super rtl|pogo|hungama|chutti|sonic|ducktv|cocomelon|peppa|lego|pokemon|doraemon|boomerang|cbbc|cbeebies|pbs kids|treehouse)").unwrap(), G_KIDS_ANIM),
            // Music & Radio (multilingual)
            (Regex::new(r"(?i)(music|música|musica|musik|musique|музыка|موسيقى|গান|সংগীত|संगीत|mtv|vh1|hits|rock|jazz|\bpop\b|concert|radio|\bfm\b|beats|dance|club|techno|trance|hip ?hop|\brap\b|classical|opera|schlager|folk|melody|songs|9xm|b4u music|mastiii|zing|vevo|trace|mcm|mezzo|deluxe music|kiss tv|capital tv|4fun|eska|shanson|europa plus|energy|nrj|virgin radio|rtl 102)").unwrap(), G_MUSIC),
            // Documentary, Nature, Science, History (multilingual)
            (Regex::new(r"(?i)(\bdoc\b|docu|documentary|documental|dokument|история|наука|природа|وثائقية|তথ্যচিত্র|history|historia|nature|natur|natura|teva|animal planet|wildlife|\bwild\b|science|\bsci\b|astro|space|nasa|discovery|nat geo|national geographic|smithsonian|curiosity|earth|planet|ocean|love nature|viasat explore|viasat history|da vinci|\bgeo\b|phoenix|\barte\b|terra|dmax|archive)").unwrap(), G_DOCUMENTARY),
            // Education & Culture (multilingual)
            (Regex::new(r"(?i)(edu|education|educación|educacao|university|universidad|school|campus|learn|academy|knowledge|culture|cultura|kultur|культура|ثقافة|শিক্ষা|সংস্কৃতি|\bart\b|arts|museum|theatre|theater|books|literat|public tv|\bpbs\b|tv escola|futura|unam|canal once|\balpha\b|3sat|srf|tvp kultura)").unwrap(), G_EDU_CULTURE),
            // Lifestyle, Travel, Cooking, Outdoor, Auto, Gaming (multilingual)
            (Regex::new(r"(?i)(travel|tourism|viaje|reisen|voyage|cook|cooking|food|kitchen|cocina|cuisine|chef|gourmet|tasty|taste|dacha|lifestyle|fashion|moda|beauty|health|fitness|yoga|wellness|garden|\bhome\b|hgtv|diy|design|auto|\bcar\b|cars|drive|outdoor|hunt|fish|fishing|camping|relax|ambient|fireplace|aquarium|beach|gaming|game|esports|twitch|tech|gadget|poker|casino|real estate|boi)").unwrap(), G_LIFESTYLE),
            // Faith & Religion (multilingual)
            (Regex::new(r"(?i)(quran|qur'an|koran|islam|islamic|makkah|mecca|madina|medina|sunnah|iqraa|resala|al-majd|peace tv|madani|huda|deen|shia|ahlulbayt|church|gospel|jesus|christ|christian|catholic|bibel|bible|faith|\bgod\b|religion|relig|ewtn|tbn|daystar|hope channel|3abn|calvary|angel tv|shalom|goodness|harvest|sonlife|grace|blessing|miracle|worship|praise|\bkto\b|tv trwam|spas|спас|союз|ভক্তি|ধর্ম|bhakti|aastha|sanskar|sadhna|shraddha|divya|satsang|buddha|dharma|sikh|gurbani|chabad|torah)").unwrap(), FAITH),
            // Entertainment, Comedy, Classic, Major Networks (multilingual)
            (Regex::new(r"(?i)(entertain|comedy|comedia|humor|funny|laugh|classic|clásico|clasico|retro|vintage|\bgold\b|family|familia|variety|\bshow\b|reality|talk|celebrity|buzzfeed|failarmy|pluto|xumo|samsung|plex|\brtl\b|prosieben|sat\.?1|\bvox\b|kabel|sixx|tele 5|\brai\b|mediaset|canale 5|italia 1|la7|antena 3|telecinco|cuatro|la sexta|tf1|\bm6\b|\bc8\b|\bw9\b|\btmc\b|itv|channel 4|channel 5|\bcbs\b|\bnbc\b|\babc\b|\bfox\b|\bcw\b|\btnt\b|\btbs\b|usa network|bravo|syfy|\btlc\b|\bbet\b|tv2|tv3|tv4|tv5|tv6|\btvn\b|polsat|\bprima\b|\bnova\b|markiza|\bjoj\b|pro tv|antena 1|kanal d|show tv|star tv|\batv\b|beyaz tv|tv8|\bmbc\b|rotana|osn|\bzee\b|\bsony\b|star plus|\bcolors\b|sab tv|dangal|sun tv|gemini|asianet|mazhavil|vijay|surya|kairali|polimer|jaya|kalaignar|manorama|\betv\b|\bdd\b|\bptv\b|\bary\b|\bhum\b|samaa|express|sctv|rcti|indosiar|mnctv|trans tv|trans7|antv|gtv|net tv|globo|sbt|record|band|rede|telefe|eltrece|caracol|rcn|televisa|azteca|univision|telemundo|\bmega\b|chilevision|tln|be mad|big time|brit asia|cctv)").unwrap(), G_ENTERTAINMENT),
            // Local / Regional / Municipal TV (multilingual)
            (Regex::new(r"(?i)(canal|canale|channel|tv \d+|ch\d+|rtv|fernsehen|regional|local|city|ciudad|municipal|county|metro|community|public access|cable|tele[a-z]+|teve|televisi[oó]n|rete |\btva\b|\butv\b|brtv|bhtv|bx1|vtv|htv|btv|ntv|ktv|stv|wtv|\bsat\b|\btv$|tv\s*\(|vision|visión|arutz|\bal[ -])").unwrap(), G_REGIONAL),
        ]
    })
}

fn tvg_country_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\.([a-zA-Z]{2})(?:@|$)").unwrap())
}

/// Extracts normalized 2-letter country code from `tvg-id` (e.g., `SomoyTV.bd@HD` -> `"BD"`).
pub fn extract_country_from_tvg_id(tvg_id: &str) -> String {
    if let Some(caps) = tvg_country_re().captures(tvg_id.trim()) {
        let cc = caps[1].to_uppercase();
        if cc == "GB" {
            return "UK".to_string();
        }
        return cc;
    }
    String::new()
}

pub fn region_for_country(cc: &str) -> &'static str {
    match cc {
        "BD" | "IN" | "PK" | "NP" | "LK" | "AF" | "BT" | "MV" => "south_asia",
        "US" | "CA" => "north_america",
        "UK" | "GB" | "IE" | "DE" | "FR" | "IT" | "ES" | "PT" | "NL" | "BE" | "LU" | "CH"
        | "AT" | "SE" | "NO" | "DK" | "FI" | "IS" | "PL" | "CZ" | "SK" | "HU" | "RO" | "BG"
        | "GR" | "HR" | "RS" | "SI" | "BA" | "ME" | "MK" | "AL" | "UA" | "BY" | "RU" | "MD"
        | "EE" | "LV" | "LT" | "CY" | "MT" | "GE" | "AM" | "AZ" | "XK" | "AD" | "MC" | "SM"
        | "LI" | "FO" => "europe",
        "AE" | "SA" | "QA" | "KW" | "BH" | "OM" | "YE" | "IQ" | "IR" | "SY" | "JO" | "LB"
        | "PS" | "IL" | "EG" | "LY" | "TN" | "DZ" | "MA" | "TR" | "SD" | "MR" => "mena",
        "JP" | "KR" | "KP" | "CN" | "HK" | "TW" | "MO" | "MN" | "ID" | "MY" | "SG" | "TH"
        | "VN" | "PH" | "MM" | "KH" | "LA" | "BN" | "TL" => "east_se_asia",
        "BR" | "MX" | "AR" | "CL" | "CO" | "PE" | "VE" | "EC" | "BO" | "PY" | "UY" | "CR"
        | "PA" | "GT" | "HN" | "SV" | "NI" | "DO" | "PR" | "CU" | "JM" | "TT" | "HT" | "GY"
        | "SR" | "BZ" | "CW" | "AW" | "BS" | "BB" => "latam",
        "AU" | "NZ" | "FJ" | "PG" | "ZA" | "NG" | "GH" | "KE" | "TZ" | "UG" | "ET" | "CM"
        | "CI" | "SN" | "CD" | "CG" | "AO" | "MZ" | "ZW" | "ZM" | "BW" | "NA" | "MU" | "MG"
        | "RW" | "BJ" | "BF" | "ML" | "NE" | "TG" | "TD" | "GA" | "GQ" | "SO" | "ER" | "DJ"
        | "GM" | "SL" | "LR" | "MW" | "SZ" | "LS" | "CV" | "ST" | "SC" | "KM" | "SS" | "CF"
        | "GW" | "GN" => "africa_oceania",
        _ => "",
    }
}

/// Returns `(flag_emoji, english_name, bangla_name)` for a 2-letter country code.
pub fn country_meta(cc: &str) -> (&'static str, &'static str, &'static str) {
    match cc {
        "BD" => ("🇧🇩", "Bangladesh", "বাংলাদেশ"),
        "IN" => ("🇮🇳", "India", "ভারত"),
        "PK" => ("🇵🇰", "Pakistan", "পাকিস্তান"),
        "NP" => ("🇳🇵", "Nepal", "নেপাল"),
        "LK" => ("🇱🇰", "Sri Lanka", "শ্রীলঙ্কা"),
        "AF" => ("🇦🇫", "Afghanistan", "আফগানিস্তান"),
        "US" => ("🇺🇸", "USA United States America", "যুক্তরাষ্ট্র"),
        "CA" => ("🇨🇦", "Canada", "কানাডা"),
        "UK" | "GB" => ("🇬🇧", "UK United Kingdom Britain England", "যুক্তরাজ্য"),
        "IE" => ("🇮🇪", "Ireland", "আয়ারল্যান্ড"),
        "DE" => ("🇩🇪", "Germany", "জার্মানি"),
        "FR" => ("🇫🇷", "France", "ফ্রান্স"),
        "IT" => ("🇮🇹", "Italy", "ইতালি"),
        "ES" => ("🇪🇸", "Spain", "স্পেন"),
        "PT" => ("🇵🇹", "Portugal", "পর্তুগাল"),
        "NL" => ("🇳🇱", "Netherlands Holland", "নেদারল্যান্ডস"),
        "BE" => ("🇧🇪", "Belgium", "বেলজিয়াম"),
        "CH" => ("🇨🇭", "Switzerland", "সুইজারল্যান্ড"),
        "AT" => ("🇦🇹", "Austria", "অস্ট্রিয়া"),
        "SE" => ("🇸🇪", "Sweden", "সুইডেন"),
        "NO" => ("🇳🇴", "Norway", "নরওয়ে"),
        "DK" => ("🇩🇰", "Denmark", "ডেনমার্ক"),
        "FI" => ("🇫🇮", "Finland", "ফিনল্যান্ড"),
        "PL" => ("🇵🇱", "Poland", "পোল্যান্ড"),
        "CZ" => ("🇨🇿", "Czechia Czech", "চেকিয়া"),
        "SK" => ("🇸🇰", "Slovakia", "স্লোভাকিয়া"),
        "HU" => ("🇭🇺", "Hungary", "হাঙ্গেরি"),
        "RO" => ("🇷🇴", "Romania", "রোমানিয়া"),
        "BG" => ("🇧🇬", "Bulgaria", "বুলগেরিয়া"),
        "GR" => ("🇬🇷", "Greece", "গ্রিস"),
        "UA" => ("🇺🇦", "Ukraine", "ইউক্রেন"),
        "RU" => ("🇷🇺", "Russia", "রাশিয়া"),
        "RS" => ("🇷🇸", "Serbia", "সার্বিয়া"),
        "HR" => ("🇭🇷", "Croatia", "ক্রোয়েশিয়া"),
        "TR" => ("🇹🇷", "Turkey Turkiye", "তুরস্ক"),
        "SA" => ("🇸🇦", "Saudi Arabia", "সৌদি আরব"),
        "AE" => ("🇦🇪", "UAE Emirates Dubai", "আরব আমিরাত"),
        "QA" => ("🇶🇦", "Qatar", "কাতার"),
        "KW" => ("🇰🇼", "Kuwait", "কুয়েত"),
        "EG" => ("🇪🇬", "Egypt", "মিশর"),
        "IR" => ("🇮🇷", "Iran Persia", "ইরান"),
        "IQ" => ("🇮🇶", "Iraq", "ইরাক"),
        "JO" => ("🇯🇴", "Jordan", "জর্ডান"),
        "LB" => ("🇱🇧", "Lebanon", "লেবানন"),
        "MA" => ("🇲🇦", "Morocco", "মরক্কো"),
        "DZ" => ("🇩🇿", "Algeria", "আলজেরিয়া"),
        "TN" => ("🇹🇳", "Tunisia", "তিউনিসিয়া"),
        "IL" => ("🇮🇱", "Israel", "ইসরায়েল"),
        "PS" => ("🇵🇸", "Palestine", "ফিলিস্তিন"),
        "JP" => ("🇯🇵", "Japan", "জাপান"),
        "KR" => ("🇰🇷", "South Korea Korea", "দক্ষিণ কোরিয়া"),
        "CN" => ("🇨🇳", "China", "চীন"),
        "HK" => ("🇭🇰", "Hong Kong", "হংকং"),
        "TW" => ("🇹🇼", "Taiwan", "তাইওয়ান"),
        "ID" => ("🇮🇩", "Indonesia", "ইন্দোনেশিয়া"),
        "MY" => ("🇲🇾", "Malaysia", "মালয়েশিয়া"),
        "SG" => ("🇸🇬", "Singapore", "সিঙ্গাপুর"),
        "TH" => ("🇹🇭", "Thailand", "থাইল্যান্ড"),
        "VN" => ("🇻🇳", "Vietnam", "ভিয়েতনাম"),
        "PH" => ("🇵🇭", "Philippines", "ফিলিপাইন"),
        "BR" => ("🇧🇷", "Brazil", "ব্রাজিল"),
        "MX" => ("🇲🇽", "Mexico", "মেক্সিকো"),
        "AR" => ("🇦🇷", "Argentina", "আর্জেন্টিনা"),
        "CL" => ("🇨🇱", "Chile", "চিলি"),
        "CO" => ("🇨🇴", "Colombia", "কলম্বিয়া"),
        "PE" => ("🇵🇪", "Peru", "পেরু"),
        "DO" => ("🇩🇴", "Dominican Republic", "ডোমিনিকান"),
        "VE" => ("🇻🇪", "Venezuela", "ভেনেজুয়েলা"),
        "EC" => ("🇪🇨", "Ecuador", "ইকুয়েডর"),
        "CR" => ("🇨🇷", "Costa Rica", "কোস্টা রিকা"),
        "UY" => ("🇺🇾", "Uruguay", "উরুগুয়ে"),
        "AU" => ("🇦🇺", "Australia", "অস্ট্রেলিয়া"),
        "NZ" => ("🇳🇿", "New Zealand", "নিউজিল্যান্ড"),
        "ZA" => ("🇿🇦", "South Africa", "দক্ষিণ আফ্রিকা"),
        "NG" => ("🇳🇬", "Nigeria", "নাইজেরিয়া"),
        "GH" => ("🇬🇭", "Ghana", "ঘানা"),
        "KE" => ("🇰🇪", "Kenya", "কেনিয়া"),
        _ => ("🌐", "", ""),
    }
}

pub fn country_display_label(cc: &str) -> String {
    if cc.is_empty() {
        return "🌐 আন্তর্জাতিক".to_string();
    }
    let (flag, _en, bn) = country_meta(cc);
    if !bn.is_empty() {
        format!("{} {} ({})", flag, bn, cc)
    } else {
        format!("{} {}", country_flag_emoji(cc), cc)
    }
}

fn country_flag_emoji(cc: &str) -> String {
    let bytes = cc.as_bytes();
    if bytes.len() == 2 && bytes[0].is_ascii_uppercase() && bytes[1].is_ascii_uppercase() {
        let c1 = char::from_u32(0x1F1E6 + (bytes[0] - b'A') as u32).unwrap_or('🌐');
        let c2 = char::from_u32(0x1F1E6 + (bytes[1] - b'A') as u32).unwrap_or(' ');
        return format!("{}{}", c1, c2);
    }
    "🌐".to_string()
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

/// Maps semicolon-separated iptv-org `group-title` tags + multilingual name analysis
/// into the 17-category Global taxonomy (reducing `অন্যান্য` from ~11.5% down to ~2.7%).
pub fn global_topics(name: &str, group: &str) -> Vec<&'static str> {
    let mut topics: Vec<&'static str> = Vec::new();
    let push_unique = |list: &mut Vec<&'static str>, label: &'static str| {
        if !list.contains(&label) {
            list.push(label);
        }
    };

    if anime_re().is_match(name) || anime_re().is_match(group) {
        push_unique(&mut topics, ANIME);
    }

    for raw_token in group.split(';') {
        match raw_token.trim().to_lowercase().as_str() {
            "general" | "public" => push_unique(&mut topics, G_GENERAL),
            "entertainment" | "comedy" | "family" | "classic" => {
                push_unique(&mut topics, G_ENTERTAINMENT)
            }
            "news" | "business" | "weather" | "legislative" => {
                push_unique(&mut topics, G_NEWS_BIZ)
            }
            "movies" => push_unique(&mut topics, MOVIES),
            "series" => push_unique(&mut topics, G_SERIES),
            "sports" => push_unique(&mut topics, SPORTS),
            "kids" | "animation" => push_unique(&mut topics, G_KIDS_ANIM),
            "music" => push_unique(&mut topics, G_MUSIC),
            "documentary" | "science" => push_unique(&mut topics, G_DOCUMENTARY),
            "education" | "culture" => push_unique(&mut topics, G_EDU_CULTURE),
            "lifestyle" | "travel" | "cooking" | "outdoor" | "auto" | "relax" => {
                push_unique(&mut topics, G_LIFESTYLE)
            }
            "religious" => push_unique(&mut topics, FAITH),
            "shop" => push_unique(&mut topics, G_SHOP),
            _ => {}
        }
    }

    if topics.is_empty() {
        for (re, label) in global_multilingual_rules() {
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
    fn global_multilingual_taxonomy_and_country_extraction() {
        let multi = Channel::new("Action Flicks", "http://x/1", "Movies;Series", None);
        assert!(multi.matches_for_mode(MOVIES, true));
        assert!(multi.matches_for_mode(G_SERIES, true));

        let shop = Channel::new("QVC Live", "http://x/2", "Shop", None);
        assert!(shop.matches_for_mode(G_SHOP, true));

        let regional = Channel::new("BR Fernsehen Sud (1080p)", "http://x/3", "Undefined", None);
        assert!(regional.matches_for_mode(G_REGIONAL, true));

        let faith = Channel::new("Bibel TV (720p)", "http://x/4", "Undefined", None);
        assert!(faith.matches_for_mode(FAITH, true));

        let doc = Channel::new("Animal Planet (Hungary)", "http://x/5", "Undefined", None);
        assert!(doc.matches_for_mode(G_DOCUMENTARY, true));

        let crunchy = Channel::new("Crunchyroll (720p)", "http://x/6", "Animation", None);
        assert!(crunchy.matches_for_mode(ANIME, true));
        assert!(crunchy.matches_for_mode(ANIME, false));

        let not_anime = Channel::new("Mangalmay TV (576p)", "http://x/7", "Religious", None);
        assert!(!not_anime.matches_for_mode(ANIME, true));

        assert_eq!("US", extract_country_from_tvg_id("00sReplay.us@SD"));
        assert_eq!("UK", extract_country_from_tvg_id("BBCNews.gb@HD"));
        assert_eq!("south_asia", region_for_country("IN"));
        assert_eq!("north_america", region_for_country("US"));
    }
}
