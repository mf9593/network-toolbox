package com.networktool.app.browser

import android.content.Context
import org.json.JSONObject

/**
 * 网站权限（照 Chrome 的「网站设置 → 权限」）：位置 / 相机 / 麦克风。
 *
 * 每个权限有一个**全局默认**（询问 / 允许 / 阻止），再按站点（origin）记覆盖值。
 * 站点没有覆盖值时用全局默认；点「询问」时弹对话框并把选择记到该站点上，和 Chrome 行为一致。
 *
 * 通知不在列表里：WebView 的 PermissionRequest 只暴露 VIDEO/AUDIO/PROTECTED_MEDIA/MIDI，
 * 没有通知资源（见 android.jar 的 PermissionRequest 常量），网页通知本来也不弹。
 */
class SitePermissions(context: Context) {

    private val sp = context.getSharedPreferences("site_permissions", Context.MODE_PRIVATE)

    /** 询问（默认）：每次弹对话框；允许 / 阻止：直接放行或拒绝 */
    fun default(type: Int): Int = sp.getInt(KEY_DEFAULT + key(type), ASK)

    fun setDefault(type: Int, state: Int) {
        sp.edit().putInt(KEY_DEFAULT + key(type), state).apply()
    }

    /** 某站点当前的生效值：有覆盖用覆盖，否则用全局默认 */
    fun siteState(type: Int, origin: String): Int =
        overrides().optJSONObject(origin)?.optInt(key(type), -1)?.takeIf { it >= 0 }
            ?: default(type)

    /** 该站点是否被单独设置过（列表里只列这些，和 Chrome 一致） */
    fun hasOverride(type: Int, origin: String): Boolean =
        overrides().optJSONObject(origin)?.has(key(type)) == true

    /** [state] = [REMOVE] 表示删掉该站点的这条设置 */
    fun setSiteState(type: Int, origin: String, state: Int) {
        if (origin.isBlank()) return
        val all = overrides()
        val site = all.optJSONObject(origin) ?: JSONObject()
        if (state == REMOVE) site.remove(key(type)) else site.put(key(type), state)
        if (site.length() == 0) all.remove(origin) else all.put(origin, site)
        save(all)
    }

    fun removeSite(origin: String) {
        val all = overrides()
        all.remove(origin)
        save(all)
    }

    /** 该权限下被单独设置过的站点，按最近设置在前 */
    fun sites(type: Int): List<Pair<String, Int>> {
        val all = overrides()
        val out = mutableListOf<Pair<String, Int>>()
        all.keys().forEach { origin ->
            val site = all.optJSONObject(origin) ?: return@forEach
            if (site.has(key(type))) out.add(origin to site.optInt(key(type)))
        }
        return out.sortedBy { it.first }
    }

    fun clearType(type: Int) {
        val all = overrides()
        val keys = mutableListOf<String>()
        val it = all.keys()
        while (it.hasNext()) keys.add(it.next())
        keys.forEach { origin ->
            val site = all.optJSONObject(origin) ?: return@forEach
            site.remove(key(type))
            if (site.length() == 0) all.remove(origin) else all.put(origin, site)
        }
        save(all)
    }

    fun clearAll() = sp.edit().remove(KEY_SITES).apply()

    private fun overrides(): JSONObject = try {
        JSONObject(sp.getString(KEY_SITES, "{}") ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    private fun save(obj: JSONObject) {
        sp.edit().putString(KEY_SITES, obj.toString()).apply()
    }

    companion object {
        const val ASK = 0
        const val ALLOW = 1
        const val BLOCK = 2

        /** 不是真实状态，只用于 [setSiteState]：删掉这条站点设置 */
        const val REMOVE = -1

        const val TYPE_LOCATION = 0
        const val TYPE_CAMERA = 1
        const val TYPE_MIC = 2

        /** 脚本发起的弹窗 / 新窗口（window.open）。用户自己点的链接不受限，和 Chrome 一致 */
        const val TYPE_POPUP = 3

        /** 跳转到外部 App（intent://、market://、tel:、weixin:// 等非 http(s) 地址） */
        const val TYPE_EXTERNAL = 4

        val TYPES = intArrayOf(
            TYPE_LOCATION, TYPE_CAMERA, TYPE_MIC, TYPE_POPUP, TYPE_EXTERNAL
        )

        private const val KEY_DEFAULT = "default_"
        private const val KEY_SITES = "sites"

        fun key(type: Int): String = when (type) {
            TYPE_LOCATION -> "location"
            TYPE_CAMERA -> "camera"
            TYPE_MIC -> "microphone"
            TYPE_POPUP -> "popup"
            TYPE_EXTERNAL -> "external"
            else -> "unknown"
        }

        /** 完整名称：用在弹窗标题和提示里 */
        fun label(type: Int): String = when (type) {
            TYPE_LOCATION -> "位置"
            TYPE_CAMERA -> "相机"
            TYPE_MIC -> "麦克风"
            TYPE_POPUP -> "弹窗与重定向"
            TYPE_EXTERNAL -> "打开外部应用"
            else -> "未知"
        }

        /** 标签页上的短名（5 个标签要放得下） */
        fun tabLabel(type: Int): String = when (type) {
            TYPE_POPUP -> "弹窗"
            TYPE_EXTERNAL -> "外部"
            else -> label(type)
        }

        /** 询问弹窗里的动作，例如「允许「x」打开弹窗？」 */
        fun verb(type: Int): String = when (type) {
            TYPE_LOCATION -> "使用位置"
            TYPE_CAMERA -> "使用相机"
            TYPE_MIC -> "使用麦克风"
            TYPE_POPUP -> "打开弹窗"
            TYPE_EXTERNAL -> "打开外部应用"
            else -> "使用权限"
        }

        fun stateLabel(state: Int): String = when (state) {
            ALLOW -> "允许"
            BLOCK -> "阻止"
            else -> "询问"
        }

        /** 把 URL 归一成 origin（scheme://host[:port]），空/非法返回空串 */
        fun originOf(url: String?): String {
            if (url.isNullOrBlank()) return ""
            return try {
                val uri = android.net.Uri.parse(url)
                val scheme = uri.scheme?.lowercase() ?: return ""
                if (scheme != "http" && scheme != "https") return ""
                val host = uri.host ?: return ""
                val port = if (uri.port > 0) ":${uri.port}" else ""
                "$scheme://$host$port"
            } catch (_: Exception) {
                ""
            }
        }

        /** 列表里显示的站点名：去掉 scheme，太长就截断 */
        fun siteLabel(origin: String): String =
            origin.removePrefix("https://").removePrefix("http://").ifBlank { origin }
    }
}
