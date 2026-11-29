package com.networktool.app.util;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 内置浏览器历史记录存储（只存标题、地址和时间，最多 100 条）。
 */
public final class BrowserHistoryStore {

    private static final String PREFS = "browser_history";
    private static final String KEY = "items";
    private static final int MAX_ITEMS = 100;

    private BrowserHistoryStore() {
    }

    public static final class Item {
        public final String title;
        public final String url;
        public final long time;

        public Item(String title, String url, long time) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
            this.time = time;
        }
    }

    public static List<Item> load(Context context) {
        List<Item> result = new ArrayList<>();
        if (context == null) return result;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = prefs.getString(KEY, null);
            if (json == null || json.isEmpty()) return result;
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String url = obj.optString("url");
                if (url.isEmpty()) continue;
                result.add(new Item(obj.optString("title"), url, obj.optLong("time")));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    /** 记录一次访问；同一 URL 会移到最前面，最多保留 100 条 */
    public static void record(Context context, String title, String url) {
        if (context == null || url == null || url.isEmpty()) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return;
        List<Item> items = load(context);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (url.equals(items.get(i).url)) items.remove(i);
        }
        items.add(0, new Item(title, url, System.currentTimeMillis()));
        while (items.size() > MAX_ITEMS) {
            items.remove(items.size() - 1);
        }
        save(context, items);
    }

    public static void clear(Context context) {
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY).apply();
    }

    /** 删除一条历史记录 */
    public static void remove(Context context, String url) {
        if (context == null || url == null) return;
        List<Item> items = load(context);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (url.equals(items.get(i).url)) items.remove(i);
        }
        save(context, items);
    }

    private static void save(Context context, List<Item> items) {
        JSONArray array = new JSONArray();
        for (Item item : items) {
            if (item == null || item.url.isEmpty()) continue;
            try {
                JSONObject obj = new JSONObject();
                obj.put("title", item.title);
                obj.put("url", item.url);
                obj.put("time", item.time);
                array.put(obj);
            } catch (Exception ignored) {
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, array.toString()).apply();
    }
}
