package app.atp.player.androidtv;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 短剧同系列多季归并与排序引擎（纯 Java，零 Android 依赖，可全量单测）：
 * - 统一识别「第X季/第X部/第X辑」（含副篇如「第九季始计篇」）、省“第”字（一季/二季/三季）、
 *   Season N / S0N、完结季、尾缀数字（2..30）及显式上下部；
 * - 严格保留「3D版/3d版」系列区分并忽略大小写与繁简差异，杜绝跨系列误并；
 * - 同一季存在多条片源重复收录时按「当前选中 > 显式季号 > 集数更全 > 更新 ID」自动去重；
 * - 支持跨分页增量合并，且保持合集卡片锚点 ID 恒定，确保列表不跳动、详情返回不丢焦点。
 */
final class ShortDramaSeriesGrouper {
    private ShortDramaSeriesGrouper() {}

    static final int FINAL_SEASON_ORDER = 999;

    // 1) 显式「第 X 季/部/辑」+ 可选副篇（如「魏家逆子成首辅第九季始计篇」「春色韫韫美人替嫁祁王第三部」）
    private static final Pattern EXPLICIT_CN_SEASON = Pattern.compile(
            "^(.{2,}?)[\\s·:：\\-—（(\\[]*第\\s*([0-9一二三四五六七八九十百零两]{1,4})\\s*([季部辑])[\\s）)\\]]*(.*)$");

    // 2) 省略「第」字的季尾缀（如「全球死考刚下刑场你让我去考试一季/二季/三季」）
    private static final Pattern OMITTED_DI_SEASON = Pattern.compile(
            "^(.{3,}?)(?<![第前后上下春夏秋冬])(十[一二三四五六七八九]|[二三四五六七八九]十[一二三四五六七八九]?|[一二三四五六七八九十两]|[1-9][0-9]?)季(.*)$");

    // 3) 英文 Season N / S0N
    private static final Pattern EN_SEASON = Pattern.compile(
            "(?i)^(.{2,}?)[\\s·:：\\-—（(\\[]*(?:season\\s*|s)0*([1-9][0-9]?)(?:[\\s）)\\]]+(.*)|[\\s）)\\]]*)$");

    // 4) 完结季 / 最终季 / 大结局季（如「妖妃系列完结季之婉婉归矣」）
    private static final Pattern FINAL_SEASON = Pattern.compile(
            "^(.{2,}?)[\\s·:：\\-—（(\\[]*(完结季|最终季|大结局季)[\\s）)\\]]*(.*)$");

    // 5) 尾缀纯数字 2..30（如「下山挖井3」「仙途平凡路2」「全球死考刚下刑场你让我去考试2」；严格避开 4 位年份、3d版、99岁等）
    private static final Pattern TRAILING_SEASON_NUM = Pattern.compile(
            "^(.{3,}?)(?<![0-9第年岁天级亿万元号栋楼班期集话])[\\s·:：\\-—]*([2-9]|[12][0-9]|30)$");

    // 6) 显式上下部/上下季/括号上中下（绝不误切「天下」「陛下」「殿下」等单字）
    private static final Pattern EXPLICIT_SUBPART = Pattern.compile(
            "^(.{3,}?)[\\s·:：\\-—]*(?:(上部|上季|上篇)|(中部|中篇)|(下部|下季|下篇)|[（(]([上中下])[）)])$");

    // 副标题简短篇名（仅保留 2~5 字以 篇/卷/传/章/记 结尾的章节名，过长副标题不在小胶囊里展开）
    private static final Pattern CONCISE_ARC = Pattern.compile("^[\\u4E00-\\u9FFF0-9A-Za-z]{2,5}[篇卷传章记]$");

    // 从副标题提取集数（如「更新第1000集」「全107集」「第308集」），用于同季重复片源择优
    private static final Pattern SUBTITLE_EP_COUNT = Pattern.compile("(?:更新至?|全|第)\\s*(\\d{1,5})\\s*集");

    record ParsedTitle(
            String seriesKey,
            String displayBaseName,
            int seasonNumber,
            boolean explicitSeason,
            String arcLabel,
            String customLabel
    ) {
        String pillLabel() {
            if (customLabel != null && !customLabel.isEmpty()) {
                return customLabel;
            }
            String base = "第 " + Math.max(1, seasonNumber) + " 季";
            if (arcLabel != null && !arcLabel.isEmpty() && CONCISE_ARC.matcher(arcLabel).matches()) {
                return base + " · " + arcLabel;
            }
            return base;
        }

        String badgeLabel() {
            if (customLabel != null && !customLabel.isEmpty()) {
                return customLabel;
            }
            return "第 " + Math.max(1, seasonNumber) + " 季";
        }
    }

    record SeasonEntry(
            Catalog.Title title,
            int seasonNumber,
            boolean explicitSeason,
            String arcLabel,
            String pillLabel,
            String badgeLabel
    ) {}

    interface DetailOpener {
        void open(long returnFocusCardId, Catalog.Title initialSeason, List<Catalog.Title> knownSeasons);
    }

    record MergeDelta(
            List<Catalog.Title> newCards,
            List<Catalog.Title> updatedCards,
            int mergedIntoExisting
    ) {}

    static ParsedTitle parse(String rawTitle) {
        String trimmed = rawTitle != null
                ? Normalizer.normalize(rawTitle, Normalizer.Form.NFKC).trim().replaceAll("\\s+", " ")
                : "";
        if (trimmed.isEmpty()) {
            return new ParsedTitle("", "", 1, false, "", "");
        }

        Matcher m = EXPLICIT_CN_SEASON.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            // 偶发口语语气词夹在季号前（如「我合成了全世界啊第四季」「全球死考刚下刑场你让我去考试啊第三季」），仅对 ≥6 字长标题剥离尾字「啊」
            if (base.length() >= 6 && base.endsWith("啊")) {
                base = base.substring(0, base.length() - 1).trim();
            }
            int num = OnlineMetadataEnricher.parseChineseOrArabicNumber(m.group(2));
            String tail = cleanArcLabel(m.group(4));
            if (base.length() >= 2 && num >= 1 && num <= 99) {
                return new ParsedTitle(seriesKeyOf(base), base, num, true, tail, "");
            }
        }

        m = FINAL_SEASON.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            String label = m.group(2);
            String tail = cleanArcLabel(m.group(3));
            if (base.length() >= 2) {
                return new ParsedTitle(seriesKeyOf(base), base, FINAL_SEASON_ORDER, true, tail, label);
            }
        }

        m = OMITTED_DI_SEASON.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            String token = m.group(2);
            String tail = cleanArcLabel(m.group(3));
            int num = OnlineMetadataEnricher.parseChineseOrArabicNumber(token);
            // 「四季」常作普通词汇（如「花开四季」），仅放行非「四」或明确带「十四/二十四」的省略季号，防误拆
            if (base.length() >= 3 && num >= 1 && num <= 99 && !"四".equals(token)) {
                return new ParsedTitle(seriesKeyOf(base), base, num, true, tail, "");
            }
        }

        m = EN_SEASON.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            int num = safeInt(m.group(2));
            String tail = cleanArcLabel(m.group(3));
            if (base.length() >= 2 && num >= 1 && num <= 99) {
                return new ParsedTitle(seriesKeyOf(base), base, num, true, tail, "");
            }
        }

        m = TRAILING_SEASON_NUM.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            int num = safeInt(m.group(2));
            if (base.length() >= 3 && num >= 2 && num <= 30) {
                return new ParsedTitle(seriesKeyOf(base), base, num, true, "", "");
            }
        }

        m = EXPLICIT_SUBPART.matcher(trimmed);
        if (m.matches()) {
            String base = cleanBaseName(m.group(1));
            if (base.length() >= 3) {
                if (m.group(2) != null) {
                    return new ParsedTitle(seriesKeyOf(base), base, 1, true, "", m.group(2));
                }
                if (m.group(3) != null) {
                    return new ParsedTitle(seriesKeyOf(base), base, 2, true, "", m.group(3));
                }
                if (m.group(4) != null) {
                    return new ParsedTitle(seriesKeyOf(base), base, 3, true, "", m.group(4));
                }
                String paren = m.group(5);
                if ("上".equals(paren)) return new ParsedTitle(seriesKeyOf(base), base, 1, true, "", "上部");
                if ("中".equals(paren)) return new ParsedTitle(seriesKeyOf(base), base, 2, true, "", "中部");
                if ("下".equals(paren)) return new ParsedTitle(seriesKeyOf(base), base, 3, true, "", "下部");
            }
        }

        String base = cleanBaseName(trimmed);
        return new ParsedTitle(seriesKeyOf(base), base.isEmpty() ? trimmed : base, 1, false, "", "");
    }

    static String seriesKeyOf(String baseName) {
        if (baseName == null || baseName.isEmpty()) return "";
        String norm = SearchResultSorter.normalizeText(baseName);
        return norm.replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** 合并同一系列的多季列表：过滤非同系列杂项、同季多源去重、按季号自然升序排齐。 */
    static List<SeasonEntry> mergeAndSortSeasons(List<Catalog.Title> candidates,
                                                 String expectedSeriesKey,
                                                 long pinnedTitleId) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        String wantKey = expectedSeriesKey != null ? expectedSeriesKey : "";
        Map<Long, Catalog.Title> uniqueById = new LinkedHashMap<>();
        for (Catalog.Title t : candidates) {
            if (t == null) continue;
            uniqueById.putIfAbsent(t.id(), t);
        }

        // 同季同副篇去重槽位（如「持械入宋第六季」多采集源重复条目或「序列吃神者3D版」+「序列吃神者3d版第一季」）
        Map<String, SeasonEntry> bySlot = new LinkedHashMap<>();
        for (Catalog.Title t : uniqueById.values()) {
            ParsedTitle p = parse(t.name());
            boolean isPinned = pinnedTitleId > 0 && t.id() == pinnedTitleId;
            if (!wantKey.isEmpty() && !wantKey.equals(p.seriesKey()) && !isPinned) {
                continue;
            }
            String slotKey = seasonSlotKey(p);
            SeasonEntry next = new SeasonEntry(t, p.seasonNumber(), p.explicitSeason(),
                    p.arcLabel(), p.pillLabel(), p.badgeLabel());
            SeasonEntry existing = bySlot.get(slotKey);
            if (existing == null || preferCandidate(next, existing, pinnedTitleId)) {
                bySlot.put(slotKey, next);
            }
        }

        List<SeasonEntry> sorted = new ArrayList<>(bySlot.values());
        sorted.sort(Comparator
                .comparingInt(SeasonEntry::seasonNumber)
                .thenComparing(e -> e.explicitSeason() ? 0 : 1)
                .thenComparingLong(e -> e.title().id()));
        return sorted;
    }

    private static String seasonSlotKey(ParsedTitle p) {
        if (p.customLabel() != null && !p.customLabel().isEmpty()) {
            return p.seasonNumber() + "|" + p.customLabel();
        }
        return Integer.toString(p.seasonNumber());
    }

    private static boolean preferCandidate(SeasonEntry cand, SeasonEntry existing, long pinnedTitleId) {
        if (pinnedTitleId > 0) {
            if (cand.title().id() == pinnedTitleId) return true;
            if (existing.title().id() == pinnedTitleId) return false;
        }
        // 显式「第 1 季」优先于未标季号的旧采集条目，避免同一系列重复出现两条第 1 季
        if (cand.explicitSeason() != existing.explicitSeason()) {
            return cand.explicitSeason();
        }
        int candEps = extractSubtitleEpisodeCount(cand.title().subtitle());
        int exEps = extractSubtitleEpisodeCount(existing.title().subtitle());
        if (candEps != exEps) {
            return candEps > exEps;
        }
        boolean candHasPoster = cand.title().poster() != null && !cand.title().poster().isEmpty();
        boolean exHasPoster = existing.title().poster() != null && !existing.title().poster().isEmpty();
        if (candHasPoster != exHasPoster) {
            return candHasPoster;
        }
        return cand.title().id() > existing.title().id();
    }

    static int extractSubtitleEpisodeCount(String subtitle) {
        if (subtitle == null || subtitle.isEmpty()) return 0;
        Matcher m = SUBTITLE_EP_COUNT.matcher(subtitle);
        return m.find() ? safeInt(m.group(1)) : 0;
    }

    /** 卡片左下角多季徽标文案：连续满季显示「共 N 季」，中间有未翻到季时如实显示「至第 M 季」。 */
    static String formatGroupBadge(List<SeasonEntry> seasons) {
        if (seasons == null || seasons.size() < 2) return "";
        int maxNormalSeason = 0;
        boolean hasCustomSubpart = false;
        for (SeasonEntry e : seasons) {
            if (e.seasonNumber() < FINAL_SEASON_ORDER && e.seasonNumber() > maxNormalSeason) {
                maxNormalSeason = e.seasonNumber();
            }
            if (e.pillLabel().equals("上部") || e.pillLabel().equals("下部")
                    || e.pillLabel().equals("上季") || e.pillLabel().equals("下季")
                    || e.pillLabel().equals("上篇") || e.pillLabel().equals("下篇")) {
                hasCustomSubpart = true;
            }
        }
        if (hasCustomSubpart) {
            return "共 " + seasons.size() + " 部";
        }
        if (maxNormalSeason > seasons.size()) {
            return "至第 " + maxNormalSeason + " 季";
        }
        return "共 " + seasons.size() + " 季";
    }

    /** 打开合集卡时自动选季：优先打开用户最近观看过的那一季，未看过则打开最早一季（通常为第 1 季）。 */
    static Catalog.Title pickInitialSeason(List<Catalog.Title> seasons, PlaybackHistory history) {
        return pickInitialSeason(seasons, id -> {
            if (history == null) return 0L;
            PlaybackHistory.Entry latest = history.latestForTitle(id);
            return latest != null ? Math.max(1L, latest.watchedAt()) : 0L;
        });
    }

    static Catalog.Title pickInitialSeason(List<Catalog.Title> seasons, ToLongFunction<Long> watchedAtProvider) {
        if (seasons == null || seasons.isEmpty()) return null;
        Catalog.Title recent = null;
        long bestTs = 0L;
        if (watchedAtProvider != null) {
            for (Catalog.Title t : seasons) {
                if (t == null) continue;
                long ts = watchedAtProvider.applyAsLong(t.id());
                if (ts > bestTs) {
                    bestTs = ts;
                    recent = t;
                }
            }
        }
        return recent != null ? recent : seasons.get(0);
    }

    private static String cleanBaseName(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\s·:：\\-—（(\\[【]+$", "").trim();
    }

    private static String cleanArcLabel(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("^[\\s·:：\\-—之（(\\[【]+", "")
                .replaceAll("[\\s）)\\]】]+$", "")
                .trim();
    }

    private static int safeInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception ignored) {
            return 0;
        }
    }

    // ==================== 跨分页增量合并会话 ====================

    static final class Session {
        private static final class Group {
            final String seriesKey;
            final long anchorId;
            String displayName;
            final Map<Long, Catalog.Title> rawById = new LinkedHashMap<>();
            List<SeasonEntry> sortedSeasons = Collections.emptyList();
            Catalog.Title cardTitle;
            String cornerBadge = "";

            Group(String seriesKey, Catalog.Title first, String displayName) {
                this.seriesKey = seriesKey;
                this.anchorId = first.id();
                this.displayName = displayName;
                this.rawById.put(first.id(), first);
                rebuildCard();
            }

            boolean addRaw(Catalog.Title title, String candidateDisplayName) {
                if (rawById.containsKey(title.id())) return false;
                rawById.put(title.id(), title);
                if (candidateDisplayName != null && !candidateDisplayName.isEmpty()
                        && (displayName == null || displayName.isEmpty()
                        || candidateDisplayName.length() < displayName.length())) {
                    displayName = candidateDisplayName;
                }
                rebuildCard();
                return true;
            }

            private void rebuildCard() {
                List<Catalog.Title> allRaw = new ArrayList<>(rawById.values());
                sortedSeasons = mergeAndSortSeasons(allRaw, seriesKey, 0L);
                if (sortedSeasons.size() <= 1) {
                    Catalog.Title single = sortedSeasons.isEmpty() ? allRaw.get(0) : sortedSeasons.get(0).title();
                    cardTitle = new Catalog.Title(anchorId, single.name(), single.poster(),
                            single.subtitle(), single.rating(), single.sourceRef());
                    cornerBadge = "";
                    return;
                }
                Catalog.Title latest = sortedSeasons.get(sortedSeasons.size() - 1).title();
                String poster = firstNonEmptyPoster(allRaw, latest.poster());
                String rating = firstNonEmptyRating(allRaw);
                String subtitle = !latest.subtitle().isEmpty() ? latest.subtitle() : firstNonEmptySubtitle(allRaw);
                String cardName = (displayName != null && !displayName.isEmpty()) ? displayName : latest.name();
                cardTitle = new Catalog.Title(anchorId, cardName, poster, subtitle, rating, latest.sourceRef());
                cornerBadge = formatGroupBadge(sortedSeasons);
            }

            private static String firstNonEmptyPoster(List<Catalog.Title> list, String preferred) {
                for (Catalog.Title t : list) {
                    if (t.poster() != null && !t.poster().trim().isEmpty()) return t.poster();
                }
                return preferred != null ? preferred : "";
            }

            private static String firstNonEmptyRating(List<Catalog.Title> list) {
                for (Catalog.Title t : list) {
                    if (t.rating() != null && !t.rating().trim().isEmpty()) return t.rating();
                }
                return "";
            }

            private static String firstNonEmptySubtitle(List<Catalog.Title> list) {
                for (Catalog.Title t : list) {
                    if (t.subtitle() != null && !t.subtitle().trim().isEmpty()) return t.subtitle();
                }
                return "";
            }
        }

        private final Map<String, Group> groupsByKey = new LinkedHashMap<>();
        private final Map<Long, Group> groupsByAnchorId = new LinkedHashMap<>();

        void clear() {
            groupsByKey.clear();
            groupsByAnchorId.clear();
        }

        /** 短剧频道分页增量归并：返回本次新增卡片、原地更新的已有卡片以及吸收进已有系列的条数。 */
        MergeDelta addPage(List<Catalog.Title> pageTitles) {
            if (pageTitles == null || pageTitles.isEmpty()) {
                return new MergeDelta(Collections.emptyList(), Collections.emptyList(), 0);
            }
            List<Catalog.Title> newCards = new ArrayList<>();
            Map<Long, Group> newCardSet = new LinkedHashMap<>();
            Map<Long, Group> updatedGroups = new LinkedHashMap<>();
            int mergedIntoExisting = 0;

            for (Catalog.Title raw : pageTitles) {
                if (raw == null) continue;
                ParsedTitle parsed = parse(raw.name());
                String key = !parsed.seriesKey().isEmpty() ? parsed.seriesKey() : ("id:" + raw.id());
                Group existing = groupsByKey.get(key);
                if (existing == null) {
                    Group created = new Group(key, raw, parsed.displayBaseName());
                    groupsByKey.put(key, created);
                    groupsByAnchorId.put(created.anchorId, created);
                    newCardSet.put(created.anchorId, created);
                } else {
                    Catalog.Title beforeCard = existing.cardTitle;
                    String beforeBadge = existing.cornerBadge;
                    boolean changed = existing.addRaw(raw, parsed.displayBaseName());
                    if (changed && !newCardSet.containsKey(existing.anchorId)) {
                        mergedIntoExisting++;
                        if (!existing.cardTitle.equals(beforeCard) || !existing.cornerBadge.equals(beforeBadge)) {
                            updatedGroups.put(existing.anchorId, existing);
                        }
                    }
                }
            }

            for (Group g : newCardSet.values()) {
                newCards.add(g.cardTitle);
            }
            List<Catalog.Title> updatedCards = new ArrayList<>(updatedGroups.size());
            for (Group g : updatedGroups.values()) {
                updatedCards.add(g.cardTitle);
            }
            return new MergeDelta(newCards, updatedCards, mergedIntoExisting);
        }

        /** 搜索结果混合归并：仅对命中 isShortDrama 的短剧条目按系列合卡，电影/电视剧/动漫/综艺保持原序原样。 */
        List<Catalog.Title> groupMixedList(List<Catalog.Title> mixed, Predicate<Catalog.Title> isShortDrama) {
            clear();
            if (mixed == null || mixed.isEmpty()) return Collections.emptyList();
            List<Object> slots = new ArrayList<>(mixed.size());
            for (Catalog.Title raw : mixed) {
                if (raw == null) continue;
                if (isShortDrama == null || !isShortDrama.test(raw)) {
                    slots.add(raw);
                    continue;
                }
                ParsedTitle parsed = parse(raw.name());
                String key = !parsed.seriesKey().isEmpty() ? parsed.seriesKey() : ("id:" + raw.id());
                Group existing = groupsByKey.get(key);
                if (existing == null) {
                    Group created = new Group(key, raw, parsed.displayBaseName());
                    groupsByKey.put(key, created);
                    groupsByAnchorId.put(created.anchorId, created);
                    slots.add(created);
                } else {
                    existing.addRaw(raw, parsed.displayBaseName());
                }
            }
            List<Catalog.Title> out = new ArrayList<>(slots.size());
            for (Object slot : slots) {
                if (slot instanceof Group g) {
                    out.add(g.cardTitle);
                } else {
                    out.add((Catalog.Title) slot);
                }
            }
            return out;
        }

        List<Catalog.Title> cardTitles() {
            List<Catalog.Title> out = new ArrayList<>(groupsByKey.size());
            for (Group g : groupsByKey.values()) {
                out.add(g.cardTitle);
            }
            return out;
        }

        String cornerBadgeForCard(long cardAnchorId) {
            Group g = groupsByAnchorId.get(cardAnchorId);
            return g != null ? g.cornerBadge : "";
        }

        boolean isGroupedMultiSeason(long cardAnchorId) {
            Group g = groupsByAnchorId.get(cardAnchorId);
            return g != null && g.sortedSeasons.size() >= 2;
        }

        boolean isKnownCard(long cardAnchorId) {
            return groupsByAnchorId.containsKey(cardAnchorId);
        }

        List<Catalog.Title> seasonsForCard(long cardAnchorId) {
            Group g = groupsByAnchorId.get(cardAnchorId);
            if (g == null || g.sortedSeasons.isEmpty()) return Collections.emptyList();
            List<Catalog.Title> out = new ArrayList<>(g.sortedSeasons.size());
            for (SeasonEntry e : g.sortedSeasons) {
                out.add(e.title());
            }
            return out;
        }
    }
}
