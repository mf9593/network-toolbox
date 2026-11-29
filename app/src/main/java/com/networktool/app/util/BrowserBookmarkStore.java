package com.networktool.app.util;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 内置浏览器书签存储。
 *
 * <p>默认给四个常用站点；用户可以在网页里「添加书签」，首页按书签列表动态渲染。
 * 长按首页书签可删除。</p>
 */
public final class BrowserBookmarkStore {

    private static final String PREFS = "browser_bookmarks";
    private static final String KEY = "items";

    private BrowserBookmarkStore() {
    }

    public static final class Item {
        public final String title;
        public final String url;

        public Item(String title, String url) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
        }
    }

    public static List<Item> load(Context context) {
        List<Item> result = new ArrayList<>();
        if (context == null) return result;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = prefs.getString(KEY, null);
            if (json != null) {
                JSONArray array = new JSONArray(json);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    String url = obj.optString("url");
                    if (url.isEmpty()) continue;
                    result.add(new Item(obj.optString("title"), url));
                }
                return result;
            }
        } catch (Exception ignored) {
        }
        result.addAll(defaults());
        return result;
    }

    /** 添加书签；已经存在时返回 false */
    public static boolean add(Context context, String title, String url) {
        if (context == null || url == null || url.isEmpty()) return false;
        List<Item> items = load(context);
        for (Item item : items) {
            if (url.equals(item.url)) return false;
        }
        items.add(0, new Item(title, url));
        save(context, items);
        return true;
    }

    public static void remove(Context context, String url) {
        if (context == null || url == null) return;
        List<Item> items = load(context);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (url.equals(items.get(i).url)) {
                items.remove(i);
            }
        }
        save(context, items);
    }

    public static void save(Context context, List<Item> items) {
        if (context == null || items == null) return;
        JSONArray array = new JSONArray();
        for (Item item : items) {
            if (item == null || item.url.isEmpty()) continue;
            try {
                JSONObject obj = new JSONObject();
                obj.put("title", item.title);
                obj.put("url", item.url);
                array.put(obj);
            } catch (Exception ignored) {
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, array.toString()).apply();
    }

    private static List<Item> defaults() {
        List<Item> list = new ArrayList<>();
        list.add(new Item("百度", "https://www.baidu.com"));
        list.add(new Item("必应", "https://www.bing.com"));
        list.add(new Item("谷歌", "https://www.google.com"));
        list.add(new Item("搜狗", "https://www.sogou.com"));
        return list;
    }
}
