package app.atp.player.androidtv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线影片收藏存储（对齐 Apple TV 端 OnlineFavoritesStore，上限 200 部，按收藏时间倒序）。
 */
final class FavoritesStore {
    private static final int MAX_ENTRIES = 200;

    record Item(Catalog.Title title, String note, long favoritedAt) {}

    private final SharedPreferences prefs;
    private List<Item> cachedItems;
    private java.util.Set<Long> cachedIds;

    FavoritesStore(Context context) {
        this.prefs = context.getSharedPreferences("atp-tv-favorites", Context.MODE_PRIVATE);
    }

    private synchronized void ensureLoaded() {
        if (cachedItems != null) return;
        List<Item> list = new ArrayList<>();
        java.util.Set<Long> ids = new java.util.HashSet<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                Catalog.Title title = SearchIndex.readTitle(obj.getJSONObject("title"));
                String note = obj.optString("note", "");
                long ts = obj.optLong("favoritedAt", 0L);
                list.add(new Item(title, note, ts));
                ids.add(title.id());
            }
        } catch (Exception ignored) {
        }
        cachedItems = list;
        cachedIds = ids;
    }

    synchronized List<Item> read() {
        ensureLoaded();
        return new ArrayList<>(cachedItems);
    }

    synchronized List<Catalog.Title> titles() {
        ensureLoaded();
        List<Catalog.Title> out = new ArrayList<>(cachedItems.size());
        for (Item item : cachedItems) out.add(item.title());
        return out;
    }

    synchronized boolean isFavorited(long titleId) {
        ensureLoaded();
        return cachedIds.contains(titleId);
    }

    /** 切换收藏状态；返回最新状态（true=已收藏，false=已取消）。 */
    synchronized boolean toggle(Catalog.Title title, String note) {
        ensureLoaded();
        for (int i = 0; i < cachedItems.size(); i++) {
            if (cachedItems.get(i).title().id() == title.id()) {
                cachedItems.remove(i);
                cachedIds.remove(title.id());
                writeAll(cachedItems);
                return false;
            }
        }
        String cleanNote = note != null ? note.trim() : "";
        cachedItems.add(0, new Item(title, cleanNote, System.currentTimeMillis()));
        cachedIds.add(title.id());
        if (cachedItems.size() > MAX_ENTRIES) {
            cachedItems = new ArrayList<>(cachedItems.subList(0, MAX_ENTRIES));
            cachedIds.clear();
            for (Item item : cachedItems) cachedIds.add(item.title().id());
        }
        writeAll(cachedItems);
        return true;
    }

    synchronized void remove(long titleId) {
        ensureLoaded();
        if (cachedIds.remove(titleId)) {
            cachedItems.removeIf(item -> item.title().id() == titleId);
            writeAll(cachedItems);
        }
    }

    synchronized void clearAll() {
        cachedItems = new ArrayList<>();
        cachedIds = new java.util.HashSet<>();
        prefs.edit().remove("items").apply();
    }

    private void writeAll(List<Item> items) {
        try {
            JSONArray arr = new JSONArray();
            for (Item item : items) {
                arr.put(new JSONObject()
                        .put("title", SearchIndex.writeTitle(item.title()))
                        .put("note", item.note())
                        .put("favoritedAt", item.favoritedAt()));
            }
            prefs.edit().putString("items", arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}
