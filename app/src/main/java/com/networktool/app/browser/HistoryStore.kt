package com.networktool.app.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 浏览历史：JSON 存 SharedPreferences，零依赖（和 BookmarkStore 同一套写法）。
 *
 * 只记主框架的 http/https 页面；同一个地址重复访问时**移到最前面**并更新时间，
 * 而不是堆一长串重复项（否则历史里全是同一个站点）。
 */
class HistoryStore(context: Context) {

    private val sp = context.getSharedPreferences("history", Context.MODE_PRIVATE)

    data class Item(val title: String, val url: String, val time: Long)

    fun all(): MutableList<Item> {
        val raw = sp.getString(KEY, null) ?: return mutableListOf()
        val list = mutableListOf<Item>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (url.isBlank()) continue
                list.add(Item(o.optString("title", url), url, o.optLong("time", 0L)))
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun size(): Int = all().size

    /** 记一条访问。[title] 为空时用地址兜底；start 页 / about: 这类不记 */
    fun record(title: String, url: String) {
        if (!url.startsWith("http")) return
        val list = all()
        list.removeAll { it.url == url }
        list.add(0, Item(title.trim().ifBlank { url }, url, System.currentTimeMillis()))
        while (list.size > MAX_ITEMS) list.removeAt(list.size - 1)
        save(list)
    }

    fun remove(url: String) {
        val list = all()
        list.removeAll { it.url == url }
        save(list)
    }

    fun clear() = sp.edit().remove(KEY).apply()

    private fun save(list: List<Item>) {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject()
                    .put("title", item.title)
                    .put("url", item.url)
                    .put("time", item.time)
            )
        }
        sp.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val KEY = "items"

        /** 上限：再多列表也没人看，且 JSON 一次读写的开销要可控 */
        private const val MAX_ITEMS = 1000
    }
}
