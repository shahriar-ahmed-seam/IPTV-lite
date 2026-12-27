package com.lean.tarango.mobile.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical Bangla & Global IPTV taxonomy, station name normalization,
 * dual-script search normalization, country/region metadata, and card title parsing.
 * Exact 1:1 parity with Tarango Desktop v1.6.0.
 */
public final class Guide {

    public static final String ALL = "সব চ্যানেল";
    public static final String BANGLA = "বাংলা";
    public static final String FAV = "পছন্দের";
    public static final String RECENT = "সাম্প্রতিক";
    public static final String NEWS = "খবর";
    public static final String SPORTS = "খেলা";
    public static final String MOVIES = "সিনেমা";
    public static final String ANIME = "অ্যানিমে";
    public static final String KIDS = "শিশু";
    public static final String MUSIC = "গান";
    public static final String FAITH = "ধর্ম";
    public static final String OTHER = "অন্যান্য";

    public static final String[] LOCAL_TABS = {
        ALL, BANGLA, FAV, RECENT, NEWS, SPORTS, MOVIES, ANIME, KIDS, MUSIC, FAITH, OTHER
    };

    // Dedicated Global IPTV taxonomy (discovery-first order)
    public static final String G_NEWS_BIZ = "খবর ও ব্যবসা";
    public static final String G_SERIES = "সিরিজ ও নাটক";
    public static final String G_ENTERTAINMENT = "বিনোদন";
    public static final String G_KIDS_ANIM = "শিশু ও কার্টুন";
    public static final String G_MUSIC = "গান ও রেডিও";
    public static final String G_DOCUMENTARY = "তথ্যচিত্র";
    public static final String G_EDU_CULTURE = "শিক্ষা ও সংস্কৃতি";
    public static final String G_LIFESTYLE = "ভ্রমণ ও লাইফস্টাইল";
    public static final String G_GENERAL = "সাধারণ টিভি";
    public static final String G_REGIONAL = "আঞ্চলিক টিভি";
    public static final String G_SHOP = "শপিং";

    public static final String[] GLOBAL_TABS = {
        ALL, FAV, RECENT, ANIME, G_NEWS_BIZ, SPORTS, MOVIES, G_SERIES, G_ENTERTAINMENT,
        G_KIDS_ANIM, G_MUSIC, G_DOCUMENTARY, G_EDU_CULTURE, G_LIFESTYLE,
        FAITH, G_GENERAL, G_REGIONAL, G_SHOP, OTHER
    };

    public static final String[][] GLOBAL_REGIONS = {
        {"", "সব দেশ"},
        {"south_asia", "দক্ষিণ এশিয়া"},
        {"north_america", "উত্তর আমেরিকা"},
        {"europe", "ইউরোপ"},
        {"mena", "মধ্যপ্রাচ্য"},
        {"east_se_asia", "পূর্ব এশিয়া"},
        {"latam", "লাতিন আমেরিকা"},
        {"africa_oceania", "আফ্রিকা ও ওশেনিয়া"}
    };

    public static final class CountryMeta {
        public final String flag;
        public final String english;
        public final String bangla;

        CountryMeta(String flag, String english, String bangla) {
            this.flag = flag;
            this.english = english;
            this.bangla = bangla;
        }
    }

    public static final class DisplayInfo {
        public final String cleanTitle;
        public final String quality; // e.g. "4K", "1080p", "720p", "HD", "SD", or ""
        public final String note;    // e.g. "Not 24/7", "Geo-blocked", or ""

        DisplayInfo(String cleanTitle, String quality, String note) {
            this.cleanTitle = cleanTitle;
            this.quality = quality;
            this.note = note;
        }
    }

    private static final class PatternRule {
        final Pattern pattern;
        final String label;

        PatternRule(String regex, String label) {
            this.pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            this.label = label;
        }
    }

    private static final Map<String, String> STATION_NAMES = buildStationNames();
    private static final Map<String, String> COUNTRY_TO_REGION = buildCountryToRegion();
    private static final Map<String, CountryMeta> COUNTRY_META = buildCountryMeta();

    private static final Pattern QUALITY_PREFIX = Pattern.compile("(?i)^\\[bd\\]\\s*");
    private static final Pattern QUALITY_TOKEN =
        Pattern.compile("(?i)\\s+(hd|backup|\\(\\d+p\\)|\\(bangladesh\\))(?=\\s|$)");
    private static final Pattern TVG_COUNTRY = Pattern.compile("\\.([a-zA-Z]{2})(?:@|$)");
    private static final Pattern DISPLAY_RES =
        Pattern.compile("\\((2160p|1080p|720p|576p|576i|540p|480p|432p|416p|406p|360p|288p|240p|4K|UHD|FHD|HD|SD)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DISPLAY_NOTE = Pattern.compile("\\[([^\\]]+)\\]");

    private static final Pattern ANIME_PATTERN = Pattern.compile(
        "(anime|animax|aniplus|crunchyroll|funimation|hidive|retrocrush|toonami|naruto|one piece|dragon ball|yu-gi-oh|pok[eé]mon|lupin|inuyasha|bleach|sailor moon|saint seiya|detective conan|digimon|beyblade|gundam|otaku|shonen|ghibli|\\bmangas?\\b|doraemon|অ্যানিমে)",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final PatternRule[] LOCAL_TOPIC_RULES = {
        new PatternRule("news|somoy|ekattor|jamuna|channel 24|independent|abp ananda|ghanta|tv9|খবর|নিউজ", NEWS),
        new PatternRule("sport|cricket|football|খেলা", SPORTS),
        new PatternRule("movie|cinema|সিনেমা", MOVIES),
        new PatternRule("(anime|animax|aniplus|crunchyroll|hidive|retrocrush|naruto|one piece|dragon ball|yu-gi-oh|pok[eé]mon|doraemon|\\bmangas?\\b|অ্যানিমে)", ANIME),
        new PatternRule("kid|cartoon|duronto|শিশু", KIDS),
        new PatternRule("music|sangeet|গান", MUSIC),
        new PatternRule("relig|islam|peace tv|ধর্ম", FAITH)
    };

    private static final PatternRule[] GLOBAL_MULTILINGUAL_RULES = {
        new PatternRule("\\b(shop|shopping|qvc|hse|hse24|teleshop|televentas|store|mall|jewelry|jtv|home shopping|channel 21|juwelo|mediashop|shoptv|tvshop)\\b", G_SHOP),
        new PatternRule("(news|noticias|notícias|haber|nachrichten|nieuws|nyheter|wiadomości|wiadomosci|новости|вести|أخبار|اخبار|खबर|समाचार|নিউজ|খবর|\\binfo\\b|24h|24/7|cnn|bbc|cnbc|bloomberg|euronews|france 24|\\bdw\\b|\\brt\\b|al jazeera|sky news|fox news|msnbc|weather|meteo|météo|wetter|tiempo|parliament|senate|congress|c-span|business|finance|economy|economia|wirtschaft|bourse|tagesschau|welt|ntv|bfm|lci|tg24|tgcom|tvn24|polsat news|aaj tak|ndtv|abp|republic)", G_NEWS_BIZ),
        new PatternRule("(sport|sports|deporte|deportes|esporte|esportes|futbol|fútbol|football|soccer|cricket|espn|bein|dazn|eurosport|golf|tennis|racing|motor|f1|moto|bike|cycling|fight|boxing|ufc|wwe|nba|nfl|mlb|nhl|hockey|rugby|chess|satranc|match tv|матч|رياضة|رياضية|खेल|খেলা|atletic|stadium|arena sport|super ?sport|fox sports|sky sport|tyc|gol tv|ballcaster)", SPORTS),
        new PatternRule("(movie|movies|cinema|cinéma|cine|film|films|película|peliculas|kino|кино|фильм|أفلام|افلام|সিনেমা|सिनेमा|मूवी|hbo|cinemax|starz|showtime|paramount|universal|sony pix|tcm|amc|hallmark|action|horror|thriller|sci-fi|western|bollywood|hollywood|tollywood|kollywood|filmy|flix|grjngo|golden|rakuten)", MOVIES),
        new PatternRule("(series|série|serie|drama|dramas|novela|telenovela|sitcom|soap|crime|detective|mystery|\\bcsi\\b|сериал|دراما|مسلسلات|ড্রামা|নাটক|calle 13|axn|fox life|sony ent|star world|tvn fabula|story)", G_SERIES),
        new PatternRule("(kid|kids|cartoon|anime|animation|animación|niños|infantil|kinder|jeunesse|bambini|детск|мульт|أطفال|اطفال|बच्चों|শিশু|junior|toon|toons|baby|disney|nickelodeon|\\bnick\\b|boing|clan|gulli|kika|super rtl|pogo|hungama|chutti|sonic|ducktv|cocomelon|peppa|lego|pokemon|doraemon|boomerang|cbbc|cbeebies|pbs kids|treehouse)", G_KIDS_ANIM),
        new PatternRule("(music|música|musica|musik|musique|музыка|موسيقى|গান|সংগীত|संगीत|mtv|vh1|hits|rock|jazz|\\bpop\\b|concert|radio|\\bfm\\b|beats|dance|club|techno|trance|hip ?hop|\\brap\\b|classical|opera|schlager|folk|melody|songs|9xm|b4u music|mastiii|zing|vevo|trace|mcm|mezzo|deluxe music|kiss tv|capital tv|4fun|eska|shanson|europa plus|energy|nrj|virgin radio|rtl 102)", G_MUSIC),
        new PatternRule("(\\bdoc\\b|docu|documentary|documental|dokument|история|наука|природа|وثائقية|তথ্যচিত্র|history|historia|nature|natur|natura|teva|animal planet|wildlife|\\bwild\\b|science|\\bsci\\b|astro|space|nasa|discovery|nat geo|national geographic|smithsonian|curiosity|earth|planet|ocean|love nature|viasat explore|viasat history|da vinci|\\bgeo\\b|phoenix|\\barte\\b|terra|dmax|archive)", G_DOCUMENTARY),
        new PatternRule("(edu|education|educación|educacao|university|universidad|school|campus|learn|academy|knowledge|culture|cultura|kultur|культура|ثقافة|শিক্ষা|সংস্কৃতি|\\bart\\b|arts|museum|theatre|theater|books|literat|public tv|\\bpbs\\b|tv escola|futura|unam|canal once|\\balpha\\b|3sat|srf|tvp kultura)", G_EDU_CULTURE),
        new PatternRule("(travel|tourism|viaje|reisen|voyage|cook|cooking|food|kitchen|cocina|cuisine|chef|gourmet|tasty|taste|dacha|lifestyle|fashion|moda|beauty|health|fitness|yoga|wellness|garden|\\bhome\\b|hgtv|diy|design|auto|\\bcar\\b|cars|drive|outdoor|hunt|fish|fishing|camping|relax|ambient|fireplace|aquarium|beach|gaming|game|esports|twitch|tech|gadget|poker|casino|real estate|boi)", G_LIFESTYLE),
        new PatternRule("(quran|qur'an|koran|islam|islamic|makkah|mecca|madina|medina|sunnah|iqraa|resala|al-majd|peace tv|madani|huda|deen|shia|ahlulbayt|church|gospel|jesus|christ|christian|catholic|bibel|bible|faith|\\bgod\\b|religion|relig|ewtn|tbn|daystar|hope channel|3abn|calvary|angel tv|shalom|goodness|harvest|sonlife|grace|blessing|miracle|worship|praise|\\bkto\\b|tv trwam|spas|спас|союз|ভক্তি|ধর্ম|bhakti|aastha|sanskar|sadhna|shraddha|divya|satsang|buddha|dharma|sikh|gurbani|chabad|torah)", FAITH),
        new PatternRule("(entertain|comedy|comedia|humor|funny|laugh|classic|clásico|clasico|retro|vintage|\\bgold\\b|family|familia|variety|\\bshow\\b|reality|talk|celebrity|buzzfeed|failarmy|pluto|xumo|samsung|plex|\\brtl\\b|prosieben|sat\\.?1|\\bvox\\b|kabel|sixx|tele 5|\\brai\\b|mediaset|canale 5|italia 1|la7|antena 3|telecinco|cuatro|la sexta|tf1|\\bm6\\b|\\bc8\\b|\\bw9\\b|\\btmc\\b|itv|channel 4|channel 5|\\bcbs\\b|\\bnbc\\b|\\babc\\b|\\bfox\\b|\\bcw\\b|\\btnt\\b|\\btbs\\b|usa network|bravo|syfy|\\btlc\\b|\\bbet\\b|tv2|tv3|tv4|tv5|tv6|\\btvn\\b|polsat|\\bprima\\b|\\bnova\\b|markiza|\\bjoj\\b|pro tv|antena 1|kanal d|show tv|star tv|\\batv\\b|beyaz tv|tv8|\\bmbc\\b|rotana|osn|\\bzee\\b|\\bsony\\b|star plus|\\bcolors\\b|sab tv|dangal|sun tv|gemini|asianet|mazhavil|vijay|surya|kairali|polimer|jaya|kalaignar|manorama|\\betv\\b|\\bdd\\b|\\bptv\\b|\\bary\\b|\\bhum\\b|samaa|express|sctv|rcti|indosiar|mnctv|trans tv|trans7|antv|gtv|net tv|globo|sbt|record|band|rede|telefe|eltrece|caracol|rcn|televisa|azteca|univision|telemundo|\\bmega\\b|chilevision|tln|be mad|big time|brit asia|cctv)", G_ENTERTAINMENT),
        new PatternRule("(canal|canale|channel|tv \\d+|ch\\d+|rtv|fernsehen|regional|local|city|ciudad|municipal|county|metro|community|public access|cable|tele[a-z]+|teve|televisi[oó]n|rete |\\btva\\b|\\butv\\b|brtv|bhtv|bx1|vtv|htv|btv|ntv|ktv|stv|wtv|\\bsat\\b|\\btv$|tv\\s*\\(|vision|visión|arutz|\\bal[ -])", G_REGIONAL)
    };

    private static final CountryMeta DEFAULT_COUNTRY = new CountryMeta("🌐", "", "");

    private Guide() {}

    public static String extractCountryFromTvgId(String tvgId) {
        if (tvgId == null || tvgId.isEmpty()) return "";
        Matcher m = TVG_COUNTRY.matcher(tvgId.trim());
        if (m.find()) {
            String cc = m.group(1).toUpperCase(Locale.ROOT);
            return "GB".equals(cc) ? "UK" : cc;
        }
        return "";
    }

    public static String regionForCountry(String cc) {
        if (cc == null || cc.isEmpty()) return "";
        String r = COUNTRY_TO_REGION.get(cc.toUpperCase(Locale.ROOT));
        return r != null ? r : "";
    }

    public static CountryMeta countryMeta(String cc) {
        if (cc == null || cc.isEmpty()) return DEFAULT_COUNTRY;
        CountryMeta m = COUNTRY_META.get(cc.toUpperCase(Locale.ROOT));
        return m != null ? m : DEFAULT_COUNTRY;
    }

    public static String countryDisplayLabel(String cc) {
        if (cc == null || cc.isEmpty()) return "🌐 আন্তর্জাতিক";
        CountryMeta m = countryMeta(cc);
        if (!m.bangla.isEmpty()) {
            return m.flag + " " + m.bangla + " (" + cc + ")";
        }
        return countryFlagEmoji(cc) + " " + cc;
    }

    public static String countryFlagEmoji(String cc) {
        if (cc != null && cc.length() == 2) {
            char a = cc.charAt(0);
            char b = cc.charAt(1);
            if (a >= 'A' && a <= 'Z' && b >= 'A' && b <= 'Z') {
                int cp1 = 0x1F1E6 + (a - 'A');
                int cp2 = 0x1F1E6 + (b - 'A');
                return new String(Character.toChars(cp1)) + new String(Character.toChars(cp2));
            }
        }
        return "🌐";
    }

    public static String digits(int n) {
        String s = Integer.toString(n);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append((char) ('০' + (c - '0')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String searchKey(String text) {
        if (text == null || text.isEmpty()) return "";
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= '০' && c <= '৯') {
                c = (char) ('0' + (c - '০'));
            }
            if (!Character.isWhitespace(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    public static String title(String name) {
        if (name == null) return "";
        String cleaned = QUALITY_PREFIX.matcher(name).replaceFirst("");
        while (true) {
            String next = QUALITY_TOKEN.matcher(cleaned).replaceAll("");
            if (next.equals(cleaned)) break;
            cleaned = next;
        }
        String key = cleaned.replace(" ", "").toLowerCase(Locale.ROOT);
        String canonical = STATION_NAMES.get(key);
        return canonical != null ? canonical : name;
    }

    public static boolean isBangla(String name, String group, String canonicalTitle) {
        if (canonicalTitle != null && !canonicalTitle.equals(name)) {
            return true;
        }
        String combined = ((group != null ? group : "") + " " + (name != null ? name : ""))
            .toLowerCase(Locale.ROOT);
        if (combined.contains("bangla") || combined.contains("bengali")) {
            return true;
        }
        for (int i = 0; i < combined.length(); i++) {
            char c = combined.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    public static String topic(String name, String group) {
        String combined = ((group != null ? group : "") + " " + (name != null ? name : ""))
            .toLowerCase(Locale.ROOT);
        for (PatternRule rule : LOCAL_TOPIC_RULES) {
            if (rule.pattern.matcher(combined).find()) {
                return rule.label;
            }
        }
        return OTHER;
    }

    public static boolean isAnime(String name, String group) {
        if (name != null && ANIME_PATTERN.matcher(name).find()) return true;
        return group != null && ANIME_PATTERN.matcher(group).find();
    }

    public static List<String> globalTopics(String name, String group) {
        List<String> topics = new ArrayList<>(3);
        if (isAnime(name, group)) {
            topics.add(ANIME);
        }
        if (group != null && !group.isEmpty()) {
            String[] parts = group.split(";");
            for (String raw : parts) {
                String tok = raw.trim().toLowerCase(Locale.ROOT);
                String mapped = null;
                switch (tok) {
                    case "general":
                    case "public":
                        mapped = G_GENERAL;
                        break;
                    case "entertainment":
                    case "comedy":
                    case "family":
                    case "classic":
                        mapped = G_ENTERTAINMENT;
                        break;
                    case "news":
                    case "business":
                    case "weather":
                    case "legislative":
                        mapped = G_NEWS_BIZ;
                        break;
                    case "movies":
                        mapped = MOVIES;
                        break;
                    case "series":
                        mapped = G_SERIES;
                        break;
                    case "sports":
                        mapped = SPORTS;
                        break;
                    case "kids":
                    case "animation":
                        mapped = G_KIDS_ANIM;
                        break;
                    case "music":
                        mapped = G_MUSIC;
                        break;
                    case "documentary":
                    case "science":
                        mapped = G_DOCUMENTARY;
                        break;
                    case "education":
                    case "culture":
                        mapped = G_EDU_CULTURE;
                        break;
                    case "lifestyle":
                    case "travel":
                    case "cooking":
                    case "outdoor":
                    case "auto":
                    case "relax":
                        mapped = G_LIFESTYLE;
                        break;
                    case "religious":
                        mapped = FAITH;
                        break;
                    case "shop":
                        mapped = G_SHOP;
                        break;
                    default:
                        break;
                }
                if (mapped != null && !topics.contains(mapped)) {
                    topics.add(mapped);
                }
            }
        }

        if (topics.isEmpty() && name != null) {
            for (PatternRule rule : GLOBAL_MULTILINGUAL_RULES) {
                if (rule.pattern.matcher(name).find()) {
                    topics.add(rule.label);
                    break;
                }
            }
        }

        if (topics.isEmpty()) {
            topics.add(OTHER);
        }
        return Collections.unmodifiableList(topics);
    }

    public static boolean matchesTab(Channel ch, String tab) {
        return ALL.equals(tab) || (BANGLA.equals(tab) && ch.bangla) || tab.equals(ch.topic);
    }

    public static boolean matchesGlobalTab(Channel ch, String tab) {
        return ALL.equals(tab) || ch.globalTopics.contains(tab);
    }

    /** Extracts clean display name + quality pill ("1080p", "720p", "4K", "HD") for sleek cards. */
    public static DisplayInfo parseDisplay(String rawTitle) {
        if (rawTitle == null || rawTitle.isEmpty()) {
            return new DisplayInfo("", "", "");
        }
        String clean = rawTitle;
        String quality = "";
        String note = "";

        Matcher rm = DISPLAY_RES.matcher(clean);
        if (rm.find()) {
            String rawQ = rm.group(1);
            if ("2160p".equalsIgnoreCase(rawQ) || "UHD".equalsIgnoreCase(rawQ)) {
                quality = "4K";
            } else if ("FHD".equalsIgnoreCase(rawQ)) {
                quality = "1080p";
            } else if ("HD".equalsIgnoreCase(rawQ) || "SD".equalsIgnoreCase(rawQ) || "4K".equalsIgnoreCase(rawQ)) {
                quality = rawQ.toUpperCase(Locale.ROOT);
            } else {
                quality = rawQ.toLowerCase(Locale.ROOT);
            }
            clean = rm.replaceFirst("").trim();
        }

        Matcher nm = DISPLAY_NOTE.matcher(clean);
        if (nm.find()) {
            note = nm.group(1).trim();
            clean = nm.replaceFirst("").trim();
        }

        clean = clean.replaceAll("\\s{2,}", " ").trim();
        if (clean.isEmpty()) clean = rawTitle;
        return new DisplayInfo(clean, quality, note);
    }

    /** Two-character monogram fallback for channels without a logo. */
    public static String initials(String title) {
        if (title == null || title.trim().isEmpty()) return "TV";
        String[] words = title.trim().split("\\s+");
        if (words.length >= 2) {
            return firstGlyph(words[0]) + firstGlyph(words[1]);
        }
        String w = words[0];
        int cpCount = w.codePointCount(0, w.length());
        if (cpCount <= 2) return w.toUpperCase(Locale.ROOT);
        int end = w.offsetByCodePoints(0, 2);
        return w.substring(0, end).toUpperCase(Locale.ROOT);
    }

    private static String firstGlyph(String word) {
        if (word.isEmpty()) return "";
        int end = word.offsetByCodePoints(0, 1);
        return word.substring(0, end).toUpperCase(Locale.ROOT);
    }

    private static Map<String, String> buildStationNames() {
        String[] stations = {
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
            "atnmusic|এটিএন মিউজিক", "drama24|ড্রামা ২৪", "musicbangla|মিউজিক বাংলা"
        };
        Map<String, String> map = new HashMap<>(256);
        for (String row : stations) {
            String[] parts = row.split("\\|");
            String canonical = parts[parts.length - 1];
            for (String key : parts) {
                map.put(key, canonical);
            }
        }
        return map;
    }

    private static Map<String, String> buildCountryToRegion() {
        Map<String, String> m = new HashMap<>(256);
        putAll(m, "south_asia", "BD", "IN", "PK", "NP", "LK", "AF", "BT", "MV");
        putAll(m, "north_america", "US", "CA");
        putAll(m, "europe",
            "UK", "GB", "IE", "DE", "FR", "IT", "ES", "PT", "NL", "BE", "LU", "CH",
            "AT", "SE", "NO", "DK", "FI", "IS", "PL", "CZ", "SK", "HU", "RO", "BG",
            "GR", "HR", "RS", "SI", "BA", "ME", "MK", "AL", "UA", "BY", "RU", "MD",
            "EE", "LV", "LT", "CY", "MT", "GE", "AM", "AZ", "XK", "AD", "MC", "SM",
            "LI", "FO");
        putAll(m, "mena",
            "AE", "SA", "QA", "KW", "BH", "OM", "YE", "IQ", "IR", "SY", "JO", "LB",
            "PS", "IL", "EG", "LY", "TN", "DZ", "MA", "TR", "SD", "MR");
        putAll(m, "east_se_asia",
            "JP", "KR", "KP", "CN", "HK", "TW", "MO", "MN", "ID", "MY", "SG", "TH",
            "VN", "PH", "MM", "KH", "LA", "BN", "TL");
        putAll(m, "latam",
            "BR", "MX", "AR", "CL", "CO", "PE", "VE", "EC", "BO", "PY", "UY", "CR",
            "PA", "GT", "HN", "SV", "NI", "DO", "PR", "CU", "JM", "TT", "HT", "GY",
            "SR", "BZ", "CW", "AW", "BS", "BB");
        putAll(m, "africa_oceania",
            "AU", "NZ", "FJ", "PG", "ZA", "NG", "GH", "KE", "TZ", "UG", "ET", "CM",
            "CI", "SN", "CD", "CG", "AO", "MZ", "ZW", "ZM", "BW", "NA", "MU", "MG",
            "RW", "BJ", "BF", "ML", "NE", "TG", "TD", "GA", "GQ", "SO", "ER", "DJ",
            "GM", "SL", "LR", "MW", "SZ", "LS", "CV", "ST", "SC", "KM", "SS", "CF",
            "GW", "GN");
        return m;
    }

    private static void putAll(Map<String, String> m, String region, String... codes) {
        for (String c : codes) m.put(c, region);
    }

    private static Map<String, CountryMeta> buildCountryMeta() {
        Map<String, CountryMeta> m = new LinkedHashMap<>(128);
        m.put("BD", new CountryMeta("🇧🇩", "Bangladesh", "বাংলাদেশ"));
        m.put("IN", new CountryMeta("🇮🇳", "India", "ভারত"));
        m.put("PK", new CountryMeta("🇵🇰", "Pakistan", "পাকিস্তান"));
        m.put("NP", new CountryMeta("🇳🇵", "Nepal", "নেপাল"));
        m.put("LK", new CountryMeta("🇱🇰", "Sri Lanka", "শ্রীলঙ্কা"));
        m.put("AF", new CountryMeta("🇦🇫", "Afghanistan", "আফগানিস্তান"));
        m.put("US", new CountryMeta("🇺🇸", "USA United States America", "যুক্তরাষ্ট্র"));
        m.put("CA", new CountryMeta("🇨🇦", "Canada", "কানাডা"));
        m.put("UK", new CountryMeta("🇬🇧", "UK United Kingdom Britain England", "যুক্তরাজ্য"));
        m.put("GB", new CountryMeta("🇬🇧", "UK United Kingdom Britain England", "যুক্তরাজ্য"));
        m.put("IE", new CountryMeta("🇮🇪", "Ireland", "আয়ারল্যান্ড"));
        m.put("DE", new CountryMeta("🇩🇪", "Germany", "জার্মানি"));
        m.put("FR", new CountryMeta("🇫🇷", "France", "ফ্রান্স"));
        m.put("IT", new CountryMeta("🇮🇹", "Italy", "ইতালি"));
        m.put("ES", new CountryMeta("🇪🇸", "Spain", "স্পেন"));
        m.put("PT", new CountryMeta("🇵🇹", "Portugal", "পর্তুগাল"));
        m.put("NL", new CountryMeta("🇳🇱", "Netherlands Holland", "নেদারল্যান্ডস"));
        m.put("BE", new CountryMeta("🇧🇪", "Belgium", "বেলজিয়াম"));
        m.put("CH", new CountryMeta("🇨🇭", "Switzerland", "সুইজারল্যান্ড"));
        m.put("AT", new CountryMeta("🇦🇹", "Austria", "অস্ট্রিয়া"));
        m.put("SE", new CountryMeta("🇸🇪", "Sweden", "সুইডেন"));
        m.put("NO", new CountryMeta("🇳🇴", "Norway", "নরওয়ে"));
        m.put("DK", new CountryMeta("🇩🇰", "Denmark", "ডেনমার্ক"));
        m.put("FI", new CountryMeta("🇫🇮", "Finland", "ফিনল্যান্ড"));
        m.put("PL", new CountryMeta("🇵🇱", "Poland", "পোল্যান্ড"));
        m.put("CZ", new CountryMeta("🇨🇿", "Czechia Czech", "চেকিয়া"));
        m.put("SK", new CountryMeta("🇸🇰", "Slovakia", "স্লোভাকিয়া"));
        m.put("HU", new CountryMeta("🇭🇺", "Hungary", "হাঙ্গেরি"));
        m.put("RO", new CountryMeta("🇷🇴", "Romania", "রোমানিয়া"));
        m.put("BG", new CountryMeta("🇧🇬", "Bulgaria", "বুলগেরিয়া"));
        m.put("GR", new CountryMeta("🇬🇷", "Greece", "গ্রিস"));
        m.put("UA", new CountryMeta("🇺🇦", "Ukraine", "ইউক্রেন"));
        m.put("RU", new CountryMeta("🇷🇺", "Russia", "রাশিয়া"));
        m.put("RS", new CountryMeta("🇷🇸", "Serbia", "সার্বিয়া"));
        m.put("HR", new CountryMeta("🇭🇷", "Croatia", "ক্রোয়েশিয়া"));
        m.put("TR", new CountryMeta("🇹🇷", "Turkey Turkiye", "তুরস্ক"));
        m.put("SA", new CountryMeta("🇸🇦", "Saudi Arabia", "সৌদি আরব"));
        m.put("AE", new CountryMeta("🇦🇪", "UAE Emirates Dubai", "আরব আমিরাত"));
        m.put("QA", new CountryMeta("🇶🇦", "Qatar", "কাতার"));
        m.put("KW", new CountryMeta("🇰🇼", "Kuwait", "কুয়েত"));
        m.put("EG", new CountryMeta("🇪🇬", "Egypt", "মিশর"));
        m.put("IR", new CountryMeta("🇮🇷", "Iran Persia", "ইরান"));
        m.put("IQ", new CountryMeta("🇮🇶", "Iraq", "ইরাক"));
        m.put("JO", new CountryMeta("🇯🇴", "Jordan", "জর্ডান"));
        m.put("LB", new CountryMeta("🇱🇧", "Lebanon", "লেবানন"));
        m.put("MA", new CountryMeta("🇲🇦", "Morocco", "মরক্কো"));
        m.put("DZ", new CountryMeta("🇩🇿", "Algeria", "আলজেরিয়া"));
        m.put("TN", new CountryMeta("🇹🇳", "Tunisia", "তিউনিসিয়া"));
        m.put("IL", new CountryMeta("🇮🇱", "Israel", "ইসরায়েল"));
        m.put("PS", new CountryMeta("🇵🇸", "Palestine", "ফিলিস্তিন"));
        m.put("JP", new CountryMeta("🇯🇵", "Japan", "জাপান"));
        m.put("KR", new CountryMeta("🇰🇷", "South Korea Korea", "দক্ষিণ কোরিয়া"));
        m.put("CN", new CountryMeta("🇨🇳", "China", "চীন"));
        m.put("HK", new CountryMeta("🇭🇰", "Hong Kong", "হংকং"));
        m.put("TW", new CountryMeta("🇹🇼", "Taiwan", "তাইওয়ান"));
        m.put("ID", new CountryMeta("🇮🇩", "Indonesia", "ইন্দোনেশিয়া"));
        m.put("MY", new CountryMeta("🇲🇾", "Malaysia", "মালয়েশিয়া"));
        m.put("SG", new CountryMeta("🇸🇬", "Singapore", "সিঙ্গাপুর"));
        m.put("TH", new CountryMeta("🇹🇭", "Thailand", "থাইল্যান্ড"));
        m.put("VN", new CountryMeta("🇻🇳", "Vietnam", "ভিয়েতনাম"));
        m.put("PH", new CountryMeta("🇵🇭", "Philippines", "ফিলিপাইন"));
        m.put("BR", new CountryMeta("🇧🇷", "Brazil", "ব্রাজিল"));
        m.put("MX", new CountryMeta("🇲🇽", "Mexico", "মেক্সিকো"));
        m.put("AR", new CountryMeta("🇦🇷", "Argentina", "আর্জেন্টিনা"));
        m.put("CL", new CountryMeta("🇨🇱", "Chile", "চিলি"));
        m.put("CO", new CountryMeta("🇨🇴", "Colombia", "কলম্বিয়া"));
        m.put("PE", new CountryMeta("🇵🇪", "Peru", "পেরু"));
        m.put("DO", new CountryMeta("🇩🇴", "Dominican Republic", "ডোমিনিকান"));
        m.put("VE", new CountryMeta("🇻🇪", "Venezuela", "ভেনেজুয়েলা"));
        m.put("EC", new CountryMeta("🇪🇨", "Ecuador", "ইকুয়েডর"));
        m.put("CR", new CountryMeta("🇨🇷", "Costa Rica", "কোস্টা রিকা"));
        m.put("UY", new CountryMeta("🇺🇾", "Uruguay", "উরুগুয়ে"));
        m.put("AU", new CountryMeta("🇦🇺", "Australia", "অস্ট্রেলিয়া"));
        m.put("NZ", new CountryMeta("🇳🇿", "New Zealand", "নিউজিল্যান্ড"));
        m.put("ZA", new CountryMeta("🇿🇦", "South Africa", "দক্ষিণ আফ্রিকা"));
        m.put("NG", new CountryMeta("🇳🇬", "Nigeria", "নাইজেরিয়া"));
        m.put("GH", new CountryMeta("🇬🇭", "Ghana", "ঘানা"));
        m.put("KE", new CountryMeta("🇰🇪", "Kenya", "কেনিয়া"));
        return m;
    }
}
