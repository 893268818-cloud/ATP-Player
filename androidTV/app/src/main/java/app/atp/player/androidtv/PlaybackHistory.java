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

    PlaybackHistory(Context context) {
        preferences = context.getSharedPreferences("atp-tv-history", Context.MODE_PRIVATE);
        watchedPrefs = context.getSharedPreferences("atp-tv-watched", Context.MODE_PRIVATE);
    }

    private static String watchKey(long titleId, Catalog.Episode ep) {
        return titleId + ":" + ep.identity();
    }

    boolean isWatched(long titleId, Catalog.Episode ep) {
        if (ep == null) return false;
        String key = watchKey(titleId, ep);
        if (watchedPrefs.contains(key)) {
            return watchedPrefs.getBoolean(key, false);
        }
        Entry e = findEpisode(titleId, ep);
        return e != null && e.isFinished();
    }

    boolean toggleWatched(long titleId, Catalog.Episode ep) {
        boolean next = !isWatched(titleId, ep);
        markWatched(titleId, ep, next);
        return next;
    }

    void markWatched(long titleId, Catalog.Episode ep, boolean watched) {
        if (ep == null) return;
        watchedPrefs.edit().putBoolean(watchKey(titleId, ep), watched).apply();
    }

    Entry findEpisode(long titleId, Catalog.Episode ep) {
        if (ep == null) return null;
        for (Entry e : read()) {
            if (e.title().id() == titleId && e.episode().identity().equals(ep.identity())) {
                return e;
            }
        }
        return null;
    }

    Entry latestForTitle(long titleId) {
        for (Entry e : read()) {
            if (e.title().id() == titleId) return e;
        }
        return null;
    }

    List<Entry> read() {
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
        return entries;
    }

    /** 按影片 ID 合并去重（每部剧在“继续观看”和“全部历史”只保留最近观看的一集）。 */
    List<Entry> readMergedByTitle() {
        Map<Long, Entry> merged = new LinkedHashMap<>();
        for (Entry e : read()) {
            merged.putIfAbsent(e.title().id(), e);
        }
        return new ArrayList<>(merged.values());
    }

    /** 仍在观看中的剧集（用于首页“继续观看”及历史页顶部“正在观看”16:9 横栏）。 */
    List<Entry> readInProgressByTitle() {
        List<Entry> merged = readMergedByTitle();
        List<Entry> active = new ArrayList<>();
        for (Entry e : merged) {
            if (!e.isFinished()) {
                active.add(e);
            }
        }
        return active;
    }

    void save(Catalog.Title title, Catalog.Episode episode, long position) {
        save(title, episode, position, 0L);
    }

    void save(Catalog.Title title, Catalog.Episode episode, long position, long duration) {
        try {
            long now = System.currentTimeMillis();
            Entry fresh = new Entry(title, episode, Math.max(0L, position), Math.max(0L, duration), now);
            JSONArray data = new JSONArray();
            data.put(write(fresh));
            for (Entry entry : read()) {
                if (data.length() >= 80) break;
                if (entry.title().id() != title.id() || !entry.episode().identity().equals(episode.identity())) {
                    data.put(write(entry));
                }
            }
            preferences.edit().putString("entries", data.toString()).apply();
            if (fresh.isFinished()) {
                markWatched(title.id(), episode, true);
            }
        } catch (Exception ignored) {
        }
    }

    void removeTitle(long titleId) {
        try {
            JSONArray data = new JSONArray();
            for (Entry entry : read()) {
                if (entry.title().id() != titleId) {
                    data.put(write(entry));
                }
            }
            preferences.edit().putString("entries", data.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    void clearAll() {
        preferences.edit().remove("entries").apply();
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
