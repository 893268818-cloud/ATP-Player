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
    private static final URI POSTERS = URI.create("https://vres.crw279.com/");
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android TV) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern TITLE = Pattern.compile("^/detail/(\\d+)\\.html$");
    private static final Pattern SHOW_CHANNEL = Pattern.compile("^/show/(\\d+)-");
    private static final Pattern EPISODE = Pattern.compile("^/play/(\\d+)-(\\d+)-\\d+\\.html$");
    private static final Pattern SCORE = Pattern.compile("豆瓣\\s*[:：]\\s*(\\d{1,2}(?:\\.\\d+)?)\\s*分");
    private static final Pattern HIDDEN = Pattern.compile("\\bdisplay\\s*:\\s*none", Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA = Pattern.compile("\\bconst\\s+playSource\\s*=\\s*\\{\\s*src\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");
    private static final Pattern REGION = Pattern.compile("暂不支持.{0,24}(地区|区域)|仅支持中国大陆");
    private static final Pattern APP_ONLY_GATE = Pattern.compile(
            "请下载安装.{0,12}(?:手机)?APP|下载.{0,8}APP观看|仅限.{0,8}APP", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("^(?:第\\s*|ep(?:isode)?\\s*)?([0-9]{1,4})(?:\\s*[集话話])?$");

    static final class AppOnlyGateException extends IOException {
        AppOnlyGateException(String message) {
            super(message);
        }
    }

    static boolean isAppOnlyGateText(String text) {
        return text != null && !text.isEmpty() && APP_ONLY_GATE.matcher(text).find();
    }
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

    record Detail(String description, String tags, List<Line> lines, int channelId) {
        Detail(String description, String tags, List<Line> lines) {
            this(description, tags, lines, 0);
        }

        boolean isShortDrama() {
            return channelId == Channel.SHORTS.id;
        }
        /**
         * 跨线路解析播放候选列表：
         * - 剧集/综艺（含数字或日期分集）严格同名集精确匹配，绝不串集；
         * - 电影/单集特辑在自动选线时允许跨线路兜底其他非分集版本（不仅限于单集线路，也涵盖「英语/国语」「HD中字/HD国语」等双版本线路，
         *   并按目标语言/版本倾向优先排序，杜绝首条 4K 线路失效时放着其余几十条高清线路不切而直接播不了）。
         */
        List<Candidate> candidates(Episode episode, int manual) {
            List<Candidate> exact = new ArrayList<>();
            List<Candidate> samePrefFallbacks = new ArrayList<>();
            List<Candidate> otherFallbacks = new ArrayList<>();
            Set<URI> seen = new LinkedHashSet<>();

            boolean isSeriesDetail = OnlineMetadataEnricher.hasSeriesEpisodes(this);
            boolean targetIsNumberedOrDate = OnlineMetadataEnricher.extractEpisodeNumber(episode.name()) > 0
                    || isDateEpisodeLabel(episode.name());
            boolean allowMovieCrossFallback = manual < 0 && !isSeriesDetail && !targetIsNumberedOrDate;
            int targetLangPref = movieTrackLangPreference(episode.name());

            for (int index = 0; index < lines.size(); index++) {
                if (manual >= 0 && manual != index) {
                    continue;
                }
                Line line = lines.get(index);
                Episode match = inLine(episode, line);
                if (match != null && seen.add(match.address())) {
                    exact.add(new Candidate(line.name(), match));
                } else if (allowMovieCrossFallback && isMovieVersionLine(line)) {
                    Episode bestInLine = pickBestMovieFallback(line, targetLangPref);
                    if (bestInLine != null && seen.add(bestInLine.address())) {
                        int candPref = movieTrackLangPreference(bestInLine.name());
                        if (targetLangPref == 0 || candPref == 0 || candPref == targetLangPref) {
                            samePrefFallbacks.add(new Candidate(line.name(), bestInLine));
                        } else {
                            otherFallbacks.add(new Candidate(line.name(), bestInLine));
                        }
                    }
                }
            }
            exact.addAll(samePrefFallbacks);
            exact.addAll(otherFallbacks);
            return exact;
        }

        private static boolean isDateEpisodeLabel(String name) {
            return name != null && name.matches(".*(?:19|20)\\d{6}.*");
        }

        private static boolean isMovieVersionLine(Line line) {
            if (line == null || line.episodes().isEmpty() || line.episodes().size() > 4) return false;
            for (Episode ep : line.episodes()) {
                if (OnlineMetadataEnricher.extractEpisodeNumber(ep.name()) > 0 || isDateEpisodeLabel(ep.name())) {
                    return false;
                }
            }
            return true;
        }

        /** 1=外语/原声/中字倾向，2=国语/粤语配音倾向，0=通用正片/清晰度标识。 */
        private static int movieTrackLangPreference(String label) {
            if (label == null || label.isEmpty()) return 0;
            String s = label.toLowerCase(Locale.ROOT);
            if (s.contains("国语") || s.contains("國語") || s.contains("普通话") || s.contains("中配") || s.contains("粤语")) {
                return 2;
            }
            if (s.contains("英语") || s.contains("英文") || s.contains("原声") || s.contains("中字")
                    || s.contains("日语") || s.contains("韩语") || s.contains("english")) {
                return 1;
            }
            return 0;
        }

        private static Episode pickBestMovieFallback(Line line, int targetLangPref) {
            if (line.episodes().size() == 1) return line.episodes().get(0);
            Episode neutral = null;
            for (Episode ep : line.episodes()) {
                int pref = movieTrackLangPreference(ep.name());
                if (targetLangPref != 0 && pref == targetLangPref) return ep;
                if (neutral == null && pref == 0) neutral = ep;
            }
            return neutral != null ? neutral : line.episodes().get(0);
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
    private record BrowseCacheEntry(long expires, Page page) {}
    private record SearchCacheEntry(long expires, List<Title> titles) {}
    private record DetailCacheEntry(long expires, Detail detail) {}
    private record SearchPageResult(List<Title> titles, URI nextPage) {}
    private Shelf home;
    private Shelf shorts;
    private final Map<Long, DetailCacheEntry> detailCache = new ConcurrentHashMap<>();
    private volatile String cachedSearchToken = "";
    private volatile long searchTokenExpiresAt = 0L;
    private final Map<String, BrowseCacheEntry> browseCache = new ConcurrentHashMap<>();
    private final Map<String, java.util.concurrent.FutureTask<Page>> inFlightBrowse = new ConcurrentHashMap<>();
    private final Map<String, SearchCacheEntry> recentSearches = new ConcurrentHashMap<>();
    private final Set<Long> knownShortDramaIds = ConcurrentHashMap.newKeySet();

    void markShortDrama(long titleId) {
        if (titleId > 0) knownShortDramaIds.add(titleId);
    }

    boolean isShortDrama(long titleId) {
        return titleId > 0 && knownShortDramaIds.contains(titleId);
    }

    /** 检索同系列短剧的其余季（复用搜索缓存、流式首屏回调并严格仅保留片源标注为「短剧」的条目，绝不混入同名动漫/电视剧）。 */
    List<Title> searchShortDramaSiblings(String seriesBaseName) throws IOException {
        return searchShortDramaSiblings(seriesBaseName, null, null);
    }

    List<Title> searchShortDramaSiblings(String seriesBaseName,
                                         java.util.concurrent.ExecutorService pool,
                                         java.util.function.Consumer<List<Title>> onProgress) throws IOException {
        if (seriesBaseName == null || seriesBaseName.trim().length() < 2) {
            return Collections.emptyList();
        }
        java.util.function.Consumer<List<Title>> filteredProgress = onProgress == null ? null : partial -> {
            List<Title> filtered = filterKnownShortDramas(partial);
            if (!filtered.isEmpty()) {
                onProgress.accept(filtered);
            }
        };
        List<Title> raw = searchProgressive(seriesBaseName.trim(), "", 2, pool, filteredProgress);
        return filterKnownShortDramas(raw);
    }

    private List<Title> filterKnownShortDramas(List<Title> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<Title> shortsOnly = new ArrayList<>();
        for (Title t : raw) {
            if (t != null && isShortDrama(t.id())) {
                shortsOnly.add(t);
            }
        }
        return shortsOnly;
    }

    private static List<String> eachText(Elements els) {
        List<String> list = new ArrayList<>(els.size());
        for (Element el : els) {
            if (el.hasText()) list.add(el.text());
        }
        return list;
    }

    static String browseCacheKey(Channel channel, Map<Facet, String> filters, Order order, int page) {
        return channel.id + "|" + facetValue(filters, Facet.GENRE) + "|"
                + facetValue(filters, Facet.REGION) + "|" + facetValue(filters, Facet.YEAR)
                + "|" + order.value + "|" + page;
    }

    /** 0ms 同步读取未过期的频道浏览缓存，命中后切页立显、零骨架闪烁。 */
    Page peekBrowseCache(Channel channel, Map<Facet, String> filters, Order order, int page) {
        BrowseCacheEntry cached = browseCache.get(browseCacheKey(channel, filters, order, page));
        if (cached != null && cached.expires() > System.currentTimeMillis()) {
            return cached.page();
        }
        return null;
    }

    /**
     * 浏览页以来源网站的排序执行分页：
     * - 5 分钟内存缓存 + 同键并发请求合并（预热进行中切入直接复用同一请求，绝不重复发包）；
     * - 首页热播合并仅走 0ms 内存命中 `peekHotShelf`，杜绝缓存过期后在频道页串行阻塞拉取 233KB 首页 HTML。
     */
    Page browse(Channel channel, Map<Facet, String> filters, Order order, int page) throws IOException {
        String key = browseCacheKey(channel, filters, order, page);
        Page hit = peekBrowseCache(channel, filters, order, page);
        if (hit != null) {
            return hit;
        }
        java.util.concurrent.FutureTask<Page> created = new java.util.concurrent.FutureTask<>(
                () -> fetchBrowsePage(channel, filters, order, page, key));
        java.util.concurrent.FutureTask<Page> existing = inFlightBrowse.putIfAbsent(key, created);
        java.util.concurrent.FutureTask<Page> task = existing != null ? existing : created;
        if (existing == null) {
            try {
                task.run();
            } finally {
                inFlightBrowse.remove(key, created);
            }
        }
        try {
            return task.get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            if (cause instanceof RuntimeException rt) throw rt;
            throw new IOException(cause != null ? cause.getMessage() : "频道加载失败", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("频道加载已中断", e);
        }
    }

    private Page fetchBrowsePage(Channel channel, Map<Facet, String> filters, Order order, int page, String cacheKey) throws IOException {
        // 短剧频道在源站的「最新(2)」按新建条目排序，前几页全为未上传片源的空占位条目；改用按实际更新排序的「综合(1)」即可返回真实最新可播短剧
        int effectiveOrderValue = (channel == Channel.SHORTS && order == Order.LATEST)
                ? Order.COMBINED.value : order.value;
        String path = "/show/" + channel.id + "-" + facetValue(filters, Facet.GENRE) + "-"
                + facetValue(filters, Facet.REGION) + "--" + facetValue(filters, Facet.YEAR)
                + "-" + effectiveOrderValue + "-" + page + ".html";
        Document doc = document(BASE.resolve(path), 8500);
        if (doc.select(".module-box-inner").first() == null || doc.select(".filter-row").first() == null) {
            throw unexpected();
        }
        Map<Long, Title> unique = new LinkedHashMap<>();
        if (page == 1 && filters.isEmpty() && order == Order.POPULAR) {
            // 仅 0ms 复用已拉取的首页热播缓存，绝不在频道页额外发起第二趟 233KB 首页请求拖慢切页
            for (Title title : peekHotShelf(channel)) {
                unique.put(title.id(), title);
            }
        }
        List<Title> parsedCards = cards(doc.select(".module-box-inner a.v-item"), "v-item-title", "v-item-bottom");
        for (Title title : parsedCards) {
            // 短剧频道深层页存在大量未上传片源的空占位条目（列表页副标题为空且详情 0 线路，实测 100% 不可播），直接过滤避免满屏死卡
            if (channel == Channel.SHORTS && (title.subtitle() == null || title.subtitle().trim().isEmpty())) {
                continue;
            }
            unique.putIfAbsent(title.id(), title);
        }
        if (channel == Channel.SHORTS && page == 1 && unique.isEmpty() && !parsedCards.isEmpty()) {
            for (Title title : parsedCards) {
                unique.putIfAbsent(title.id(), title);
            }
        }
        if (channel == Channel.SHORTS) {
            for (Long id : unique.keySet()) {
                knownShortDramaIds.add(id);
            }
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
        Page result = new Page(new ArrayList<>(unique.values()), facets, next);
        if (browseCache.size() >= 64) browseCache.clear();
        browseCache.put(cacheKey, new BrowseCacheEntry(System.currentTimeMillis() + 300_000L, result));
        return result;
    }

    private List<Title> peekHotShelf(Channel channel) {
        Shelf cached = channel == Channel.SHORTS ? shorts : home;
        if (cached == null) return Collections.emptyList();
        return cached.titles().getOrDefault(channel, Collections.emptyList());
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
        for (int attempt = 0; attempt < 2 && shelves.isEmpty(); attempt++) {
            try {
                Document doc = document(shortChannel ? BASE.resolve("channel/6.html") : BASE, attempt == 0 ? 10_000 : 12_000, 1);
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
                                if (kind == Channel.SHORTS) {
                                    for (Title t : titles) knownShortDramaIds.add(t.id());
                                }
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // 首次请求超时或抖动时再重试一次；若仍失败，交由上层展示重试按钮。
            }
        }
        if (shelves.isEmpty() && cached != null) {
            shelves = cached.titles();
        }
        Shelf refreshed = new Shelf(now + (shelves.isEmpty() ? 5_000 : 900_000), shelves);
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

    static boolean shouldCacheSearchResults(List<Title> results) {
        return results != null && !results.isEmpty();
    }

    /**
     * 并发多页流式搜索（对齐并超越 Apple TV 响应速度）：
     * - 复用已缓存的搜索令牌（省去每次重拉 230KB 首页的 2~3 秒）；
     * - 4 分钟内相同非空查询 0ms 命中缓存（绝不缓存空结果，防止瞬时异常把关键词锁死 4 分钟）；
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
                if (filtered.isEmpty() && primaryFailure != null) {
                    throw primaryFailure;
                }
                primary = filtered;
            } catch (IOException extraFail) {
                if (primaryFailure != null) throw primaryFailure;
            }
        } else if (primaryFailure != null) {
            throw primaryFailure;
        }

        if (shouldCacheSearchResults(primary)) {
            if (recentSearches.size() >= 48) recentSearches.clear();
            recentSearches.put(cacheKey, new SearchCacheEntry(System.currentTimeMillis() + 240_000L, primary));
        }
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
                    return fetchOneSearchPage(url2, 1);
                } catch (Exception ignored) {
                    return null;
                }
            });
        }

        int page1Attempts = pageLimit == 1 ? 1 : 2;
        SearchPageResult page1;
        try {
            page1 = fetchOneSearchPage(url1, page1Attempts);
            if (page1.titles().isEmpty() && usedCachedToken) {
                if (page2Future != null) page2Future.cancel(true);
                token = ensureSearchToken(true);
                encToken = encode(token);
                page1 = fetchOneSearchPage(BASE.resolve("/search?k=" + encQuery + "&t=" + encToken), page1Attempts);
                page2Future = null;
            }
        } catch (IOException firstErr) {
            if (page2Future != null) page2Future.cancel(true);
            if (!usedCachedToken) throw firstErr;
            // 缓存令牌失效时自动刷新一次重试
            token = ensureSearchToken(true);
            encToken = encode(token);
            page1 = fetchOneSearchPage(BASE.resolve("/search?k=" + encQuery + "&t=" + encToken), page1Attempts);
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
                    parsed = fetchOneSearchPage(nextUrl, 1);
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

    private SearchPageResult fetchOneSearchPage(URI url, int maxAttempts) throws IOException {
        Document doc = document(url, 6500, maxAttempts);
        Elements items = doc.select("a.search-result-item");
        List<Title> titles = cards(items, "title", "tags");
        for (Element node : items) {
            String header = node.select(".search-result-item-header").text().trim();
            if ("短剧".equals(header)) {
                URI address = source(node.attr("href"));
                if (address != null) {
                    Matcher tm = TITLE.matcher(address.getPath());
                    if (tm.matches() && tm.group(1).length() <= 15) {
                        knownShortDramaIds.add(Long.parseLong(tm.group(1)));
                    }
                }
            }
        }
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
        Map<String, String> seriesPosters = new LinkedHashMap<>();

        if (primary != null) {
            for (Title item : primary) {
                if (item == null || !seenIds.add(item.id())) continue;
                if (item.poster() != null && !item.poster().isEmpty()) {
                    String baseKey = Title.normalizedEnglishMergeKey(item.name());
                    if (!baseKey.isEmpty() && !seasonPosters.containsKey(baseKey)) {
                        seasonPosters.put(baseKey, item.poster());
                    }
                    String seriesKey = seriesPosterKey(item.name());
                    if (!seriesKey.isEmpty() && !seriesPosters.containsKey(seriesKey)) {
                        seriesPosters.put(seriesKey, item.poster());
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
                String curPoster = extra.poster() != null ? extra.poster() : "";
                boolean archiveSlowPoster = curPoster.contains("archive.org");
                boolean needsPoster = curPoster.isEmpty() || archiveSlowPoster;
                if (needsPoster && mergeKey != null) {
                    String verticalPoster = seasonPosters.get(mergeKey);
                    if (verticalPoster == null || verticalPoster.isEmpty()) {
                        verticalPoster = findSeriesPoster(seriesPosters, extra.name());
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

    /** 仅同系列（或带冒号子标题的同系列衍生季）才允许共享兜底海报，杜绝跨系列串图。 */
    private static String findSeriesPoster(Map<String, String> seriesPosters, String rawName) {
        if (seriesPosters == null || seriesPosters.isEmpty() || rawName == null) return null;
        String exact = seriesPosters.get(seriesPosterKey(rawName));
        if (exact != null && !exact.isEmpty()) return exact;
        int colon = rawName.indexOf('：');
        if (colon < 0) colon = rawName.indexOf(':');
        if (colon > 0) {
            String base = seriesPosterKey(rawName.substring(0, colon));
            if (!base.isEmpty()) {
                return seriesPosters.get(base);
            }
        }
        return null;
    }

    private static String seriesPosterKey(String rawName) {
        if (rawName == null) return "";
        String cleaned = OnlineMetadataEnricher.cleanOnlineTitle(rawName);
        return SearchResultSorter.compact(cleaned);
    }

    private static Title mergeTitlePair(Title base, Title extra) {
        String poster = (base.poster() != null && !base.poster().isEmpty()) ? base.poster() : extra.poster();
        String sub = (base.subtitle() != null && !base.subtitle().isEmpty()) ? base.subtitle() : extra.subtitle();
        String rating = (base.rating() != null && !base.rating().isEmpty()) ? base.rating() : extra.rating();
        return new Title(base.id(), base.name(), poster != null ? poster : "", sub != null ? sub : "",
                rating != null ? rating : "", base.sourceRef());
    }

    /** 从已选影视详情读取真实线路及完整集名（带短期缓存、瞬时超时重试，以及主源 App 拦截或空线路时自动切换公开备用源兜底）。 */
    Detail detail(Title title) throws IOException {
        long now = System.currentTimeMillis();
        DetailCacheEntry cached = detailCache.get(title.id());
        if (cached != null && cached.expires() > now) {
            return cached.detail();
        }
        Detail parsed;
        try {
            parsed = parseDetail(document(BASE.resolve("/detail/" + title.id() + ".html"), 9500, 3), title.id());
            if (parsed.lines().isEmpty()) {
                Detail fallback = EnglishSources.loadGeneralMacCMSFallback(title, parsed.tags());
                if (fallback != null && !fallback.lines().isEmpty()) {
                    String desc = !parsed.description().isEmpty() ? parsed.description() : fallback.description();
                    String tags = !parsed.tags().isEmpty() ? parsed.tags() : fallback.tags();
                    parsed = new Detail(desc, tags, fallback.lines(), parsed.channelId());
                }
            }
        } catch (AppOnlyGateException appOnly) {
            Detail fallback = EnglishSources.loadGeneralMacCMSFallback(title, "");
            if (fallback != null && !fallback.lines().isEmpty()) {
                parsed = fallback;
            } else {
                throw appOnly;
            }
        }
        if (parsed.isShortDrama()) {
            knownShortDramaIds.add(title.id());
        }
        if (detailCache.size() >= 32) {
            detailCache.clear();
        }
        detailCache.put(title.id(), new DetailCacheEntry(System.currentTimeMillis() + 120_000L, parsed));
        return parsed;
    }

    /** 清理片源简介中二次转义的 HTML 标签（如 &lt;br&gt;、&lt;p&gt;）、实体字符与多余空白，避免原文直接露到电视界面。 */
    static String sanitizeDescription(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replace('\u00A0', ' ').replace('\u3000', ' ');
        // 先把显式或转义的换行/段落标签转成空格，防止前后两句粘连
        s = s.replaceAll("(?i)(?:&lt;|<)\\s*/?\\s*(?:br|p|div)\\b[^>&]*(?:&gt;|>)", " ");
        // 若仍含 HTML 实体或标签，用 Jsoup 解析剥除（兼容多层转义）
        for (int pass = 0; pass < 2; pass++) {
            if (s.indexOf('<') >= 0 || s.indexOf('&') >= 0) {
                s = Jsoup.parse(s).text();
                s = s.replaceAll("(?i)<\\s*/?\\s*(?:br|p|div)\\b[^>]*>", " ");
                s = s.replaceAll("<[^>]+>", " ");
            } else {
                break;
            }
        }
        return s.replace('\u00A0', ' ').replace('\u3000', ' ').replaceAll("\\s+", " ").trim();
    }

    static Detail parseDetail(Document doc, long titleID) throws IOException {
        List<List<Element>> panels = new ArrayList<>();
        Elements sourceItems = doc.select("a.source-item");
        List<String> names = eachText(sourceItems);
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
                        ? sourceItems.get(index).select(".source-item-label").text() : "";
                lines.add(new Line(name.isEmpty() ? "线路 " + (index + 1) : name, new ArrayList<>(episodes.values())));
            }
        }
        String description = sanitizeDescription(doc.select(".detail-desc").text());
        Elements tagLinks = doc.select("a.detail-tags-item");
        String tags = String.join("  ·  ", eachText(tagLinks));
        int channelId = parseChannelIdFromTags(tagLinks);
        if (lines.isEmpty() && isAppOnlyGateText(doc.text())) {
            throw new AppOnlyGateException("主片源该片仅限其手机 App 观看，备用公开片源暂未收录。");
        }
        if (lines.isEmpty() && description.isEmpty() && tags.isEmpty()) {
            throw unexpected();
        }
        return new Detail(description, tags, lines, channelId);
    }

    static int parseChannelIdFromTags(Elements tagLinks) {
        if (tagLinks == null) return 0;
        for (Element link : tagLinks) {
            String href = link.attr("href").trim();
            Matcher m = SHOW_CHANNEL.matcher(href);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (Exception ignored) {
                }
            }
        }
        return 0;
    }

    /** 仅使用页面公布的 HTTPS 地址，小范围读取媒体头验证内容；同时兼容备用公开源直链（.m3u8/.mp4）。 */
    Stream probe(Candidate candidate) throws IOException {
        if (candidate != null && EnglishSources.isDirectMediaEpisode(candidate.episode())) {
            return checkMedia(candidate.line(), candidate.episode().address(), true);
        }
        Document doc = document(candidate.episode().address(), 5000, 1);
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

    /** 仅对瞬时网络/TLS/超时及 502/503/504 做自动重试，绝不盲目重试 404/429 或页面结构错误。 */
    static boolean isTransientNetworkError(Throwable error) {
        if (error == null) return false;
        if (error instanceof java.net.SocketTimeoutException
                || error instanceof java.io.InterruptedIOException
                || error instanceof java.net.UnknownHostException
                || error instanceof java.net.ConnectException
                || error instanceof javax.net.ssl.SSLException
                || error instanceof java.io.EOFException) {
            return true;
        }
        String msg = error.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("connection reset")
                || lower.contains("unexpected end of stream")
                || lower.contains("http 502")
                || lower.contains("http 503")
                || lower.contains("http 504");
    }

    /** 将底层英文网络异常统一转换为自然直白的中文提示，已为中文的业务提示原样保留。 */
    static String friendlyErrorMessage(Throwable error) {
        if (error == null) return "网络暂时不稳定，请稍后重试";
        String msg = error.getMessage();
        String trimmed = msg != null ? msg.trim() : "";
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (error instanceof java.net.SocketTimeoutException
                || error instanceof java.io.InterruptedIOException
                || lower.contains("timeout")
                || lower.contains("timed out")) {
            return "网络连接超时，请重试";
        }
        if (error instanceof java.net.UnknownHostException) {
            return "暂时无法解析片源地址，请检查网络";
        }
        if (error instanceof java.net.ConnectException) {
            return "无法连接片源服务器，请稍后重试";
        }
        if (error instanceof javax.net.ssl.SSLException || lower.contains("ssl") || lower.contains("handshake")) {
            return "安全连接中断，请重试";
        }
        if (error instanceof java.io.EOFException
                || lower.contains("unexpected end of stream")
                || lower.contains("connection reset")) {
            return "网络波动导致连接中断，请重试";
        }
        if (!trimmed.isEmpty()) {
            for (int i = 0; i < trimmed.length(); i++) {
                if (trimmed.charAt(i) >= 0x4E00 && trimmed.charAt(i) <= 0x9FFF) {
                    return trimmed;
                }
            }
        }
        return "网络暂时不稳定，请稍后重试";
    }

    private Document document(URI address, int timeout) throws IOException {
        return document(address, timeout, 2);
    }

    private Document document(URI address, int timeout, int maxAttempts) throws IOException {
        return Jsoup.parse(fetchHtml(address, timeout, maxAttempts), address.toString());
    }

    private String fetchHtml(URI address, int timeout) throws IOException {
        return fetchHtml(address, timeout, 2);
    }

    private String fetchHtml(URI address, int timeout, int maxAttempts) throws IOException {
        int attempts = Math.max(1, maxAttempts);
        IOException lastError = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            int attemptTimeout = attempt == 0 ? timeout : timeout + 2000;
            try {
                return fetchHtmlOnce(address, attemptTimeout);
            } catch (IOException e) {
                lastError = e;
                if (attempt + 1 >= attempts || !isTransientNetworkError(e)) {
                    throw e;
                }
                try {
                    Thread.sleep(250L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        throw lastError != null ? lastError : unexpected();
    }

    private String fetchHtmlOnce(URI address, int timeout) throws IOException {
        if (source(address.toString()) == null) {
            throw unexpected();
        }
        for (int hops = 0; hops < 4; hops++) {
            HttpsURLConnection conn = (HttpsURLConnection) address.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(Math.min(timeout, 7000));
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
                        // 兼容长篇经典动漫/综艺（如火影忍者/武神主宰/无上神帝/你好星期六，单页 HTML 可达 3.5~6MB）
                        if (buf.size() > 12_000_000) throw unexpected();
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
