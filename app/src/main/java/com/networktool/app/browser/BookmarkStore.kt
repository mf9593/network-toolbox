package com.networktool.app.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 书签：JSON 存 SharedPreferences，零依赖 */
class BookmarkStore(context: Context) {

    private val sp = context.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)

    data class Item(val title: String, val url: String)

    fun all(): MutableList<Item> {
        val raw = sp.getString(KEY, null) ?: return mutableListOf()
        val list = mutableListOf<Item>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (url.isBlank()) continue
                list.add(Item(o.optString("title", url), url))
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun add(title: String, url: String) {
        if (url.isBlank()) return
        val list = all()
        list.removeAll { it.url == url }
        list.add(0, Item(title.ifBlank { url }, url))
        save(list)
    }

    fun remove(url: String) {
        val list = all()
        list.removeAll { it.url == url }
        save(list)
    }

    fun contains(url: String): Boolean = all().any { it.url == url }

    fun clear() = sp.edit().remove(KEY).apply()

    private fun save(list: List<Item>) {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(JSONObject().put("title", item.title).put("url", item.url))
        }
        sp.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val KEY = "items"
    }
}
