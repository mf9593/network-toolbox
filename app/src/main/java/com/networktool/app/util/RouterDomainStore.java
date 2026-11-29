package com.networktool.app.util;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 路由器域名配置的读写。
 *
 * <p>默认值来自 {@code assets/routerList.json}；用户在设备扫描页增删改后写入
 * {@code app_settings} 的 {@code router_domains_json}，之后扫描优先使用这份配置。
 * 存的是 {@code {"routers":[{"brand":"...","link":"..."}]}}，和 assets 格式一致，
 * 空数组表示用户主动清空了列表，不再回退默认值。</p>
 */
public final class RouterDomainStore {

    private static final String TAG = "RouterDomainStore";
    private static final String PREFS = "app_settings";
    private static final String KEY = "router_domains_json";

    private RouterDomainStore() {
    }

    /** 一条路由器域名：品牌 + 域名（不带 http://） */
    public static final class Entry {
        public final String brand;
        public final String link;

        public Entry(String brand, String link) {
            this.brand = brand == null ? "" : brand;
            this.link = link == null ? "" : link;
        }
    }

    /**
     * 读取当前配置。
     *
     * <p>有用户配置就原样返回（包括空列表）；没有配置或配置损坏时才回退 assets。</p>
     */
    public static List<Entry> load(Context context) {
        if (context == null) return new ArrayList<>();
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = prefs.getString(KEY, null);
            if (json != null) {
                List<Entry> saved = parse(json);
                if (saved != null) return saved;
            }
        } catch (Exception e) {
            android.util.Log.w(TAG, "读取路由器域名配置失败: " + e.getMessage());
        }
        return loadDefaults(context);
    }

    /** 保存当前配置（空列表也会保存，表示用户主动清空）。 */
    public static void save(Context context, List<Entry> entries) {
        if (context == null) return;
        JSONArray array = new JSONArray();
        if (entries != null) {
            for (Entry entry : entries) {
                if (entry == null || entry.link.isEmpty()) continue;
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("brand", entry.brand);
                    obj.put("link", entry.link);
                    array.put(obj);
                } catch (Exception ignored) {
                }
            }
        }
        try {
            JSONObject root = new JSONObject();
            root.put("routers", array);
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY, root.toString())
                    .apply();
        } catch (Exception e) {
            android.util.Log.e(TAG, "保存路由器域名配置失败: " + e.getMessage());
        }
    }

    /** 从 assets 读取内置默认列表。 */
    public static List<Entry> loadDefaults(Context context) {
        List<Entry> defaults = new ArrayList<>();
        if (context == null) return defaults;
        try (InputStream is = context.getAssets().open("routerList.json");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            List<Entry> parsed = parse(sb.toString());
            if (parsed != null) defaults.addAll(parsed);
        } catch (Exception e) {
            android.util.Log.w(TAG, "读取 assets/routerList.json 失败: " + e.getMessage());
        }
        if (defaults.isEmpty()) {
            defaults.add(new Entry("TP-Link", "tplogin.cn"));
            defaults.add(new Entry("小米路由", "miwifi.com"));
        }
        return defaults;
    }

    /** 解析 {"routers":[...]}；格式不对返回 null，区别于“合法但为空”的列表。 */
    private static List<Entry> parse(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray array = root.optJSONArray("routers");
            if (array == null) return null;
            List<Entry> result = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String brand = obj.optString("brand", "").trim();
                String link = obj.optString("link", "").trim();
                if (brand.isEmpty() || link.isEmpty()) continue;
                result.add(new Entry(brand, link));
            }
            return result;
        } catch (Exception e) {
            return null;
        }
    }
}
