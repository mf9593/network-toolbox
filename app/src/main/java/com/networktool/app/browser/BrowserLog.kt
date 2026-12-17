package com.networktool.app.browser

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量运行日志（不依赖第三方库、不上报、全部存本机）。
 *
 *  - 落盘文件：filesDir/browser.log，超过 [MAX_BYTES] 轮转成 browser.1.log；
 *  - 内存环形缓冲：最近 [MAX_LINES] 条，文件读不出来时兜底；
 *  - 未捕获异常钩子：Java/Kotlin 崩溃当场写盘，重启后依然能看到；
 *  - [collectPreviousExits]：Android 11+ 用 ApplicationExitInfo 补录原生崩溃 / ANR / 被系统杀，
 *    这类异常 Java 钩子根本捕获不到（WebView 渲染进程崩溃、libwebview SIGSEGV 都在这里）；
 *  - 同时打到 logcat（tag = DesktopBrowser），方便 adb 侧对照。
 *
 * 注意：写入都在调用线程同步完成，但单条只是 append，开销可忽略；
 * 绝不能在日志里写 Cookie / 密码（调用方负责）。
 */
object BrowserLog {

    private const val TAG = "DesktopBrowser"
    private const val MAX_LINES = 400
    private const val MAX_BYTES = 256 * 1024L
    private const val FILE_NAME = "browser.log"
    private const val OLD_FILE_NAME = "browser.1.log"
    private const val CRASH_MARK = "===== 未捕获异常"
    private const val EXIT_MARK = "!!! 上次异常退出"

    /** 被系统因内存不足回收：不是崩溃，单独标记，避免用户以为 App 挂了 */
    internal const val KILL_MARK = "!!! 上次被系统回收（内存不足）"
    /** 系统结束（原因未知 / OTHER）：多半是回收 WebView 沙箱或清理后台，不当作崩溃 */
    internal const val SYSTEM_END_MARK = "!!! 上次被系统结束（原因未知）"
    private const val END_MARK = "===== end ====="
    private val LEGACY_UNKNOWN_EXIT = Regex("reason=UNKNOWN(?:\\s|$)")

    /** 旧版本把 reason=UNKNOWN 的系统清理也写成了「上次异常退出」，统计时排除 */
    internal fun isLegacyUnknownExit(line: String): Boolean =
        line.contains(EXIT_MARK) && LEGACY_UNKNOWN_EXIT.containsMatchIn(line)
    private const val KEY_EXIT_WATERMARK = "log_exit_watermark"

    private val buffer = ArrayDeque<String>()
    private val lock = Any()
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var installed = false

    fun init(context: Context) {
        if (logFile == null) {
            logFile = File(context.filesDir, FILE_NAME)
        }
        installCrashHandler()
        // 先把上次「非正常退出」补进来，再写本次启动行，顺序才对得上
        collectPreviousExits(context)
        i("App", "启动 ${com.networktool.app.BuildConfig.VERSION_NAME}(${com.networktool.app.BuildConfig.VERSION_CODE}) " +
            "Android ${Build.VERSION.RELEASE}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
    }

    /**
     * D 级只进 logcat，**不落盘**。
     * 运行日志是给人看的：系统栏/菜单项数/视口尺寸这类高频细节留在文件里，
     * 复制出来全是噪音、看不到重点（只有 I/W/E 会进文件）。
     */
    fun d(tag: String, message: String) {
        Log.d(TAG, "[$tag] $message")
    }

    fun i(tag: String, message: String) {
        write("I", tag, message)
        Log.i(TAG, "[$tag] $message")
    }

    fun w(tag: String, message: String) {
        write("W", tag, message)
        Log.w(TAG, "[$tag] $message")
    }

    fun e(tag: String, message: String, tr: Throwable? = null) {
        val full = if (tr == null) message else "$message\n${tr.stackTraceToString()}"
        write("E", tag, full)
        Log.e(TAG, "[$tag] $message", tr)
    }

    /**
     * 最近 [maxLines] 行（给「运行日志」页）。
     *
     * 优先读落盘文件：上次闪退的内容只可能在文件里，内存缓冲重启就没了。
     */
    fun tail(maxLines: Int = 400): String {
        val text = readFileText()
        val lines = if (text != null) {
            text.split('\n').filter { it.isNotEmpty() }
        } else {
            synchronized(lock) { buffer.toList() }
        }
        if (lines.isEmpty()) return ""
        return lines.takeLast(maxLines).joinToString("\n")
    }

    /** 日志总行数（给页面顶部的统计） */
    fun lineCount(): Int {
        val text = readFileText() ?: return synchronized(lock) { buffer.size }
        var n = 0
        var idx = text.indexOf('\n')
        while (idx >= 0) {
            n++
            idx = text.indexOf('\n', idx + 1)
        }
        return n + if (text.isNotEmpty() && !text.endsWith("\n")) 1 else 0
    }

    data class CrashInfo(val count: Int, val lastLine: String)

    /**
     * 文件里记录过的崩溃次数与最近一次（给页面顶部提示，用户一眼能看到「上次为什么挂的」）。
     * 用 contains 而不是 startsWith：崩溃行带时间戳前缀（`12-15 12:00:01 E/Crash: ===== 未捕获异常 ...`），
     * 早期版本写的是不带前缀的独立行，两种格式都要认。
     */
    fun crashInfo(): CrashInfo? {
        val text = readFileText() ?: return null
        var count = 0
        var last = ""
        text.lineSequence().forEach { line ->
            val isCrash = line.contains(CRASH_MARK) ||
                (line.contains(EXIT_MARK) && !isLegacyUnknownExit(line))
            if (isCrash) {
                count++
                last = line.trim()
            }
        }
        return if (count == 0) null else CrashInfo(count, last)
    }

    /**
     * 最近一次崩溃块的完整内容（标题行 + 堆栈 + end 标记）。
     *
     * 「最近 400 行」窗口不一定覆盖到崩溃（比如崩溃发生在很久以前，之后又刷了几百行正常日志），
     * 所以页面要把这一块单独摘出来放在最上面，否则用户只能看到统计数字却看不到原因。
     */
    fun lastCrashBlock(): String? {
        val text = readFileText() ?: return null
        val lines = text.split('\n')
        var start = -1
        lines.forEachIndexed { i, line ->
            val isCrash = line.contains(CRASH_MARK) ||
                (line.contains(EXIT_MARK) && !isLegacyUnknownExit(line))
            if (isCrash) start = i
        }
        if (start < 0) return null
        var end = lines.size - 1
        for (i in start + 1 until lines.size) {
            if (lines[i].startsWith(END_MARK)) {
                end = i
                break
            }
        }
        // 极端情况（日志被截断）：最多带 100 行，别把整页撑爆
        end = minOf(end, start + 100)
        return lines.subList(start, end + 1).joinToString("\n")
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            runCatching { logFile?.writeText("") }
            runCatching { File(logFile?.parentFile, OLD_FILE_NAME).delete() }
        }
        i("Log", "日志已清空")
    }

    fun fileSize(): Long = runCatching { logFile?.length() ?: 0L }.getOrDefault(0L)

    private fun readFileText(): String? {
        val file = logFile ?: return null
        return runCatching {
            if (file.exists() && file.length() > 0) file.readText() else null
        }.getOrNull()
    }

    private fun write(level: String, tag: String, message: String) {
        synchronized(lock) {
            // SimpleDateFormat 不是线程安全的，必须在锁内格式化
            val line = "${timeFmt.format(Date())} $level/$tag: $message"
            buffer.addLast(line)
            while (buffer.size > MAX_LINES) buffer.removeFirst()
            appendToFile(line)
        }
    }

    private fun appendToFile(line: String) {
        val file = logFile ?: return
        runCatching {
            if (file.length() > MAX_BYTES) {
                val old = File(file.parentFile, OLD_FILE_NAME)
                runCatching { old.delete() }
                runCatching { file.renameTo(old) }
            }
            file.appendText(line + "\n")
        }
    }

    /**
     * 闪退原因必须留下证据：系统默认只是把异常丢给 crashpad，
     * 用户看不到、下次启动也查不到。这里先写盘再交回原处理器。
     */
    private fun installCrashHandler() {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                synchronized(lock) {
                    val time = timeFmt.format(Date())
                    val head = "$time E/Crash: $CRASH_MARK $time thread=${thread.name} ====="
                    val body = throwable.stackTraceToString()
                    buffer.addLast(head)
                    appendToFile(head)
                    body.lineSequence().forEach { appendToFile(it) }
                    appendToFile("===== end =====")
                    Log.e(TAG, "[Crash] 未捕获异常 thread=${thread.name}", throwable)
                }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * 补录「上次是怎么挂的」。
     *
     * Java 钩子只能抓本进程的未捕获异常；原生崩溃（libwebview SIGSEGV）、ANR、被系统 OOM 杀掉
     * 都会绕过它。Android 11+ 的 ApplicationExitInfo 能看到这些，所以每次启动查一次历史，
     * 把上次的退出原因（含 trace）写进日志。
     */
    private fun collectPreviousExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val infos = am.getHistoricalProcessExitReasons(context.packageName, 0, 8) ?: return
            // 水位线：同一次退出只补录一次，否则连开几次 App 会重复刷同一条
            val sp = context.getSharedPreferences("desktop_browser", Context.MODE_PRIVATE)
            val watermark = sp.getLong(KEY_EXIT_WATERMARK, 0L)
            val now = System.currentTimeMillis()
            infos.forEach { info ->
                // 只看主进程：WebView 的 sandboxed_process 经常被系统以 OTHER /
                // ISOLATED NOT NEEDED 回收，混进来会把运行日志刷满，也不是 App 闪退。
                if (info.processName != context.packageName) return@forEach
                // 只补录「异常退出」；正常退出/被用户划掉的不记，免得日志被噪音淹没。
                // UNKNOWN / OTHER 也要记：淘宝那次就是主进程被系统直接杀掉，
                // reason=0(UNKNOWN) subreason=17，之前因为不在白名单里完全没进日志。
                if (!isAbnormal(info.reason)) return@forEach
                if (info.timestamp <= watermark) return@forEach
                val whenText = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(Date(info.timestamp))
                // 内存不足 / UNKNOWN / OTHER 都是系统侧结束，不是进程内崩溃：
                // 用 W/System 单独记，别混进「崩溃记录」。Android 12 的虚拟机实测
                // UNKNOWN 记录多与 WebView 沙箱进程同一毫秒死亡（dumpsys subreason=17
                // ISOLATED NOT NEEDED），公开 API 拿不到 subreason/description/trace。
                val reclaimed = info.reason == ApplicationExitInfo.REASON_LOW_MEMORY
                val systemEnded = reclaimed ||
                    info.reason == ApplicationExitInfo.REASON_UNKNOWN ||
                    info.reason == ApplicationExitInfo.REASON_OTHER
                val level = if (systemEnded) "W/System" else "E/Crash"
                val mark = when {
                    reclaimed -> KILL_MARK
                    systemEnded -> SYSTEM_END_MARK
                    else -> EXIT_MARK
                }
                val desc = runCatching { info.description }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                val head = "$whenText $level: $mark reason=${reasonName(info.reason)} " +
                    "process=${info.processName} status=${info.status} " +
                    "importance=${info.importance} pss=${info.pss}KB" +
                    (if (desc != null) " desc=$desc" else "") + " ====="
                synchronized(lock) {
                    buffer.addLast(head)
                    appendToFile(head)
                    // 原生崩溃的堆栈只有这里拿得到（Java 钩子抓不到 SIGSEGV）
                    var traceLines = 0
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching {
                            info.traceInputStream?.bufferedReader()?.use { reader ->
                                reader.lineSequence().forEach {
                                    appendToFile(it)
                                    traceLines++
                                }
                            }
                        }
                    }
                    if (traceLines == 0) {
                        val note = if (info.reason == ApplicationExitInfo.REASON_UNKNOWN ||
                            info.reason == ApplicationExitInfo.REASON_OTHER
                        ) {
                            "(系统未提供具体原因与 trace：这类记录多为系统回收 WebView 渲染进程或清理后台，不等同于崩溃；如有 Java 崩溃，同时间应有「未捕获异常」块)"
                        } else {
                            "(系统未提供 trace；若是 Java 崩溃，同时间的「未捕获异常」块里应有堆栈)"
                        }
                        appendToFile(note)
                    }
                    appendToFile("===== end =====")
                }
            }
            sp.edit().putLong(KEY_EXIT_WATERMARK, now).apply()
        }
    }

    private fun isAbnormal(reason: Int): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        // 系统直接杀进程 / 原因未知：进程没有 Java 异常，但日志必须留下证据
        ApplicationExitInfo.REASON_UNKNOWN,
        ApplicationExitInfo.REASON_OTHER -> true
        else -> false
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        else -> "reason=$reason"
    }
}
