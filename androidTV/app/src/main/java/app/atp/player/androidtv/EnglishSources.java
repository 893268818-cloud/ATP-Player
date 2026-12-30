package app.atp.player.androidtv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 免登录直连的英文动漫/影视补充片源（完整对齐 Apple TV EnglishSources.swift）：
 * - Internet Archive 公开英文原声少儿动画（海底小纵队 S1~S4 + 登陆冒险 英文版）；
 * - 公开苹果 CMS 英文片源接口（modu / guangsu / subo）并行搜索、4 分钟结果缓存 + 详情预缓存；
 * - 严格按片名 `Catalog.Title.isEnglishTitle(name)` 过滤，避免把中文配音片误标成英文版，
 *   并自动丢弃已知失效的 guangsuimage 404 图床，由同季/同系列竖版海报无缝补全。
 */
final class EnglishSources {
    private EnglishSources() {}

    record ArchiveEntry(
            long id,
            String remoteId,
            String identifier,
            String seasonPrefix,
            String name,
            String subtitle,
            String synopsis,
            String tags,
            String[] aliases,
            String poster
    ) {
        Catalog.Title asTitle() {
            return new Catalog.Title(id, name, poster, subtitle, "", "archive:" + remoteId);
        }

        boolean matches(String rawQuery) {
            if (rawQuery == null || rawQuery.trim().isEmpty()) return false;
            String base = SearchResultSorter.strippedBaseQuery(rawQuery);
            String q = SearchResultSorter.compact(base);
            if (q.isEmpty()) return SearchResultSorter.prefersEnglish(rawQuery);
            if (matchesSingleToken(q)) return true;
            String[] tokens = base.split("\\s+");
            if (tokens.length > 1) {
                int nonEmpty = 0;
                for (String tok : tokens) {
                    String tk = SearchResultSorter.compact(tok);
                    if (tk.isEmpty()) continue;
                    nonEmpty++;
                    if (!matchesSingleToken(tk)) return false;
                }
                return nonEmpty > 1;
            }
            return false;
        }

        private boolean matchesSingleToken(String token) {
            if (token.isEmpty()) return false;
            if (SearchResultSorter.compact(name).contains(token)) return true;
            for (String a : aliases) {
                String ak = SearchResultSorter.compact(a);
                if (!ak.isEmpty() && ak.contains(token)) {
                    return true;
                }
            }
            return false;
        }
    }

    record MacCMSEndpoint(String key, String label, String baseUrl, long idOffset, String[] preferredHints) {}
    private record CachedSearch(long expiresAtMs, List<Catalog.Title> titles) {}
    private record CachedDetail(long expiresAtMs, Catalog.Detail detail) {}
    private record CachedRaw(long expiresAtMs, String json) {}
    private record FetchOutcome(String body, String error) {}

    static final MacCMSEndpoint[] ENDPOINTS = {
            new MacCMSEndpoint("modu", "魔都", "https://caiji.moduapi.cc/api.php/provide/vod/", 100_000_000L, new String[]{"modum3u8", "m3u8"}),
            new MacCMSEndpoint("guangsu", "光速", "https://api.guangsuapi.com/api.php/provide/vod/", 200_000_000L, new String[]{"gsm3u8", "m3u8"}),
            new MacCMSEndpoint("subo", "速播", "https://subocaiji.com/api.php/provide/vod/", 300_000_000L, new String[]{"subm3u8", "m3u8"})
    };

    /** 主源遇到「仅限手机 App 观看」拦截时的公开备用源（均经实机核验直连 HTTPS 200 且流媒体 CDN 可达）。 */
    static final MacCMSEndpoint[] GENERAL_FALLBACK_ENDPOINTS = {
            ENDPOINTS[0], // 魔都 caiji.moduapi.cc
            ENDPOINTS[1], // 光速 api.guangsuapi.com
            new MacCMSEndpoint("hhzy", "豪华", "https://hhzyapi.com/api.php/provide/vod/", 500_000_000L, new String[]{"hhm3u8", "m3u8"})
    };

    /** 只用于下方“已听音核验”条目的采集站，不参与泛搜索（其余条目语言标注不可信）。 */
    static final MacCMSEndpoint[] CURATED_ONLY_ENDPOINTS = {
            new MacCMSEndpoint("360", "360资源", "https://360zy.com/api.php/provide/vod/", 600_000_000L, new String[]{"360zy", "m3u8"}),
            new MacCMSEndpoint("ikun", "iKun", "https://ikunzyapi.com/api.php/provide/vod/", 700_000_000L, new String[]{"ikm3u8", "m3u8"})
    };

    private static final String[] PAW_ALIASES = {"汪汪队", "汪汪队立大功", "PAW Patrol", "Paw Patrol", "wwd", "wwdldg"};
    private static final String[] OCTO_ALIASES = {"海底小纵队", "Octonauts", "The Octonauts", "hdxzd"};

    static final ArchiveEntry[] ARCHIVE_ENTRIES = {
            new ArchiveEntry(
                    400_000_001L, "octonauts-2010-episodes:S01", "octonauts-2010-episodes", "S01",
                    "海底小纵队 第一季 英文版", "50集全 · 英文原版",
                    "巴克队长与海底小纵队成员驾驶章鱼堡潜艇探索世界各大海洋、救助海洋生物。Internet Archive 公开英文原声全 50 集。",
                    "2010 · 英国 · 英语原声 · Archive",
                    new String[]{"海底小纵队", "海底小纵队第一季", "Octonauts", "The Octonauts", "hdxzd"},
                    "https://archive.org/services/img/octonauts-2010-episodes"),
            new ArchiveEntry(
                    400_000_002L, "octonauts-2010-episodes:S02", "octonauts-2010-episodes", "S02",
                    "海底小纵队 第二季 英文版", "22集全 · 英文原版",
                    "海底小纵队第二季继续深入极地、深海与珊瑚礁展开海洋科普与救援任务。Internet Archive 公开英文原声全 22 集。",
                    "2012 · 英国 · 英语原声 · Archive",
                    new String[]{"海底小纵队", "海底小纵队第二季", "Octonauts", "The Octonauts", "hdxzd"},
                    "https://archive.org/services/img/octonauts-2010-episodes"),
            new ArchiveEntry(
                    400_000_003L, "octonauts-2010-episodes:S03", "octonauts-2010-episodes", "S03",
                    "海底小纵队 第三季 英文版", "20集全 · 英文原版",
                    "海底小纵队第三季深入亚马孙水域、深海热泉与未知海域执行救援。Internet Archive 公开英文原声全 20 集。",
                    "2013 · 英国 · 英语原声 · Archive",
                    new String[]{"海底小纵队", "海底小纵队第三季", "Octonauts", "The Octonauts", "hdxzd"},
                    "https://archive.org/services/img/octonauts-2010-episodes"),
            new ArchiveEntry(
                    400_000_004L, "octonauts-2010-episodes:S04", "octonauts-2010-episodes", "S04",
                    "海底小纵队 第四季 英文版", "24集全 · 英文原版",
                    "海底小纵队第四季探索沼泽、暗湖与热带海域，结识更多珍稀物种。Internet Archive 公开英文原声全 24 集。",
                    "2015 · 英国 · 英语原声 · Archive",
                    new String[]{"海底小纵队", "海底小纵队第四季", "Octonauts", "The Octonauts", "hdxzd"},
                    "https://archive.org/services/img/octonauts-2010-episodes"),
            new ArchiveEntry(
                    400_000_005L, "octonauts-above-and-beyond:ALL", "octonauts-above-and-beyond", "",
                    "海底小纵队：登陆冒险 第一季 英文版", "13集全 · 英文原版",
                    "《Octonauts: Above & Beyond》将冒险从海洋拓展至陆地、沙漠与雨林。Internet Archive 公开英文原声全 13 集。",
                    "2021 · 英国 · 英语原声 · Archive",
                    new String[]{"海底小纵队", "海底小纵队登陆冒险", "Octonauts", "Octonauts Above & Beyond", "Above & Beyond", "hdxzd"},
                    "https://archive.org/services/img/octonauts-above-and-beyond"),

            // ===== 国内采集站中经音频语种识别（Whisper）逐一核验为英文原声的条目 =====
            // identifier 格式：maccms:<站点>:<vod_id>[|<备用站点>:<vod_id>]。其余标 vod_lang=英语 的条目实测均为国语配音。
            new ArchiveEntry(
                    400_000_009L, "verified:octonauts-s09", "maccms:modu:8531", "",
                    "海底小纵队 第九季 英文版", "26集 · 英文原声（已核验）",
                    "海底小纵队第九季英文原声版。音频已核验为英语。",
                    "2024 · 英国 · 英语原声 · 已核验",
                    concat(OCTO_ALIASES, "海底小纵队第九季"),
                    "https://www.mdzypic.com/upload/vod/20240525-1/d91a8a96f302133ef656473843e91ff8.jpg"),
            new ArchiveEntry(
                    400_000_011L, "verified:octonauts-s11", "maccms:modu:83764|ikun:68860", "",
                    "海底小纵队 第十一季 英文版", "26集 · 英文原声（已核验）",
                    "海底小纵队第十一季英文原声版。音频已核验为英语。",
                    "2026 · 英国 · 英语原声 · 已核验",
                    concat(OCTO_ALIASES, "海底小纵队第十一季"),
                    "https://www.mdzypic.com/upload/vod/20260530-1/34620b24d7ad1393a87d1c5c5c6dea7b.jpg"),
            new ArchiveEntry(
                    400_000_101L, "verified:paw-s01", "maccms:modu:2282", "",
                    "汪汪队立大功 第一季 英文版", "23集 · 英文原声（已核验）",
                    "莱德和他的六只狗狗守护冒险湾，哪里有困难就出发。英文原声版，音频已核验为英语。",
                    "2013 · 加拿大 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "汪汪队立大功第一季"),
                    "https://www.mdzypic.com/upload/vod/20230811-1/1f4ce388fe157abe387e88426b25c853.jpg"),
            new ArchiveEntry(
                    400_000_102L, "verified:paw-s02", "maccms:modu:2280", "",
                    "汪汪队立大功 第二季 英文版", "24集 · 英文原声（已核验）",
                    "汪汪队第二季英文原声版，音频已核验为英语。",
                    "2014 · 加拿大 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "汪汪队立大功第二季"),
                    "https://www.mdzypic.com/upload/vod/20230811-1/2cd0eae6587fcffb89491e888abeb060.jpg"),
            new ArchiveEntry(
                    400_000_111L, "verified:paw-movie-1",
                    "maccms:360:70703|direct:https://vod1.maowushi.com/20250106/IZkEuC89/index.m3u8", "",
                    "汪汪队立大功大电影 英文版", "电影 · 英文原声（已核验）",
                    "PAW Patrol: The Movie（2021）英文原声版，音频已核验为英语。",
                    "2021 · 电影 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "汪汪队立大功大电影", "PAW Patrol The Movie"),
                    "https://www.imgzy360.com:7788/upload/vod/20250109-1/43009a65514d6e05f2f5c5d60baea568.jpg"),
            new ArchiveEntry(
                    400_000_112L, "verified:paw-movie-2",
                    "maccms:360:57458|direct:https://vod2.maowushi.com/20240504/vAfLsqYl/index.m3u8|direct:https://play.modujx10.com/20240327/nte5wp2z/index.m3u8", "",
                    "汪汪队立大功大电影2：超能大冒险 英文版", "电影 · 英文原声（已核验）",
                    "PAW Patrol: The Mighty Movie（2023）英文原声版，音频已核验为英语。",
                    "2023 · 电影 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "汪汪队立大功大电影2", "超能大冒险", "The Mighty Movie"),
                    "https://www.imgzy360.com:7788/upload/vod/20240504-1/819d04bcfbef66e16b1ee5750550e890.jpg"),
            new ArchiveEntry(
                    400_000_113L, "verified:paw-mighty-pups",
                    "maccms:360:70704|direct:https://vod1.maowushi.com/20250106/nR9pKPCy/index.m3u8", "",
                    "汪汪队立大功之超能救援 英文版", "电影 · 英文原声（已核验）",
                    "PAW Patrol: Mighty Pups 英文原声版，音频已核验为英语。",
                    "2018 · 电影 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "超能救援", "Mighty Pups"),
                    "https://www.imgzy360.com:7788/upload/vod/20250109-1/b8f47b016ae1a06822c9b9a835d6a61c.jpg"),
            new ArchiveEntry(
                    400_000_114L, "verified:paw-big-truck",
                    "maccms:360:58936|direct:https://vod2.maowushi.com/20240625/KVZFCj0C/index.m3u8", "",
                    "汪汪队立大功之勇敢大营救 英文版", "电影 · 英文原声（已核验）",
                    "汪汪队立大功之勇敢大营救英文原声版，音频已核验为英语。",
                    "2022 · 电影 · 英语原声 · 已核验",
                    concat(PAW_ALIASES, "勇敢大营救"),
                    "https://www.imgzy360.com:7788/upload/vod/20240626-1/5671da14e6a84c7931b664424a9069ed.jpg")
    };

    private static String[] concat(String[] base, String... extra) {
        String[] out = Arrays.copyOf(base, base.length + extra.length);
        System.arraycopy(extra, 0, out, base.length, extra.length);
        return out;
    }

    private static MacCMSEndpoint endpointByKey(String key) {
        for (MacCMSEndpoint ep : ENDPOINTS) if (ep.key().equals(key)) return ep;
        for (MacCMSEndpoint ep : CURATED_ONLY_ENDPOINTS) if (ep.key().equals(key)) return ep;
        return null;
    }

    /** 已收录为核验条目的 站点:vod_id，泛搜索时跳过以免重复。 */
    static boolean isCuratedVod(String epKey, long vodId) {
        String needle = epKey + ":" + vodId;
        for (ArchiveEntry e : ARCHIVE_ENTRIES) {
            if (!e.identifier().startsWith("maccms:")) continue;
            for (String part : e.identifier().substring("maccms:".length()).split("\\|")) {
                if (part.equals(needle)) return true;
            }
        }
        return false;
    }

    /** 从已核验条目的 identifier 中提取内置直链备用地址（形如 |direct:https://...）。 */
    static List<Catalog.Line> parseDirectFallbackLines(String identifier, String titleName) {
        List<Catalog.Line> out = new ArrayList<>();
        if (identifier == null || identifier.isEmpty()) return out;
        String body = identifier.startsWith("maccms:") ? identifier.substring("maccms:".length()) : identifier;
        int idx = 0;
        for (String part : body.split("\\|")) {
            if (!part.startsWith("direct:")) continue;
            String rawUrl = part.substring("direct:".length()).trim();
            if (!rawUrl.startsWith("https://")) continue;
            try {
                URI uri = URI.create(rawUrl);
                idx++;
                String lineName = idx == 1 ? "高清直连 · 英文原声" : ("备用直连 " + idx + " · 英文原声");
                String epLabel = (titleName != null && !titleName.isEmpty()) ? titleName : "正片";
                out.add(new Catalog.Line(lineName, Collections.singletonList(new Catalog.Episode(uri, epLabel))));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** 从核验过的国内采集站条目加载选集（主站失败或 DNS 被拦时自动跳过并回落至已核验直链/备用站）。 */
    private static Catalog.Detail loadCuratedMacCMS(ArchiveEntry entry) throws IOException {
        List<Catalog.Line> lines = new ArrayList<>();
        List<Catalog.Line> directLines = parseDirectFallbackLines(entry.identifier(), entry.name());
        java.util.Set<String> seenFirstUrls = new java.util.HashSet<>();
        IOException last = null;
        long now = System.currentTimeMillis();
        String body = entry.identifier().substring("maccms:".length());
        String[] parts = body.split("\\|");

        for (String part : parts) {
            if (part.startsWith("direct:")) continue;
            String[] kv = part.split(":", 2);
            MacCMSEndpoint ep = kv.length == 2 ? endpointByKey(kv[0]) : null;
            if (ep == null) continue;
            Long cool = ENDPOINT_COOLDOWN.get(ep.key());
            if (cool != null && cool > now && (!lines.isEmpty() || !directLines.isEmpty())) {
                continue;
            }
            try {
                for (Catalog.Line l : loadMacCMSDetail(ep, kv[1]).lines()) {
                    lines.add(new Catalog.Line(ep.label() + " · 英文原声", l.episodes()));
                    if (!l.episodes().isEmpty()) {
                        seenFirstUrls.add(l.episodes().get(0).address().toString());
                    }
                }
            } catch (IOException e) {
                last = e;
            }
        }
        for (Catalog.Line dl : directLines) {
            String firstUrl = dl.episodes().isEmpty() ? "" : dl.episodes().get(0).address().toString();
            if (lines.isEmpty() || !seenFirstUrls.contains(firstUrl)) {
                lines.add(dl);
                if (!firstUrl.isEmpty()) seenFirstUrls.add(firstUrl);
            }
        }
        if (lines.isEmpty()) throw last != null ? last : new IOException("英文原声片源暂时无法连接，请稍后重试。");
        return new Catalog.Detail(entry.synopsis(), entry.tags(), lines);
    }

    private static final ExecutorService QUERY_POOL = Executors.newFixedThreadPool(10, r -> {
        Thread t = new Thread(r, "atp-en-sources");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, CachedSearch> SEARCH_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CachedDetail> DETAIL_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CachedRaw> RAW_MACCMS_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> ENDPOINT_COOLDOWN = new ConcurrentHashMap<>();
    private static volatile long archiveCooldownUntil = 0L;

    static List<Catalog.Title> allArchiveTitles() {
        List<Catalog.Title> out = new ArrayList<>(ARCHIVE_ENTRIES.length);
        for (ArchiveEntry e : ARCHIVE_ENTRIES) out.add(e.asTitle());
        return out;
    }

    static List<Catalog.Title> matchLocalArchive(String query) {
        List<Catalog.Title> out = new ArrayList<>();
        for (ArchiveEntry e : ARCHIVE_ENTRIES) {
            if (e.matches(query)) out.add(e.asTitle());
        }
        return out;
    }

    /** 并行搜索 Archive 本地公开库与 MacCMS 英文条目（总等待上限 2.5 秒 + 4 分钟缓存）。 */
    static List<Catalog.Title> search(String rawQuery, String canonicalKeyword) {
        Map<Long, Catalog.Title> merged = new LinkedHashMap<>();
        for (Catalog.Title t : matchLocalArchive(rawQuery)) {
            merged.put(t.id(), t);
        }
        if (canonicalKeyword != null && !canonicalKeyword.equals(rawQuery)) {
            for (Catalog.Title t : matchLocalArchive(canonicalKeyword)) {
                merged.putIfAbsent(t.id(), t);
            }
        }

        String base = SearchResultSorter.strippedBaseQuery(
                (canonicalKeyword != null && !canonicalKeyword.isEmpty()) ? canonicalKeyword : rawQuery).trim();
        if (base.isEmpty()) return new ArrayList<>(merged.values());

        long now = System.currentTimeMillis();
        CachedSearch cached = SEARCH_CACHE.get(base);
        if (cached != null && cached.expiresAtMs() > now) {
            for (Catalog.Title t : cached.titles()) merged.putIfAbsent(t.id(), t);
            return new ArrayList<>(merged.values());
        }

        List<Future<List<Catalog.Title>>> futures = new ArrayList<>(ENDPOINTS.length);
        for (MacCMSEndpoint ep : ENDPOINTS) {
            Long cool = ENDPOINT_COOLDOWN.get(ep.key());
            if (cool != null && cool > now) continue;
            futures.add(QUERY_POOL.submit(() -> searchMacCMS(ep, base)));
        }

        long deadline = System.currentTimeMillis() + 5500L;
        List<Catalog.Title> macItems = new ArrayList<>();
        for (Future<List<Catalog.Title>> f : futures) {
            long remain = Math.max(120L, deadline - System.currentTimeMillis());
            try {
                List<Catalog.Title> part = f.get(remain, TimeUnit.MILLISECONDS);
                if (part != null) macItems.addAll(part);
            } catch (Exception ignored) {
                f.cancel(true);
            }
        }

        if (!macItems.isEmpty()) {
            if (SEARCH_CACHE.size() >= 48) SEARCH_CACHE.clear();
            SEARCH_CACHE.put(base, new CachedSearch(now + 240_000L, macItems));
            for (Catalog.Title t : macItems) merged.putIfAbsent(t.id(), t);
        }
        return new ArrayList<>(merged.values());
    }

    static List<Catalog.Title> search(String rawQuery) {
        return search(rawQuery, SearchResultSorter.canonicalQuery(SearchResultSorter.strippedBaseQuery(rawQuery)));
    }

    private static List<Catalog.Title> searchMacCMS(MacCMSEndpoint ep, String keyword) {
        List<Catalog.Title> out = new ArrayList<>();
        try {
            String url = ep.baseUrl() + "?ac=detail&wd=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8.name());
            FetchOutcome res = fetchTextWithDiag(url, 4500, 6500);
            String raw = res.body();
            if (raw == null) {
                ENDPOINT_COOLDOWN.put(ep.key(), System.currentTimeMillis()
                        + (isHardBlockedError(res.error()) ? 300_000L : 90_000L));
                return out;
            }
            if (!raw.trim().startsWith("{")) return out;
            // 缓存原始 MacCMS 列表 JSON（10 分钟），供 Archive 不可达时 0ms 直接提取同系列英文直链
            if (RAW_MACCMS_CACHE.size() >= 32) RAW_MACCMS_CACHE.clear();
            RAW_MACCMS_CACHE.put(ep.key() + ":" + keyword, new CachedRaw(System.currentTimeMillis() + 600_000L, raw));
            JSONObject obj = new JSONObject(raw);
            JSONArray list = obj.optJSONArray("list");
            if (list == null) return out;
            long detailExpiry = System.currentTimeMillis() + 600_000L;
            for (int i = 0; i < Math.min(25, list.length()); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("vod_name", "").trim();
                if (name.isEmpty()) continue;
                // 严格对齐 Apple TV EnglishSources.swift:337：仅保留标题显式标明英文/英语/原声的条目
                if (!Catalog.Title.isEnglishTitle(name)) continue;

                long vodId = item.optLong("vod_id", 0L);
                if (vodId <= 0) continue;
                if (isCuratedVod(ep.key(), vodId)) continue;

                List<Catalog.Line> lines = parseMacCMSLines(ep, item);
                if (lines.isEmpty()) continue;

                String pic = sanitizeMacCMSPoster(item.optString("vod_pic", ""));
                String remarks = item.optString("vod_remarks", "").trim();
                String sub = remarks.isEmpty() ? ep.label() : remarks + " · " + ep.label();
                String ref = "maccms:" + ep.key() + ":" + vodId;

                // 同步缓存详情，用户点进卡片时 0ms 秒开选集
                String desc = item.optString("vod_content", item.optString("vod_blurb", ""))
                        .replaceAll("<[^>]+>", "").trim();
                String year = item.optString("vod_year", "").trim();
                String area = item.optString("vod_area", "").trim();
                String tags = joinNonEmpty(year, area, "英文版");
                DETAIL_CACHE.put(ref, new CachedDetail(detailExpiry, new Catalog.Detail(desc, tags, lines)));

                out.add(new Catalog.Title(
                        ep.idOffset() + vodId,
                        name,
                        pic,
                        sub,
                        "",
                        ref));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 过滤已知失效图床（如 img.guangsuimage.com 全站 404），返回空串交由同系列竖版海报无缝补全。 */
    static String sanitizeMacCMSPoster(String raw) {
        if (raw == null) return "";
        String pic = raw.trim();
        if (!pic.startsWith("https://")) return "";
        String lower = pic.toLowerCase(Locale.ROOT);
        if (lower.contains("guangsuimage.com") || lower.contains("logo_placeholder")) {
            return "";
        }
        return pic;
    }

    private static List<Catalog.Line> parseMacCMSLines(MacCMSEndpoint ep, JSONObject item) {
        String[] fromArr = item.optString("vod_play_from", "").split("\\$\\$\\$");
        String[] urlGroups = item.optString("vod_play_url", "").split("\\$\\$\\$");
        List<Catalog.Line> preferred = new ArrayList<>();
        List<Catalog.Line> fallback = new ArrayList<>();
        for (int g = 0; g < urlGroups.length; g++) {
            String from = g < fromArr.length ? fromArr[g].trim().toLowerCase(Locale.ROOT) : "";
            String group = urlGroups[g];
            List<Catalog.Episode> eps = new ArrayList<>();
            for (String token : group.split("#")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty()) continue;
                String[] pair = trimmed.split("\\$", 2);
                String epName = pair.length == 2 ? pair[0].trim() : "";
                String mediaUrl = (pair.length == 2 ? pair[1] : pair[0]).trim();
                if (!mediaUrl.startsWith("https://")) continue;
                String lp = mediaUrl.toLowerCase(Locale.ROOT);
                if (!lp.contains(".m3u8") && !lp.contains(".mp4")) continue;
                try {
                    eps.add(new Catalog.Episode(URI.create(mediaUrl),
                            epName.isEmpty() ? "第" + (eps.size() + 1) + "集" : epName));
                } catch (Exception ignored) {
                }
            }
            if (eps.isEmpty()) continue;
            sortEpisodesByNumberIfConsistent(eps);
            boolean isPref = false;
            for (String hint : ep.preferredHints()) {
                if (from.contains(hint)) {
                    isPref = true;
                    break;
                }
            }
            Catalog.Line line = new Catalog.Line(ep.label(), eps);
            if (isPref) preferred.add(line);
            else fallback.add(line);
        }
        preferred.addAll(fallback);
        return preferred;
    }

    /** 修正部分片源集序颠倒（如“第1集、第3集、第2集”）：当绝大多数分集都能解析出唯一正集号时按集号升序排列。 */
    static void sortEpisodesByNumberIfConsistent(List<Catalog.Episode> eps) {
        if (eps == null || eps.size() < 2) return;
        int parsed = 0;
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (Catalog.Episode e : eps) {
            int n = OnlineMetadataEnricher.extractEpisodeNumber(e.name());
            if (n > 0 && seen.add(n)) parsed++;
        }
        if (parsed != eps.size()) return;
        eps.sort(Comparator.comparingInt(e -> OnlineMetadataEnricher.extractEpisodeNumber(e.name())));
    }

    static Catalog.Detail loadDetail(Catalog.Title title) throws IOException {
        String ref = title.sourceRef();
        if (ref == null || ref.isEmpty()) {
            throw new IOException("缺少补充片源标识。");
        }
        CachedDetail cached = DETAIL_CACHE.get(ref);
        if (cached != null && cached.expiresAtMs() > System.currentTimeMillis()) {
            return cached.detail();
        }
        if (ref.startsWith("archive:")) {
            String remoteId = ref.substring("archive:".length());
            for (ArchiveEntry entry : ARCHIVE_ENTRIES) {
                if (entry.remoteId().equals(remoteId)) {
                    Catalog.Detail d = entry.identifier().startsWith("maccms:")
                            ? loadCuratedMacCMS(entry)
                            : loadArchiveDetail(entry);
                    DETAIL_CACHE.put(ref, new CachedDetail(System.currentTimeMillis() + 600_000L, d));
                    return d;
                }
            }
            throw new IOException("未找到对应的 Archive 英文条目。");
        }
        if (ref.startsWith("maccms:")) {
            String[] parts = ref.split(":");
            if (parts.length == 3) {
                MacCMSEndpoint ep = endpointByKey(parts[1]);
                IOException primaryErr = null;
                if (ep != null) {
                    try {
                        Catalog.Detail d = loadMacCMSDetail(ep, parts[2]);
                        DETAIL_CACHE.put(ref, new CachedDetail(System.currentTimeMillis() + 600_000L, d));
                        return d;
                    } catch (IOException e) {
                        primaryErr = e;
                    }
                }
                // 原采集站超时或 DNS 被拦截时，自动在其余可用英文采集站按同片名+同季检索兜底
                Catalog.Detail fallback = loadMacCMSCrossEndpointFallback(title, parts[1]);
                if (fallback != null && !fallback.lines().isEmpty()) {
                    DETAIL_CACHE.put(ref, new CachedDetail(System.currentTimeMillis() + 600_000L, fallback));
                    return fallback;
                }
                if (primaryErr != null) throw primaryErr;
            }
        }
        throw new IOException("不支持的补充片源类型。");
    }

    /** 判断动态 MacCMS 跨源兜底结果是否与目标英文条目同系列、同季且明确标注英文原声。 */
    static boolean matchesSameEnglishTitle(String candidateName, String targetTitleName) {
        if (candidateName == null || targetTitleName == null) return false;
        if (!Catalog.Title.isEnglishTitle(candidateName)) return false;
        String candKey = Catalog.Title.normalizedEnglishMergeKey(candidateName);
        String targetKey = Catalog.Title.normalizedEnglishMergeKey(targetTitleName);
        if (!candKey.isEmpty() && candKey.equals(targetKey)) return true;

        int targetSeason = OnlineMetadataEnricher.parseSeasonNumber(targetTitleName);
        int candSeason = OnlineMetadataEnricher.parseSeasonNumber(candidateName);
        if (targetSeason != candSeason) return false;
        String baseTarget = SearchResultSorter.compact(OnlineMetadataEnricher.cleanOnlineTitle(targetTitleName));
        String baseCand = SearchResultSorter.compact(OnlineMetadataEnricher.cleanOnlineTitle(candidateName));
        return !baseTarget.isEmpty() && baseTarget.equals(baseCand);
    }

    private static Catalog.Detail loadMacCMSCrossEndpointFallback(Catalog.Title title, String failedEpKey) {
        if (title == null || title.name() == null || title.name().trim().isEmpty()) return null;
        String keyword = OnlineMetadataEnricher.cleanOnlineTitle(title.name());
        if (keyword.isEmpty()) keyword = SearchResultSorter.strippedBaseQuery(title.name());
        if (keyword.isEmpty()) return null;

        long now = System.currentTimeMillis();
        List<Catalog.Line> lines = new ArrayList<>();
        String desc = "";
        String tags = "英文版";
        for (MacCMSEndpoint ep : ENDPOINTS) {
            if (ep.key().equals(failedEpKey)) continue;
            Long cool = ENDPOINT_COOLDOWN.get(ep.key());
            if (cool != null && cool > now) continue;
            try {
                String url = ep.baseUrl() + "?ac=detail&wd=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8.name());
                FetchOutcome res = fetchTextWithDiag(url, 5500, 7500);
                if (res.body() == null) {
                    if (isHardBlockedError(res.error())) {
                        ENDPOINT_COOLDOWN.put(ep.key(), System.currentTimeMillis() + 300_000L);
                    }
                    continue;
                }
                if (!res.body().trim().startsWith("{")) continue;
                JSONArray list = new JSONObject(res.body()).optJSONArray("list");
                if (list == null) continue;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) continue;
                    String candName = item.optString("vod_name", "").trim();
                    if (!matchesSameEnglishTitle(candName, title.name())) continue;
                    List<Catalog.Line> parsed = parseMacCMSLines(ep, item);
                    if (parsed.isEmpty()) continue;
                    lines.addAll(parsed);
                    if (desc.isEmpty()) {
                        desc = item.optString("vod_content", item.optString("vod_blurb", ""))
                                .replaceAll("<[^>]+>", "").trim();
                        String year = item.optString("vod_year", "").trim();
                        String area = item.optString("vod_area", "").trim();
                        tags = joinNonEmpty(year, area, "英文版");
                    }
                }
                if (!lines.isEmpty()) break;
            } catch (Exception ignored) {
            }
        }
        return lines.isEmpty() ? null : new Catalog.Detail(desc, tags, lines);
    }

    private static String compactBaseForFallback(String rawName) {
        if (rawName == null) return "";
        String s = OnlineMetadataEnricher.cleanOnlineTitle(rawName);
        s = s.replaceAll("(?i)(?:导演剪辑版|未删减版|蓝光修复版|修复版|重制版|完整版|高清版|蓝光版|加长版|典藏版|纪念版|tv版|4k版|hd版)$", "").trim();
        s = s.replaceAll("(?:19|20)\\d{2}$", "").trim();
        return SearchResultSorter.compact(s);
    }

    /**
     * 主片源某影片触发「仅限手机 App 观看」拦截时，校验公开备用采集源候选条目是否精准匹配原片：
     * - 必须主干片名一致、同季、同电影/剧集类型、同语种倾向，且非重制版不允许跨 ≥ 5 年错配；
     * - 返回负分表示拒绝，正分越高越匹配（完整同写 > 同重制标记 > 同年份 > 集数更全）。
     */
    static int scoreGeneralFallbackCandidate(String candName, String candYear, Catalog.Title target, int episodeCount) {
        return scoreGeneralFallbackCandidate(candName, candYear, target, episodeCount, "");
    }

    static int scoreGeneralFallbackCandidate(String candName, String candYear, Catalog.Title target,
                                             int episodeCount, String extraTags) {
        if (candName == null || candName.trim().isEmpty() || target == null || target.name() == null) return -1;
        String targetBase = compactBaseForFallback(target.name());
        String candBase = compactBaseForFallback(candName);
        if (targetBase.isEmpty() || !targetBase.equals(candBase)) return -1;

        int targetSeason = OnlineMetadataEnricher.parseSeasonNumber(target.name());
        int candSeason = OnlineMetadataEnricher.parseSeasonNumber(candName);
        if (targetSeason > 0 && candSeason != targetSeason) return -1;
        if (targetSeason == 0 && candSeason >= 2) return -1;

        boolean targetMovie = SearchResultSorter.containsMovieKeyword(SearchResultSorter.normalizeText(target.name()));
        boolean candMovie = SearchResultSorter.containsMovieKeyword(SearchResultSorter.normalizeText(candName));
        if (targetMovie != candMovie) return -1;

        boolean targetEn = target.isEnglish();
        boolean candEn = Catalog.Title.isEnglishTitle(candName);
        if (targetEn != candEn) return -1;

        boolean targetRemaster = OnlineMetadataEnricher.isRemasterTitle(target.name());
        boolean candRemaster = OnlineMetadataEnricher.isRemasterTitle(candName);
        int targetYear = OnlineMetadataEnricher.parseYear(target.name() + " " + target.subtitle()
                + (extraTags != null ? " " + extraTags : ""));
        int candYearNum = OnlineMetadataEnricher.parseYear(candName + " " + (candYear != null ? candYear : ""));
        if (!targetRemaster && targetYear > 0 && candYearNum > 0 && Math.abs(candYearNum - targetYear) >= 5) {
            return -1;
        }

        int score = 10;
        if (SearchResultSorter.compact(candName).equals(SearchResultSorter.compact(target.name()))) {
            score += 100;
        }
        if (candRemaster == targetRemaster) {
            score += 40;
        }
        if (targetYear > 0 && candYearNum > 0) {
            int diff = Math.abs(candYearNum - targetYear);
            if (diff == 0) score += 30;
            else if (diff == 1) score += 15;
        }
        score += Math.min(20, Math.max(0, episodeCount));
        return score;
    }

    static Catalog.Detail loadGeneralMacCMSFallback(Catalog.Title title) {
        return loadGeneralMacCMSFallback(title, "");
    }

    /** 主片源详情页提示仅限手机 App 观看或空线路时，并发检索公开备用 MacCMS 源并按片名/季号/年份精确兜底。 */
    static Catalog.Detail loadGeneralMacCMSFallback(Catalog.Title title, String extraTags) {
        if (title == null || title.name() == null || title.name().trim().isEmpty()) return null;
        String cacheKey = "general:" + title.id();
        CachedDetail cached = DETAIL_CACHE.get(cacheKey);
        if (cached != null && cached.expiresAtMs() > System.currentTimeMillis()) {
            return cached.detail();
        }
        String keyword = OnlineMetadataEnricher.cleanOnlineTitle(title.name())
                .replaceAll("(?i)(?:导演剪辑版|未删减版|蓝光修复版|修复版|重制版|完整版|高清版|蓝光版|加长版|典藏版|纪念版|tv版|4k版|hd版)$", "")
                .replaceAll("(?:19|20)\\d{2}$", "")
                .trim();
        if (keyword.length() < 2) keyword = OnlineMetadataEnricher.cleanOnlineTitle(title.name());
        if (keyword.isEmpty()) return null;

        long now = System.currentTimeMillis();
        record ScoredMatch(int score, String desc, String tags, List<Catalog.Line> lines) {}
        java.util.concurrent.ExecutorCompletionService<ScoredMatch> ecs =
                new java.util.concurrent.ExecutorCompletionService<>(QUERY_POOL);
        List<Future<ScoredMatch>> pending = new ArrayList<>();
        final String searchKw = keyword;
        final String hintTags = extraTags != null ? extraTags : "";
        for (MacCMSEndpoint ep : GENERAL_FALLBACK_ENDPOINTS) {
            Long cool = ENDPOINT_COOLDOWN.get(ep.key());
            if (cool != null && cool > now) continue;
            pending.add(ecs.submit(() -> {
                try {
                    String url = ep.baseUrl() + "?ac=detail&wd=" + URLEncoder.encode(searchKw, StandardCharsets.UTF_8.name());
                    FetchOutcome res = fetchTextWithDiag(url, 6000, 12_000);
                    if (res.body() == null) {
                        if (isHardBlockedError(res.error())) {
                            ENDPOINT_COOLDOWN.put(ep.key(), System.currentTimeMillis() + 300_000L);
                        }
                        return null;
                    }
                    if (!res.body().trim().startsWith("{")) return null;
                    JSONArray list = new JSONObject(res.body()).optJSONArray("list");
                    if (list == null) return null;

                    ScoredMatch best = null;
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject item = list.optJSONObject(i);
                        if (item == null) continue;
                        String candName = item.optString("vod_name", "").trim();
                        String candYear = item.optString("vod_year", "").trim();
                        List<Catalog.Line> parsed = parseMacCMSLines(ep, item);
                        if (parsed.isEmpty()) continue;
                        int maxEps = 0;
                        for (Catalog.Line l : parsed) maxEps = Math.max(maxEps, l.episodes().size());
                        int sc = scoreGeneralFallbackCandidate(candName, candYear, title, maxEps, hintTags);
                        if (sc < 0) continue;
                        if (best == null || sc > best.score()) {
                            List<Catalog.Line> labeled = new ArrayList<>(parsed.size());
                            for (Catalog.Line l : parsed) {
                                labeled.add(new Catalog.Line(l.name() + " · 备用公开源", l.episodes()));
                            }
                            String desc = Catalog.sanitizeDescription(
                                    item.optString("vod_content", item.optString("vod_blurb", "")));
                            String area = item.optString("vod_area", "").trim();
                            String typeName = item.optString("type_name", "").trim();
                            String tags = joinNonEmpty(candYear, area, typeName);
                            best = new ScoredMatch(sc, desc, tags, labeled);
                        }
                    }
                    return best;
                } catch (Exception ignored) {
                    return null;
                }
            }));
        }

        // 先到先得竞速：首个高分源一落地最多再等 1.2 秒收第二条备线，绝不因某一条源抖动卡死整页
        List<ScoredMatch> matched = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 13_500L;
        int completed = 0;
        while (completed < pending.size()) {
            long rem = deadline - System.currentTimeMillis();
            if (rem <= 0) break;
            try {
                Future<ScoredMatch> done = ecs.poll(rem, TimeUnit.MILLISECONDS);
                if (done == null) break;
                completed++;
                ScoredMatch m = done.get();
                if (m != null && !m.lines().isEmpty()) {
                    matched.add(m);
                    // 拿到首条有效源后收紧剩余等待至 1200ms，兼顾极速首开与多线热备
                    deadline = Math.min(deadline, System.currentTimeMillis() + 1200L);
                }
            } catch (Exception ignored) {
                completed++;
            }
        }
        for (Future<ScoredMatch> f : pending) {
            if (!f.isDone()) f.cancel(true);
        }
        if (matched.isEmpty()) return null;
        matched.sort((a, b) -> Integer.compare(b.score(), a.score()));

        int topScore = matched.get(0).score();
        List<Catalog.Line> mergedLines = new ArrayList<>();
        String desc = matched.get(0).desc();
        String tags = matched.get(0).tags();
        for (ScoredMatch m : matched) {
            // 仅合并与最高分同档次的备用线路（防止把 1995 版线路混进 2003 重制版）
            if (topScore - m.score() <= 20) {
                mergedLines.addAll(m.lines());
            }
        }
        Catalog.Detail result = new Catalog.Detail(desc, tags, mergedLines);
        DETAIL_CACHE.put(cacheKey, new CachedDetail(System.currentTimeMillis() + 600_000L, result));
        return result;
    }

    private static Catalog.Detail loadArchiveDetail(ArchiveEntry entry) throws IOException {
        long now = System.currentTimeMillis();
        Future<Catalog.Detail> archiveFuture = null;
        if (archiveCooldownUntil <= now) {
            archiveFuture = QUERY_POOL.submit(() -> {
                // 对齐 Apple TV（10 秒超时）：国内直连 archive.org 首包常需 1.5–2.5 秒，旧版 2.5 秒上限会误判不可达
                FetchOutcome res = fetchTextWithDiag("https://archive.org/metadata/" + entry.identifier(), 6000, 10000);
                if (res.body() == null) {
                    res = fetchTextWithDiag("https://archive.org/metadata/" + entry.identifier(), 6000, 10000);
                }
                if (res.body() == null) {
                    archiveCooldownUntil = System.currentTimeMillis() + 30_000L;
                    return null;
                }
                try {
                    Catalog.Detail parsed = parseArchiveMetadata(res.body(), entry);
                    return (parsed != null && !parsed.lines().isEmpty()) ? parsed : null;
                } catch (Exception ignored) {
                    return null;
                }
            });
        }

        // 同时并发启动国内直连源检索（优先复用搜索阶段已缓存的 MacCMS 原始列表，0ms 秒出）
        List<String> diag = Collections.synchronizedList(new ArrayList<>());
        Future<Catalog.Detail> fallbackFuture = QUERY_POOL.submit(() -> loadDomesticFallbackForArchive(entry, diag));

        Catalog.Detail archiveDetail = null;
        if (archiveFuture != null) {
            try {
                archiveDetail = archiveFuture.get(14_000L, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                archiveCooldownUntil = System.currentTimeMillis() + 30_000L;
                archiveFuture.cancel(true);
            }
        }
        if (archiveDetail != null && !archiveDetail.lines().isEmpty()) {
            // 若国内直连英文线路也已就绪，一并附加到可选线路列表
            try {
                Catalog.Detail extra = fallbackFuture.get(200L, TimeUnit.MILLISECONDS);
                if (extra != null && !extra.lines().isEmpty()) {
                    List<Catalog.Line> merged = new ArrayList<>(archiveDetail.lines());
                    merged.addAll(extra.lines());
                    return new Catalog.Detail(archiveDetail.description(), archiveDetail.tags(), merged);
                }
            } catch (Exception ignored) {
            }
            return archiveDetail;
        }

        try {
            Catalog.Detail fallback = fallbackFuture.get(10_500L, TimeUnit.MILLISECONDS);
            if (fallback != null && !fallback.lines().isEmpty()) {
                return fallback;
            }
        } catch (Exception e) {
            diag.add("fallback:" + e.getClass().getSimpleName());
            fallbackFuture.cancel(true);
        }

        String detailMsg = diag.isEmpty() ? "" : "（" + String.join("；", diag) + "）";
        throw new IOException("暂时连不上 Internet Archive 英文原版，国内源也没有这一季的英文原声"
                + "（国内源标注“英语”的条目实为国语配音，已屏蔽）" + detailMsg + "，请稍后重试。");
    }

    static Catalog.Detail parseArchiveMetadata(String raw, ArchiveEntry entry) throws Exception {
        JSONObject obj = new JSONObject(raw);
        JSONObject meta = obj.optJSONObject("metadata");
        if (meta != null && ("true".equalsIgnoreCase(meta.optString("access-restricted-item", ""))
                || meta.optBoolean("access-restricted-item", false))) {
            return null;
        }
        JSONArray files = obj.optJSONArray("files");
        List<String> fileNames = new ArrayList<>();
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                JSONObject f = files.optJSONObject(i);
                if (f != null) {
                    String fname = f.optString("name", "").trim();
                    if (!fname.isEmpty()) fileNames.add(fname);
                }
            }
        }
        List<Catalog.Episode> episodes = buildArchiveEpisodesFromFileNames(fileNames, entry);
        if (episodes.isEmpty()) return null;
        return new Catalog.Detail(entry.synopsis(), entry.tags(),
                Collections.singletonList(new Catalog.Line("Archive 英文原版", episodes)));
    }

    static List<Catalog.Episode> buildArchiveEpisodesFromFileNames(List<String> fileNames, ArchiveEntry entry) throws Exception {
        List<Catalog.Episode> episodes = new ArrayList<>();
        if (fileNames == null || fileNames.isEmpty()) return episodes;
        Pattern sePat = entry.seasonPrefix().isEmpty()
                ? Pattern.compile("E0*(\\d{1,3})", Pattern.CASE_INSENSITIVE)
                : Pattern.compile(entry.seasonPrefix() + "E0*(\\d{1,3})[\\s._\\-]*(.*)$", Pattern.CASE_INSENSITIVE);
        record FileEp(int num, String name, String url) {}
        List<FileEp> found = new ArrayList<>();
        int seq = 0;
        for (String fname : fileNames) {
            String lower = fname.toLowerCase(Locale.ROOT);
            // 对齐 Apple TV EnglishSources.swift:421：跳过 .ia.mp4 转码重复副本
            if (!lower.endsWith(".mp4") || lower.endsWith(".ia.mp4")) continue;
            String baseName = fname.contains("/") ? fname.substring(fname.lastIndexOf('/') + 1) : fname;
            String stem = baseName.replaceAll("(?i)\\.mp4$", "").trim();
            int epNum;
            String epLabel;
            Matcher m = sePat.matcher(stem);
            if (m.find()) {
                epNum = Integer.parseInt(m.group(1));
                String tail = (m.groupCount() >= 2 && m.group(2) != null)
                        ? m.group(2).replaceAll("^[\\s\\-._]+|[\\s\\-._]+$", "") : "";
                String code = String.format(Locale.US, "E%02d", epNum);
                epLabel = tail.isEmpty() ? code : code + " " + tail;
            } else if (entry.seasonPrefix().isEmpty()) {
                epNum = ++seq;
                epLabel = String.format(Locale.US, "E%02d %s", epNum, stem);
            } else {
                continue;
            }
            String encoded = URLEncoder.encode(fname, StandardCharsets.UTF_8.name())
                    .replace("+", "%20").replace("%2F", "/");
            String directUrl = "https://archive.org/download/" + entry.identifier() + "/" + encoded;
            found.add(new FileEp(epNum, epLabel, directUrl));
        }
        found.sort(Comparator.comparingInt(FileEp::num).thenComparing(FileEp::name));
        for (FileEp fe : found) {
            episodes.add(new Catalog.Episode(URI.create(fe.url()), fe.name()));
        }
        return episodes;
    }

    record MatchedFallbackLines(List<Catalog.Line> englishLines, List<Catalog.Line> backupLines) {}

    /** Archive 不可达时的国内直连兜底：优先 0ms 复用搜索阶段缓存的 MacCMS 原始数据，未命中再并发请求并按最先返回的英文源快速结束等待。 */
    private static Catalog.Detail loadDomesticFallbackForArchive(ArchiveEntry entry, List<String> diag) {
        int targetSeason = OnlineMetadataEnricher.parseSeasonNumber(entry.name());
        String baseKeyword = SearchResultSorter.strippedBaseQuery(entry.name())
                .replaceAll("第\\s*[0-9一二三四五六七八九十两]+\\s*季", "")
                .replaceAll("[：:]\\s*.*$", "")
                .trim();
        if (baseKeyword.isEmpty()) return null;

        boolean isSpinoff = entry.name().contains("登陆冒险");
        String queryWord = isSpinoff ? "登陆冒险" : baseKeyword;
        long now = System.currentTimeMillis();

        List<Catalog.Line> englishLines = new ArrayList<>();
        List<Catalog.Line> backupLines = new ArrayList<>();
        List<MacCMSEndpoint> toFetch = new ArrayList<>(ENDPOINTS.length);

        // 1) 优先 0ms 从搜索阶段已缓存的原始 MacCMS JSON 中直接提取
        for (MacCMSEndpoint ep : ENDPOINTS) {
            CachedRaw cached = RAW_MACCMS_CACHE.get(ep.key() + ":" + queryWord);
            if (cached != null && cached.expiresAtMs() > now && cached.json() != null) {
                MatchedFallbackLines parsed = parseMacCMSFallbackJson(ep, cached.json(), baseKeyword, targetSeason, isSpinoff);
                englishLines.addAll(parsed.englishLines());
                backupLines.addAll(parsed.backupLines());
            } else {
                toFetch.add(ep);
            }
        }

        // 若缓存已命中英文线路，立即返回（0ms，不等待不可达的速播等源超时）
        if (englishLines.isEmpty() && !toFetch.isEmpty()) {
            java.util.concurrent.ExecutorCompletionService<MatchedFallbackLines> ecs =
                    new java.util.concurrent.ExecutorCompletionService<>(QUERY_POOL);
            List<Future<MatchedFallbackLines>> pending = new ArrayList<>(toFetch.size());
            for (MacCMSEndpoint ep : toFetch) {
                pending.add(ecs.submit(() -> queryMacCMSFallback(ep, queryWord, baseKeyword, targetSeason, isSpinoff, diag)));
            }
            long deadline = System.currentTimeMillis() + 8500L;
            int remaining = pending.size();
            while (remaining > 0) {
                long waitMs = deadline - System.currentTimeMillis();
                if (waitMs <= 0) break;
                try {
                    Future<MatchedFallbackLines> done = ecs.poll(waitMs, TimeUnit.MILLISECONDS);
                    if (done == null) break;
                    remaining--;
                    MatchedFallbackLines matched = done.get();
                    if (matched != null) {
                        boolean hadEnglish = !englishLines.isEmpty();
                        englishLines.addAll(matched.englishLines());
                        backupLines.addAll(matched.backupLines());
                        // 一旦首个高速英文源返回，最多再给其他并行源 700ms 补充备用线路，绝不死等不可达节点超时
                        if (!hadEnglish && !englishLines.isEmpty()) {
                            deadline = Math.min(deadline, System.currentTimeMillis() + 700L);
                        }
                    }
                } catch (Exception e) {
                    diag.add("wait:" + e.getClass().getSimpleName());
                    break;
                }
            }
            for (Future<MatchedFallbackLines> f : pending) {
                if (!f.isDone()) f.cancel(true);
            }
        }

        // 英文版条目绝不回落国语配音线路：宁可报错重试，也不能把中文配音当英文版播放
        if (englishLines.isEmpty()) return null;
        String note = "（Archive 当前网络不可直连，已自动切换至国内英文原声直链）";
        return new Catalog.Detail(entry.synopsis() + "\n" + note, entry.tags(), englishLines);
    }

    private static MatchedFallbackLines queryMacCMSFallback(
            MacCMSEndpoint ep, String queryWord, String baseSeries, int targetSeason, boolean isSpinoff, List<String> diag) {
        try {
            long now = System.currentTimeMillis();
            String cacheKey = ep.key() + ":" + queryWord;
            CachedRaw cached = RAW_MACCMS_CACHE.get(cacheKey);
            String raw;
            if (cached != null && cached.expiresAtMs() > now && cached.json() != null) {
                raw = cached.json();
            } else {
                String url = ep.baseUrl() + "?ac=detail&wd=" + URLEncoder.encode(queryWord, StandardCharsets.UTF_8.name());
                FetchOutcome res = fetchTextWithDiag(url, 5500, 7500);
                raw = res.body();
                if (raw == null) {
                    diag.add(ep.key() + ":" + res.error());
                    return new MatchedFallbackLines(Collections.emptyList(), Collections.emptyList());
                }
                if (raw.trim().startsWith("{")) {
                    if (RAW_MACCMS_CACHE.size() >= 32) RAW_MACCMS_CACHE.clear();
                    RAW_MACCMS_CACHE.put(cacheKey, new CachedRaw(System.currentTimeMillis() + 600_000L, raw));
                }
            }
            MatchedFallbackLines parsed = parseMacCMSFallbackJson(ep, raw, baseSeries, targetSeason, isSpinoff);
            if (parsed.englishLines().isEmpty() && parsed.backupLines().isEmpty()) {
                diag.add(ep.key() + ":0match(len=" + raw.length() + ")");
            }
            return parsed;
        } catch (Exception e) {
            diag.add(ep.key() + ":" + e.getClass().getSimpleName());
            return new MatchedFallbackLines(Collections.emptyList(), Collections.emptyList());
        }
    }

    static MatchedFallbackLines parseMacCMSFallbackJson(
            MacCMSEndpoint ep, String raw, String baseSeries, int targetSeason, boolean isSpinoff) {
        List<Catalog.Line> englishLines = new ArrayList<>();
        List<Catalog.Line> backupLines = new ArrayList<>();
        if (raw == null || !raw.trim().startsWith("{")) {
            return new MatchedFallbackLines(englishLines, backupLines);
        }
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray list = obj.optJSONArray("list");
            if (list == null) return new MatchedFallbackLines(englishLines, backupLines);
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("vod_name", "").trim();
                if (!matchesArchiveFallbackItem(name, baseSeries, targetSeason, isSpinoff)) continue;

                // 只认标题里明确写了“英文/英语/English”的条目。采集站的 vod_lang 字段不可信：
                // 实测“海底小纵队第一季/第二季/第三季”等标 vod_lang=英语 的条目实际是国语配音。
                if (!Catalog.Title.isEnglishTitle(name)) continue;
                for (Catalog.Line l : parseMacCMSLines(ep, item)) {
                    englishLines.add(new Catalog.Line(l.name() + " · 英语", l.episodes()));
                }
            }
        } catch (Exception ignored) {
        }
        return new MatchedFallbackLines(englishLines, backupLines);
    }

    static boolean matchesArchiveFallbackItem(String itemName, String baseSeries, int targetSeason, boolean isSpinoff) {
        if (itemName == null || itemName.trim().isEmpty()) return false;
        String baseCompact = SearchResultSorter.compact(baseSeries);
        String nameCompact = SearchResultSorter.compact(itemName);
        if (baseCompact.isEmpty() || !nameCompact.contains(baseCompact)) return false;

        boolean itemIsSpinoff = itemName.contains("登陆冒险") || itemName.contains("大电影")
                || itemName.contains("剧场版") || itemName.contains("特别篇");
        if (isSpinoff) {
            if (!itemName.contains("登陆冒险")) return false;
        } else {
            if (itemIsSpinoff) return false;
        }

        int itemSeason = OnlineMetadataEnricher.parseSeasonNumber(itemName);
        return targetSeason <= 0 || itemSeason == targetSeason;
    }

    /** 连接拒绝 / DNS 无法解析 / 握手重置属于硬阻断，无需重试并立即冷却；超时等瞬时抖动自动重试一次。 */
    static boolean isHardBlockedError(String diagError) {
        if (diagError == null || diagError.isEmpty()) return false;
        return diagError.startsWith("ConnectException")
                || diagError.startsWith("UnknownHostException")
                || diagError.startsWith("SSLHandshakeException");
    }

    private static Catalog.Detail loadMacCMSDetail(MacCMSEndpoint ep, String vodId) throws IOException {
        String url = ep.baseUrl() + "?ac=detail&ids=" + vodId;
        FetchOutcome res = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            int connectMs = attempt == 0 ? 6000 : 8000;
            int readMs = attempt == 0 ? 8000 : 10_000;
            res = fetchTextWithDiag(url, connectMs, readMs);
            if (res.body() != null) break;
            if (isHardBlockedError(res.error())) {
                ENDPOINT_COOLDOWN.put(ep.key(), System.currentTimeMillis() + 300_000L);
                break;
            }
            if (attempt == 0) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        String raw = res != null ? res.body() : null;
        if (raw == null) {
            String errHint = (res != null && res.error() != null && !res.error().isEmpty())
                    ? "（" + ep.label() + "：" + res.error() + "）" : "";
            throw new IOException("无法连接英文补充片源" + errHint + "。");
        }
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray list = obj.optJSONArray("list");
            if (list == null || list.length() == 0) throw new IOException("英文片源未返回详情。");
            JSONObject item = list.getJSONObject(0);
            String desc = Catalog.sanitizeDescription(item.optString("vod_content", ""));
            String year = item.optString("vod_year", "").trim();
            String area = item.optString("vod_area", "").trim();
            String lang = item.optString("vod_lang", "英语").trim();
            String tags = joinNonEmpty(year, area, lang);
            List<Catalog.Line> lines = parseMacCMSLines(ep, item);
            if (lines.isEmpty()) throw new IOException("该英文条目暂无直连可播线路。");
            return new Catalog.Detail(desc, tags, lines);
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception e) {
            throw new IOException("解析英文片源详情失败。", e);
        }
    }

    private static String joinNonEmpty(String... parts) {
        List<String> list = new ArrayList<>();
        for (String p : parts) {
            if (p != null && !p.trim().isEmpty()) list.add(p.trim());
        }
        return String.join(" · ", list);
    }

    static boolean isDirectMediaEpisode(Catalog.Episode ep) {
        if (ep == null || ep.address() == null) return false;
        String path = ep.address().getPath() != null ? ep.address().getPath().toLowerCase(Locale.ROOT) : "";
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.contains(".m3u8");
    }

    static String stripEnglishMarkers(String q) {
        return SearchResultSorter.strippedBaseQuery(q);
    }

    private static String fetchText(String rawUrl, int connectTimeoutMs, int readTimeoutMs) {
        return fetchTextWithDiag(rawUrl, connectTimeoutMs, readTimeoutMs).body();
    }

    private static FetchOutcome fetchTextWithDiag(String rawUrl, int connectTimeoutMs, int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(rawUrl).openConnection();
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", Catalog.USER_AGENT);
            int code = conn.getResponseCode();
            if (code != 200) {
                return new FetchOutcome(null, "HTTP" + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > 3 * 1024 * 1024) return new FetchOutcome(null, "tooLarge");
                    out.write(buf, 0, n);
                }
                return new FetchOutcome(out.toString(StandardCharsets.UTF_8.name()), "");
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            String brief = e.getClass().getSimpleName() + (msg != null && !msg.isEmpty()
                    ? "(" + msg.substring(0, Math.min(36, msg.length())) + ")" : "");
            return new FetchOutcome(null, brief);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
