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

    FavoritesStore(Context context) {
        this.prefs = context.getSharedPreferences("atp-tv-favorites", Context.MODE_PRIVATE);
    }

    List<Item> read() {
        List<Item> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                Catalog.Title title = SearchIndex.readTitle(obj.getJSONObject("title"));
                String note = obj.optString("note", "");
                long ts = obj.optLong("favoritedAt", 0L);
                list.add(new Item(title, note, ts));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    List<Catalog.Title> titles() {
        List<Item> items = read();
        List<Catalog.Title> out = new ArrayList<>(items.size());
        for (Item item : items) out.add(item.title());
        return out;
    }

    boolean isFavorited(long titleId) {
        for (Item item : read()) {
            if (item.title().id() == titleId) return true;
        }
        return false;
    }

    /** 切换收藏状态；返回最新状态（true=已收藏，false=已取消）。 */
    boolean toggle(Catalog.Title title, String note) {
        List<Item> items = read();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).title().id() == title.id()) {
                items.remove(i);
                writeAll(items);
                return false;
            }
        }
        String cleanNote = note != null ? note.trim() : "";
        items.add(0, new Item(title, cleanNote, System.currentTimeMillis()));
        if (items.size() > MAX_ENTRIES) {
            items = items.subList(0, MAX_ENTRIES);
        }
        writeAll(items);
        return true;
    }

    void remove(long titleId) {
        List<Item> items = read();
        items.removeIf(item -> item.title().id() == titleId);
        writeAll(items);
    }

    void clearAll() {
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
