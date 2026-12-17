package com.networktool.app.browser

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast

/**
 * 下载：走系统 DownloadManager（不额外起服务），并记录本 App 发起的任务 id，
 * 供「更多工具 → 下载管理」列出进度、取消、打开。
 */
object Downloads {

    private const val SP = "downloads"
    private const val KEY_IDS = "ids"

    fun enqueue(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        /** 是否写进「下载管理」；无痕窗口传 false，只保存文件不留下载记录 */
        record: Boolean = true
    ) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(context, "暂不支持下载该类型链接", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(name)
                setDescription("电脑浏览器下载")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
                mimeType?.let { setMimeType(it) }
                userAgent?.let { addRequestHeader("User-Agent", it) }
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
            }
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val id = manager.enqueue(request)
            if (record) remember(context, id)
            BrowserLog.i("Download", "开始下载 $name id=$id")
            Toast.makeText(context, "已开始下载：$name", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "下载失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 本 App 发起过的下载 id，新的在前（对外展示用） */
    fun ids(context: Context): List<Long> = rawIds(context).reversed()

    /**
     * 存储顺序（旧的在前、新的在后）。
     *
     * 写入 / 删除都必须在**存储顺序**上做：以前用 [ids]（已经反转）去改再写回，
     * 每记一次下载整张表的顺序就翻一次，第二次下载之后列表顺序就乱了。
     */
    private fun rawIds(context: Context): List<Long> {
        val raw = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getString(KEY_IDS, "") ?: ""
        return raw.split(',').mapNotNull { it.trim().toLongOrNull() }
    }

    private fun remember(context: Context, id: Long) {
        val sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val list = rawIds(context).toMutableList()
        list.add(id)
        // 只留最近 100 条，避免列表无限长（存储顺序是新在最后，所以删最前面的）
        while (list.size > 100) list.removeAt(0)
        sp.edit().putString(KEY_IDS, list.joinToString(",")).apply()
    }

    fun forget(context: Context, id: Long) {
        val sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val list = rawIds(context).filterNot { it == id }
        sp.edit().putString(KEY_IDS, list.joinToString(",")).apply()
    }

    /** 取消下载 / 删除记录（系统里的文件是否删除由 DownloadManager 决定） */
    fun remove(context: Context, id: Long) {
        runCatching {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.remove(id)
        }
        forget(context, id)
        BrowserLog.i("Download", "删除下载记录 id=$id")
    }
}
