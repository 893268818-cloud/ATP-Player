package app.atp.player.androidtv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本机观看记录、单集进度与已看状态持久化（对齐 Apple TV PlaybackHistoryStore）。
 */
final class PlaybackHistory {
    record Entry(Catalog.Title title, Catalog.Episode episode, long position, long duration, long watchedAt) {
        Entry(Catalog.Title title, Catalog.Episode episode, long position) {
            this(title, episode, position, 0L, 0L);
        }

        Entry(Catalog.Title title, Catalog.Episode episode, long position, long duration) {
            this(title, episode, position, duration, System.currentTimeMillis());
        }

        double progress() {
            if (duration <= 0 || position <= 0) return 0.0;
            return Math.min(1.0, Math.max(0.0, (double) position / duration));
        }

        boolean isFinished() {
            return duration > 0 && progress() >= 0.94;
        }

        boolean isInProgress() {
            return !isFinished() && (position >= 15_000L || progress() >= 0.03);
        }

        String remainingPill() {
            if (duration > 0 && position > 10_000L) {
                if (isFinished()) return "已看完";
                long remMin = Math.max(1L, Math.round((duration - position) / 60_000.0));
                return "剩 " + remMin + " 分钟";
            }
            return "";
        }

        String resumeHint() {
            if (duration > 0 && position > 10_000L) {
                if (isFinished()) return episode.name() + " · 已看完";
                return episode.name() + " · " + formatTime(position);
            }
            return episode.name();
        }

        String relativeWatchedAt() {
            if (watchedAt <= 0L) return "";
            long diffSec = Math.max(0L, (System.currentTimeMillis() - watchedAt) / 1000L);
            if (diffSec < 90L) return "刚刚";
            if (diffSec < 3600L) return (diffSec / 60L) + " 分钟前";
            if (diffSec < 86_400L) return (diffSec / 3600L) + " 小时前";
            if (diffSec < 172_800L) return "昨天";
            return new SimpleDateFormat("MM-dd", Locale.CHINA).format(new Date(watchedAt));
        }
    }

    private final SharedPreferences preferences;
    private final SharedPreferences watchedPrefs;
    private List<Entry> cachedEntries;
    private final Map<String, Entry> entryByKey = new java.util.HashMap<>();
    private final Map<Long, Entry> latestByTitle = new java.util.HashMap<>();
    private Map<String, Boolean> watchedCache;

    PlaybackHistory(Context context) {
        preferences = context.getSharedPreferences("atp-tv-history", Context.MODE_PRIVATE);
        watchedPrefs = context.getSharedPreferences("atp-tv-watched", Context.MODE_PRIVATE);
    }

    private static String watchKey(long titleId, Catalog.Episode ep) {
        return titleId + ":" + ep.identity();
    }

    private synchronized void ensureEntriesLoaded() {
        if (cachedEntries != null) return;
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(preferences.getString("entries", "[]"));
            for (int i = 0; i < data.length(); i++) {
                JSONObject entry = data.getJSONObject(i);
                entries.add(new Entry(
                        SearchIndex.readTitle(entry.getJSONObject("title")),
                        new Catalog.Episode(URI.create(entry.getString("address")), entry.getString("episode")),
                        entry.optLong("position", 0L),
                        entry.optLong("duration", 0L),
                        entry.optLong("watchedAt", 0L)));
            }
        } catch (Exception ignored) {
        }
        rebuildEntryIndexes(entries);
    }

    private void rebuildEntryIndexes(List<Entry> entries) {
        cachedEntries = entries;
        entryByKey.clear();
        latestByTitle.clear();
        for (Entry e : entries) {
            entryByKey.putIfAbsent(watchKey(e.title().id(), e.episode()), e);
            latestByTitle.putIfAbsent(e.title().id(), e);
        }
    }

    private synchronized void ensureWatchedLoaded() {
        if (watchedCache != null) return;
        watchedCache = new java.util.HashMap<>();
        try {
            for (Map.Entry<String, ?> kv : watchedPrefs.getAll().entrySet()) {
                if (kv.getValue() instanceof Boolean b) {
                    watchedCache.put(kv.getKey(), b);
                }
            }
        } catch (Exception ignored) {
        }
    }

    synchronized boolean isWatched(long titleId, Catalog.Episode ep) {
        if (ep == null) return false;
        ensureWatchedLoaded();
        String key = watchKey(titleId, ep);
        Boolean explicit = watchedCache.get(key);
        if (explicit != null) {
            return explicit;
        }
        Entry e = findEpisode(titleId, ep);
        return e != null && e.isFinished();
    }

    synchronized boolean toggleWatched(long titleId, Catalog.Episode ep) {
        boolean next = !isWatched(titleId, ep);
        markWatched(titleId, ep, next);
        return next;
    }

    synchronized void markWatched(long titleId, Catalog.Episode ep, boolean watched) {
        if (ep == null) return;
        ensureWatchedLoaded();
        String key = watchKey(titleId, ep);
        watchedCache.put(key, watched);
        watchedPrefs.edit().putBoolean(key, watched).apply();
    }

    synchronized Entry findEpisode(long titleId, Catalog.Episode ep) {
        if (ep == null) return null;
        ensureEntriesLoaded();
        return entryByKey.get(watchKey(titleId, ep));
    }

    synchronized Entry latestForTitle(long titleId) {
        ensureEntriesLoaded();
        return latestByTitle.get(titleId);
    }

    synchronized List<Entry> read() {
        ensureEntriesLoaded();
        return new ArrayList<>(cachedEntries);
    }

    /** 按影片 ID 合并去重（每部剧在“继续观看”和“全部历史”只保留最近观看的一集）。 */
    synchronized List<Entry> readMergedByTitle() {
        ensureEntriesLoaded();
        Map<Long, Entry> merged = new LinkedHashMap<>();
        for (Entry e : cachedEntries) {
            merged.putIfAbsent(e.title().id(), e);
        }
        return new ArrayList<>(merged.values());
    }

    /** 仍在观看中的剧集（用于首页“继续观看”及历史页顶部“正在观看”16:9 横栏；过滤已自然看完及手动标为已看的剧集）。 */
    synchronized List<Entry> readInProgressByTitle() {
        List<Entry> merged = readMergedByTitle();
        List<Entry> active = new ArrayList<>();
        for (Entry e : merged) {
            if (!e.isFinished() && !isWatched(e.title().id(), e.episode())) {
                active.add(e);
            }
        }
        return active;
    }

    void save(Catalog.Title title, Catalog.Episode episode, long position) {
        save(title, episode, position, 0L);
    }

    synchronized void save(Catalog.Title title, Catalog.Episode episode, long position, long duration) {
        ensureEntriesLoaded();
        try {
            long now = System.currentTimeMillis();
            Entry fresh = new Entry(title, episode, Math.max(0L, position), Math.max(0L, duration), now);
            List<Entry> nextList = new ArrayList<>(Math.min(80, cachedEntries.size() + 1));
            nextList.add(fresh);
            JSONArray data = new JSONArray();
            data.put(write(fresh));
            for (Entry entry : cachedEntries) {
                if (data.length() >= 80) break;
                if (entry.title().id() != title.id() || !entry.episode().identity().equals(episode.identity())) {
                    nextList.add(entry);
                    data.put(write(entry));
                }
            }
            rebuildEntryIndexes(nextList);
            preferences.edit().putString("entries", data.toString()).apply();
            if (fresh.isFinished()) {
                markWatched(title.id(), episode, true);
            }
        } catch (Exception ignored) {
        }
    }

    synchronized void removeTitle(long titleId) {
        ensureEntriesLoaded();
        ensureWatchedLoaded();
        try {
            List<Entry> nextList = new ArrayList<>();
            JSONArray data = new JSONArray();
            for (Entry entry : cachedEntries) {
                if (entry.title().id() != titleId) {
                    nextList.add(entry);
                    data.put(write(entry));
                }
            }
            rebuildEntryIndexes(nextList);
            preferences.edit().putString("entries", data.toString()).apply();

            String prefix = titleId + ":";
            SharedPreferences.Editor wEd = watchedPrefs.edit();
            boolean removedWatch = false;
            java.util.Iterator<String> it = watchedCache.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (k.startsWith(prefix)) {
                    it.remove();
                    wEd.remove(k);
                    removedWatch = true;
                }
            }
            if (removedWatch) wEd.apply();
        } catch (Exception ignored) {
        }
    }

    synchronized void clearAll() {
        rebuildEntryIndexes(new ArrayList<>());
        watchedCache = new java.util.HashMap<>();
        preferences.edit().remove("entries").apply();
        watchedPrefs.edit().clear().apply();
    }

    static String formatTime(long millis) {
        long totalSec = Math.max(0L, millis / 1000L);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static JSONObject write(Entry entry) throws Exception {
        return new JSONObject()
                .put("title", SearchIndex.writeTitle(entry.title()))
                .put("address", entry.episode().address().toString())
                .put("episode", entry.episode().name())
                .put("position", entry.position())
                .put("duration", entry.duration())
                .put("watchedAt", entry.watchedAt());
    }
}
