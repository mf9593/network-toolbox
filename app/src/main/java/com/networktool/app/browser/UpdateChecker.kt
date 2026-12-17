package com.networktool.app.browser

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * 在线更新：从 Gitee 仓库（mfkun/computer-browser）的「发行版」读取最新版本并下载 APK。
 *
 * - 只依赖系统 HttpURLConnection + org.json，不引入第三方库；
 * - 下载由 UpdateDownloadService 在前台服务里完成（通知栏进度、WakeLock 防休眠）；
 * - 发布约定：Release 的标签或标题写版本号（如 v1.1.3），正文可写 `versionCode=26`
 *   和更新说明，附件上传 APK（文件名以 .apk 结尾）。没有 versionCode 时按版本号比较。
 */
object UpdateChecker {

    const val RELEASES_PAGE = "https://gitee.com/mfkun/computer-browser/releases"
    const val API_URL = "https://gitee.com/api/v5/repos/mfkun/computer-browser/releases/latest"
    const val APK_MIME = "application/vnd.android.package-archive"

    private const val UPDATE_DIR = "updates"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private val VERSION_REGEX = Regex("""v?(\d+(?:\.\d+){1,3})""", RegexOption.IGNORE_CASE)
    private val VERSION_CODE_REGEX =
        Regex("""versionCode\s*[=:：]?\s*(\d+)""", RegexOption.IGNORE_CASE)

    data class UpdateInfo(
        val versionName: String,
        val versionCode: Int?,
        val tagName: String,
        val notes: String,
        val apkUrl: String?,
        val apkFileName: String
    )

    sealed class CheckResult {
        data class Available(val info: UpdateInfo) : CheckResult()
        object UpToDate : CheckResult()
        object NoRelease : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    /** 后台线程请求 Gitee API，结果切回主线程回调 */
    fun check(context: Context, onResult: (CheckResult) -> Unit) {
        val appContext = context.applicationContext
        Thread({
            val result = try {
                fetchLatest(appContext)
            } catch (e: Exception) {
                BrowserLog.e(TAG, "检查更新失败", e)
                CheckResult.Error(friendlyError(e))
            }
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }, "update-check").start()
    }

    private fun fetchLatest(context: Context): CheckResult {
        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty(
                "User-Agent",
                "DesktopBrowser/${com.networktool.app.BuildConfig.VERSION_NAME} (${com.networktool.app.BuildConfig.VERSION_CODE})"
            )
        }
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                BrowserLog.i(TAG, "检查更新：Gitee 暂无发行版（404）")
                return CheckResult.NoRelease
            }
            if (code !in 200..299) {
                BrowserLog.w(TAG, "检查更新：Gitee API HTTP $code")
                return CheckResult.Error("Gitee 返回 HTTP $code")
            }
            val text = BufferedReader(conn.inputStream.reader(Charsets.UTF_8)).use { it.readText() }
            return parseRelease(text, com.networktool.app.BuildConfig.VERSION_CODE, com.networktool.app.BuildConfig.VERSION_NAME)
        } finally {
            conn.disconnect()
        }
    }

    /** 纯 JSON 解析与版本比较，方便单独验证 */
    fun parseRelease(json: String, currentCode: Int, currentVersion: String): CheckResult {
        val root = JSONObject(json)
        val tag = root.optString("tag_name").trim()
        val name = root.optString("name").trim()
        val notes = root.optString("body").trim()
        val remoteVersion = extractVersion(tag)
            ?: extractVersion(name)
            ?: extractVersion(notes)
        val remoteCode = VERSION_CODE_REGEX.find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (remoteVersion.isNullOrBlank() && remoteCode == null) {
            return CheckResult.Error("发布信息缺少版本号")
        }
        val newer = if (remoteCode != null) {
            remoteCode > currentCode
        } else {
            compareVersions(remoteVersion.orEmpty(), currentVersion) > 0
        }
        if (!newer) {
            BrowserLog.i(TAG, "检查更新：已是最新（远端 ${remoteVersion.orEmpty()} / code=$remoteCode）")
            return CheckResult.UpToDate
        }

        var apkUrl: String? = null
        var apkFileName = ""
        val assets = root.optJSONArray("assets")
        if (assets != null) {
            val candidates = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
                .filter { it.optString("browser_download_url").isNotBlank() }
            val apk = candidates.firstOrNull {
                it.optString("name").endsWith(".apk", ignoreCase = true) &&
                    it.optString("name").contains("desktopbrowser", ignoreCase = true)
            } ?: candidates.firstOrNull {
                it.optString("name").endsWith(".apk", ignoreCase = true)
            }
            if (apk != null) {
                apkUrl = apk.optString("browser_download_url")
                apkFileName = sanitizeFileName(
                    apk.optString("name").ifBlank { "desktopbrowser-${remoteVersion ?: "update"}.apk" }
                )
            }
        }
        val info = UpdateInfo(
            versionName = remoteVersion ?: "新版本",
            versionCode = remoteCode,
            tagName = tag,
            notes = notes.replace(VERSION_CODE_REGEX, "").trim(),
            apkUrl = apkUrl,
            apkFileName = apkFileName.ifBlank { "desktopbrowser-${remoteVersion ?: "update"}.apk" }
        )
        BrowserLog.i(
            TAG,
            "检查更新：发现新版本 ${info.versionName}（code=${info.versionCode ?: "未写"}）APK=${apkUrl != null}"
        )
        return CheckResult.Available(info)
    }

    private fun extractVersion(text: String): String? =
        VERSION_REGEX.find(text)?.groupValues?.getOrNull(1)

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val diff = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0)
            if (diff != 0) return diff
        }
        return 0
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val clean = base.replace(Regex("""[^A-Za-z0-9._-]"""), "_").trim('.')
        return if (clean.endsWith(".apk", ignoreCase = true) && clean.length > 4) {
            clean
        } else {
            "desktopbrowser-update.apk"
        }
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is SocketTimeoutException -> "连接超时，请检查网络"
        is UnknownHostException -> "无法解析 Gitee 域名，请检查网络"
        is IOException -> e.message?.takeIf { it.isNotBlank() } ?: "网络异常"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
    }

    /** 更新 APK 的保存目录（App 专属外部下载目录，无需存储权限） */
    fun updateDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IOException("外部存储不可用")
        return File(base, UPDATE_DIR)
    }

    fun updateFile(context: Context, info: UpdateInfo): File =
        File(updateDir(context), info.apkFileName)

    private const val TAG = "Update"
}
