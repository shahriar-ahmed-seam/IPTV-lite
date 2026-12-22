package com.lean.iptv;

import java.util.*;
import java.util.regex.Pattern;

/** Display names and browsing categories, independent of playlist spelling. */
final class Guide {
    static final String ALL = "সব চ্যানেল", BANGLA = "বাংলা", FAV = "পছন্দের",
            NEWS = "খবর", SPORTS = "খেলা", MOVIES = "সিনেমা", KIDS = "শিশু",
            MUSIC = "গান", FAITH = "ধর্ম", OTHER = "অন্যান্য";
    static final List<String> TABS = Arrays.asList(ALL, BANGLA, FAV, NEWS, SPORTS,
            MOVIES, KIDS, MUSIC, FAITH, OTHER);
    private static final Map<String,String> names = new HashMap<>();
    private static final Pattern QUALITY = Pattern.compile(
            "(?i)^\\[bd]\\s*|\\s+(hd|backup|\\(\\d+p\\)|\\(bangladesh\\))(?=\\s|$)");
    static {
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
        for (String row : stations) {
            String[] parts = row.split("\\|");
            for (String key : parts) names.put(key, parts[parts.length - 1]);
        }
    }

    static String digits(int n) {
        StringBuilder out = new StringBuilder();
        for (char ch : Integer.toString(n).toCharArray()) out.append((char) ('০' + ch - '0'));
        return out.toString();
    }

    /** Match both Bengali and Latin numerals, regardless of spaces in playlist names. */
    static String searchKey(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= '০' && c <= '৯') c = (char) ('0' + c - '০');
            if (!Character.isWhitespace(c)) key.append(c);
        }
        return key.toString();
    }

    static String title(String name) {
        String key = QUALITY.matcher(name).replaceAll("").replace(" ", "").toLowerCase(Locale.ROOT);
        String label = names.get(key);
        return label == null ? name : label;
    }

    private static final Pattern BENGALI = Pattern.compile("[\u0980-\u09ff]");
    private static final Pattern[] TOPICS = {
        Pattern.compile("news|somoy|ekattor|jamuna|channel 24|independent|abp ananda|ghanta|tv9|খবর|নিউজ"),
        Pattern.compile("sport|cricket|football|খেলা"),
        Pattern.compile("movie|cinema|সিনেমা"),
        Pattern.compile("kid|cartoon|duronto|শিশু"),
        Pattern.compile("music|sangeet|গান"),
        Pattern.compile("relig|islam|peace tv|ধর্ম")
    };
    private static final String[] LABELS = {NEWS, SPORTS, MOVIES, KIDS, MUSIC, FAITH};

    static boolean bangla(Channel c) {
        String key = (c.group + " " + c.name).toLowerCase(Locale.ROOT);
        return !c.title.equals(c.name) || key.contains("bangla") || key.contains("bengali")
                || BENGALI.matcher(key).find();
    }

    static String topic(Channel c) {
        String s = (c.group + " " + c.name).toLowerCase(Locale.ROOT);
        for (int i = 0; i < TOPICS.length; i++)
            if (TOPICS[i].matcher(s).find()) return LABELS[i];
        return OTHER;
    }
}
