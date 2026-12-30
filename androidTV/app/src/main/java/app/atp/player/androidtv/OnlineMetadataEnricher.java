package app.atp.player.androidtv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TMDB 影院级元数据增强器（完整对齐 Apple TV 端 OnlineCinemaEnhancer.swift）：
 * - 支持地区偏好提取（美版/英版/日版/韩版等）、评分/投票数优选候选排序、低质量合集降权；
 * - 支持逐级回退搜索关键词（去季数、去“之xxx”、去国语/英文版后缀）；
 * - 支持中文数字集号（如“第十二集”）、S05E01、纯数字集号提取与跨季集号偏移对齐；
 * - 防缓存污染：首页轻量预热（无 Detail）绝不覆盖或阻断详情页的完整剧照与演职员拉取。
 */
final class OnlineMetadataEnricher {
    // 完整对齐 Apple TV LocalMediaModels.defaultTMDBAPIBases：优先直连国内可达的 api.tmdb.org，失败再回退 api.themoviedb.org
    static final String[] TMDB_BASES = {
            "https://api.tmdb.org/3",
            "https://api.themoviedb.org/3"
    };
    private static final String IMG_BASE = "https://image.tmdb.org/t/p";

    private static final Pattern SEASON_CN = Pattern.compile("第\\s*([一二三四五六七八九十百零两0-9]{1,3})\\s*季");
    private static final Pattern SEASON_EN = Pattern.compile("\\b(?:season|s)\\s*0*([0-9]{1,2})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEASON_TRAILING_NUM = Pattern.compile(
            "(?<=[\\u4E00-\\u9FFF\\u3400-\\u4DBFa-zA-Z])\\s*([1-9][0-9]?)(?=$|[\\s:：\\-—·]|(?![集话話年分秒期部])[\\u4E00-\\u9FFF\\u3400-\\u4DBF])");
    private static final Pattern NON_SEASON_TITLE = Pattern.compile(
            "(?i)合集|年番|总集|特别篇|特别版|特别节目|特辑|番外|大电影|剧场版|电影版|纯享|精选|儿歌|动态漫");
    private static final Pattern REMASTER_TITLE = Pattern.compile(
            "(?i)重制版|修复版|导演剪辑版|未删减版|蓝光版|高清版|典藏版|纪念版");
    private static final Pattern YEAR_RE = Pattern.compile("(?:^|[^0-9])((?:19|20)\\d{2})(?:$|[^0-9])");
    private static final Pattern CONCERT_OR_LIVE = Pattern.compile("(?i)演唱会|巡演|现场版|音乐会|演奏会|live\\s*(?:in|at|from)|concert|tour");
    private static final Pattern EP_SE = Pattern.compile("S\\d{1,2}E0*([1-9]\\d{0,3})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_CN_NUM = Pattern.compile("第\\s*0*([1-9]\\d{0,3})(?:\\s*[-~至到]\\s*0*\\d{1,4})?\\s*[集话話回期]");
    private static final Pattern EP_RANGE_PLAIN = Pattern.compile("^0*([1-9]\\d{0,3})\\s*[-~至到]\\s*0*\\d{1,4}\\s*[集话話回期]?$");
    private static final Pattern EP_CN_HAN = Pattern.compile("第\\s*([一二三四五六七八九十百零两]{1,5})\\s*[集话話回]");
    private static final Pattern EP_EN = Pattern.compile("\\b(?:ep(?:isode)?|e)\\s*0*([1-9]\\d{0,3})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_LEAD_NUM = Pattern.compile("^0*([1-9]\\d{0,3})(?:\\s|$|[._\\-·（(])");
    private static final Pattern EP_DATE = Pattern.compile("(?:19|20)\\d{6}");
    private static final Pattern SERIES_HINT_RE = Pattern.compile(
            "更新至|更新中|\\d+\\s*[集话話期]|第\\s*[0-9一二三四五六七八九十百零两]+\\s*[集话話期季]"
                    + "|欧美剧|美剧|英剧|韩剧|日剧|泰剧|国产剧|大陆剧|内地剧|港剧|台剧|海外剧|电视剧|连续剧|剧集|短剧|番剧|日漫|国漫|连载|综艺|真人秀");

    record CastMember(String name, String character, String avatarUrl) {}

    record EpisodeArt(int number, String name, String overview, String stillUrl, int runtimeMin) {}

    record Metadata(
            String backdropUrl,
            String posterUrl,
            String logoUrl,
            String overview,
            String year,
            String genres,
            String rating,
            List<CastMember> cast,
            Map<Integer, EpisodeArt> episodes,
            boolean hasDetailContext,
            int seasonNumber,
            int totalSeasons,
            boolean verifiedWithDetail
    ) {
        Metadata(
                String backdropUrl,
                String posterUrl,
                String logoUrl,
                String overview,
                String year,
                String genres,
                String rating,
                List<CastMember> cast,
                Map<Integer, EpisodeArt> episodes,
                boolean hasDetailContext,
                int seasonNumber,
                int totalSeasons
        ) {
            this(backdropUrl, posterUrl, logoUrl, overview, year, genres, rating, cast, episodes,
                    hasDetailContext, seasonNumber, totalSeasons, hasDetailContext);
        }

        Metadata(
                String backdropUrl,
                String posterUrl,
                String logoUrl,
                String overview,
                String year,
                String genres,
                String rating,
                List<CastMember> cast,
                Map<Integer, EpisodeArt> episodes,
                boolean hasDetailContext
        ) {
            this(backdropUrl, posterUrl, logoUrl, overview, year, genres, rating, cast, episodes,
                    hasDetailContext, 0, 0, hasDetailContext);
        }

        Metadata(
                String backdropUrl,
                String logoUrl,
                String overview,
                String year,
                String genres,
                String rating,
                List<CastMember> cast,
                Map<Integer, EpisodeArt> episodes,
                boolean hasDetailContext
        ) {
            this(backdropUrl, "", logoUrl, overview, year, genres, rating, cast, episodes,
                    hasDetailContext, 0, 0, hasDetailContext);
        }

        /** 跨季集号对齐：例如某线路第 5 季沿用累计集号 49~60，而 TMDB 第 5 季编号为 1~12 时自动偏移对齐。 */
        EpisodeArt resolvedEpisodeArtwork(int epNum, int minEpNumInLine) {
            if (episodes == null || episodes.isEmpty() || epNum <= 0) return null;
            EpisodeArt direct = episodes.get(epNum);
            if (direct != null) return direct;
            if (minEpNumInLine > 1) {
                int shifted = epNum - minEpNumInLine + 1;
                if (shifted > 0) {
                    return episodes.get(shifted);
                }
            }
            return null;
        }
    }

    private static final long DISK_TTL_HOME_MS = 12L * 60L * 60L * 1000L;
    private static final long DISK_TTL_DETAIL_MS = 24L * 60L * 60L * 1000L;
    private static final long RATING_TTL_HIT_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long RATING_TTL_MISS_MS = 24L * 60L * 60L * 1000L;
    private static final int DISK_MAX_ENTRIES = 160;
    private static final int RATING_DISK_MAX_ENTRIES = 1000;
    private static final String DISK_CACHE_FILE = "tmdb_meta_v8.json";
    private static final String LEGACY_DISK_CACHE_FILE = "tmdb_meta_v7.json";
    private static final String RATING_CACHE_FILE = "rating_cache_v1.json";

    private record DiskEntry(long savedAtMs, Metadata meta) {}
    private record RatingEntry(long savedAtMs, String rating) {}

    private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "atp-tmdb-meta");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService ratingPool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "atp-tmdb-rating");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final Map<Long, Metadata> cache = new ConcurrentHashMap<>();
    private final Map<Long, Long> savedAtById = new ConcurrentHashMap<>();
    private final Map<Long, RatingEntry> ratingCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, java.util.concurrent.CopyOnWriteArrayList<Consumer<String>>> inFlightRatings = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean ratingSaveScheduled = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Object diskLock = new Object();
    private final Object ratingDiskLock = new Object();
    private volatile File diskFile;
    private volatile File ratingDiskFile;
    private final String apiKey;
    private volatile String preferredBase = TMDB_BASES[0];

    OnlineMetadataEnricher(String apiKey) {
        this.apiKey = apiKey != null ? apiKey.trim() : "";
    }

    /** 挂载磁盘 JSON 缓存（二次启动与重进详情页 0ms 瞬出完整元数据、分季剧照与全站卡片评分）。 */
    void attachDiskCache(File cacheDir) {
        if (cacheDir == null) return;
        File legacy = new File(cacheDir, LEGACY_DISK_CACHE_FILE);
        if (legacy.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            legacy.delete();
        }
        this.diskFile = new File(cacheDir, DISK_CACHE_FILE);
        this.ratingDiskFile = new File(cacheDir, RATING_CACHE_FILE);
        loadDiskCache();
        loadRatingDiskCache();
    }

    boolean isEnabled() {
        return !apiKey.isEmpty();
    }

    Metadata peekCache(long titleId) {
        return cache.get(titleId);
    }

    /** 0ms 同步读取已缓存评分（优先完整元数据缓存，再查 7 天持久化轻量评分缓存）。 */
    String peekRating(long titleId) {
        Metadata m = cache.get(titleId);
        if (m != null && m.rating() != null && !m.rating().isEmpty()) {
            return m.rating();
        }
        RatingEntry entry = ratingCache.get(titleId);
        if (entry != null && !isRatingEntryExpired(entry, System.currentTimeMillis())) {
            return entry.rating();
        }
        return "";
    }

    private static boolean isRatingEntryExpired(RatingEntry entry, long nowMs) {
        long ttl = (entry.rating() != null && !entry.rating().isEmpty()) ? RATING_TTL_HIT_MS : RATING_TTL_MISS_MS;
        return nowMs - entry.savedAtMs() > ttl;
    }

    /**
     * 专供海报卡片网格/货架的轻量级异步评分补全：
     * - 独立低优先级 6 线程池，绝不挤占首页大图、详情页或视频播放请求；
     * - 仅发起 1 次 TMDB /search 查询即直接提取 vote_average，省去 images/credits/season 三连拉取；
     * - 同片目并发去重 + 命中 7 天 / 未命中 24 小时磁盘持久化，二次进入 0ms 秒显。
     */
    void enrichRatingForCard(Catalog.Title title, Consumer<String> onRating) {
        if (!isEnabled() || title == null || onRating == null) return;
        if (title.rating() != null && !title.rating().trim().isEmpty()) return;

        Metadata full = cache.get(title.id());
        if (full != null) {
            if (full.rating() != null && !full.rating().isEmpty()) {
                onRating.accept(full.rating());
            }
            return;
        }
        RatingEntry cached = ratingCache.get(title.id());
        if (cached != null && !isRatingEntryExpired(cached, System.currentTimeMillis())) {
            if (!cached.rating().isEmpty()) {
                onRating.accept(cached.rating());
            }
            return;
        }
        if (ratingPool.isShutdown()) return;

        synchronized (inFlightRatings) {
            RatingEntry cachedNow = ratingCache.get(title.id());
            if (cachedNow != null && !isRatingEntryExpired(cachedNow, System.currentTimeMillis())) {
                if (!cachedNow.rating().isEmpty()) onRating.accept(cachedNow.rating());
                return;
            }
            java.util.concurrent.CopyOnWriteArrayList<Consumer<String>> existing = inFlightRatings.get(title.id());
            if (existing != null) {
                existing.add(onRating);
                return;
            }
            java.util.concurrent.CopyOnWriteArrayList<Consumer<String>> waiters = new java.util.concurrent.CopyOnWriteArrayList<>();
            waiters.add(onRating);
            inFlightRatings.put(title.id(), waiters);
        }
        ratingPool.execute(() -> {
            String resolved = "";
            try {
                resolved = fetchRatingOnlySync(title);
            } catch (Exception ignored) {
            } finally {
                List<Consumer<String>> callbacks;
                synchronized (inFlightRatings) {
                    ratingCache.put(title.id(), new RatingEntry(System.currentTimeMillis(), resolved));
                    java.util.concurrent.CopyOnWriteArrayList<Consumer<String>> removed = inFlightRatings.remove(title.id());
                    callbacks = removed != null ? new ArrayList<>(removed) : Collections.emptyList();
                }
                scheduleRatingDiskSave();
                if (!resolved.isEmpty()) {
                    for (Consumer<String> cb : callbacks) {
                        cb.accept(resolved);
                    }
                }
            }
        });
    }

    /** 仅查 TMDB 搜索接口提取合法评分（单次请求，复用罗马数字/动态漫降权/外文别名/相关性过滤全套规则）。 */
    String fetchRatingOnlySync(Catalog.Title title) {
        if (!isEnabled() || title == null || title.name() == null || title.name().trim().isEmpty()) return "";
        String existing = peekRating(title.id());
        if (!existing.isEmpty()) return existing;

        String rawName = title.name();
        int seasonNum = parseSeasonNumber(rawName);
        int effectiveSeasonHint = seasonNum > 0 ? seasonNum : parseTrailingSeasonNumber(rawName);
        int hintYear = parseYear(rawName + " " + title.subtitle());
        boolean isRemaster = isRemasterTitle(rawName);
        String prefCountry = extractPreferredCountryCode(rawName, title.subtitle());
        boolean isSeries = inferSeries(title, null, seasonNum);
        String primaryType = isSeries ? "tv" : "movie";
        String secondaryType = isSeries ? "movie" : "tv";

        List<String> queries = fallbackSearchCandidates(rawName);
        JSONObject best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        int checked = 0;
        for (String q : queries) {
            if (++checked > 3) break;
            JSONObject primaryHit = searchAndRank(primaryType, q, hintYear, prefCountry, isRemaster);
            if (primaryHit != null) {
                double sc = candidateCrossTypeScore(primaryHit, primaryType, hintYear, effectiveSeasonHint, true, isRemaster);
                String r = extractFormattedVoteRating(primaryHit);
                if (!r.isEmpty() && sc > bestScore) {
                    bestScore = sc;
                    best = primaryHit;
                }
                if (!r.isEmpty() && isStrongTmdbMatch(primaryHit, primaryType, hintYear, effectiveSeasonHint, isRemaster)) {
                    return r;
                }
            }
            if (best == null) {
                JSONObject secondaryHit = searchAndRank(secondaryType, q, hintYear, prefCountry, isRemaster);
                if (secondaryHit != null) {
                    double sc = candidateCrossTypeScore(secondaryHit, secondaryType, hintYear, effectiveSeasonHint, false, isRemaster);
                    String r = extractFormattedVoteRating(secondaryHit);
                    if (!r.isEmpty() && sc > bestScore) {
                        bestScore = sc;
                        best = secondaryHit;
                    }
                    if (!r.isEmpty() && primaryHit == null
                            && isStrongTmdbMatch(secondaryHit, secondaryType, hintYear, effectiveSeasonHint, isRemaster)) {
                        return r;
                    }
                }
            }
        }
        return extractFormattedVoteRating(best);
    }

    static String extractFormattedVoteRating(JSONObject candidate) {
        if (candidate == null) return "";
        int votes = candidate.optInt("vote_count", 0);
        double avg = candidate.optDouble("vote_average", 0.0);
        if (votes >= 1 && avg >= 1.0 && avg <= 10.0) {
            return String.format(Locale.US, "%.1f", avg);
        }
        return "";
    }

    /** 在独立 TMDB 线程池并行发起查询，避免占满并阻塞主片源网络池。 */
    java.util.concurrent.Future<Metadata> submitFetch(Catalog.Title title, Catalog.Detail detail, boolean includeDetailContext) {
        return pool.submit(() -> fetchSync(title, detail, includeDetailContext));
    }

    /** 同步获取元数据（支持内存/磁盘缓存秒回，供首页与详情页并行原子加载使用）。 */
    Metadata fetchSync(Catalog.Title title, Catalog.Detail detail, boolean includeDetailContext) {
        return fetchSync(title, detail, includeDetailContext, false);
    }

    /** 携带完整片源详情（分集列表与标签）强制核验并刷新 TMDB 元数据，修正无 detail 阶段产生的电影/年份错配缓存。 */
    Metadata fetchSyncWithDetail(Catalog.Title title, Catalog.Detail detail) {
        return fetchSync(title, detail, true, true);
    }

    private Metadata fetchSync(Catalog.Title title, Catalog.Detail detail,
                               boolean includeDetailContext, boolean forceRefresh) {
        if (!isEnabled() || title == null) return null;
        Metadata existing = cache.get(title.id());
        if (!forceRefresh && existing != null) {
            if (!includeDetailContext) {
                return existing;
            }
            if (existing.hasDetailContext() && !needsDetailRefinement(title, detail, existing)) {
                return existing;
            }
        }
        try {
            Metadata meta = fetch(title, detail, includeDetailContext);
            if (meta != null) {
                if (includeDetailContext || forceRefresh) {
                    cache.put(title.id(), meta);
                } else {
                    cache.putIfAbsent(title.id(), meta);
                }
                if (meta.rating() != null && !meta.rating().isEmpty()) {
                    ratingCache.put(title.id(), new RatingEntry(System.currentTimeMillis(), meta.rating()));
                    scheduleRatingDiskSave();
                }
                savedAtById.put(title.id(), System.currentTimeMillis());
                saveDiskCacheAsync();
                return cache.getOrDefault(title.id(), meta);
            }
        } catch (Exception ignored) {
        }
        return existing;
    }

    /**
     * 判断已缓存（或无 detail 并行预查拿到）的 TMDB 结果是否需要用完整 detail 修正：
     * - 尚无结果或仅来自首页轻量预热；
     * - 片源已确认为剧集，但缓存结果没有分集剧照且未经过 detail 核验（典型如同名老电影错配）；
     * - 第 1 季/单部作品的片源年份与缓存 TMDB 年份相差 ≥ 5 年且未经过 detail 核验。
     */
    static boolean needsDetailRefinement(Catalog.Title title, Catalog.Detail detail, Metadata existing) {
        if (detail == null) return false;
        if (existing == null || !existing.hasDetailContext()) return true;
        if (existing.verifiedWithDetail()) return false;

        String rawName = title != null ? title.name() : "";
        int seasonNum = parseSeasonNumber(rawName);
        boolean series = inferSeries(title, detail, seasonNum);
        if (series && existing.episodes().isEmpty()) {
            return true;
        }
        // 电影在无 detail 预查阶段因副标题污染（如「更新第16集」）误配成剧集时，强制按电影复查纠偏
        if (!series && !existing.episodes().isEmpty()) {
            return true;
        }
        int detailYear = parseYear(detail.tags());
        int existingYear = parseYear(existing.year());
        int effectiveSeasonHint = seasonNum > 0 ? seasonNum : parseTrailingSeasonNumber(rawName);
        return detailYear > 0 && existingYear > 0 && effectiveSeasonHint <= 1
                && Math.abs(existingYear - detailYear) >= 5;
    }

    /** 首页聚光灯/继续观看轻量预热：仅取背景图（含第 2 季及以上专属分季剧照）、Logo、简介。 */
    void enrichForHome(Catalog.Title title, Consumer<Metadata> callback) {
        if (!isEnabled() || title == null) return;
        Metadata existing = cache.get(title.id());
        if (existing != null) {
            callback.accept(existing);
            return;
        }
        pool.execute(() -> {
            Metadata meta = fetchSync(title, null, false);
            if (meta != null) callback.accept(meta);
        });
    }

    /** 详情页完整增强：强制携带 detail 上下文拉取季集剧照与当季演职员，覆盖首页轻量缓存。 */
    void enrich(Catalog.Title title, Catalog.Detail detail, Consumer<Metadata> callback) {
        if (!isEnabled() || title == null) return;
        Metadata existing = cache.get(title.id());
        if (existing != null && existing.hasDetailContext() && !needsDetailRefinement(title, detail, existing)) {
            callback.accept(existing);
            return;
        }
        pool.execute(() -> {
            Metadata meta = fetchSync(title, detail, true, detail != null);
            if (meta != null) callback.accept(meta);
        });
    }

    private Metadata fetch(Catalog.Title title, Catalog.Detail detail, boolean includeDetailContext) {
        String rawName = title.name();
        String tags = detail != null ? detail.tags() : "";
        int seasonNum = parseSeasonNumber(rawName);
        int effectiveSeasonHint = seasonNum > 0 ? seasonNum : parseTrailingSeasonNumber(rawName);
        int hintYear = parseYear(rawName + " " + title.subtitle() + " " + tags);
        boolean isRemaster = isRemasterTitle(rawName);
        String prefCountry = extractPreferredCountryCode(rawName, tags);
        boolean confirmedSeries = seasonNum > 0 || (detail != null && hasSeriesEpisodes(detail));
        boolean confirmedMovie = detail != null && !confirmedSeries
                && !matchesSeriesHint(tags) && !matchesSeriesHint(title.subtitle());
        boolean isSeries = inferSeries(title, detail, seasonNum);

        List<String> queries = fallbackSearchCandidates(rawName);
        JSONObject best = null;
        String chosenType = isSeries ? "tv" : "movie";
        double bestOverallScore = Double.NEGATIVE_INFINITY;
        String primaryType = isSeries ? "tv" : "movie";
        String secondaryType = isSeries ? "movie" : "tv";

        for (String q : queries) {
            JSONObject primaryHit = searchAndRank(primaryType, q, hintYear, prefCountry, isRemaster);
            if (primaryHit != null) {
                double sc = candidateCrossTypeScore(primaryHit, primaryType, hintYear, effectiveSeasonHint, true, isRemaster);
                if (sc > bestOverallScore) {
                    bestOverallScore = sc;
                    best = primaryHit;
                    chosenType = primaryType;
                }
                // 仅在命中「有横幅剧照、投票数 ≥ 5 且年份无明显冲突」的强候选时才提前结束，
                // 绝不被 0 票无图占位条目（如「仙逆合集篇」「2003重制版」无图条目）或相差 25 年的同名老电影截断回退！
                if (isStrongTmdbMatch(primaryHit, primaryType, hintYear, effectiveSeasonHint, isRemaster)) {
                    break;
                }
            }
            // 已凭多数线路分集/季号确认是剧集时，若同类型已命中有效结果则锁定；
            // 即便同类型未命中，多集电视剧也不允许盲目回落到不同年份或弱相关的同名老电影（防止 2026 国产剧误配 1969 无关电影）
            boolean lockCurrentType = (confirmedSeries && "tv".equals(chosenType) && isUsableCandidate(best))
                    || (confirmedMovie && "movie".equals(chosenType) && isUsableCandidate(best));
            if (!lockCurrentType) {
                JSONObject secondaryHit = searchAndRank(secondaryType, q, hintYear, prefCountry, isRemaster);
                if (secondaryHit != null) {
                    boolean rejectCrossType = false;
                    if (confirmedSeries && "movie".equals(secondaryType)) {
                        int candYear = candidateYear(secondaryHit, "movie");
                        boolean exactTitle = isExactOrContainedTitle(q, secondaryHit, "movie");
                        boolean yearClose = hintYear <= 0 || candYear <= 0 || Math.abs(candYear - hintYear) <= 2;
                        if (!exactTitle || !yearClose) {
                            rejectCrossType = true;
                        }
                    } else if (confirmedMovie && "tv".equals(secondaryType)) {
                        int candYear = candidateYear(secondaryHit, "tv");
                        boolean exactTitle = isExactOrContainedTitle(q, secondaryHit, "tv");
                        boolean yearClose = hintYear <= 0 || candYear <= 0 || Math.abs(candYear - hintYear) <= 2;
                        if (!exactTitle || !yearClose || !isStrongTmdbMatch(secondaryHit)) {
                            rejectCrossType = true;
                        }
                    }
                    if (!rejectCrossType) {
                        double sc = candidateCrossTypeScore(secondaryHit, secondaryType, hintYear, effectiveSeasonHint, false, isRemaster);
                        if (sc > bestOverallScore) {
                            bestOverallScore = sc;
                            best = secondaryHit;
                            chosenType = secondaryType;
                        }
                        if (primaryHit == null && !confirmedSeries && !confirmedMovie
                                && isStrongTmdbMatch(secondaryHit, secondaryType, hintYear, effectiveSeasonHint, isRemaster)) {
                            break;
                        }
                    }
                }
            }
        }
        if (best == null) return null;

        int tmdbId = best.optInt("id", 0);
        if (tmdbId <= 0) return null;

        // 剧集并行拉取主信息与对应季信息（第 2 季及以上首页也拉分季数据，避免换角新季仍展示第一季旧演员大图！）
        int initialSeason = seasonNum > 0 ? seasonNum : 1;
        boolean needSeason = "tv".equals(chosenType) && (includeDetailContext || seasonNum >= 2);
        String append = includeDetailContext ? "images,credits" : "images";

        Future<JSONObject> seasonFuture = null;
        if (needSeason) {
            String seasonPath = "/tv/" + tmdbId + "/season/" + initialSeason
                    + "?language=zh-CN" + (includeDetailContext ? "&append_to_response=credits" : "");
            seasonFuture = pool.submit(() -> {
                JSONObject sj = getJson(seasonPath);
                if (sj == null && initialSeason != 1 && includeDetailContext) {
                    return getJson("/tv/" + tmdbId + "/season/1?language=zh-CN&append_to_response=credits");
                }
                return sj;
            });
        }

        JSONObject info = getJson("/" + chosenType + "/" + tmdbId
                + "?language=zh-CN&include_image_language=zh,en,null&append_to_response=" + append);
        if (info == null) info = best;

        int totalSeasons = "tv".equals(chosenType) ? info.optInt("number_of_seasons", 0) : 0;
        int effectiveSeason = resolveEffectiveSeasonNumber(rawName, chosenType, totalSeasons);

        JSONObject sJson = null;
        if (seasonFuture != null) {
            try {
                sJson = seasonFuture.get(5500L, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                seasonFuture.cancel(true);
            }
        }
        // 尾缀数字季（如「模范出租车2」「模范出租车3」「超级飞侠17」）需在拿到 totalSeasons 后再切到真实季号
        if ("tv".equals(chosenType) && effectiveSeason >= 2
                && (seasonFuture == null || effectiveSeason != initialSeason)) {
            String refinedSeasonPath = "/tv/" + tmdbId + "/season/" + effectiveSeason
                    + "?language=zh-CN" + (includeDetailContext ? "&append_to_response=credits" : "");
            JSONObject refinedSeason = getJson(refinedSeasonPath);
            if (refinedSeason != null) sJson = refinedSeason;
        }
        int artSeasonNum = effectiveSeason > 0 ? effectiveSeason : seasonNum;

        String seriesBackdropPath = info.optString("backdrop_path", best.optString("backdrop_path", ""));
        String seriesBackdropUrl = seriesBackdropPath.isEmpty() ? "" : IMG_BASE + "/w1280" + seriesBackdropPath;
        String backdropUrl = resolveBackdropUrl(seriesBackdropUrl, sJson, artSeasonNum);
        String seasonPosterPath = (artSeasonNum >= 2 && sJson != null) ? sJson.optString("poster_path", "").trim() : "";
        String seriesPosterPath = info.optString("poster_path", best.optString("poster_path", "")).trim();
        String chosenPosterPath = !seasonPosterPath.isEmpty() ? seasonPosterPath : seriesPosterPath;
        String posterUrl = chosenPosterPath.isEmpty() ? "" : IMG_BASE + "/w500" + chosenPosterPath;
        String logoUrl = pickBestLogo(info.optJSONObject("images"));

        String seriesOverview = info.optString("overview", best.optString("overview", "")).trim();
        String seasonOverview = (artSeasonNum >= 2 && sJson != null) ? sJson.optString("overview", "").trim() : "";
        String overview = !seasonOverview.isEmpty() ? seasonOverview : seriesOverview;

        String seasonDate = (artSeasonNum >= 2 && sJson != null) ? sJson.optString("air_date", "") : "";
        String date = !seasonDate.isEmpty() ? seasonDate
                : ("tv".equals(chosenType)
                ? info.optString("first_air_date", best.optString("first_air_date", ""))
                : info.optString("release_date", best.optString("release_date", "")));
        String year = date.length() >= 4 ? date.substring(0, 4) : (hintYear > 0 ? String.valueOf(hintYear) : "");

        Set<String> localizedGenres = new LinkedHashSet<>();
        JSONArray gArr = info.optJSONArray("genres");
        if (gArr != null) {
            for (int i = 0; i < gArr.length() && localizedGenres.size() < 3; i++) {
                String gName = gArr.optJSONObject(i) != null ? gArr.optJSONObject(i).optString("name", "") : "";
                for (String cn : splitAndLocalizeGenre(gName)) {
                    if (!cn.isEmpty() && localizedGenres.size() < 3) {
                        localizedGenres.add(cn);
                    }
                }
            }
        }
        String genresJoined = String.join(" / ", localizedGenres);

        double voteAvg = info.optDouble("vote_average", best.optDouble("vote_average", 0.0));
        String rating = (voteAvg >= 1.0 && voteAvg <= 10.0)
                ? String.format(Locale.US, "%.1f", voteAvg) : "";

        // 演职员：第 2 季及以上优先使用当季 credits（例如《猎魔人第四季》显示新主演利亚姆·海姆斯沃斯）
        List<CastMember> cast = new ArrayList<>();
        if (includeDetailContext) {
            List<CastMember> seasonCast = (artSeasonNum >= 2 && sJson != null)
                    ? parseCastList(sJson.optJSONObject("credits")) : Collections.emptyList();
            if (!seasonCast.isEmpty()) {
                cast.addAll(seasonCast);
            } else {
                cast.addAll(parseCastList(info.optJSONObject("credits")));
            }
        }

        Map<Integer, EpisodeArt> episodes = new LinkedHashMap<>();
        if (includeDetailContext && sJson != null) {
            JSONArray epArr = sJson.optJSONArray("episodes");
            if (epArr != null) {
                for (int i = 0; i < epArr.length(); i++) {
                    JSONObject e = epArr.optJSONObject(i);
                    if (e == null) continue;
                    int num = e.optInt("episode_number", 0);
                    if (num <= 0) continue;
                    String epName = e.optString("name", "").trim();
                    String epOverview = e.optString("overview", "").trim();
                    String still = e.optString("still_path", "");
                    String stillUrl = still.isEmpty() ? "" : IMG_BASE + "/w500" + still;
                    int runtime = e.optInt("runtime", 0);
                    episodes.put(num, new EpisodeArt(num, epName, epOverview, stillUrl, runtime));
                }
            }
        }

        return new Metadata(
                backdropUrl,
                posterUrl,
                logoUrl,
                overview,
                year,
                genresJoined,
                rating,
                Collections.unmodifiableList(cast),
                Collections.unmodifiableMap(episodes),
                includeDetailContext,
                effectiveSeason,
                totalSeasons,
                includeDetailContext && detail != null);
    }

    /**
     * 第 2 季及以上剧集优先取当季高清 16:9 剧照（w1280）作横幅大图，
     * 避免如《猎魔人第四季》换主角后仍展示第一季旧主角剧集总背景图；第 1 季与电影保留官方剧集/电影横幅。
     */
    static String resolveBackdropUrl(String seriesBackdropUrl, JSONObject seasonJson, int seasonNum) {
        if (seasonNum >= 2 && seasonJson != null) {
            JSONArray epArr = seasonJson.optJSONArray("episodes");
            if (epArr != null) {
                for (int i = 0; i < epArr.length(); i++) {
                    JSONObject e = epArr.optJSONObject(i);
                    if (e == null) continue;
                    String still = e.optString("still_path", "").trim();
                    if (!still.isEmpty()) {
                        return IMG_BASE + "/w1280" + still;
                    }
                }
            }
        }
        return seriesBackdropUrl != null ? seriesBackdropUrl : "";
    }

    static List<CastMember> parseCastList(JSONObject credits) {
        List<CastMember> out = new ArrayList<>();
        JSONArray castArr = credits != null ? credits.optJSONArray("cast") : null;
        if (castArr == null) return out;
        for (int i = 0; i < Math.min(14, castArr.length()); i++) {
            JSONObject c = castArr.optJSONObject(i);
            if (c == null) continue;
            String cName = c.optString("name", "").trim();
            if (cName.isEmpty()) continue;
            String ch = c.optString("character", "").trim();
            String profile = c.optString("profile_path", "");
            String avatar = profile.isEmpty() ? "" : IMG_BASE + "/w185" + profile;
            out.add(new CastMember(cName, ch, avatar));
        }
        return out;
    }

    private void loadDiskCache() {
        File f = diskFile;
        if (f == null || !f.isFile() || f.length() < 4) return;
        synchronized (diskLock) {
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) >= 0) buf.write(b, 0, n);
                JSONObject root = new JSONObject(buf.toString(StandardCharsets.UTF_8.name()));
                long now = System.currentTimeMillis();
                java.util.Iterator<String> keys = root.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    long id;
                    try { id = Long.parseLong(k); } catch (NumberFormatException ignored) { continue; }
                    JSONObject entry = root.optJSONObject(k);
                    if (entry == null) continue;
                    boolean hasDetail = entry.optBoolean("hd", false);
                    long savedAt = entry.optLong("t", 0L);
                    long ttl = hasDetail ? DISK_TTL_DETAIL_MS : DISK_TTL_HOME_MS;
                    if (now - savedAt > ttl) continue;
                    List<CastMember> cast = new ArrayList<>();
                    JSONArray ca = entry.optJSONArray("cast");
                    if (ca != null) {
                        for (int i = 0; i < ca.length(); i++) {
                            JSONObject c = ca.optJSONObject(i);
                            if (c != null) {
                                cast.add(new CastMember(c.optString("n", ""), c.optString("c", ""), c.optString("a", "")));
                            }
                        }
                    }
                    Map<Integer, EpisodeArt> eps = new LinkedHashMap<>();
                    JSONArray ea = entry.optJSONArray("eps");
                    if (ea != null) {
                        for (int i = 0; i < ea.length(); i++) {
                            JSONObject e = ea.optJSONObject(i);
                            if (e != null) {
                                int num = e.optInt("no", 0);
                                if (num > 0) {
                                    eps.put(num, new EpisodeArt(num, e.optString("n", ""),
                                            e.optString("o", ""), e.optString("s", ""), e.optInt("r", 0)));
                                }
                            }
                        }
                    }
                    Metadata m = new Metadata(
                            entry.optString("bg", ""),
                            entry.optString("ps", ""),
                            entry.optString("lg", ""),
                            entry.optString("ov", ""),
                            entry.optString("yr", ""),
                            entry.optString("gn", ""),
                            entry.optString("rt", ""),
                            Collections.unmodifiableList(cast),
                            Collections.unmodifiableMap(eps),
                            hasDetail,
                            entry.optInt("sn", 0),
                            entry.optInt("ts", 0),
                            entry.optBoolean("vd", hasDetail));
                    cache.put(id, m);
                    savedAtById.put(id, savedAt);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void saveDiskCacheAsync() {
        File f = diskFile;
        if (f == null || pool.isShutdown()) return;
        pool.execute(() -> {
            synchronized (diskLock) {
                try {
                    List<Map.Entry<Long, Metadata>> list = new ArrayList<>(cache.entrySet());
                    list.sort((a, b) -> Long.compare(
                            savedAtById.getOrDefault(b.getKey(), 0L),
                            savedAtById.getOrDefault(a.getKey(), 0L)));
                    JSONObject root = new JSONObject();
                    int limit = Math.min(DISK_MAX_ENTRIES, list.size());
                    for (int i = 0; i < limit; i++) {
                        long id = list.get(i).getKey();
                        Metadata m = list.get(i).getValue();
                        JSONObject o = new JSONObject();
                        o.put("t", savedAtById.getOrDefault(id, System.currentTimeMillis()));
                        o.put("hd", m.hasDetailContext());
                        o.put("vd", m.verifiedWithDetail());
                        o.put("bg", m.backdropUrl());
                        o.put("ps", m.posterUrl());
                        o.put("lg", m.logoUrl());
                        o.put("ov", m.overview());
                        o.put("yr", m.year());
                        o.put("gn", m.genres());
                        o.put("rt", m.rating());
                        o.put("sn", m.seasonNumber());
                        o.put("ts", m.totalSeasons());
                        if (!m.cast().isEmpty()) {
                            JSONArray ca = new JSONArray();
                            for (CastMember c : m.cast()) {
                                JSONObject co = new JSONObject();
                                co.put("n", c.name());
                                co.put("c", c.character());
                                co.put("a", c.avatarUrl());
                                ca.put(co);
                            }
                            o.put("cast", ca);
                        }
                        if (!m.episodes().isEmpty()) {
                            JSONArray ea = new JSONArray();
                            for (EpisodeArt e : m.episodes().values()) {
                                JSONObject eo = new JSONObject();
                                eo.put("no", e.number());
                                eo.put("n", e.name());
                                eo.put("o", e.overview());
                                eo.put("s", e.stillUrl());
                                eo.put("r", e.runtimeMin());
                                ea.put(eo);
                            }
                            o.put("eps", ea);
                        }
                        root.put(Long.toString(id), o);
                    }
                    File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    //noinspection ResultOfMethodCallIgnored
                    if (!tmp.renameTo(f)) {
                        try (FileOutputStream out = new FileOutputStream(f)) {
                            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                        }
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private JSONObject searchAndRank(String mediaType, String query, int hintYear, String prefCountry, boolean isRemaster) {
        try {
            String enc = URLEncoder.encode(query, StandardCharsets.UTF_8.name());
            JSONObject resp = getJson("/search/" + mediaType + "?language=zh-CN&include_adult=false&query=" + enc);
            JSONArray results = resp != null ? resp.optJSONArray("results") : null;
            if (results == null || results.length() == 0) {
                // 对齐 Apple TV：中文无结果时回退无语言限制检索（兼容纯英文片名）
                resp = getJson("/search/" + mediaType + "?include_adult=false&query=" + enc);
                results = resp != null ? resp.optJSONArray("results") : null;
            }
            if (results == null || results.length() == 0) return null;

            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < Math.min(12, results.length()); i++) {
                JSONObject o = results.optJSONObject(i);
                if (o != null) list.add(o);
            }
            return rankCandidates(list, query, mediaType, hintYear, prefCountry, isRemaster);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 将 TMDB zh-CN 偶发未汉化的英文复合类型名（如 Sci-Fi & Fantasy、War & Politics）统一转换为自然中文并去重。 */
    static String localizeGenres(String rawGenres) {
        if (rawGenres == null || rawGenres.trim().isEmpty()) return "";
        Set<String> out = new LinkedHashSet<>();
        for (String part : rawGenres.split("\\s*/\\s*")) {
            for (String cn : splitAndLocalizeGenre(part)) {
                if (!cn.isEmpty() && out.size() < 3) {
                    out.add(cn);
                }
            }
        }
        return String.join(" / ", out);
    }

    private static List<String> splitAndLocalizeGenre(String raw) {
        if (raw == null) return Collections.emptyList();
        String t = raw.trim();
        if (t.isEmpty()) return Collections.emptyList();
        String lower = t.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "sci-fi & fantasy":
            case "science fiction & fantasy":
                return List.of("科幻", "奇幻");
            case "war & politics":
                return List.of("战争", "政治");
            case "action & adventure":
                return List.of("动作", "冒险");
            case "science fiction":
            case "sci-fi":
                return List.of("科幻");
            case "fantasy":
                return List.of("奇幻");
            case "animation":
                return List.of("动画");
            case "comedy":
                return List.of("喜剧");
            case "drama":
                return List.of("剧情");
            case "crime":
                return List.of("犯罪");
            case "mystery":
                return List.of("悬疑");
            case "thriller":
                return List.of("惊悚");
            case "horror":
                return List.of("恐怖");
            case "romance":
                return List.of("爱情");
            case "family":
                return List.of("家庭");
            case "kids":
                return List.of("儿童");
            case "documentary":
                return List.of("纪录");
            case "reality":
                return List.of("真人秀");
            case "talk":
                return List.of("脱口秀");
            case "soap":
                return List.of("肥皂剧");
            case "news":
                return List.of("新闻");
            case "western":
                return List.of("西部");
            case "history":
                return List.of("历史");
            case "music":
                return List.of("音乐");
            case "war":
                return List.of("战争");
            case "action":
                return List.of("动作");
            case "adventure":
                return List.of("冒险");
            case "tv movie":
                return List.of("电视电影");
            default:
                return List.of(t);
        }
    }

    /** 校验 TMDB 候选标题与查询词的真实相关性，拦截跨年代/无关字面巧合（如「无常录」误配 1969「异常性爱记录」）。 */
    static boolean isRelevantCandidateTitle(String query, String candTitle, String candOrig) {
        String q = normalizeName(query);
        if (q.isEmpty()) return false;
        if (matchesNormalizedTitle(q, normalizeName(candTitle))) return true;
        return matchesNormalizedTitle(q, normalizeName(candOrig));
    }

    private static boolean matchesNormalizedTitle(String q, String cand) {
        if (cand.isEmpty()) return false;
        if (cand.equals(q)) return true;
        int minLen = Math.min(q.length(), cand.length());
        if (minLen >= 2 && (cand.contains(q) || q.contains(cand))) {
            return true;
        }
        if (q.length() >= 3 && cand.length() >= 3) {
            boolean hasBigram = false;
            for (int i = 0; i <= q.length() - 2; i++) {
                if (cand.contains(q.substring(i, i + 2))) {
                    hasBigram = true;
                    break;
                }
            }
            if (!hasBigram) return false;
            int overlap = 0;
            for (int i = 0; i < q.length(); i++) {
                if (cand.indexOf(q.charAt(i)) >= 0) overlap++;
            }
            double dice = (2.0 * overlap) / (q.length() + cand.length());
            return dice >= 0.55;
        }
        return false;
    }

    private static boolean isExactOrContainedTitle(String query, JSONObject candidate, String mediaType) {
        if (candidate == null) return false;
        String q = normalizeName(query);
        if (q.isEmpty()) return false;
        String t = normalizeName("tv".equals(mediaType) ? candidate.optString("name", "") : candidate.optString("title", ""));
        String o = normalizeName("tv".equals(mediaType) ? candidate.optString("original_name", "") : candidate.optString("original_title", ""));
        if (t.equals(q) || o.equals(q)) return true;
        int minT = Math.min(q.length(), t.length());
        if (minT >= 2 && (t.contains(q) || q.contains(t))) return true;
        int minO = Math.min(q.length(), o.length());
        return minO >= 2 && (o.contains(q) || q.contains(o));
    }

    static JSONObject rankCandidates(List<JSONObject> candidates, String query, String mediaType,
                                     int hintYear, String prefCountry) {
        return rankCandidates(candidates, query, mediaType, hintYear, prefCountry, isRemasterTitle(query));
    }

    static JSONObject rankCandidates(List<JSONObject> candidates, String query, String mediaType,
                                     int hintYear, String prefCountry, boolean isRemaster) {
        if (candidates == null || candidates.isEmpty()) return null;
        String qNorm = normalizeName(query);
        boolean concertOrLive = CONCERT_OR_LIVE.matcher(query != null ? query : "").find();
        JSONObject best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < candidates.size(); i++) {
            JSONObject c = candidates.get(i);
            String titleField = "tv".equals(mediaType) ? c.optString("name", "") : c.optString("title", "");
            String origField = "tv".equals(mediaType) ? c.optString("original_name", "") : c.optString("original_title", "");
            String tNorm = normalizeName(titleField);
            String oNorm = normalizeName(origField);

            boolean titleRelevant = isRelevantCandidateTitle(query, titleField, origField);
            String date = "tv".equals(mediaType) ? c.optString("first_air_date", "") : c.optString("release_date", "");
            int candYear = 0;
            if (date.length() >= 4) {
                candYear = safeInt(date.substring(0, 4));
            }
            int votes = c.optInt("vote_count", 0);
            boolean countryMatched = false;
            if (prefCountry != null && !prefCountry.isEmpty()) {
                JSONArray origins = c.optJSONArray("origin_country");
                if (origins != null) {
                    for (int k = 0; k < origins.length(); k++) {
                        if (prefCountry.equalsIgnoreCase(origins.optString(k, ""))) {
                            countryMatched = true;
                            break;
                        }
                    }
                }
            }
            // 跨年代同名异片硬把关：
            // 1) 电影（非重制版/演唱会）：上映年份相差 ≥ 8 年直接拒收，避免 2026 新片误配 1970 西部片或 1987 经典《红楼梦》误配 2018 同名片；
            // 2) 剧集：TMDB 首播晚于片源年份 3 年以上拒收；短泛名（≤3字）非动画剧首播早于片源 8 年以上且地区不符也拒收。
            if (hintYear > 0 && candYear > 0 && !isRemaster && !concertOrLive) {
                int yearDiff = Math.abs(candYear - hintYear);
                if ("movie".equals(mediaType) && yearDiff >= 8) {
                    continue;
                }
                if ("tv".equals(mediaType)) {
                    if (candYear > hintYear + 2) {
                        continue;
                    }
                    if (hintYear - candYear >= 8 && qNorm.length() <= 3 && !countryMatched && !hasAnimationGenreId(c)) {
                        continue;
                    }
                }
            }
            // 标题与查询词毫不相干时，仅放行两类合法情况，拦截无关噪点条目：
            // 1) 地区中文译名差异：年份贴合（±1年）+ 高票（≥10）+ 地区不冲突；
            // 2) 外文片名尚未录中文译名但被 TMDB 别名索引命中的高票大片（如「以他人之名」-> En nombre de otro，434票+高清横幅）。
            boolean hasBackdrop = !c.optString("backdrop_path", "").trim().isEmpty();
            if (!titleRelevant) {
                boolean yearExact = hintYear > 0 && candYear > 0 && Math.abs(candYear - hintYear) <= 1;
                boolean yearCompatible = hintYear <= 0 || candYear <= 0 || Math.abs(candYear - hintYear) <= 2;
                boolean countryConflict = prefCountry != null && !prefCountry.isEmpty()
                        && c.optJSONArray("origin_country") != null && c.optJSONArray("origin_country").length() > 0
                        && !countryMatched;
                boolean foreignAliasHit = containsCjk(query) && !containsCjk(titleField)
                        && hasBackdrop && votes >= 20 && yearCompatible && !countryConflict;
                if (!((yearExact && votes >= 10 && !countryConflict) || foreignAliasHit)) {
                    continue;
                }
            }

            double score = 0.0;
            if (tNorm.equals(qNorm) || oNorm.equals(qNorm)) {
                score += 60.0;
            } else if (tNorm.startsWith(qNorm) || qNorm.startsWith(tNorm)) {
                score += 36.0;
            } else if (tNorm.contains(qNorm) || oNorm.contains(qNorm)) {
                score += 22.0;
            }

            // 未主动搜索「动态漫/合集/总集/解说/花絮」时，重度降权低质量衍生条目（避免动态漫合集无图条目压过正版3D动画）
            if (isUnwantedDerivativeCandidate(query, titleField)) {
                score -= 35.0;
            }

            if (countryMatched) {
                score += 42.0;
            }

            if (hintYear > 0 && candYear > 0) {
                int diff = Math.abs(candYear - hintYear);
                if (diff == 0) score += 26.0;
                else if (diff == 1) score += 14.0;
                else if (diff >= 10) score -= 12.0;
            }

            double pop = c.optDouble("popularity", 0.0);
            score += Math.log1p(Math.max(0, votes)) * 4.5 + Math.log1p(Math.max(0.0, pop)) * 2.0;
            if (hasBackdrop) score += 22.0;
            else if (votes < 5) score -= 20.0;
            if (votes < 3 && i > 0) score -= 18.0;

            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    private static final String[] DERIVATIVE_NOISE_WORDS = {"动态漫", "合集", "总集", "解说", "花絮", "幕后"};

    private static boolean isUnwantedDerivativeCandidate(String query, String candTitle) {
        if (candTitle == null || candTitle.isEmpty()) return false;
        String q = query != null ? query : "";
        for (String w : DERIVATIVE_NOISE_WORDS) {
            if (candTitle.contains(w) && !q.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnimationGenreId(JSONObject candidate) {
        if (candidate == null) return false;
        JSONArray gids = candidate.optJSONArray("genre_ids");
        if (gids == null) return false;
        for (int i = 0; i < gids.length(); i++) {
            if (gids.optInt(i, -1) == 16) return true;
        }
        return false;
    }

    private static boolean containsCjk(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x4E00 && ch <= 0x9FFF) return true;
        }
        return false;
    }

    static String extractPreferredCountryCode(String title, String tags) {
        String text = (title != null ? title : "") + " " + (tags != null ? tags : "");
        if (text.contains("美版") || text.contains("美国") || text.contains("美剧")) return "US";
        if (text.contains("英版") || text.contains("英国") || text.contains("英剧")) return "GB";
        if (text.contains("日版") || text.contains("日本") || text.contains("日剧") || text.contains("日漫")) return "JP";
        if (text.contains("韩版") || text.contains("韩国") || text.contains("韩剧")) return "KR";
        if (text.contains("港版") || text.contains("香港") || text.contains("港剧")) return "HK";
        if (text.contains("台版") || text.contains("台湾") || text.contains("台剧")) return "TW";
        if (text.contains("加拿大")) return "CA";
        if (text.contains("法版") || text.contains("法国")) return "FR";
        if (text.contains("中国大陆") || text.contains("国产") || text.contains("内地")) return "CN";
        return "";
    }

    static boolean isStrongTmdbMatch(JSONObject candidate) {
        if (candidate == null) return false;
        String bg = candidate.optString("backdrop_path", "").trim();
        return !bg.isEmpty() && candidate.optInt("vote_count", 0) >= 5;
    }

    static boolean isUsableCandidate(JSONObject candidate) {
        if (candidate == null) return false;
        String bg = candidate.optString("backdrop_path", "").trim();
        return !bg.isEmpty() || candidate.optInt("vote_count", 0) >= 2;
    }

    static boolean isRemasterTitle(String rawTitle) {
        return rawTitle != null && REMASTER_TITLE.matcher(rawTitle).find();
    }

    /** 带年份校验的强命中判定：防止 2026 新播剧集在首查电影时被 2001 同名老电影提前截断。 */
    static boolean isStrongTmdbMatch(JSONObject candidate, String mediaType, int hintYear, int seasonHint) {
        return isStrongTmdbMatch(candidate, mediaType, hintYear, seasonHint, false);
    }

    static boolean isStrongTmdbMatch(JSONObject candidate, String mediaType, int hintYear,
                                     int seasonHint, boolean isRemaster) {
        if (!isStrongTmdbMatch(candidate)) return false;
        if (hintYear <= 0) return true;
        int candYear = candidateYear(candidate, mediaType);
        if (candYear <= 0) return true;
        if (isRemaster && candYear <= hintYear) {
            return true;
        }
        if ("tv".equals(mediaType) && seasonHint >= 2) {
            return candYear <= hintYear + 1;
        }
        return Math.abs(candYear - hintYear) <= 2;
    }

    static double candidateQualityScore(JSONObject candidate) {
        if (candidate == null) return Double.NEGATIVE_INFINITY;
        String bg = candidate.optString("backdrop_path", "").trim();
        int votes = Math.max(0, candidate.optInt("vote_count", 0));
        double pop = Math.max(0.0, candidate.optDouble("popularity", 0.0));
        return (!bg.isEmpty() ? 50.0 : 0.0)
                + (votes >= 2 ? 25.0 : 0.0)
                + Math.log1p(votes) * 6.0
                + Math.log1p(pop) * 2.0;
    }

    /** 跨电影/剧集类型综合评分：纳入年份贴合度，避免高票老电影压过重启新剧，也避免无图低票重制占位条目压过高分原版。 */
    static double candidateCrossTypeScore(JSONObject candidate, String mediaType, int hintYear,
                                          int seasonHint, boolean isPrimary) {
        return candidateCrossTypeScore(candidate, mediaType, hintYear, seasonHint, isPrimary, false);
    }

    static double candidateCrossTypeScore(JSONObject candidate, String mediaType, int hintYear,
                                          int seasonHint, boolean isPrimary, boolean isRemaster) {
        if (candidate == null) return Double.NEGATIVE_INFINITY;
        double score = candidateQualityScore(candidate) + (isPrimary ? 18.0 : 0.0);
        if (hintYear > 0) {
            int candYear = candidateYear(candidate, mediaType);
            if (candYear > 0) {
                boolean weakNoBackdropStub = candidate.optString("backdrop_path", "").trim().isEmpty()
                        && candidate.optInt("vote_count", 0) < 5;
                if (isRemaster && candYear <= hintYear) {
                    score += weakNoBackdropStub ? 10.0 : 25.0;
                } else if ("tv".equals(mediaType) && seasonHint >= 2) {
                    if (candYear <= hintYear) score += 20.0;
                    else if (candYear > hintYear + 1) score -= 55.0;
                } else {
                    int diff = Math.abs(candYear - hintYear);
                    if (diff == 0) score += weakNoBackdropStub ? 15.0 : 55.0;
                    else if (diff == 1) score += weakNoBackdropStub ? 10.0 : 35.0;
                    else if (diff == 2) score += weakNoBackdropStub ? 5.0 : 15.0;
                    else if (diff >= 10) score -= 75.0;
                    else if (diff >= 5) score -= 45.0;
                }
            }
        }
        return score;
    }

    private static int candidateYear(JSONObject candidate, String mediaType) {
        if (candidate == null) return 0;
        String date = "tv".equals(mediaType)
                ? candidate.optString("first_air_date", "")
                : candidate.optString("release_date", "");
        if (date.length() >= 4) {
            int y = safeInt(date.substring(0, 4));
            if (y >= 1900 && y <= 2100) return y;
        }
        return 0;
    }

    static boolean isCollectionOrSpecialTitle(String rawTitle) {
        return rawTitle != null && NON_SEASON_TITLE.matcher(rawTitle).find();
    }

    static int parseTrailingSeasonNumber(String rawTitle) {
        if (rawTitle == null || isCollectionOrSpecialTitle(rawTitle)) return 0;
        String cleaned = rawTitle.replaceAll("(?:19|20)\\d{2}$", "").trim();
        Matcher m = SEASON_TRAILING_NUM.matcher(cleaned);
        if (m.find()) {
            int val = safeInt(m.group(1));
            if (val >= 1 && val <= 40) return val;
        }
        return 0;
    }

    /** 统一推断剧集季号：显式季号 → 尾缀数字（如「模范出租车2/3」「超级飞侠17」，须 ≤ TMDB 总季数）→ 多季剧未标季号默认第 1 季。 */
    static int resolveEffectiveSeasonNumber(String rawTitle, String chosenType, int totalSeasons) {
        int explicit = parseSeasonNumber(rawTitle);
        if (explicit > 0) return explicit;
        if (!"tv".equals(chosenType) || totalSeasons < 2 || isCollectionOrSpecialTitle(rawTitle)) {
            return 0;
        }
        int trailing = parseTrailingSeasonNumber(rawTitle);
        if (trailing >= 1 && trailing <= totalSeasons) {
            return trailing;
        }
        return 1;
    }

    static List<String> fallbackSearchCandidates(String rawTitle) {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return Collections.emptyList();
        Set<String> out = new LinkedHashSet<>();
        String base = cleanOnlineTitle(rawTitle);
        if (!base.isEmpty()) out.add(base);

        // 去掉尾缀四位年份（如「遮天2023」 -> 「遮天」）
        String noTrailingYear = base.replaceAll("(?:19|20)\\d{2}$", "").trim();
        if (noTrailingYear.length() >= 2) out.add(noTrailingYear);

        // 去掉“之xxx”副标题（例如“超级飞侠20之星核危机下” -> “超级飞侠”）
        String noZhi = base.replaceAll("之[^\\s]+$", "").replaceAll("[0-9]+$", "").trim();
        if (noZhi.length() >= 2) out.add(noZhi);

        // 去掉「年份 + 圣诞特辑/特别篇/纪念演出」、综艺地区副篇（如「奔跑吧大湾区篇」->「奔跑吧」）或「TV未放送第13话/OVA」后缀
        String noSpecialTail = base
                .replaceAll("(?i)\\s*(?:(?:19|20)\\d{2}\\s*)?(?:圣诞|新春|新年|春节|万圣节)?(?:特别篇|特辑|特别节目|番外篇?|纪念演出|演唱会)$", "")
                .replaceAll("(?i)\\s*(?:TV)?(?:未放送|未播|OVA|OAD|SP)(?:第?\\d+[集话話期])?$", "")
                .replaceAll("(?i)\\s*\\d+周年(?:纪念)?(?:演出|演唱会|特别篇|特辑)?$", "")
                .replaceAll("(?<=[\\u4E00-\\u9FFF]{3})(?:大湾区|生态|黄河|丝路|茶马古道|共同富裕|新疆|西藏|海南|云南|川渝|东北|江南|海外|国际|少年|青春)篇$", "")
                .trim();
        if (noSpecialTail.length() >= 2) out.add(noSpecialTail);

        // 循环剥离复合后缀（如「大主宰年番合集篇」 -> 「大主宰年番」 -> 「大主宰」、「雪中悍刀行动画版」 -> 「雪中悍刀行」）
        String cur = noTrailingYear;
        for (int i = 0; i < 4; i++) {
            String next = cur.replaceAll(
                    "(?:合集篇|总集篇|合集|年番|大电影\\d*|剧场版|圣诞特别篇|圣诞特辑|特别篇|特别版|特别节目|特辑|番外篇|纯享版|加更版|精编版|完整版|重制版|动态漫|动画版|真人版|剧集版|美剧版|英剧版|韩剧版|日剧版|网剧版|电视版|剧版|电影版|影版|3D版|全集|精选|上下部|[上下])$",
                    "").trim();
            if (next.equals(cur) || next.length() < 2) break;
            out.add(next);
            String nextNoYear = next.replaceAll("(?:19|20)\\d{2}$", "").trim();
            if (nextNoYear.length() >= 2) out.add(nextNoYear);
            String nextNoDigits = next.replaceAll("[0-9]+$", "").trim();
            if (nextNoDigits.length() >= 2) out.add(nextNoDigits);
            cur = next;
        }

        int colon = Math.max(base.indexOf('：'), base.indexOf(':'));
        if (colon >= 2) {
            String left = base.substring(0, colon).trim();
            if (left.length() >= 2) out.add(left);
        }

        // 重制番/翻拍剧常见「新/新版/全新」前缀兜底（放在原片名之后，绝不影响《新世纪福音战士》《新闻女王》等原生带「新」片名）
        addPrefixStrippedCandidate(out, noTrailingYear);
        if (!cur.equals(noTrailingYear)) {
            addPrefixStrippedCandidate(out, cur);
        }
        return new ArrayList<>(out);
    }

    private static void addPrefixStrippedCandidate(Set<String> out, String candidate) {
        if (candidate == null || candidate.length() < 4) return;
        String trimmed = candidate.trim();
        if (trimmed.startsWith("新版") || trimmed.startsWith("全新")) {
            String rem = trimmed.substring(2).replaceFirst("^[\\s·:：\\-—]+", "").trim();
            if (rem.length() >= 2) out.add(rem);
            return;
        }
        if (trimmed.startsWith("重制版")) {
            String rem = trimmed.substring(3).replaceFirst("^[\\s·:：\\-—]+", "").trim();
            if (rem.length() >= 2) out.add(rem);
            return;
        }
        if (trimmed.startsWith("新") && !trimmed.startsWith("新世纪")) {
            char next = trimmed.charAt(1);
            // 排除中文固定复合词（新闻/新年/新娘/新婚/新生/新手/新星/新兵/新秀/新月/新锐/新疆/新加/新西/新德）
            if ("闻年娘婚生手星兵秀月锐疆加西德".indexOf(next) >= 0) return;
            String rem = trimmed.substring(1).replaceFirst("^[\\s·:：\\-—]+", "").trim();
            if (rem.length() >= 3) out.add(rem);
        }
    }

    static String cleanOnlineTitle(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = SEASON_CN.matcher(s).replaceAll("");
        s = SEASON_EN.matcher(s).replaceAll("");
        s = s.replaceAll("(?i)\\s*(?:普通话版?|国语版?|粤语版?|英语版?|英文原版|英文版|中文版?|中配版?|双语版?|泰语版?|日语版?|韩语版?|原声版?|配音版?|中字|未删减版?|美版|英版|日版|韩版|4K|HD|BD)$", "");
        s = s.replaceAll("[（(][^）)]*[）)]", " ");
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? raw.trim() : s;
    }

    static int parseSeasonNumber(String raw) {
        if (raw == null) return 0;
        Matcher mCn = SEASON_CN.matcher(raw);
        if (mCn.find()) return parseChineseOrArabicNumber(mCn.group(1));
        Matcher mEn = SEASON_EN.matcher(raw);
        if (mEn.find()) {
            try { return Integer.parseInt(mEn.group(1)); } catch (Exception ignored) {}
        }
        return 0;
    }

    static int parseYear(String raw) {
        if (raw == null) return 0;
        Matcher m = YEAR_RE.matcher(raw);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
        }
        return 0;
    }

    /** 提取单集数字编号：支持 第01集、第十二集、S05E01、EP12、05 高清；排除日期型期号（如 20261125）。 */
    static int extractEpisodeNumber(String label) {
        if (label == null) return 0;
        String s = label.trim();
        if (s.isEmpty() || EP_DATE.matcher(s).find()) return 0;

        Matcher m = EP_SE.matcher(s);
        if (m.find()) return safeInt(m.group(1));
        m = EP_CN_NUM.matcher(s);
        if (m.find()) return safeInt(m.group(1));
        m = EP_RANGE_PLAIN.matcher(s);
        if (m.find()) return safeInt(m.group(1));
        m = EP_CN_HAN.matcher(s);
        if (m.find()) return parseChineseOrArabicNumber(m.group(1));
        m = EP_EN.matcher(s);
        if (m.find()) return safeInt(m.group(1));
        m = EP_LEAD_NUM.matcher(s);
        if (m.find()) return safeInt(m.group(1));
        return 0;
    }

    static int parseChineseOrArabicNumber(String token) {
        if (token == null || token.isEmpty()) return 0;
        if (token.matches("\\d+")) return safeInt(token);
        Map<Character, Integer> digits = new HashMap<>();
        digits.put('零', 0); digits.put('一', 1); digits.put('二', 2); digits.put('两', 2);
        digits.put('三', 3); digits.put('四', 4); digits.put('五', 5); digits.put('六', 6);
        digits.put('七', 7); digits.put('八', 8); digits.put('九', 9);
        int total = 0;
        int cur = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '百') {
                total += Math.max(1, cur) * 100;
                cur = 0;
            } else if (c == '十') {
                total += Math.max(1, cur) * 10;
                cur = 0;
            } else if (digits.containsKey(c)) {
                cur = digits.get(c);
            }
        }
        return total + cur;
    }

    private static int safeInt(String s) {
        try { return Integer.parseInt(s); } catch (Exception ignored) { return 0; }
    }

    static boolean matchesSeriesHint(String text) {
        return text != null && !text.isEmpty() && SERIES_HINT_RE.matcher(text).find();
    }

    /**
     * 按多线路共识判断片源分集列表是否属于真实剧集/综艺分集：
     * - 识别数字集号（第1集/第01集/S01E01/EP01/01）及日期期号（20261125）；
     * - 排除电影双音轨/多画质版本（如 ['HD中字', 'HD国语']、['1080P', '4K']、['HD全集']）；
     * - 要求多数线路一致认定为分集，避免电影 20+ 条正常正片线路中混入 1 条误标「第01集」或串采集多集的异常线路，
     *   把《奥德赛》《小鬼当家》《功夫女足》《泥面人》等电影误判为剧集。
     */
    static boolean hasSeriesEpisodes(Catalog.Detail detail) {
        if (detail == null || detail.lines() == null) return false;
        int multiSeriesLines = 0;
        int singleNumberedLines = 0;
        int movieLines = 0;
        for (Catalog.Line l : detail.lines()) {
            List<Catalog.Episode> eps = l.episodes();
            if (eps == null || eps.isEmpty()) continue;
            int numberedCount = 0;
            int dateEpisodeCount = 0;
            for (Catalog.Episode ep : eps) {
                String name = ep != null && ep.name() != null ? ep.name().trim() : "";
                if (name.isEmpty()) continue;
                if (extractEpisodeNumber(name) > 0) {
                    numberedCount++;
                } else if (EP_DATE.matcher(name).find()) {
                    dateEpisodeCount++;
                }
            }
            if (numberedCount >= 2 || dateEpisodeCount >= 2) {
                multiSeriesLines++;
            } else if (eps.size() == 1 && numberedCount == 1) {
                singleNumberedLines++;
            } else {
                movieLines++;
            }
        }
        if (multiSeriesLines > 0) {
            return multiSeriesLines >= movieLines;
        }
        return singleNumberedLines > 0 && singleNumberedLines > movieLines;
    }

    static boolean inferSeries(Catalog.Title title, Catalog.Detail detail, int seasonNum) {
        if (seasonNum > 0) return true;
        if (detail != null) {
            if (hasSeriesEpisodes(detail)) return true;
            if (matchesSeriesHint(detail.tags())) return true;
            // detail 已明确只含单集正片/双音轨画质版本且无剧集标签时，按电影处理
            if (!detail.lines().isEmpty()) return false;
        }
        String sub = title != null && title.subtitle() != null ? title.subtitle() : "";
        return matchesSeriesHint(sub);
    }

    private static String pickBestLogo(JSONObject images) {
        if (images == null) return "";
        JSONArray logos = images.optJSONArray("logos");
        if (logos == null || logos.length() == 0) return "";
        String zh = "", en = "", any = "";
        for (int i = 0; i < logos.length(); i++) {
            JSONObject l = logos.optJSONObject(i);
            if (l == null) continue;
            String path = l.optString("file_path", "");
            if (path.isEmpty() || path.endsWith(".svg")) continue;
            String lang = l.optString("iso_639_1", "");
            if ("zh".equalsIgnoreCase(lang) && zh.isEmpty()) zh = path;
            else if ("en".equalsIgnoreCase(lang) && en.isEmpty()) en = path;
            else if (any.isEmpty()) any = path;
        }
        String chosen = !zh.isEmpty() ? zh : (!en.isEmpty() ? en : any);
        return chosen.isEmpty() ? "" : IMG_BASE + "/w500" + chosen;
    }

    /** 规范化片名用于精准比对：先将罗马数字（Ⅰ–Ⅹ、汉字夹持的 II/III/IV）与全角数字统一为阿拉伯数字，解决「斗罗大陆2」与「斗罗大陆Ⅱ」无法匹配的问题。 */
    static String normalizeName(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case 'Ⅰ': case 'ⅰ': sb.append('1'); break;
                case 'Ⅱ': case 'ⅱ': sb.append('2'); break;
                case 'Ⅲ': case 'ⅲ': sb.append('3'); break;
                case 'Ⅳ': case 'ⅳ': sb.append('4'); break;
                case 'Ⅴ': case 'ⅴ': sb.append('5'); break;
                case 'Ⅵ': case 'ⅵ': sb.append('6'); break;
                case 'Ⅶ': case 'ⅶ': sb.append('7'); break;
                case 'Ⅷ': case 'ⅷ': sb.append('8'); break;
                case 'Ⅸ': case 'ⅸ': sb.append('9'); break;
                case 'Ⅹ': case 'ⅹ': sb.append("10"); break;
                default: sb.append(ch); break;
            }
        }
        String norm = java.text.Normalizer.normalize(sb.toString(), java.text.Normalizer.Form.NFKC);
        norm = norm.replaceAll("(?<=[\\u4E00-\\u9FFF])III(?=$|[\\u4E00-\\u9FFF\\s:：·])", "3");
        norm = norm.replaceAll("(?<=[\\u4E00-\\u9FFF])II(?=$|[\\u4E00-\\u9FFF\\s:：·])", "2");
        norm = norm.replaceAll("(?<=[\\u4E00-\\u9FFF])IV(?=$|[\\u4E00-\\u9FFF\\s:：·])", "4");
        return norm.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    List<String> orderedApiBases() {
        List<String> out = new ArrayList<>(TMDB_BASES.length);
        String pref = preferredBase;
        if (pref != null && !pref.isEmpty()) out.add(pref);
        for (String base : TMDB_BASES) {
            if (!out.contains(base)) out.add(base);
        }
        return out;
    }

    private JSONObject getJson(String pathWithQuery) {
        String sep = pathWithQuery.contains("?") ? "&" : "?";
        for (String base : orderedApiBases()) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(base + pathWithQuery + sep + "api_key=" + apiKey);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(6500);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", Catalog.USER_AGENT);
                int code = conn.getResponseCode();
                if (code == 404) {
                    preferredBase = base;
                    return null;
                }
                if (code != 200) continue;
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                    JSONObject parsed = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
                    preferredBase = base;
                    return parsed;
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private void loadRatingDiskCache() {
        File f = ratingDiskFile;
        if (f == null || !f.isFile() || f.length() < 4) return;
        synchronized (ratingDiskLock) {
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) >= 0) buf.write(b, 0, n);
                JSONObject root = new JSONObject(buf.toString(StandardCharsets.UTF_8.name()));
                long now = System.currentTimeMillis();
                java.util.Iterator<String> keys = root.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    long id;
                    try { id = Long.parseLong(k); } catch (NumberFormatException ignored) { continue; }
                    JSONObject o = root.optJSONObject(k);
                    if (o == null) continue;
                    RatingEntry entry = new RatingEntry(o.optLong("t", 0L), o.optString("r", ""));
                    if (!isRatingEntryExpired(entry, now)) {
                        ratingCache.put(id, entry);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void scheduleRatingDiskSave() {
        File f = ratingDiskFile;
        if (f == null || ratingPool.isShutdown()) return;
        if (!ratingSaveScheduled.compareAndSet(false, true)) return;
        ratingPool.execute(() -> {
            try {
                Thread.sleep(1800L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                ratingSaveScheduled.set(false);
            }
            saveRatingDiskCacheNow();
        });
    }

    private void saveRatingDiskCacheNow() {
        File f = ratingDiskFile;
        if (f == null) return;
        synchronized (ratingDiskLock) {
            try {
                List<Map.Entry<Long, RatingEntry>> list = new ArrayList<>(ratingCache.entrySet());
                list.sort((a, b) -> Long.compare(b.getValue().savedAtMs(), a.getValue().savedAtMs()));
                JSONObject root = new JSONObject();
                int limit = Math.min(RATING_DISK_MAX_ENTRIES, list.size());
                for (int i = 0; i < limit; i++) {
                    Map.Entry<Long, RatingEntry> e = list.get(i);
                    JSONObject o = new JSONObject();
                    o.put("t", e.getValue().savedAtMs());
                    o.put("r", e.getValue().rating());
                    root.put(Long.toString(e.getKey()), o);
                }
                File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                if (!tmp.renameTo(f)) {
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } catch (Exception ignored) {
            }
        }
    }

    void close() {
        pool.shutdownNow();
        ratingPool.shutdownNow();
    }
}
