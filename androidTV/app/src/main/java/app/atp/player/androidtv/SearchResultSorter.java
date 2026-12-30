package app.atp.player.androidtv;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 搜索结果按剧集结构有序排列（1:1 完整对齐 Apple TV TitleSearch.swift SearchResultSorter）：
 * 主系列正季（未标季号基准作 → 第1季 → 第2季 → … → 第10季 → 第11季严格数字递增；普通中文搜索下国语正季连续排完后英文版紧跟按季排齐）
 * → 主系列大电影 / 剧场版（按部数、年份升序）
 * → 主系列特别篇 / 番外 / 合集
 * → 衍生剧（按子系列 groupKey 紧密聚类，多季衍生剧优先，组内仍按 正季 → 电影 → 特别篇 与季数递增）
 * → 包含关键词的其它相关作品
 * → 其它。
 */
final class SearchResultSorter {
    private SearchResultSorter() {}

    static final class FavoriteGroup {
        final String label;
        final String title;
        final boolean romanizedImpliesEnglish;
        final List<String> otherNames;

        FavoriteGroup(String label, String title, String... otherNames) {
            this(label, title, true, otherNames);
        }

        FavoriteGroup(String label, String title, boolean romanizedImpliesEnglish, String... otherNames) {
            this.label = label;
            this.title = title;
            this.romanizedImpliesEnglish = romanizedImpliesEnglish;
            this.otherNames = Arrays.asList(otherNames);
        }

        List<String> searchNames() {
            List<String> out = new ArrayList<>();
            out.add(title);
            if (!label.equals(title)) out.add(label);
            out.addAll(otherNames);
            return out;
        }
    }

    static final List<FavoriteGroup> FAVORITES = Arrays.asList(
            new FavoriteGroup("超级飞侠", "超级飞侠", "Super Wings"),
            new FavoriteGroup("小砾工程队", "汪汪队之小砾与工程家族", "小砾与工程家族", "小砾和他的工程队", "Rubble & Crew"),
            new FavoriteGroup("汪汪队", "汪汪队立大功", "汪汪队", "PAW Patrol"),
            new FavoriteGroup("海底小纵队", "海底小纵队", "Octonauts", "Above & Beyond"),
            new FavoriteGroup("福音战士", "福音战士", false,
                    "新世纪福音战士", "EVA", "Evangelion", "Neon Genesis Evangelion")
    );

    private static final Pattern STRIP_QUERY_LANG = Pattern.compile(
            "(?i)(?:英文原版|英文版|英语版|英語版|原声版|原聲版|纯英文|純英文|英文|英语|英語|原声|原聲|english)");
    private static final Pattern PAREN_NOISE = Pattern.compile(
            "(?i)[(\\[（【]\\s*(?:纯英文|英语原声|英文原声|英文版|英语版|原声版|国语版|中文版|中文配音|粤语版|日语版|韩语版|英配|中配|双语|普通话|英语|英文|原声|国语|粤语|日语|韩语|english|hd|4k|蓝光|修复版|未删减版|重制版|tv版|动画版|(?:19|20)\\d{2})\\s*[)\\]）】]");
    private static final Pattern LANG_WORDS = Pattern.compile(
            "(?i)(?:纯英文|英语原声|英文原声|英文版|英语版|原声版|国语版|中文版|中文配音|粤语版|日语版|韩语版|英配|中配|双语版|普通话版|英语|英文|原声|国语|普通话|粤语|双语|\\benglish\\b)");
    private static final Pattern EDITION_WORDS = Pattern.compile(
            "(?i)(?:导演剪辑版|未删减版|蓝光修复版|修复版|重制版|完整版|高清版|蓝光版|加长版|典藏版|tv版|4k版|hd版)");
    private static final Pattern TRAILING_YEAR = Pattern.compile("[\\s·\\-_/]+(?:19|20)\\d{2}$");
    private static final Pattern SUBPART_TAIL = Pattern.compile("[(\\[（【]?\\s*(?:上篇|下篇|前篇|后篇|完结篇|上季|下季|[上中下])\\s*[)\\]）】]?$");
    private static final Pattern END_YEAR = Pattern.compile("(?:19|20)\\d{2}$");
    private static final Pattern MOVIE_REGEX = Pattern.compile("(?i)(?:^|[\\s:：·\\-—])movie(?:$|[\\s:：·\\-—0-9])|电影$");
    private static final Pattern SPECIAL_REGEX = Pattern.compile("(?i)(?:^|[\\s:：·\\-—(（])(?:ova|oad|sp|special|shorts?)(?:$|[\\s:：·\\-—)）0-9])");
    private static final Pattern MOVIE_STRIP = Pattern.compile("(?i)大电影|剧场版|电影版|电影|themovie|movie");
    private static final Pattern SPECIAL_STRIP = Pattern.compile("(?i)特别篇|特别节目|特别版|终映特辑|制作特辑|特辑|特典|番外|前传|后传|彩蛋|花絮|合集|精选|儿歌|绘本|总集篇|短片|迷你剧|小剧场|玩具|ova|oad|special|sp");
    private static final Pattern YEAR_PATTERN = Pattern.compile("(?:^|[^\\d])((?:19|20)\\d{2})(?:$|[^\\d])");
    private static final Pattern SUBPART_1 = Pattern.compile("(?i)(?:上篇|前篇|part\\s*1|[(\\[（【\\s]上[)\\]）】]?$)");
    private static final Pattern SUBPART_2 = Pattern.compile("(?i)(?:中篇|part\\s*2|[(\\[（【\\s]中[)\\]）】]?$)");
    private static final Pattern SUBPART_3 = Pattern.compile("(?i)(?:下篇|后篇|part\\s*3|[(\\[（【\\s]下[)\\]）】]?$)");
    private static final Pattern SUBPART_4 = Pattern.compile("(?:完结篇|终篇)");

    private static final Pattern EXPLICIT_ORDER_1 = Pattern.compile("第\\s*([0-9一二三四五六七八九十百两]+)\\s*[季辑部]");
    private static final Pattern EXPLICIT_ORDER_2 = Pattern.compile("(?:^|[\\s:：·\\-—])([一二三四五六七八九十两]+)\\s*季(?=$|[\\s:：·\\-—])");
    private static final Pattern EXPLICIT_ORDER_3 = Pattern.compile("(?i)(?:^|[\\s:：·\\-—])(?:season\\s*|s)0*([0-9]{1,2})(?=$|[\\s:：·\\-—])");
    private static final Pattern TRAILING_ARABIC = Pattern.compile("(?<=[\\u4E00-\\u9FFF\\u3400-\\u4DBFa-zA-Z])\\s*([1-9][0-9]?)(?=$|[\\s:：\\-—·]|(?![集话話年分秒周])[\\u4E00-\\u9FFF\\u3400-\\u4DBF])");
    private static final Pattern ROMAN_ORDER = Pattern.compile("(?i)(?<=\\s)(ii|iii|iv|v|vi|vii|viii|ix|x)(?=$|[\\s:：\\-—·])");
    private static final Pattern NATURAL_TOKEN = Pattern.compile("(\\d+|\\D+)");

    private static final String[] MOVIE_KEYWORDS = {"大电影", "剧场版", "电影版", "the movie"};
    private static final String[] SPECIAL_KEYWORDS = {
            "特别篇", "特别节目", "特别版", "终映特辑", "制作特辑", "特辑", "特典", "番外", "前传", "后传", "彩蛋", "花絮",
            "合集", "精选", "儿歌", "绘本", "总集篇", "短片", "迷你剧", "小剧场", "玩具"
    };

    // 常见影视片名繁转简映射（兼容 Android 9 / API 28 无 ICU Transliterator）
    private static final Map<Character, Character> TRAD_TO_SIMP = buildTradMap();

    private static Map<Character, Character> buildTradMap() {
        String[][] pairs = {
                {"國", "国"}, {"語", "语"}, {"聲", "声"}, {"劇", "剧"}, {"場", "场"},
                {"電", "电"}, {"視", "视"}, {"話", "话"}, {"輯", "辑"}, {"終", "终"},
                {"後", "后"}, {"與", "与"}, {"隊", "队"}, {"俠", "侠"}, {"飛", "飞"},
                {"龍", "龙"}, {"傳", "传"}, {"記", "记"}, {"萬", "万"}, {"體", "体"},
                {"點", "点"}, {"頭", "头"}, {"學", "学"}, {"樂", "乐"}, {"雙", "双"},
                {"風", "风"}, {"雲", "云"}, {"夢", "梦"}, {"時", "时"}, {"間", "间"},
                {"愛", "爱"}, {"動", "动"}, {"畫", "画"}, {"無", "无"}, {"惡", "恶"},
                {"戰", "战"}, {"鬥", "斗"}, {"開", "开"}, {"關", "关"}, {"門", "门"},
                {"東", "东"}, {"長", "长"}, {"車", "车"}, {"馬", "马"}, {"魚", "鱼"},
                {"鳥", "鸟"}, {"黃", "黄"}, {"紅", "红"}, {"藍", "蓝"}, {"綠", "绿"},
                {"銀", "银"}, {"鐵", "铁"}, {"聖", "圣"}, {"劍", "剑"}, {"獵", "猎"},
                {"師", "师"}, {"殺", "杀"}, {"絕", "绝"}, {"權", "权"}, {"遊", "游"},
                {"戲", "戏"}, {"紙", "纸"}, {"鈔", "钞"}, {"屍", "尸"}, {"華", "华"},
                {"節", "节"}, {"飆", "飙"}, {"隱", "隐"}, {"蓮", "莲"}, {"樓", "楼"},
                {"錄", "录"}, {"潛", "潜"}, {"覺", "觉"}, {"蒼", "苍"}, {"訣", "诀"},
                {"鳳", "凤"}, {"邊", "边"}, {"難", "难"}, {"現", "现"}, {"發", "发"},
                {"極", "极"}, {"羅", "罗"}, {"陸", "陆"}, {"滄", "沧"}, {"圖", "图"},
                {"誅", "诛"}, {"靈", "灵"}, {"籠", "笼"}, {"賊", "贼"}, {"進", "进"},
                {"擊", "击"}, {"滅", "灭"}, {"諜", "谍"}, {"紀", "纪"}, {"鋸", "锯"},
                {"鋼", "钢"}, {"煉", "炼"}, {"籃", "篮"}, {"歷", "历"}, {"險", "险"},
                {"島", "岛"}, {"爍", "烁"}, {"礫", "砾"}, {"兩", "两"}, {"純", "纯"},
                {"粵", "粤"}, {"韓", "韩"}, {"編", "编"}, {"選", "选"}, {"兒", "儿"},
                {"繪", "绘"}, {"總", "总"}, {"別", "别"}
        };
        Map<Character, Character> map = new HashMap<>(pairs.length * 2);
        for (String[] p : pairs) {
            map.put(p[0].charAt(0), p[1].charAt(0));
        }
        return map;
    }

    private enum ResultTier {
        MAIN_SERIES,        // 0
        MAIN_MOVIE,         // 1
        MAIN_SPECIAL,       // 2
        SPIN_OFF,           // 3
        RELATED_CONTAINING, // 4
        OTHER               // 5
    }

    private enum SubKind {
        SERIES,  // 0
        MOVIE,   // 1
        SPECIAL  // 2
    }

    private record OrderMatch(Integer number, String prefixBeforeMarker) {}

    private record ParsedEntry(
            Catalog.Title title,
            int originalIndex,
            ResultTier tier,
            SubKind subKind,
            String groupKey,
            boolean isEnglish,
            boolean hasOrderNumber,
            int orderNumber,
            int subPart,
            Integer year
    ) {}

    static boolean prefersEnglish(String query) {
        if (query == null || query.trim().isEmpty()) return false;
        String folded = normalizeText(query);
        for (String marker : new String[]{"英文", "英语", "原声", "english"}) {
            if (folded.contains(marker)) return true;
        }
        String key = compact(query);
        if (key.isEmpty()) return false;
        for (FavoriteGroup g : FAVORITES) {
            if (!g.romanizedImpliesEnglish) continue;
            for (String alias : g.otherNames) {
                if (!isRomanized(alias)) continue;
                String ak = compact(alias);
                if (key.equals(ak) || key.contains(ak) || (ak.contains(key) && key.length() >= 4)) {
                    return true;
                }
            }
        }
        return false;
    }

    static String strippedBaseQuery(String query) {
        if (query == null) return "";
        String cleaned = STRIP_QUERY_LANG.matcher(query).replaceAll(" ")
                .replaceAll("\\s+", " ").trim();
        return cleaned.isEmpty() ? query.trim() : cleaned;
    }

    static String canonicalQuery(String query) {
        String key = compact(query);
        if (key.isEmpty()) return query == null ? "" : query;
        for (FavoriteGroup g : FAVORITES) {
            for (String alias : g.searchNames()) {
                if (compact(alias).equals(key)) {
                    return g.title;
                }
            }
        }
        return query;
    }

    static boolean isCanonicalFavorite(String keyword) {
        if (keyword == null || keyword.isEmpty()) return false;
        for (FavoriteGroup g : FAVORITES) {
            if (g.title.equals(keyword)) return true;
        }
        return false;
    }

    static List<String> namesFor(String title) {
        String key = compact(title);
        if (key.isEmpty()) return Collections.emptyList();
        for (FavoriteGroup g : FAVORITES) {
            for (String n : g.searchNames()) {
                String nk = compact(n);
                if (nk.isEmpty()) continue;
                if (isRomanized(n) && nk.length() <= 4) {
                    if (matchesShortAsciiAliasAtStart(key, nk)) {
                        return g.searchNames();
                    }
                } else if (key.startsWith(nk)) {
                    return g.searchNames();
                }
            }
        }
        return Collections.emptyList();
    }

    private static boolean matchesShortAsciiAliasAtStart(String compactText, String alias) {
        if (!compactText.startsWith(alias)) return false;
        if (compactText.length() == alias.length()) return true;
        char next = compactText.charAt(alias.length());
        return !(next >= 'a' && next <= 'z');
    }

    private static boolean containsCandidateToken(String compactText, String rawCandidate) {
        String ck = compact(rawCandidate);
        if (ck.isEmpty()) return false;
        if (isRomanized(rawCandidate) && ck.length() <= 4) {
            int idx = compactText.indexOf(ck);
            while (idx >= 0) {
                boolean leftOk = idx == 0 || !(compactText.charAt(idx - 1) >= 'a' && compactText.charAt(idx - 1) <= 'z');
                int end = idx + ck.length();
                boolean rightOk = end == compactText.length() || !(compactText.charAt(end) >= 'a' && compactText.charAt(end) <= 'z');
                if (leftOk && rightOk) return true;
                idx = compactText.indexOf(ck, idx + 1);
            }
            return false;
        }
        return compactText.contains(ck);
    }

    static boolean namesMatch(String name, String keyword) {
        String text = compact(name);
        if (text.isEmpty()) return false;
        String base = strippedBaseQuery(keyword);
        List<String> candidates = new ArrayList<>();
        candidates.add(base);
        candidates.add(keyword);
        candidates.addAll(namesFor(base));
        candidates.addAll(namesFor(keyword));
        for (String c : candidates) {
            if (containsCandidateToken(text, c)) return true;
        }
        String[] tokens = base.split("\\s+");
        if (tokens.length > 1) {
            boolean allMatch = true;
            int nonEmpty = 0;
            for (String tok : tokens) {
                String tk = compact(tok);
                if (tk.isEmpty()) continue;
                nonEmpty++;
                if (!text.contains(tk)) {
                    allMatch = false;
                    break;
                }
            }
            if (nonEmpty > 1 && allMatch) return true;
        }
        return false;
    }

    static List<Catalog.Title> sort(List<Catalog.Title> input, String query) {
        return sort(input, query, prefersEnglish(query));
    }

    static List<Catalog.Title> sort(List<Catalog.Title> input, String query, boolean preferEnglish) {
        if (input == null || input.size() <= 1) {
            return input == null ? new ArrayList<>() : new ArrayList<>(input);
        }
        List<String> anchors = queryAnchors(query);
        String queryNorm = normalizeText(strippedBaseQuery(query));
        boolean queryWantsMovie = containsMovieKeyword(queryNorm);
        boolean queryWantsSpecial = containsSpecialKeyword(queryNorm);

        List<ParsedEntry> parsed = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            parsed.add(parse(input.get(i), i, anchors, queryWantsMovie, queryWantsSpecial));
        }

        // 记录每个衍生/子系列分组在原始结果中的首次出现位置与体量，让同一衍生剧的所有季稳稳聚在一起
        Map<String, Integer> groupFirstIndex = new HashMap<>();
        Map<String, Integer> groupCount = new HashMap<>();
        for (ParsedEntry item : parsed) {
            if (!item.groupKey().isEmpty()) {
                groupFirstIndex.putIfAbsent(item.groupKey(), item.originalIndex());
                groupCount.put(item.groupKey(), groupCount.getOrDefault(item.groupKey(), 0) + 1);
            }
        }

        parsed.sort(new Comparator<ParsedEntry>() {
            @Override
            public int compare(ParsedEntry lhs, ParsedEntry rhs) {
                // 明确检索英文时，英文整组优先，内部仍严格按 主系列各季 → 电影 → 特别篇 → 衍生剧 排序
                if (preferEnglish && lhs.isEnglish() != rhs.isEnglish()) {
                    return lhs.isEnglish() ? -1 : 1;
                }
                if (lhs.tier() != rhs.tier()) {
                    return Integer.compare(lhs.tier().ordinal(), rhs.tier().ordinal());
                }
                // 同在衍生/子系列层级时，先按子系列分组（同一衍生剧的第1季、第2季紧挨一起）
                if (lhs.tier().ordinal() >= ResultTier.SPIN_OFF.ordinal()
                        && !lhs.groupKey().equals(rhs.groupKey())) {
                    boolean lhsMulti = groupCount.getOrDefault(lhs.groupKey(), 0) > 1;
                    boolean rhsMulti = groupCount.getOrDefault(rhs.groupKey(), 0) > 1;
                    if (lhsMulti != rhsMulti) {
                        return lhsMulti ? -1 : 1;
                    }
                    int lhsFirst = groupFirstIndex.getOrDefault(lhs.groupKey(), lhs.originalIndex());
                    int rhsFirst = groupFirstIndex.getOrDefault(rhs.groupKey(), rhs.originalIndex());
                    if (lhsFirst != rhsFirst) {
                        return Integer.compare(lhsFirst, rhsFirst);
                    }
                    return lhs.groupKey().compareTo(rhs.groupKey());
                }
                // 同一子系列内：正季 → 大电影 → 特别篇
                if (lhs.subKind() != rhs.subKind()) {
                    return Integer.compare(lhs.subKind().ordinal(), rhs.subKind().ordinal());
                }
                // 普通中文搜索下，同一系列内国语正季连续排完（第1季…第11季），英文版紧跟在后也按季排齐
                if (!preferEnglish && lhs.isEnglish() != rhs.isEnglish()) {
                    return lhs.isEnglish() ? 1 : -1;
                }
                // 季数/部数严格按数字递增（未标季号的基准作排第1季之前，如「模范出租车」→「模范出租车第二季」）
                if (lhs.orderNumber() != rhs.orderNumber()) {
                    return Integer.compare(lhs.orderNumber(), rhs.orderNumber());
                }
                if (lhs.hasOrderNumber() != rhs.hasOrderNumber()) {
                    return lhs.hasOrderNumber() ? 1 : -1;
                }
                if (lhs.subPart() != rhs.subPart()) {
                    return Integer.compare(lhs.subPart(), rhs.subPart());
                }
                // 无季号差异时（如多部剧场版或年份版），按年份升序
                if (lhs.year() != null && rhs.year() != null && !lhs.year().equals(rhs.year())) {
                    return Integer.compare(lhs.year(), rhs.year());
                }
                if (!lhs.title().name().equals(rhs.title().name())) {
                    int cmp = naturalCompare(lhs.title().name(), rhs.title().name());
                    if (cmp != 0) return cmp;
                }
                return Integer.compare(lhs.originalIndex(), rhs.originalIndex());
            }
        });

        List<Catalog.Title> out = new ArrayList<>(parsed.size());
        for (ParsedEntry e : parsed) out.add(e.title());
        return out;
    }

    private static List<String> queryAnchors(String query) {
        String base = strippedBaseQuery(query);
        String canonical = canonicalQuery(base);
        List<String> raw = new ArrayList<>();
        raw.add(canonical);
        raw.add(base);
        raw.addAll(namesFor(canonical));
        raw.addAll(namesFor(base));
        Set<String> seen = new LinkedHashSet<>();
        List<String> anchors = new ArrayList<>();
        for (String c : raw) {
            String k = compact(c);
            if (!k.isEmpty() && seen.add(k)) {
                anchors.add(k);
            }
        }
        anchors.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return anchors;
    }

    private static ParsedEntry parse(
            Catalog.Title title,
            int originalIndex,
            List<String> anchors,
            boolean queryWantsMovie,
            boolean queryWantsSpecial
    ) {
        String norm = normalizeText(title.name());
        boolean isEnglish = title.isEnglish();
        Integer year = extractYear(norm);
        if (year == null) {
            year = extractYear(normalizeText(title.subtitle()));
        }

        String cleaned = stripLanguageAndNoise(norm);
        boolean isMovie = !queryWantsMovie && containsMovieKeyword(cleaned);
        boolean isSpecial = !queryWantsSpecial && containsSpecialKeyword(cleaned);
        int subPart = extractSubPart(cleaned);

        OrderMatch numberMatch = extractOrderNumber(cleaned, isMovie);
        String prefixCompact = numberMatch.prefixBeforeMarker() != null
                ? compact(numberMatch.prefixBeforeMarker())
                : compact(stripSubPartAndYear(cleaned));
        String fullCompact = compact(cleaned);

        SubKind subKind = isMovie ? SubKind.MOVIE : (isSpecial ? SubKind.SPECIAL : SubKind.SERIES);

        String matchedAnchor = null;
        String prefixNoNew = stripRemakePrefix(prefixCompact);
        String fullNoNew = stripRemakePrefix(fullCompact);
        for (String a : anchors) {
            if (prefixCompact.equals(a) || fullCompact.equals(a)
                    || (!prefixNoNew.isEmpty() && prefixNoNew.equals(a))
                    || (!fullNoNew.isEmpty() && fullNoNew.equals(a))) {
                matchedAnchor = a;
                break;
            }
        }
        String startsWithAnchor = null;
        String matchedPrefixText = prefixCompact;
        if (matchedAnchor == null) {
            for (String a : anchors) {
                if (prefixCompact.startsWith(a) || fullCompact.startsWith(a)) {
                    startsWithAnchor = a;
                    matchedPrefixText = prefixCompact;
                    break;
                }
                if ((!prefixNoNew.isEmpty() && prefixNoNew.startsWith(a))
                        || (!fullNoNew.isEmpty() && fullNoNew.startsWith(a))) {
                    startsWithAnchor = a;
                    matchedPrefixText = !prefixNoNew.isEmpty() ? prefixNoNew : fullNoNew;
                    break;
                }
            }
        }
        String containsAnchor = null;
        if (matchedAnchor == null && startsWithAnchor == null) {
            for (String a : anchors) {
                if (fullCompact.contains(a)) {
                    containsAnchor = a;
                    break;
                }
            }
        }

        ResultTier tier;
        String groupKey;
        if (matchedAnchor != null) {
            tier = isMovie ? ResultTier.MAIN_MOVIE : (isSpecial ? ResultTier.MAIN_SPECIAL : ResultTier.MAIN_SERIES);
            groupKey = "";
        } else if (startsWithAnchor != null) {
            String remainder = matchedPrefixText.length() >= startsWithAnchor.length()
                    ? matchedPrefixText.substring(startsWithAnchor.length()) : "";
            boolean isSpinOffBranch = remainder.startsWith("之");
            if (isMovie && !isSpinOffBranch) {
                tier = ResultTier.MAIN_MOVIE;
                groupKey = "";
            } else if (isSpecial && !isSpinOffBranch) {
                tier = ResultTier.MAIN_SPECIAL;
                groupKey = "";
            } else {
                tier = ResultTier.SPIN_OFF;
                groupKey = normalizedGroupKey(prefixCompact, anchors);
            }
        } else if (containsAnchor != null) {
            tier = ResultTier.RELATED_CONTAINING;
            groupKey = normalizedGroupKey(prefixCompact, anchors);
        } else {
            tier = ResultTier.OTHER;
            groupKey = normalizedGroupKey(prefixCompact, anchors);
        }

        return new ParsedEntry(
                title,
                originalIndex,
                tier,
                subKind,
                groupKey,
                isEnglish,
                numberMatch.number() != null,
                numberMatch.number() != null ? numberMatch.number() : 0,
                subPart,
                year
        );
    }

    private static String normalizedGroupKey(String prefixCompact, List<String> anchors) {
        String stripped = SPECIAL_STRIP.matcher(MOVIE_STRIP.matcher(prefixCompact).replaceAll("")).replaceAll("");
        if (stripped.isEmpty()) stripped = prefixCompact;
        // 子系列如「猎魔女团之星光征程 / 猎魔女团之无畏同行」统一按「之」前主干聚类（但不折叠直接挂在搜索锚点下的衍生剧，如「汪汪队之小砾与工程家族」）。
        int zhi = stripped.indexOf('之');
        if (zhi >= 3) {
            String base = stripped.substring(0, zhi);
            if (!anchors.contains(base)) {
                return base;
            }
        }
        return stripped;
    }

    static String normalizeText(String raw) {
        if (raw == null) return "";
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(nfkc.length());
        for (int i = 0; i < nfkc.length(); i++) {
            char c = nfkc.charAt(i);
            Character mapped = TRAD_TO_SIMP.get(c);
            sb.append(mapped != null ? mapped : c);
        }
        return sb.toString().toLowerCase(Locale.ROOT).trim();
    }

    static String compact(String raw) {
        return normalizeText(raw).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static boolean isRomanized(String text) {
        String folded = compact(text);
        if (folded.isEmpty()) return false;
        boolean hasLetter = false;
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if (c >= 128) return false;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) hasLetter = true;
        }
        return hasLetter;
    }

    private static String stripRemakePrefix(String compactText) {
        if (compactText == null || compactText.length() < 4) return "";
        if (compactText.startsWith("新版") || compactText.startsWith("全新")) {
            String rem = compactText.substring(2);
            return rem.length() >= 2 ? rem : "";
        }
        if (compactText.startsWith("重制版")) {
            String rem = compactText.substring(3);
            return rem.length() >= 2 ? rem : "";
        }
        if (compactText.startsWith("新") && !compactText.startsWith("新世纪")) {
            char next = compactText.charAt(1);
            if ("闻年娘婚生手星兵秀月锐疆加西德".indexOf(next) >= 0) return "";
            String rem = compactText.substring(1);
            return rem.length() >= 3 ? rem : "";
        }
        return "";
    }

    private static String stripLanguageAndNoise(String input) {
        String text = PAREN_NOISE.matcher(input).replaceAll(" ");
        text = LANG_WORDS.matcher(text).replaceAll(" ");
        text = EDITION_WORDS.matcher(text).replaceAll(" ");
        text = TRAILING_YEAR.matcher(text).replaceAll("");
        return text.replaceAll("\\s+", " ").trim();
    }

    private static String stripSubPartAndYear(String input) {
        String text = SUBPART_TAIL.matcher(input).replaceAll("");
        text = END_YEAR.matcher(text).replaceAll("");
        return text.trim();
    }

    static boolean containsMovieKeyword(String text) {
        for (String kw : MOVIE_KEYWORDS) {
            if (text.contains(kw)) return true;
        }
        return MOVIE_REGEX.matcher(text).find();
    }

    private static boolean containsSpecialKeyword(String text) {
        for (String kw : SPECIAL_KEYWORDS) {
            if (text.contains(kw)) return true;
        }
        return SPECIAL_REGEX.matcher(text).find();
    }

    private static Integer extractYear(String text) {
        Matcher m = YEAR_PATTERN.matcher(text);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int extractSubPart(String text) {
        if (SUBPART_1.matcher(text).find()) return 1;
        if (SUBPART_2.matcher(text).find()) return 2;
        if (SUBPART_3.matcher(text).find()) return 3;
        if (SUBPART_4.matcher(text).find()) return 4;
        return 0;
    }

    private static OrderMatch extractOrderNumber(String text, boolean isMovie) {
        Pattern[] explicit = {EXPLICIT_ORDER_1, EXPLICIT_ORDER_2, EXPLICIT_ORDER_3};
        for (Pattern p : explicit) {
            Matcher m = p.matcher(text);
            if (m.find()) {
                Integer val = parseNumberToken(m.group(1));
                if (val != null && val > 0) {
                    return new OrderMatch(val, text.substring(0, m.start()));
                }
            }
        }

        Matcher arabic = TRAILING_ARABIC.matcher(text);
        if (arabic.find()) {
            try {
                int val = Integer.parseInt(arabic.group(1));
                if (val >= 1 && val <= 30) {
                    return new OrderMatch(val, text.substring(0, arabic.start()));
                }
            } catch (Exception ignored) {
            }
        }

        if (isMovie || text.contains(" ")) {
            Matcher roman = ROMAN_ORDER.matcher(text);
            if (roman.find()) {
                Integer val = parseRomanToken(roman.group(1));
                if (val != null) {
                    return new OrderMatch(val, text.substring(0, roman.start()));
                }
            }
        }
        return new OrderMatch(null, null);
    }

    static Integer parseNumberToken(String token) {
        if (token == null || token.isEmpty()) return null;
        try {
            int n = Integer.parseInt(token);
            return n > 0 ? n : null;
        } catch (NumberFormatException ignored) {
        }
        int total = 0;
        int current = 0;
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            int d = cnDigit(ch);
            if (d >= 0) {
                current = d;
            } else if (ch == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (ch == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else {
                return null;
            }
        }
        int sum = total + current;
        return sum > 0 ? sum : null;
    }

    private static int cnDigit(char ch) {
        return switch (ch) {
            case '零', '〇' -> 0;
            case '一' -> 1;
            case '二', '两', '兩' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }

    private static Integer parseRomanToken(String token) {
        if (token == null) return null;
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "i" -> 1;
            case "ii" -> 2;
            case "iii" -> 3;
            case "iv" -> 4;
            case "v" -> 5;
            case "vi" -> 6;
            case "vii" -> 7;
            case "viii" -> 8;
            case "ix" -> 9;
            case "x" -> 10;
            default -> null;
        };
    }

    private static int naturalCompare(String a, String b) {
        Matcher ma = NATURAL_TOKEN.matcher(a);
        Matcher mb = NATURAL_TOKEN.matcher(b);
        while (true) {
            boolean fa = ma.find();
            boolean fb = mb.find();
            if (!fa && !fb) return 0;
            if (!fa) return -1;
            if (!fb) return 1;
            String sa = ma.group(1);
            String sb = mb.group(1);
            boolean da = Character.isDigit(sa.charAt(0));
            boolean db = Character.isDigit(sb.charAt(0));
            int cmp;
            if (da && db) {
                try {
                    cmp = Long.compare(Long.parseLong(sa), Long.parseLong(sb));
                } catch (Exception e) {
                    cmp = sa.compareTo(sb);
                }
            } else {
                cmp = sa.compareToIgnoreCase(sb);
            }
            if (cmp != 0) return cmp;
        }
    }
}
