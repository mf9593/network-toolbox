package com.networktool.app.browser

import android.content.Context

/**
 * 一次性迁移：旧版内置浏览器（已移除的 WebViewActivity）的书签与浏览历史。
 *
 * 两代存储的 JSON 格式完全一致（[{title,url}] / [{title,url,time}]，key 都是 items），
 * 只是 SharedPreferences 文件名不同（browser_bookmarks / browser_history →
 * bookmarks / history），所以直接把 JSON 原样拷过去即可：
 * - 新存储已有数据（用户在新浏览器里加过书签/访问过页面）时不覆盖；
 * - 迁移标记写在 desktop_browser_migrate，避免每次启动重复拷贝。
 */
object BrowserDataMigration {

    private const val TAG = "Migration"
    private const val FLAG_PREFS = "desktop_browser_migrate"
    private const val FLAG = "legacy_data_migrated"

    fun migrate(context: Context) {
        try {
            val target = context.getSharedPreferences(FLAG_PREFS, Context.MODE_PRIVATE)
            if (target.getBoolean(FLAG, false)) return
            copy(context, "browser_bookmarks", "bookmarks")
            copy(context, "browser_history", "history")
            target.edit().putBoolean(FLAG, true).apply()
        } catch (_: Exception) {
        }
    }

    private fun copy(context: Context, from: String, to: String) {
        val src = context.getSharedPreferences(from, Context.MODE_PRIVATE)
        val dst = context.getSharedPreferences(to, Context.MODE_PRIVATE)
        val raw = src.getString("items", null) ?: return
        if (raw.isBlank()) return
        if (!dst.getString("items", null).isNullOrBlank()) return
        dst.edit().putString("items", raw).apply()
        BrowserLog.i(TAG, "旧浏览器数据迁移 $from -> $to")
    }
}