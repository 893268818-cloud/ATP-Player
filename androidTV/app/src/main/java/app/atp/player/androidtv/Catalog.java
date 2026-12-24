package app.atp.player.androidtv;

import org.json.JSONTokener;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 安卓电视直接访问已有 ATP 片源，搜索表单与请求共用会话。 */
final class Catalog {
    static final URI BASE = URI.create("https://www.kkys20.com/");
    private static final URI POSTERS = URI.create("https://vres.jzxjlj.com/");
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android TV) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern TITLE = Pattern.compile("^/detail/(\\d+)\\.html$");
    private static final Pattern EPISODE = Pattern.compile("^/play/(\\d+)-(\\d+)-\\d+\\.html$");
    private static final Pattern SCORE = Pattern.compile("豆瓣\\s*[:：]\\s*(\\d{1,2}(?:\\.\\d+)?)\\s*分");
    private static final Pattern HIDDEN = Pattern.compile("\\bdisplay\\s*:\\s*none", Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA = Pattern.compile("\\bconst\\s+playSource\\s*=\\s*\\{\\s*src\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");
    private static final Pattern REGION = Pattern.compile("暂不支持.{0,24}(地区|区域)|仅支持中国大陆");
    private static final Pattern NUMBER = Pattern.compile("^(?:第\\s*|ep(?:isode)?\\s*)?([0-9]{1,4})(?:\\s*[集话話])?$");
    private static final Pattern TOKEN_INPUT_1 = Pattern.compile("name\\s*=\\s*[\"']t[\"'][^>]*value\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN_INPUT_2 = Pattern.compile("value\\s*=\\s*[\"']([^\"']+)[\"'][^>]*name\\s*=\\s*[\"']t[\"']", Pattern.CASE_INSENSITIVE);

    enum Channel {
        MOVIES(1, "电影", "近期热门电影"), SERIES(2, "电视剧", "近期热门剧集"),
        ANIMATION(3, "动漫", "热播动漫"), VARIETY(4, "综艺·纪录", "热播综艺纪录"),
        SHORTS(6, "短剧", "排行榜");

        final int id;
        final String label;
        final String shelf;
        Channel(int id, String label, String shelf) {
            this.id = id;
            this.label = label;
            this.shelf = shelf;
        }
    }

    enum Facet {
        REGION("国家/地区", "地区", 2), GENRE("类型", "类型", 1), YEAR("年份", "年份", 4);
        final String label;
        final String sourceLabel;
        final int field;
        Facet(String label, String sourceLabel, int field) {
            this.label = label;
            this.sourceLabel = sourceLabel;
            this.field = field;
        }
    }

    enum Order {
        POPULAR(3, "热度"), RATING(4, "评分"), LATEST(2, "最新"), COMBINED(1, "综合");
        final int value;
        final String label;
        Order(int value, String label) {
            this.value = value;
            this.label = label;
        }
    }

    record Title(long id, String name, String poster, String subtitle, String rating, String sourceRef) {
        private static final String[] EXCLUDED_DUBS = {
                "国语", "國語", "普通话", "普通話", "中文配音", "中配", "粤语", "粵語", "韩语", "韓語", "日语", "日語"
        };
        private static final String[] EXPLICIT_EN_MARKERS = {
                "英文版", "英语版", "英語版", "英配", "原声版", "原聲版", "纯英文", "純英文", "英语原声", "英文原声"
        };
        private static final Pattern EN_BOUNDARY = Pattern.compile(
                "(?i)(?:^|[\\s（(\\[【·\\-/:：])(?:英文|英语|英語|原声|原聲|english)(?:$|[\\s）)\\]】·\\-/:：])");
        private static final Pattern EN_STRIP = Pattern.compile(
                "(?i)(?:纯英文|英语原声|英文原声|英文版|英语版|原声版|英配|英文|英语|原声|english)");
        private static final Pattern SEASON_TOKEN = Pattern.compile(
                "(?i)第\\s*([0-9一二三四五六七八九十百两]+)\\s*季|(?:season\\s*|s)0*([0-9]{1,2})\\b");

        Title(long id, String name, String poster, String subtitle, String rating) {
            this(id, name, poster, subtitle, rating, "");
        }

        boolean isEnglish() {
            if (sourceRef != null && (sourceRef.startsWith("archive:") || sourceRef.startsWith("maccms:"))) {
                return true;
            }
            return isEnglishTitle(name);
        }

        /** 对齐 Apple TV CatalogTitle.isEnglishTitle：仅认定标题显式标注英文/英语/原声且非国语配音的条目。 */
        static boolean isEnglishTitle(String raw) {
            if (raw == null) return false;
            String folded = SearchResultSorter.normalizeText(raw);
            if (folded.isEmpty()) return false;
            for (String ex : EXCLUDED_DUBS) {
                if (folded.contains(ex)) return false;
            }
            for (String marker : EXPLICIT_EN_MARKERS) {
                if (folded.contains(marker)) return true;
            }
            if (folded.endsWith("英语") || folded.endsWith("英文") || folded.endsWith("原声")) {
                return true;
            }
            if (folded.contains("英语第") || folded.contains("英文第")) {
                return true;
            }
            return EN_BOUNDARY.matcher(folded).find();
        }

        String englishMergeKey() {
            return isEnglish() ? normalizedEnglishMergeKey(name) : null;
        }

        static String normalizedEnglishMergeKey(String raw) {
            if (raw == null) return "";
            String text = SearchResultSorter.normalizeText(raw);
            text = EN_STRIP.matcher(text).replaceAll("");
            Matcher m = SEASON_TOKEN.matcher(text);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String token = m.group(1) != null ? m.group(1) : m.group(2);
                Integer num = SearchResultSorter.parseNumberToken(token);
                if (num != null && num > 0) {
                    m.appendReplacement(sb, "s" + num);
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                }
            }
            m.appendTail(sb);
            String compact = sb.toString().replaceAll("[^\\p{L}\\p{N}]", "");
            return compact.isEmpty() ? "" : compact + "|en";
        }
    }
    record Page(List<Title> titles, Map<Facet, Map<String, String>> facets, boolean hasNext) {}
    record Episode(URI address, String name) {
        String identity() {
            String label = Normalizer.normalize(name, Normalizer.Form.NFKC)
                    .toLowerCase(Locale.ROOT).trim().replaceAll("[\\s\\p{Z}]+", " ");
            Matcher number = NUMBER.matcher(label);
            if (number.matches() && Integer.parseInt(number.group(1)) > 0) {
                return "#" + Integer.parseInt(number.group(1));
            }
            return label;
        }
    }
    record Line(String name, List<Episode> episodes) {}
    record Candidate(String line, Episode episode) {}
    record Stream(String line, URI uri, boolean hls) {}
    record HomeShelf(Channel channel, String title, List<Title> titles) {}

    record Detail(String description, String tags, List<Line> lines) {
        /** 同名集精确匹配；单集电影在自动选线时允许跨线路兜底其它单集版本（如 1080P -> HD中字/正片）。 */
        List<Candidate> candidates(Episode episode, int manual) {
            List<Candidate> exact = new ArrayList<>();
            List<Candidate> singleFallbacks = new ArrayList<>();
            Set<URI> seen = new LinkedHashSet<>();
            boolean sourceIsSingle = false;
            for (Line l : lines) {
                if (l.episodes().size() == 1 && l.episodes().get(0).address().equals(episode.address())) {
                    sourceIsSingle = true;
                    break;
                }
            }
            for (int index = 0; index < lines.size(); index++) {
                if (manual >= 0 && manual != index) {
                    continue;
                }
                Line line = lines.get(index);
                Episode match = inLine(episode, line);
                if (match != null && seen.add(match.address())) {
                    exact.add(new Candidate(line.name(), match));
                } else if (manual < 0 && sourceIsSingle && line.episodes().size() == 1) {
                    Episode only = line.episodes().get(0);
                    if (seen.add(only.address())) {
                        singleFallbacks.add(new Candidate(line.name(), only));
                    }
                }
            }
            exact.addAll(singleFallbacks);
            return exact;
        }

        private static Episode inLine(Episode target, Line line) {
            Episode result = null;
            int count = 0;
            for (Episode episode : line.episodes()) {
                if (episode.address().equals(target.address())) {
                    return episode;
                }
                if (episode.identity().equals(target.identity())) {
                    result = episode;
                    count++;
                }
            }
            return count == 1 ? result : null;
        }
    }

    /** 使用标准 HttpsURLConnection + 会话 Cookie 表，避免某些电视 ROM 的 bootclasspath 旧版 Jsoup 缺失 newSession()。 */
    private final Map<String, String> cookies = new ConcurrentHashMap<>();
    private record Shelf(long expires, Map<Channel, List<Title>> titles) {}
    private record SearchCacheEntry(long expires, List<Title> titles) {}
    private record SearchPageResult(List<Title> titles, URI nextPage) {}
    private Shelf home;
    private Shelf shorts;
    private volatile String cachedSearchToken = "";
    private volatile long searchTokenExpiresAt = 0L;
    private final Map<String, SearchCacheEntry> recentSearches = new ConcurrentHashMap<>();

    private static List<String> eachText(Elements els) {
        List<String> list = new ArrayList<>(els.size());
        for (Element el : els) {
            if (el.hasText()) list.add(el.text());
        }
        return list;
    }

    /** 浏览页以来源网站的排序执行分页，第一批补上与 Mac 相同的首页热播组。 */
    Page browse(Channel channel, Map<Facet, String> filters, Order order, int page) throws IOException {
        String path = "/show/" + channel.id + "-" + facetValue(filters, Facet.GENRE) + "-"
                + facetValue(filters, Facet.REGION) + "--" + facetValue(filters, Facet.YEAR)
                + "-" + order.value + "-" + page + ".html";
        Document doc = document(BASE.resolve(path), 8500);
        if (doc.select(".module-box-inner").first() == null || doc.select(".filter-row").first() == null) {
            throw unexpected();
        }
        Map<Long, Title> unique = new LinkedHashMap<>();
        if (page == 1 && filters.isEmpty() && order == Order.POPULAR) {
            for (Title title : hotShelf(channel)) {
                unique.put(title.id(), title);
            }
        }
        for (Title title : cards(doc.select(".module-box-inner a.v-item"), "v-item-title", "v-item-bottom")) {
            unique.putIfAbsent(title.id(), title);
        }
        Map<Facet, Map<String, String>> facets = new EnumMap<>(Facet.class);
        for (Element row : doc.select(".filter-row")) {
            String label = row.select(".filter-row-side").text().replace("：", "").replace(":", "").trim();
            for (Facet facet : Facet.values()) {
                if (facet.sourceLabel.equals(label)) {
                    Map<String, String> options = new LinkedHashMap<>();
                    options.put("", "全部");
                    for (Element link : row.select("a.filter-item")) {
                        String[] parts = pathParts(link.attr("href"), channel);
                        if (parts != null && !parts[facet.field].isEmpty() && !link.text().isEmpty()) {
                            options.putIfAbsent(decode(parts[facet.field]), link.text());
                        }
                    }
                    if (options.size() > 1) {
                        facets.put(facet, options);
                    }
                }
            }
        }
        boolean next = false;
        for (Element link : doc.select("a.page-item-next")) {
            String[] parts = pathParts(link.attr("href"), channel);
            next |= parts != null && parts[6].equals(Integer.toString(page + 1));
        }
        return new Page(new ArrayList<>(unique.values()), facets, next);
    }

    /** 供「首页」一次性复用首页热播缓存，输出电影/电视剧/动漫/综艺纪录四个货架（对齐 tvOS homeShelves）。 */
    List<HomeShelf> homeShelves() {
        List<HomeShelf> result = new ArrayList<>();
        Channel[] order = {Channel.MOVIES, Channel.SERIES, Channel.ANIMATION, Channel.VARIETY};
        for (Channel ch : order) {
            List<Title> items = hotShelf(ch);
            if (!items.isEmpty()) {
                result.add(new HomeShelf(ch, ch.shelf, items));
            }
        }
        return result;
    }

    private synchronized List<Title> hotShelf(Channel channel) {
        long now = System.currentTimeMillis();
        boolean shortChannel = channel == Channel.SHORTS;
        Shelf cached = shortChannel ? shorts : home;
        if (cached != null && cached.expires() > now) {
            return cached.titles().getOrDefault(channel, Collections.emptyList());
        }
        Map<Channel, List<Title>> shelves = new EnumMap<>(Channel.class);
        try {
            Document doc = document(shortChannel ? BASE.resolve("channel/6.html") : BASE, 4500);
            if (!shortChannel) {
                captureSearchToken(doc);
            }
            for (Element section : doc.select(".section-box")) {
                String headline = section.select(".section-header-title").text();
                for (Channel kind : Channel.values()) {
                    if ((kind == Channel.SHORTS) == shortChannel && kind.shelf.equals(headline)) {
                        List<Title> titles = cards(section.select("a.v-item"), "v-item-title", "v-item-bottom");
                        if (!titles.isEmpty()) {
                            shelves.putIfAbsent(kind, titles);
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // 热播请求失败时，仍展示已经读取的片库目录。
        }
        if (shelves.isEmpty() && cached != null) {
            shelves = cached.titles();
        }
        Shelf refreshed = new Shelf(now + (shelves.isEmpty() ? 30_000 : 300_000), shelves);
        if (shortChannel) {
            shorts = refreshed;
        } else {
            home = refreshed;
        }
        return shelves.getOrDefault(channel, Collections.emptyList());
    }

    private void captureSearchToken(Document doc) {
        if (doc == null) return;
        Element token = doc.select("input[name=t][type=hidden]").first();
        if (token != null && !token.val().isEmpty()) {
            cachedSearchToken = token.val();
            searchTokenExpiresAt = System.currentTimeMillis() + 900_000L; // 15 分钟复用，免去每次搜片重拉首页
        }
    }

    private void captureSearchTokenFromHtml(String html) {
        if (html == null || html.isEmpty()) return;
        Matcher m = TOKEN_INPUT_1.matcher(html);
        if (!m.find()) m = TOKEN_INPUT_2.matcher(html);
        if (m.find() && !m.group(1).isEmpty()) {
            cachedSearchToken = m.group(1);
            searchTokenExpiresAt = System.currentTimeMillis() + 900_000L;
        }
    }

    private String ensureSearchToken(boolean forceRefresh) throws IOException {
        long now = System.currentTimeMillis();
        if (!forceRefresh && !cachedSearchToken.isEmpty() && searchTokenExpiresAt > now) {
            return cachedSearchToken;
        }
        synchronized (this) {
            now = System.currentTimeMillis();
            if (!forceRefresh && !cachedSearchToken.isEmpty() && searchTokenExpiresAt > now) {
                return cachedSearchToken;
            }
            // 直接对原始 HTML 字符串做正则提取令牌，免去在低算力电视 CPU 上对 230KB 首页做全量 Jsoup DOM 解析
            String html = fetchHtml(BASE, 6000);
            captureSearchTokenFromHtml(html);
            if (cachedSearchToken.isEmpty()) {
                throw unexpected();
            }
            return cachedSearchToken;
        }
    }

    /** 兼容旧调用：默认最多查 3 页并复用 4 分钟缓存。 */
    List<Title> search(String query, String fallback) throws IOException {
        return searchProgressive(query, fallback, 3, null, null);
    }

    /**
     * 并发多页流式搜索（对齐并超越 Apple TV 响应速度）：
     * - 复用已缓存的搜索令牌（省去每次重拉 230KB 首页的 2~3 秒）；
     * - 4 分钟内相同查询 0ms 命中缓存；
     * - 当 maxPages >= 2 时并行拉取第 1 页与第 2 页：第 1 页一到即回调 onProgress，第 2 页几乎同时落地即再次回调 onProgress（覆盖全部第 1~11 季！），第 3 页按需续拉。
     */
    List<Title> searchProgressive(String query, String fallback, int maxPages,
                                  java.util.concurrent.ExecutorService pool,
                                  java.util.function.Consumer<List<Title>> onProgress) throws IOException {
        int pageLimit = Math.max(1, Math.min(3, maxPages));
        String cacheKey = query + "|p" + pageLimit;
        long now = System.currentTimeMillis();
        SearchCacheEntry cached = recentSearches.get(cacheKey);
        if (cached != null && cached.expires() > now) {
            if (onProgress != null) onProgress.accept(cached.titles());
            return new ArrayList<>(cached.titles());
        }

        List<Title> primary;
        IOException primaryFailure = null;
        try {
            primary = fetchSearchPages(query, pageLimit, pool, onProgress);
        } catch (IOException failure) {
            primary = new ArrayList<>();
            primaryFailure = failure;
        }

        String suffix = supplementalQuery(query, fallback);
        if (suffix != null && !suffix.equals(query)
                && primary.stream().noneMatch(t -> SearchResultSorter.namesMatch(t.name(), query))) {
            try {
                List<Title> extra = fetchSearchPages(suffix, 1, null, null);
                List<Title> filtered = new ArrayList<>();
                Set<Long> seen = new LinkedHashSet<>();
                for (Title t : extra) {
                    if (SearchResultSorter.namesMatch(t.name(), query) && seen.add(t.id())) {
                        filtered.add(t);
                    }
                }
                for (Title t : primary) {
                    if (seen.add(t.id())) filtered.add(t);
                }
                primary = filtered;
            } catch (IOException extraFail) {
                if (primaryFailure != null) throw primaryFailure;
            }
        } else if (primaryFailure != null) {
            throw primaryFailure;
        }

        if (recentSearches.size() >= 48) recentSearches.clear();
        recentSearches.put(cacheKey, new SearchCacheEntry(System.currentTimeMillis() + 240_000L, primary));
        return new ArrayList<>(primary);
    }

    private List<Title> fetchSearchPages(String query, int pageLimit,
                                         java.util.concurrent.ExecutorService pool,
                                         java.util.function.Consumer<List<Title>> onProgress) throws IOException {
        boolean usedCachedToken = !cachedSearchToken.isEmpty() && searchTokenExpiresAt > System.currentTimeMillis();
        String token = ensureSearchToken(false);
        String encQuery = encode(query);
        String encToken = encode(token);
        URI url1 = BASE.resolve("/search?k=" + encQuery + "&t=" + encToken);

        // 若允许查 >= 2 页且有线程池，立刻并行预拉第 2 页，把多页耗时从串行 2.5~4s 压到单次 RTT（~1s）
        java.util.concurrent.Future<SearchPageResult> page2Future = null;
        if (pageLimit >= 2 && pool != null) {
            URI url2 = BASE.resolve("/search?k=" + encQuery + "&page=2&t=" + encToken);
            page2Future = pool.submit(() -> {
                try {
                    return fetchOneSearchPage(url2);
                } catch (Exception ignored) {
                    return null;
                }
            });
        }

        SearchPageResult page1;
        try {
            page1 = fetchOneSearchPage(url1);
        } catch (IOException firstErr) {
            if (page2Future != null) page2Future.cancel(true);
            if (!usedCachedToken) throw firstErr;
            // 缓存令牌失效时自动刷新一次重试
            token = ensureSearchToken(true);
            encToken = encode(token);
            page1 = fetchOneSearchPage(BASE.resolve("/search?k=" + encQuery + "&t=" + encToken));
            page2Future = null;
        }

        List<Title> collected = new ArrayList<>(page1.titles());
        Set<Long> seen = new LinkedHashSet<>();
        for (Title t : collected) seen.add(t.id());

        if (onProgress != null && !collected.isEmpty()) {
            onProgress.accept(new ArrayList<>(collected));
        }

        URI nextUrl = collected.isEmpty() ? null : page1.nextPage();
        if (nextUrl == null) {
            if (page2Future != null) page2Future.cancel(true);
            return collected;
        }

        int pageNum = 1;
        while (nextUrl != null && pageNum < pageLimit) {
            pageNum++;
            SearchPageResult parsed = null;
            if (pageNum == 2 && page2Future != null) {
                try {
                    parsed = page2Future.get(4500, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    page2Future.cancel(true);
                }
                page2Future = null;
            }
            if (parsed == null) {
                try {
                    parsed = fetchOneSearchPage(nextUrl);
                } catch (IOException ignored) {
                    break;
                }
            }
            List<Title> fresh = new ArrayList<>();
            for (Title t : parsed.titles()) {
                if (seen.add(t.id())) fresh.add(t);
            }
            collected.addAll(fresh);
            if (onProgress != null && !fresh.isEmpty()) {
                onProgress.accept(new ArrayList<>(collected));
            }
            if (pageNum >= 2 && fresh.stream().noneMatch(t -> SearchResultSorter.namesMatch(t.name(), query))) {
                break;
            }
            nextUrl = fresh.isEmpty() ? null : parsed.nextPage();
        }
        return collected;
    }

    private SearchPageResult fetchOneSearchPage(URI url) throws IOException {
        Document doc = document(url, 6500);
        List<Title> titles = cards(doc.select("a.search-result-item"), "title", "tags");
        URI nextPage = null;
        Element nextEl = doc.select("a.page-item-next").first();
        if (nextEl != null) {
            URI candidate = source(nextEl.attr("href"));
            if (candidate != null && "/search".equals(candidate.getPath())) {
                nextPage = candidate;
            }
        }
        return new SearchPageResult(titles, nextPage);
    }

    private static String supplementalQuery(String query, String fallback) {
        if (fallback != null && !fallback.isEmpty() && !fallback.equals(query)) {
            return fallback;
        }
        if (query != null && query.length() >= 3 && query.matches("^[\\u4E00-\\u9FFF\\u3400-\\u4DBF]+$")) {
            return query.substring(query.length() - 2);
        }
        return null;
    }

    /**
     * 合并主片源与补充英文片源（1:1 对齐 Apple TV KekeCatalog.mergeCatalogTitles）：
     * - 同季英文版按 `englishMergeKey` 跨源去重，不展示重复卡片；
     * - Archive 与无海报/坏图床的补充条目自动复用同季（或主系列）竖版海报，彻底杜绝缺封面。
     */
    static List<Title> mergeCatalogTitles(List<Title> primary, List<Title> supplemental, boolean preferEnglish) {
        List<Title> merged = new ArrayList<>();
        Set<Long> seenIds = new LinkedHashSet<>();
        Map<String, Integer> englishIndexByKey = new LinkedHashMap<>();
        Map<String, String> seasonPosters = new LinkedHashMap<>();
        String seriesFallbackPoster = "";

        if (primary != null) {
            for (Title item : primary) {
                if (item == null || !seenIds.add(item.id())) continue;
                if (item.poster() != null && !item.poster().isEmpty()) {
                    if (seriesFallbackPoster.isEmpty()) seriesFallbackPoster = item.poster();
                    String baseKey = Title.normalizedEnglishMergeKey(item.name());
                    if (!baseKey.isEmpty() && !seasonPosters.containsKey(baseKey)) {
                        seasonPosters.put(baseKey, item.poster());
                    }
                }
                String mergeKey = item.englishMergeKey();
                if (mergeKey != null && englishIndexByKey.containsKey(mergeKey)) {
                    int idx = englishIndexByKey.get(mergeKey);
                    merged.set(idx, mergeTitlePair(merged.get(idx), item));
                } else {
                    int idx = merged.size();
                    merged.add(item);
                    if (mergeKey != null) englishIndexByKey.put(mergeKey, idx);
                }
            }
        }

        if (supplemental != null) {
            for (Title rawExtra : supplemental) {
                if (rawExtra == null) continue;
                Title extra = rawExtra;
                String mergeKey = extra.englishMergeKey();
                boolean isArchive = extra.sourceRef() != null && extra.sourceRef().startsWith("archive:");
                boolean needsPoster = extra.poster() == null || extra.poster().isEmpty();
                if ((isArchive || needsPoster) && mergeKey != null) {
                    String verticalPoster = seasonPosters.get(mergeKey);
                    if ((verticalPoster == null || verticalPoster.isEmpty()) && (needsPoster || isArchive)) {
                        verticalPoster = seriesFallbackPoster;
                    }
                    if (verticalPoster != null && !verticalPoster.isEmpty()) {
                        extra = new Title(extra.id(), extra.name(), verticalPoster,
                                extra.subtitle(), extra.rating(), extra.sourceRef());
                    }
                }
                if (mergeKey != null && englishIndexByKey.containsKey(mergeKey)) {
                    int idx = englishIndexByKey.get(mergeKey);
                    merged.set(idx, mergeTitlePair(merged.get(idx), extra));
                } else if (seenIds.add(extra.id())) {
                    int idx = merged.size();
                    merged.add(extra);
                    if (mergeKey != null) englishIndexByKey.put(mergeKey, idx);
                }
            }
        }
        return merged;
    }

    private static Title mergeTitlePair(Title base, Title extra) {
        String poster = (base.poster() != null && !base.poster().isEmpty()) ? base.poster() : extra.poster();
        String sub = (base.subtitle() != null && !base.subtitle().isEmpty()) ? base.subtitle() : extra.subtitle();
        String rating = (base.rating() != null && !base.rating().isEmpty()) ? base.rating() : extra.rating();
        return new Title(base.id(), base.name(), poster != null ? poster : "", sub != null ? sub : "",
                rating != null ? rating : "", base.sourceRef());
    }

    /** 从已选影视详情读取真实线路及完整集名。 */
    Detail detail(Title title) throws IOException {
        return parseDetail(document(BASE.resolve("/detail/" + title.id() + ".html"), 8500), title.id());
    }

    static Detail parseDetail(Document doc, long titleID) throws IOException {
        List<List<Element>> panels = new ArrayList<>();
        List<String> names = eachText(doc.select("a.source-item"));
        for (Element panel : doc.select(".episode-list")) {
            panels.add(panel.select("a.episode-item"));
        }
        if (panels.isEmpty()) {
            Map<String, List<Element>> grouped = new LinkedHashMap<>();
            for (Element link : doc.select("a.episode-item")) {
                URI address = source(link.attr("href"));
                if (address != null) {
                    Matcher parsed = EPISODE.matcher(address.getPath());
                    if (parsed.matches()) {
                        grouped.computeIfAbsent(parsed.group(2), key -> new ArrayList<>()).add(link);
                    }
                }
            }
            panels.addAll(grouped.values());
        }
        List<Line> lines = new ArrayList<>();
        for (int index = 0; index < panels.size(); index++) {
            Map<URI, Episode> episodes = new LinkedHashMap<>();
            for (Element link : panels.get(index)) {
                URI address = source(link.attr("href"));
                if (address != null && !link.text().isEmpty()) {
                    Matcher parsed = EPISODE.matcher(address.getPath());
                    if (parsed.matches() && parsed.group(1).equals(Long.toString(titleID))) {
                        episodes.putIfAbsent(address, new Episode(address, link.text()));
                    }
                }
            }
            if (!episodes.isEmpty()) {
                String name = names.size() == panels.size()
                        ? doc.select("a.source-item").get(index).select(".source-item-label").text() : "";
                lines.add(new Line(name.isEmpty() ? "线路 " + (index + 1) : name, new ArrayList<>(episodes.values())));
            }
        }
        String description = doc.select(".detail-desc").text();
        String tags = String.join("  ·  ", eachText(doc.select("a.detail-tags-item")));
        if (lines.isEmpty() && description.isEmpty() && tags.isEmpty()) {
            throw unexpected();
        }
        return new Detail(description, tags, lines);
    }

    /** 仅使用页面公布的 HTTPS 地址，小范围读取媒体头验证内容。 */
    Stream probe(Candidate candidate) throws IOException {
        Document doc = document(candidate.episode().address(), 5000);
        if (REGION.matcher(doc.body().text()).find()) {
            throw new IOException("片源提示当前地区无法播放这条线路。");
        }
        Matcher raw = MEDIA.matcher(doc.outerHtml());
        URI uri;
        try {
            if (!raw.find()) {
                throw new IllegalArgumentException();
            }
            uri = secure(BASE, (String) new JSONTokener(raw.group(1)).nextValue());
            if (uri == null) {
                throw new IllegalArgumentException();
            }
        } catch (Exception badAddress) {
            throw new IOException("片源没有提供电视可直接播放的地址。");
        }
        return checkMedia(candidate.line(), uri, true);
    }

    private static Stream checkMedia(String line, URI uri, boolean range) throws IOException {
        HttpsURLConnection request = (HttpsURLConnection) uri.toURL().openConnection();
        request.setConnectTimeout(4200);
        request.setReadTimeout(4200);
        request.setRequestProperty("User-Agent", USER_AGENT);
        request.setRequestProperty("Referer", BASE.toString());
        if (range) {
            request.setRequestProperty("Range", "bytes=0-4095");
        }
        try {
            int status = request.getResponseCode();
            if (range && (status == 403 || status == 416)) {
                request.disconnect();
                return checkMedia(line, uri, false);
            }
            if (status != 200 && status != 206) {
                throw new IOException("媒体暂时无法访问。");
            }
            String contentType = request.getContentType();
            try (InputStream body = request.getInputStream()) {
                byte[] buffer = new byte[512];
                int count = body.read(buffer);
                String head = count < 0 ? "" : new String(buffer, 0, count, StandardCharsets.UTF_8).trim();
                if (count <= 0 || head.startsWith("<")) {
                    throw new IOException("线路未返回视频内容。");
                }
                boolean hls = head.startsWith("#EXTM3U") || looksLikeHls(uri)
                        || (contentType != null && contentType.contains("mpegurl"));
                return new Stream(line, uri, hls);
            }
        } finally {
            request.disconnect();
        }
    }

    private static boolean looksLikeHls(URI uri) {
        return uri.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8");
    }

    private Document document(URI address, int timeout) throws IOException {
        return Jsoup.parse(fetchHtml(address, timeout), address.toString());
    }

    private String fetchHtml(URI address, int timeout) throws IOException {
        if (source(address.toString()) == null) {
            throw unexpected();
        }
        for (int hops = 0; hops < 4; hops++) {
            HttpsURLConnection conn = (HttpsURLConnection) address.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (!cookies.isEmpty()) {
                StringBuilder cb = new StringBuilder();
                for (Map.Entry<String, String> c : cookies.entrySet()) {
                    if (cb.length() > 0) cb.append("; ");
                    cb.append(c.getKey()).append('=').append(c.getValue());
                }
                conn.setRequestProperty("Cookie", cb.toString());
            }
            try {
                int code = conn.getResponseCode();
                List<String> setCookies = conn.getHeaderFields().get("Set-Cookie");
                if (setCookies == null) setCookies = conn.getHeaderFields().get("set-cookie");
                if (setCookies != null) {
                    for (String sc : setCookies) {
                        int semi = sc.indexOf(';');
                        String pair = semi >= 0 ? sc.substring(0, semi) : sc;
                        int eq = pair.indexOf('=');
                        if (eq > 0) {
                            cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                        }
                    }
                }
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    URI target = loc != null ? secure(address, loc) : null;
                    address = target == null ? null : source(target.toString());
                    if (address == null) throw unexpected();
                    continue;
                }
                if (code == 429) {
                    throw new IOException("片源请求过多，请稍后再试。");
                }
                if (code != 200) {
                    throw new IOException("片源暂时无法访问（HTTP " + code + "）。");
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) >= 0) {
                        buf.write(chunk, 0, n);
                        if (buf.size() > 3_000_000) throw unexpected();
                    }
                }
                return buf.toString(StandardCharsets.UTF_8.name());
            } finally {
                conn.disconnect();
            }
        }
        throw unexpected();
    }

    private static List<Title> cards(Iterable<Element> nodes, String nameClass, String descriptionClass) {
        Map<Long, Title> unique = new LinkedHashMap<>();
        for (Element node : nodes) {
            URI address = source(node.attr("href"));
            String name = visible(node, nameClass);
            if (address == null || name.isEmpty()) {
                continue;
            }
            Matcher title = TITLE.matcher(address.getPath());
            if (!title.matches() || title.group(1).length() > 15) {
                continue;
            }
            String poster = "";
            for (Element image : node.select("img")) {
                URI url = poster(image.attr("data-original"));
                if (url == null) {
                    url = poster(image.attr("src"));
                }
                if (url != null) {
                    poster = url.toString();
                    break;
                }
            }
            Matcher score = SCORE.matcher(node.select(".v-item-top-left").text());
            String rating = "";
            if (score.find()) {
                double value = Double.parseDouble(score.group(1));
                if (value > 0 && value <= 10) {
                    rating = score.group(1);
                }
            }
            long id = Long.parseLong(title.group(1));
            unique.putIfAbsent(id, new Title(id, name, poster, visible(node, descriptionClass), rating));
        }
        return new ArrayList<>(unique.values());
    }

    private static String visible(Element in, String className) {
        for (Element child : in.getElementsByClass(className)) {
            if (!child.hasAttr("hidden") && !HIDDEN.matcher(child.attr("style")).find() && !child.text().isEmpty()) {
                return child.text();
            }
        }
        return "";
    }

    private static URI poster(String value) {
        return value.contains("logo_placeholder") ? null : secure(value.startsWith("/vod1/") ? POSTERS : BASE, value);
    }

    private static URI source(String raw) {
        URI address = secure(BASE, raw);
        return address != null && BASE.getHost().equalsIgnoreCase(address.getHost())
                && (address.getPort() == -1 || address.getPort() == 443) ? address : null;
    }

    private static URI secure(URI base, String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            URI address = base.resolve(raw.trim());
            return "https".equalsIgnoreCase(address.getScheme()) && address.getHost() != null
                    && address.getUserInfo() == null ? address : null;
        } catch (IllegalArgumentException failure) {
            return null;
        }
    }

    private static String[] pathParts(String raw, Channel channel) {
        URI address = source(raw);
        if (address == null) {
            return null;
        }
        String prefix = "/show/" + channel.id + "-";
        String path = address.getRawPath();
        if (!path.startsWith(prefix) || !path.endsWith(".html")) {
            return null;
        }
        String[] values = path.substring(6, path.length() - 5).split("-", -1);
        return values.length == 7 ? values : null;
    }

    private static String facetValue(Map<Facet, String> filters, Facet facet) {
        return encode(filters.getOrDefault(facet, "")).replace("-", "%2D");
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static IOException unexpected() {
        return new IOException("片源返回了无法读取的页面。");
    }
}
