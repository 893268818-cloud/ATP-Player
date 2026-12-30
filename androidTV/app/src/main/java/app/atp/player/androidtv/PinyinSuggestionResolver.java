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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 在线拼音首字母片名联想器（对齐 Apple TV PinyinSuggestionResolver）：
 * 输入如 "lmr" / "wwd" / "cjfx" 时，并发查询公开影视联想词库（爱奇艺 / 优酷 / B站），
 * 共识排序并过滤杂词，让遥控器纯字母首拼也能秒出真实中文片名。
 */
final class PinyinSuggestionResolver {
    private static final Map<String, List<String>> CACHE = new ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "atp-pinyin-sug");
        t.setDaemon(true);
        return t;
    });

    private PinyinSuggestionResolver() {}

    static List<String> resolve(String query) {
        if (query == null) return Collections.emptyList();
        String q = query.trim().toLowerCase(Locale.ROOT);
        if (q.length() < 2 || q.length() > 16 || !q.matches("[a-z0-9]+")) {
            return Collections.emptyList();
        }
        List<String> cached = CACHE.get(q);
        if (cached != null) return cached;

        Future<List<String>> fIqiyi = POOL.submit(() -> fetchIqiyi(q));
        Future<List<String>> fBili = POOL.submit(() -> fetchBilibili(q));
        Future<List<String>> fYouku = POOL.submit(() -> fetchYouku(q));

        // 共享 1.3s 总预算（避免三路串行各等 2.2s 拖成 6.6s），超时立即取消慢源
        long deadlineMs = System.currentTimeMillis() + 1300L;
        Map<String, Integer> scores = new LinkedHashMap<>();
        merge(scores, safeGet(fIqiyi, deadlineMs), 3);
        merge(scores, safeGet(fYouku, deadlineMs), 3);
        merge(scores, safeGet(fBili, deadlineMs), 2);

        List<Map.Entry<String, Integer>> entries = new ArrayList<>(scores.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : entries) {
            out.add(e.getKey());
            if (out.size() >= 8) break;
        }
        if (!out.isEmpty()) {
            CACHE.put(q, Collections.unmodifiableList(out));
        }
        return out;
    }

    private static List<String> safeGet(Future<List<String>> f, long deadlineMs) {
        long remain = Math.max(40L, deadlineMs - System.currentTimeMillis());
        try {
            return f.get(remain, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            f.cancel(true);
            return Collections.emptyList();
        }
    }

    private static void merge(Map<String, Integer> scores, List<String> list, int weight) {
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) {
            String item = cleanTerm(list.get(i));
            if (item == null) continue;
            int bonus = Math.max(1, 10 - i) * weight;
            scores.put(item, scores.getOrDefault(item, 0) + bonus);
        }
    }

    private static String cleanTerm(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("<[^>]+>", "").trim();
        if (s.length() < 2 || s.length() > 20) return null;
        // 至少包含一个汉字，过滤掉纯英文杂词或带乱码后缀的词
        boolean hasHan = false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeScript.of(s.charAt(i)) == Character.UnicodeScript.HAN) {
                hasHan = true;
                break;
            }
        }
        if (!hasHan) return null;
        if (s.contains("在线观看") || s.contains("全集") || s.contains("下载") || s.contains("百度")) return null;
        return s;
    }

    private static List<String> fetchIqiyi(String q) {
        List<String> out = new ArrayList<>();
        try {
            String raw = get("https://suggest.video.iqiyi.com/?if=mobile&key=" + enc(q));
            if (raw == null) return out;
            JSONObject obj = new JSONObject(raw);
            JSONArray data = obj.optJSONArray("data");
            if (data == null) return out;
            for (int i = 0; i < Math.min(8, data.length()); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item != null) {
                    String name = item.optString("name", "").trim();
                    if (!name.isEmpty()) out.add(name);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<String> fetchBilibili(String q) {
        List<String> out = new ArrayList<>();
        try {
            String raw = get("https://s.search.bilibili.com/main/suggest?term=" + enc(q));
            if (raw == null) return out;
            JSONObject obj = new JSONObject(raw);
            JSONObject result = obj.optJSONObject("result");
            JSONArray tags = result != null ? result.optJSONArray("tag") : null;
            if (tags == null) return out;
            for (int i = 0; i < Math.min(8, tags.length()); i++) {
                JSONObject item = tags.optJSONObject(i);
                if (item != null) {
                    String val = item.optString("value", "").trim();
                    if (!val.isEmpty()) out.add(val);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<String> fetchYouku(String q) {
        List<String> out = new ArrayList<>();
        try {
            String raw = get("https://tip.soku.com/search_tip_1?query=" + enc(q));
            if (raw == null) return out;
            JSONObject obj = new JSONObject(raw);
            JSONArray r = obj.optJSONArray("r");
            if (r == null) return out;
            for (int i = 0; i < Math.min(8, r.length()); i++) {
                JSONObject item = r.optJSONObject(i);
                if (item != null) {
                    String w = item.optString("w", "").trim();
                    if (!w.isEmpty()) out.add(w);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
    }

    private static String get(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(2000);
            conn.setRequestProperty("User-Agent", Catalog.USER_AGENT);
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
