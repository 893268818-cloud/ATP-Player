package app.atp.player.androidtv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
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
    private static final Pattern YEAR_RE = Pattern.compile("\\b((?:19|20)\\d{2})\\b");
    private static final Pattern EP_SE = Pattern.compile("S\\d{1,2}E0*([1-9]\\d{0,3})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_CN_NUM = Pattern.compile("第\\s*0*([1-9]\\d{0,3})\\s*[集话話回期]");
    private static final Pattern EP_CN_HAN = Pattern.compile("第\\s*([一二三四五六七八九十百零两]{1,5})\\s*[集话話回]");
    private static final Pattern EP_EN = Pattern.compile("\\b(?:ep(?:isode)?|e)\\s*0*([1-9]\\d{0,3})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_LEAD_NUM = Pattern.compile("^0*([1-9]\\d{0,3})(?:\\s|$|[._\\-·（(])");
    private static final Pattern EP_DATE = Pattern.compile("(?:19|20)\\d{6}");

    record CastMember(String name, String character, String avatarUrl) {}

    record EpisodeArt(int number, String name, String overview, String stillUrl, int runtimeMin) {}

    record Metadata(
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

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Map<Long, Metadata> cache = new ConcurrentHashMap<>();
    private final String apiKey;
    private volatile String preferredBase = TMDB_BASES[0];

    OnlineMetadataEnricher(String apiKey) {
        this.apiKey = apiKey != null ? apiKey.trim() : "";
    }

    boolean isEnabled() {
        return !apiKey.isEmpty();
    }

    Metadata peekCache(long titleId) {
        return cache.get(titleId);
    }

    /** 首页聚光灯/继续观看轻量预热：仅取背景图、Logo、简介，标记 hasDetailContext=false，防止污染详情页剧照。 */
    void enrichForHome(Catalog.Title title, Consumer<Metadata> callback) {
        if (!isEnabled() || title == null) return;
        Metadata existing = cache.get(title.id());
        if (existing != null) {
            callback.accept(existing);
            return;
        }
        pool.execute(() -> {
            try {
                Metadata meta = fetch(title, null, false);
                if (meta != null) {
                    // 仅在尚无完整详情缓存时写入
                    cache.putIfAbsent(title.id(), meta);
                    callback.accept(cache.getOrDefault(title.id(), meta));
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** 详情页完整增强：强制携带 detail 上下文拉取季集剧照与演职员，覆盖首页轻量缓存。 */
    void enrich(Catalog.Title title, Catalog.Detail detail, Consumer<Metadata> callback) {
        if (!isEnabled() || title == null) return;
        Metadata existing = cache.get(title.id());
        if (existing != null && existing.hasDetailContext()) {
            callback.accept(existing);
            return;
        }
        pool.execute(() -> {
            try {
                Metadata meta = fetch(title, detail, true);
                if (meta != null) {
                    cache.put(title.id(), meta);
                    callback.accept(meta);
                }
            } catch (Exception ignored) {
            }
        });
    }

    private Metadata fetch(Catalog.Title title, Catalog.Detail detail, boolean includeDetailContext) {
        String rawName = title.name();
        String tags = detail != null ? detail.tags() : "";
        int seasonNum = parseSeasonNumber(rawName);
        int hintYear = parseYear(rawName + " " + title.subtitle() + " " + tags);
        String prefCountry = extractPreferredCountryCode(rawName, tags);
        boolean isSeries = inferSeries(title, detail, seasonNum);

        List<String> queries = fallbackSearchCandidates(rawName);
        JSONObject best = null;
        String chosenType = isSeries ? "tv" : "movie";

        for (String q : queries) {
            if (isSeries) {
                JSONObject tv = searchAndRank("tv", q, hintYear, prefCountry);
                if (tv != null) {
                    best = tv;
                    chosenType = "tv";
                    break;
                }
                JSONObject mv = searchAndRank("movie", q, hintYear, prefCountry);
                if (mv != null) {
                    best = mv;
                    chosenType = "movie";
                    break;
                }
            } else {
                JSONObject mv = searchAndRank("movie", q, hintYear, prefCountry);
                if (mv != null) {
                    best = mv;
                    chosenType = "movie";
                    break;
                }
                JSONObject tv = searchAndRank("tv", q, hintYear, prefCountry);
                if (tv != null) {
                    best = tv;
                    chosenType = "tv";
                    break;
                }
            }
        }
        if (best == null) return null;

        int tmdbId = best.optInt("id", 0);
        if (tmdbId <= 0) return null;

        String append = includeDetailContext ? "images,credits" : "images";
        JSONObject info = getJson("/" + chosenType + "/" + tmdbId
                + "?language=zh-CN&include_image_language=zh,en,null&append_to_response=" + append);
        if (info == null) info = best;

        String backdropPath = info.optString("backdrop_path", best.optString("backdrop_path", ""));
        String backdropUrl = backdropPath.isEmpty() ? "" : IMG_BASE + "/w1280" + backdropPath;
        String logoUrl = pickBestLogo(info.optJSONObject("images"));

        String overview = info.optString("overview", best.optString("overview", "")).trim();
        String date = "tv".equals(chosenType)
                ? info.optString("first_air_date", best.optString("first_air_date", ""))
                : info.optString("release_date", best.optString("release_date", ""));
        String year = date.length() >= 4 ? date.substring(0, 4) : (hintYear > 0 ? String.valueOf(hintYear) : "");

        StringBuilder genresSb = new StringBuilder();
        JSONArray gArr = info.optJSONArray("genres");
        if (gArr != null) {
            for (int i = 0; i < Math.min(3, gArr.length()); i++) {
                String gName = gArr.optJSONObject(i) != null ? gArr.optJSONObject(i).optString("name", "") : "";
                if (!gName.isEmpty()) {
                    if (genresSb.length() > 0) genresSb.append(" / ");
                    genresSb.append(gName);
                }
            }
        }

        double voteAvg = info.optDouble("vote_average", best.optDouble("vote_average", 0.0));
        String rating = (voteAvg >= 1.0 && voteAvg <= 10.0)
                ? String.format(Locale.US, "%.1f", voteAvg) : "";

        List<CastMember> cast = new ArrayList<>();
        if (includeDetailContext) {
            JSONObject credits = info.optJSONObject("credits");
            JSONArray castArr = credits != null ? credits.optJSONArray("cast") : null;
            if (castArr != null) {
                for (int i = 0; i < Math.min(14, castArr.length()); i++) {
                    JSONObject c = castArr.optJSONObject(i);
                    if (c == null) continue;
                    String cName = c.optString("name", "").trim();
                    if (cName.isEmpty()) continue;
                    String ch = c.optString("character", "").trim();
                    String profile = c.optString("profile_path", "");
                    String avatar = profile.isEmpty() ? "" : IMG_BASE + "/w185" + profile;
                    cast.add(new CastMember(cName, ch, avatar));
                }
            }
        }

        Map<Integer, EpisodeArt> episodes = new LinkedHashMap<>();
        if (includeDetailContext && "tv".equals(chosenType)) {
            int targetSeason = seasonNum > 0 ? seasonNum : 1;
            JSONObject sJson = getJson("/tv/" + tmdbId + "/season/" + targetSeason + "?language=zh-CN");
            if (sJson == null && targetSeason != 1) {
                sJson = getJson("/tv/" + tmdbId + "/season/1?language=zh-CN");
            }
            JSONArray epArr = sJson != null ? sJson.optJSONArray("episodes") : null;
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
                logoUrl,
                overview,
                year,
                genresSb.toString(),
                rating,
                Collections.unmodifiableList(cast),
                Collections.unmodifiableMap(episodes),
                includeDetailContext);
    }

    private JSONObject searchAndRank(String mediaType, String query, int hintYear, String prefCountry) {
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
            return rankCandidates(list, query, mediaType, hintYear, prefCountry);
        } catch (Exception ignored) {
            return null;
        }
    }

    static JSONObject rankCandidates(List<JSONObject> candidates, String query, String mediaType,
                                     int hintYear, String prefCountry) {
        if (candidates == null || candidates.isEmpty()) return null;
        String qNorm = normalizeName(query);
        JSONObject best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < candidates.size(); i++) {
            JSONObject c = candidates.get(i);
            String titleField = "tv".equals(mediaType) ? c.optString("name", "") : c.optString("title", "");
            String origField = "tv".equals(mediaType) ? c.optString("original_name", "") : c.optString("original_title", "");
            String tNorm = normalizeName(titleField);
            String oNorm = normalizeName(origField);

            double score = 0.0;
            if (tNorm.equals(qNorm) || oNorm.equals(qNorm)) {
                score += 60.0;
            } else if (tNorm.startsWith(qNorm) || qNorm.startsWith(tNorm)) {
                score += 36.0;
            } else if (tNorm.contains(qNorm)) {
                score += 22.0;
            }

            if (prefCountry != null && !prefCountry.isEmpty()) {
                JSONArray origins = c.optJSONArray("origin_country");
                boolean matched = false;
                if (origins != null) {
                    for (int k = 0; k < origins.length(); k++) {
                        if (prefCountry.equalsIgnoreCase(origins.optString(k, ""))) {
                            matched = true;
                            break;
                        }
                    }
                }
                if (matched) score += 42.0;
            }

            String date = "tv".equals(mediaType) ? c.optString("first_air_date", "") : c.optString("release_date", "");
            if (hintYear > 0 && date.length() >= 4) {
                try {
                    int y = Integer.parseInt(date.substring(0, 4));
                    int diff = Math.abs(y - hintYear);
                    if (diff == 0) score += 26.0;
                    else if (diff == 1) score += 14.0;
                    else if (diff >= 10) score -= 12.0;
                } catch (Exception ignored) {
                }
            }

            int votes = c.optInt("vote_count", 0);
            double pop = c.optDouble("popularity", 0.0);
            score += Math.log1p(Math.max(0, votes)) * 4.5 + Math.log1p(Math.max(0.0, pop)) * 2.0;
            if (!c.optString("backdrop_path", "").isEmpty()) score += 8.0;
            if (votes < 3 && i > 0) score -= 18.0;

            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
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

    static List<String> fallbackSearchCandidates(String rawTitle) {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return Collections.emptyList();
        Set<String> out = new LinkedHashSet<>();
        String base = cleanOnlineTitle(rawTitle);
        if (!base.isEmpty()) out.add(base);

        // 去掉“之xxx”副标题（例如“超级飞侠20之星核危机下” -> “超级飞侠”）
        String noZhi = base.replaceAll("之[^\\s]+$", "").replaceAll("[0-9]+$", "").trim();
        if (noZhi.length() >= 2) out.add(noZhi);

        String noTrailingPart = base.replaceAll("(?:大电影\\d*|剧场版|特别篇|番外篇|上下部|[上下])$", "").trim();
        if (noTrailingPart.length() >= 2) out.add(noTrailingPart);

        int colon = Math.max(base.indexOf('：'), base.indexOf(':'));
        if (colon >= 2) {
            String left = base.substring(0, colon).trim();
            if (left.length() >= 2) out.add(left);
        }
        return new ArrayList<>(out);
    }

    static String cleanOnlineTitle(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = SEASON_CN.matcher(s).replaceAll("");
        s = SEASON_EN.matcher(s).replaceAll("");
        s = s.replaceAll("(?:国语版?|粤语版?|英语版?|英文原版|英文版|中字|双语|未删减版?|美版|英版|日版|韩版|4K|HD|BD)$", "");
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

    private static boolean inferSeries(Catalog.Title title, Catalog.Detail detail, int seasonNum) {
        if (seasonNum > 0) return true;
        if (detail != null) {
            for (Catalog.Line l : detail.lines()) {
                if (l.episodes().size() > 1) return true;
            }
        }
        String sub = title.subtitle() != null ? title.subtitle() : "";
        return sub.contains("集") || sub.contains("期") || sub.contains("更新");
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

    private static String normalizeName(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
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

    void close() {
        pool.shutdownNow();
    }
}
