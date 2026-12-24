package app.atp.player.androidtv;

import android.content.Context;
import android.os.Build;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 共用 Apple TV 的拼音字表，优先匹配已浏览的真实片名和常用搜索。 */
final class SearchIndex {
    record Shortcut(String label, String query, String fallback, String[] aliases) {}
    static final Shortcut[] FAVORITES = {
            new Shortcut("超级飞侠", "超级飞侠", "超级飞", new String[]{"Super Wings", "cjfx"}),
            new Shortcut("小砾工程队", "汪汪队之小砾与工程家族", "小砾",
                    new String[]{"小砾与工程家族", "小砾和他的工程队", "Rubble & Crew", "xlgcd"}),
            new Shortcut("汪汪队", "汪汪队立大功", "汪汪", new String[]{"汪汪队", "汪汪队立大功", "PAW Patrol", "wwd", "wwdldg"}),
            new Shortcut("汪汪队 英文", "汪汪队 英文", "汪汪队", new String[]{"PAW Patrol English", "wwdyw"}),
            new Shortcut("海底小纵队", "海底小纵队", "海底小", new String[]{"Octonauts", "Above & Beyond", "hdxzd"}),
            new Shortcut("海底小纵队 英文", "海底小纵队 英文", "海底小纵队", new String[]{"Octonauts English", "hdxzdyw"}),
            new Shortcut("小猪佩奇", "小猪佩奇", "佩奇", new String[]{"Peppa Pig", "xzpq"})
    };

    /** 预置高频片名词典（对齐 Apple TV TitleSearchIndex.starterTitles），离线首字母也能秒出联想。 */
    static final String[] STARTER_TITLES = {
            "汪汪队立大功", "汪汪队之小砾与工程家族", "超级飞侠", "海底小纵队", "小猪佩奇", "熊出没", "喜羊羊与灰太狼",
            "奥特曼", "猪猪侠", "宝宝巴士", "舒克贝塔", "名侦探柯南", "海贼王", "鬼灭之刃", "千与千寻", "龙猫",
            "疯狂动物城", "哪吒之魔童闹海", "哪吒之魔童降世", "长安三万里", "寻梦环游记", "玩具总动员", "冰雪奇缘",
            "庆余年", "三体", "繁花", "漫长的季节", "狂飙", "甄嬛传", "知否知否应是绿肥红瘦", "西游记", "武林外传",
            "猎魔人", "纸钞屋", "无耻之徒", "绝命毒师", "权力的游戏", "怪奇物语", "黑镜", "老友记", "生活大爆炸",
            "复仇者联盟", "哈利波特", "指环王", "星际穿越", "盗梦空间", "阿凡达", "泰坦尼克号", "肖申克的救赎"
    };

    private record Key(String name, String spelling, String initials, List<Set<Character>> choices) {
        boolean exact(String query) {
            return !query.isEmpty() && (query.equals(name) || query.equals(spelling) || query.equals(initials));
        }

        int score(String query, boolean roman) {
            if (query.isEmpty()) {
                return 0;
            }
            if (name.equals(query)) {
                return 100;
            }
            if (name.startsWith(query)) {
                return 94;
            }
            if (spelling.equals(query) || initials.equals(query)) {
                return 92;
            }
            if (roman) {
                if (spelling.startsWith(query) || initials.startsWith(query)) {
                    return 84;
                }
                if (query.length() >= 3) {
                    if (alternatePrefix(query)) {
                        return 76;
                    }
                    if (initials.contains(query) || spelling.contains(query)) {
                        return 68;
                    }
                }
            }
            return name.contains(query) ? 65 : 0;
        }

        private boolean alternatePrefix(String query) {
            if (query.length() > choices.size()) {
                return false;
            }
            for (int index = 0; index < query.length(); index++) {
                if (!choices.get(index).contains(query.charAt(index))) {
                    return false;
                }
            }
            return true;
        }
    }

    private record Entry(Catalog.Title title, Key key) {}
    private record Match(Entry entry, int score) {}
    private final Map<String, String> syllables = new LinkedHashMap<>();
    private final Map<Integer, String> preferred = new HashMap<>();
    private final Map<Integer, Set<Character>> initials = new HashMap<>();
    private final Map<Long, Entry> titles = new LinkedHashMap<>();
    private final Map<String, Key> keyCache = new HashMap<>();
    private final AtomicFile saved;
    private boolean loaded;

    SearchIndex(Context context) {
        this.saved = new AtomicFile(new File(context.getCacheDir(), "tv-title-index.json"));
        try (InputStream input = context.getAssets().open("PinyinCharacters.json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read; (read = input.read(buffer)) != -1; ) {
                bytes.write(buffer, 0, read);
            }
            JSONObject data = new JSONObject(bytes.toString("UTF-8"));
            java.util.Iterator<String> keys = data.keys();
            while (keys.hasNext()) {
                String syllable = keys.next();
                String characters = data.getString(syllable);
                syllables.put(syllable, characters);
                characters.codePoints().forEach(character -> {
                    preferred.putIfAbsent(character, syllable);
                    initials.computeIfAbsent(character, unused -> new LinkedHashSet<>()).add(syllable.charAt(0));
                });
            }
        } catch (Exception unavailable) {
            android.util.Log.e("ATP.Search", "无法载入拼音字表", unavailable);
        }
    }

    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            JSONArray data = new JSONArray(new String(saved.readFully(), StandardCharsets.UTF_8));
            for (int i = 0; i < data.length(); i++) {
                Catalog.Title title = readTitle(data.getJSONObject(i));
                // 旧版本缓存的采集站“英文”条目语言标注不可信（实测多为国语配音），不再从本地缓存恢复，由实时搜索按最新规则重新筛选
                if (isUntrustedSupplemental(title)) continue;
                titles.put(title.id(), new Entry(title, key(title.name())));
            }
        } catch (Exception ignored) {
            // 缓存可失效，重新浏览时会补回。
        }
    }

    void seedIfAbsent(List<Catalog.Title> seeds) {
        synchronized (this) {
            load();
            for (Catalog.Title title : seeds) {
                if (!titles.containsKey(title.id())) {
                    titles.put(title.id(), new Entry(title, key(title.name())));
                }
            }
        }
    }

    void remember(List<Catalog.Title> found) {
        List<Catalog.Title> snapshot = null;
        synchronized (this) {
            load();
            boolean changed = false;
            for (Catalog.Title title : found) {
                if (isUntrustedSupplemental(title)) continue;
                Entry previous = titles.get(title.id());
                if (previous == null) {
                    titles.put(title.id(), new Entry(title, key(title.name())));
                    changed = true;
                } else if (!previous.title().equals(title)) {
                    // 绝不用 archive.org 慢图床或空海报覆盖已经升级好的竖版海报
                    String prevPoster = previous.title().poster();
                    String nextPoster = title.poster();
                    boolean prevBetterPoster = prevPoster != null && !prevPoster.isEmpty()
                            && !prevPoster.contains("archive.org")
                            && (nextPoster == null || nextPoster.isEmpty() || nextPoster.contains("archive.org"));
                    Catalog.Title merged = prevBetterPoster
                            ? new Catalog.Title(title.id(), title.name(), prevPoster,
                            title.subtitle().isEmpty() ? previous.title().subtitle() : title.subtitle(),
                            title.rating().isEmpty() ? previous.title().rating() : title.rating(),
                            title.sourceRef())
                            : title;
                    if (!previous.title().equals(merged)) {
                        titles.put(title.id(), new Entry(merged, key(merged.name())));
                        changed = true;
                    }
                }
            }
            while (titles.size() > 3600) {
                titles.remove(titles.keySet().iterator().next());
            }
            if (changed) {
                snapshot = new ArrayList<>(titles.size());
                for (Entry entry : titles.values()) {
                    snapshot.add(entry.title());
                }
            }
        }
        if (snapshot == null) return;
        // 磁盘 JSON 写入移出 synchronized 锁，彻底消除点击搜索时的主线程阻塞
        synchronized (saved) {
            java.io.FileOutputStream output = null;
            try {
                JSONArray data = new JSONArray();
                for (Catalog.Title t : snapshot) {
                    data.put(writeTitle(t));
                }
                output = saved.startWrite();
                output.write(data.toString().getBytes(StandardCharsets.UTF_8));
                saved.finishWrite(output);
            } catch (Exception ignored) {
                saved.failWrite(output);
            }
        }
    }

    synchronized boolean hasIndex() {
        load();
        return titles.size() >= 200;
    }

    /** 返回适合电视展示的前排联想，查询可以是中文、全拼或首字母（主系列按季序排齐）。 */
    synchronized List<String> suggestions(String draft) {
        String query = compact(draft);
        boolean roman = query.matches("[a-z0-9]+");
        String canonical = onlineQuery(draft);
        boolean wantsEnglish = SearchResultSorter.prefersEnglish(draft);
        Set<String> picks = new LinkedHashSet<>();
        for (Shortcut item : FAVORITES) {
            if (shortcutScore(item, query, roman) > 0) {
                picks.add(item.query());
            }
        }
        for (String starter : STARTER_TITLES) {
            if (!query.isEmpty() && key(starter).score(query, roman) > 0) {
                picks.add(starter);
            }
        }
        List<Catalog.Title> local = new ArrayList<>(matches(draft));
        if (roman && !canonical.equals(draft)) {
            Set<Long> seen = new LinkedHashSet<>();
            for (Catalog.Title t : local) seen.add(t.id());
            for (Catalog.Title t : matches(canonical)) {
                if (seen.add(t.id())) local.add(t);
            }
        }
        List<Catalog.Title> sorted = SearchResultSorter.sort(local, canonical, wantsEnglish);
        for (Catalog.Title match : sorted) {
            picks.add(match.name());
            if (picks.size() >= 10) {
                break;
            }
        }
        return new ArrayList<>(picks);
    }

    /** 若首字母/别名唯一对应高频片名或已缓存片名，直接还原成中文关键词供片源检索。 */
    synchronized String onlineQuery(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String base = SearchResultSorter.strippedBaseQuery(raw);
        String canonical = SearchResultSorter.canonicalQuery(base);
        Shortcut sc = shortcut(base);
        if (sc != null) return sc.query();
        String keyStr = compact(base);
        if (!canonical.equals(base) || keyStr.length() < 2 || !SearchResultSorter.isRomanized(keyStr)) {
            return canonical;
        }
        Set<String> exactStarters = new LinkedHashSet<>();
        for (String s : STARTER_TITLES) {
            if (key(s).exact(keyStr)) exactStarters.add(SearchResultSorter.canonicalQuery(s));
        }
        if (exactStarters.size() == 1) return exactStarters.iterator().next();
        if (keyStr.length() >= 3) {
            load();
            Set<String> exactIndexed = new LinkedHashSet<>();
            for (Entry e : titles.values()) {
                if (e.key().exact(keyStr)) exactIndexed.add(e.title().name());
            }
            if (exactIndexed.size() == 1) return exactIndexed.iterator().next();
        }
        return canonical;
    }

    synchronized List<Catalog.Title> matches(String draft) {
        load();
        String query = compact(draft);
        boolean roman = query.matches("[a-z0-9]+");
        List<Match> matches = new ArrayList<>();
        if (!query.isEmpty()) {
            for (Entry entry : titles.values()) {
                int score = entry.key().score(query, roman);
                if (score > 0) {
                    matches.add(new Match(entry, score));
                }
            }
        }
        matches.sort(Comparator.comparingInt(Match::score).reversed()
                .thenComparingInt(item -> item.entry().key().name().length()));
        List<Catalog.Title> output = new ArrayList<>();
        for (Match match : matches) {
            output.add(match.entry().title());
            if (output.size() >= 60) {
                break;
            }
        }
        return output;
    }

    Shortcut shortcut(String draft) {
        String query = compact(draft);
        for (Shortcut item : FAVORITES) {
            if (key(item.label()).exact(query) || key(item.query()).exact(query)) {
                return item;
            }
            for (String alias : item.aliases()) {
                if (key(alias).exact(query)) {
                    return item;
                }
            }
        }
        return null;
    }

    private int shortcutScore(Shortcut item, String query, boolean roman) {
        int score = Math.max(key(item.label()).score(query, roman), key(item.query()).score(query, roman));
        for (String alias : item.aliases()) {
            score = Math.max(score, key(alias).score(query, roman));
        }
        return score;
    }

    /** 精确音节优先，也能在只输入音节开头时选字。 */
    List<String> characters(String reading) {
        if (reading.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> result = new LinkedHashSet<>();
        String exact = syllables.get(reading);
        if (exact != null) {
            exact.codePoints().forEach(ch -> result.add(new String(Character.toChars(ch))));
        } else {
            for (Map.Entry<String, String> item : syllables.entrySet()) {
                if (item.getKey().startsWith(reading)) {
                    item.getValue().codePoints().limit(8).forEach(ch -> result.add(new String(Character.toChars(ch))));
                }
            }
        }
        return new ArrayList<>(result);
    }

    private Key key(String source) {
        if (source == null) return new Key("", "", "", Collections.emptyList());
        Key cached = keyCache.get(source);
        if (cached != null) return cached;
        String name = compact(source);
        StringBuilder spelling = new StringBuilder();
        StringBuilder head = new StringBuilder();
        List<Set<Character>> choices = new ArrayList<>();
        boolean afterLatin = false;
        for (int ch : name.codePoints().toArray()) {
            String reading = preferred.get(ch);
            if (reading != null) {
                spelling.append(reading);
                head.append(reading.charAt(0));
                choices.add(initials.get(ch));
                afterLatin = false;
            } else {
                spelling.appendCodePoint(ch);
                if (ch < 128 && !afterLatin) {
                    head.append((char) ch);
                    choices.add(Collections.singleton((char) ch));
                }
                afterLatin = ch < 128;
            }
        }
        Key built = new Key(name, spelling.toString(), head.toString(), choices);
        if (keyCache.size() < 4096) keyCache.put(source, built);
        return built;
    }

    private static String compact(String value) {
        String text = Normalizer.normalize(value, Normalizer.Form.NFKD);
        if (Build.VERSION.SDK_INT >= 29) {
            text = Simplified.convert(text);
        }
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    @android.annotation.TargetApi(29)
    private static final class Simplified {
        private static final ThreadLocal<android.icu.text.Transliterator> TRANSLITERATOR =
                ThreadLocal.withInitial(() -> android.icu.text.Transliterator.getInstance("Traditional-Simplified"));

        private static String convert(String text) {
            return TRANSLITERATOR.get().transliterate(text);
        }
    }

    private static boolean isUntrustedSupplemental(Catalog.Title title) {
        String ref = title.sourceRef();
        return ref != null && ref.startsWith("maccms:");
    }

    static JSONObject writeTitle(Catalog.Title title) throws JSONException {
        JSONObject obj = new JSONObject()
                .put("id", title.id())
                .put("name", title.name())
                .put("poster", title.poster())
                .put("subtitle", title.subtitle())
                .put("rating", title.rating());
        if (title.sourceRef() != null && !title.sourceRef().isEmpty()) {
            obj.put("sourceRef", title.sourceRef());
        }
        return obj;
    }

    static Catalog.Title readTitle(JSONObject data) throws JSONException {
        return new Catalog.Title(
                data.getLong("id"),
                data.getString("name"),
                data.optString("poster"),
                data.optString("subtitle"),
                data.optString("rating"),
                data.optString("sourceRef", ""));
    }
}
