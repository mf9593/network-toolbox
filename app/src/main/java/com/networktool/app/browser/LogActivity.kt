package com.networktool.app.browser

import com.networktool.app.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.doOnLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout

/**
 * 运行日志（二级页面，不再是弹窗）。
 *
 * 内容读的是落盘文件而不是内存缓冲：上次闪退的记录只可能在文件里。
 * 崩溃块（未捕获异常 / 系统记录的异常退出）整段标红加粗；
 * 顶部标签可筛选「全部 / 错误 / 诊断」。
 */
class LogActivity : AppCompatActivity() {

    private lateinit var logText: TextView
    private lateinit var stats: TextView
    private lateinit var tabs: TabLayout
    private lateinit var btnCopy: MaterialButton

    /** 日志标签筛选：全部 / 错误 / 诊断 */
    private enum class Filter { ALL, ERRORS, DIAGNOSE }

    private var filter = Filter.ALL
    private var fullText = ""

    /** 当前页面上真正显示的内容（过滤后），复制按它来，保证「看到什么就复制什么」 */
    private var displayed = ""
    private var pendingScroll = false
    private var crashAtTop = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_log)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        logText = findViewById(R.id.log_text)
        stats = findViewById(R.id.log_stats)
        tabs = findViewById(R.id.log_tabs)
        btnCopy = findViewById(R.id.btn_copy)
        logText.typeface = Typeface.MONOSPACE

        if (savedInstanceState != null) {
            filter = Filter.entries.getOrElse(savedInstanceState.getInt(KEY_FILTER, 0)) { Filter.ALL }
        }
        listOf(
            R.string.db_log_tab_all to Filter.ALL,
            R.string.db_log_tab_errors to Filter.ERRORS,
            R.string.db_log_tab_diagnose to Filter.DIAGNOSE
        ).forEach { (title, mode) ->
            tabs.addTab(tabs.newTab().setText(title))
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                filter = Filter.entries.getOrElse(tab.position) { Filter.ALL }
                render()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.getTabAt(filter.ordinal)?.select()
        btnCopy.setOnClickListener { copyCurrent() }
        findViewById<MaterialButton>(R.id.btn_share).setOnClickListener { shareLog() }
        findViewById<MaterialButton>(R.id.btn_clear).setOnClickListener { confirmClear() }

        render()
        BrowserLog.i(TAG, "打开运行日志 共 ${BrowserLog.lineCount()} 行")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_FILTER, filter.ordinal)
    }

    override fun onResume() {
        super.onResume()
        // 从后台回来时日志可能又涨了，重新读一次
        render()
    }

    private fun render() {
        val window = BrowserLog.tail(MAX_LINES)
        val crashBlock = BrowserLog.lastCrashBlock()
        val crashHead = crashBlock?.lineSequence()?.firstOrNull()
        // 崩溃块可能早就被挤出「最近 N 行」窗口了，单独摘出来放最上面，
        // 否则用户只看到「崩溃记录 1 条」却找不到原因
        val crashOnTop = crashBlock != null && crashHead != null && !window.contains(crashHead)
        fullText = if (crashOnTop) {
            getString(R.string.db_log_last_crash) + "\n" + crashBlock + "\n\n" +
                getString(R.string.db_log_recent_logs) + "\n" + window
        } else {
            window
        }
        val shown = when (filter) {
            Filter.ALL -> fullText
            Filter.ERRORS -> filterErrors(fullText)
            Filter.DIAGNOSE -> filterDiagnose(fullText)
        }
        displayed = shown

        // 过滤状态下复制的是过滤后的内容，按钮文字跟着变，避免以为复制了全部
        btnCopy.text = getString(
            when (filter) {
                Filter.ALL -> R.string.db_log_copy
                Filter.ERRORS -> R.string.db_log_copy_errors
                Filter.DIAGNOSE -> R.string.db_log_copy_diagnostics
            }
        )
        stats.text = buildStats(shown)
        val empty = when (filter) {
            Filter.ALL -> R.string.db_log_empty
            Filter.ERRORS -> R.string.db_log_no_errors
            Filter.DIAGNOSE -> R.string.db_log_no_diagnostics
        }
        logText.text = highlight(shown.ifBlank { getString(empty) })

        // 有崩溃就先滚到崩溃块（用户点开日志基本都是为了看它），没有就看最新。
        // 诊断标签只看诊断块，不滚到崩溃块。
        // 必须等 TextView 真正完成布局再滚动：此时 ScrollView 的内容高度才是最终值，
        // 否则 scrollTo 会被夹到 0（表现为「打开日志永远停在最上面」）
        pendingScroll = true
        crashAtTop = crashOnTop && filter != Filter.DIAGNOSE
        logText.doOnLayout { if (pendingScroll) applyScroll(shown) }
    }

    private fun buildStats(shown: String): String {
        val total = BrowserLog.lineCount()
        val shownLines = if (shown.isBlank()) 0 else shown.count { it == '\n' } + 1
        val sizeKb = BrowserLog.fileSize() / 1024
        val base = if (shownLines in 1 until total) {
            getString(R.string.db_log_stats_window, total, shownLines, sizeKb)
        } else {
            getString(R.string.db_log_stats, total, sizeKb)
        }
        val crash = BrowserLog.crashInfo() ?: return base
        return base + "\n" + getString(R.string.db_log_crash_stats, crash.count, crashLabel(crash.lastLine))
    }

    /** 把原始崩溃行压成「时间 + 类型」，别让一长串 ==== 占满统计区 */
    private fun crashLabel(raw: String): String {
        val time = Regex("\\d{2}-\\d{2} \\d{2}:\\d{2}").find(raw)?.value ?: ""
        val kind = if (raw.contains(EXIT_MARK)) {
            val reason = Regex("reason=(\\S+)").find(raw)?.groupValues?.get(1)
            if (reason != null) "系统记录 $reason" else "系统记录异常退出"
        } else {
            "未捕获异常"
        }
        return listOf(time, kind).filter { it.isNotBlank() }.joinToString(" ")
    }

    /** 打开时把视野放到崩溃块上（有崩溃时用户就是为了看它），否则看最新一行 */
    private fun applyScroll(shown: String) {
        pendingScroll = false
        val scroll = findViewById<ScrollView>(R.id.log_scroll)
        val layout = logText.layout ?: return
        if (crashAtTop) {
            scroll.scrollTo(0, 0)
            return
        }
        val line = shown.lineSequence().indexOfFirst {
            it.contains(CRASH_MARK) ||
                (it.contains(EXIT_MARK) && !BrowserLog.isLegacyUnknownExit(it))
        }
        if (line < 0) {
            scroll.fullScroll(View.FOCUS_DOWN)
            return
        }
        // 逻辑行 ≠ 折行后的视觉行，用字符偏移换算才准
        val offset = shown.lineSequence().take(line).sumOf { it.length + 1 }
        val visualLine = layout.getLineForOffset(offset.coerceIn(0, shown.length))
        scroll.scrollTo(0, layout.getLineTop(visualLine))
    }

    /** 只看错误：E 行、崩溃块、系统记录的异常退出 */
    private fun filterErrors(text: String): String {
        if (text.isBlank()) return ""
        val out = ArrayList<String>()
        var inBlock = false
        text.lineSequence().forEach { line ->
            val isBlockStart = line.contains(CRASH_MARK) || line.contains(EXIT_MARK) ||
                line.contains(BrowserLog.KILL_MARK) || line.contains(BrowserLog.SYSTEM_END_MARK)
            if (isBlockStart) inBlock = true
            val isError = isBlockStart || inBlock || line.contains(" E/") || line.contains(" W/") ||
                line.startsWith(getString(R.string.db_log_last_crash))
            if (isError) out.add(line)
            if (inBlock && line.startsWith(END_MARK)) inBlock = false
        }
        return out.joinToString("\n")
    }

    /** 只看诊断：站点诊断块（===== 站点诊断 … ===== 诊断结束）整段保留 */
    private fun filterDiagnose(text: String): String {
        if (text.isBlank()) return ""
        val out = ArrayList<String>()
        var inBlock = false
        text.lineSequence().forEach { line ->
            if (line.contains(DIAG_START)) inBlock = true
            if (inBlock) out.add(line)
            if (inBlock && line.contains(DIAG_END)) inBlock = false
        }
        return out.joinToString("\n")
    }

    /** 崩溃块整段标红，标题加粗；其它行保持普通样式 */
    private fun highlight(text: String): CharSequence {
        if (text.isBlank()) return text
        val sb = SpannableStringBuilder(text)
        val errorColor = ContextCompat.getColor(this, R.color.db_log_crash)
        var blockStart = -1
        var index = 0
        text.lineSequence().forEach { line ->
            val start = index
            val end = index + line.length
            val isCrashStart = line.contains(CRASH_MARK) ||
                (line.contains(EXIT_MARK) && !BrowserLog.isLegacyUnknownExit(line))
            if (isCrashStart) {
                blockStart = start
                sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(
                    ForegroundColorSpan(errorColor), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            } else if (blockStart >= 0) {
                sb.setSpan(
                    ForegroundColorSpan(errorColor), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                if (line.startsWith(END_MARK)) blockStart = -1
            }
            index = end + 1
        }
        return sb
    }

    private fun copyCurrent() {
        val shown = displayed
        if (shown.isBlank()) {
            val empty = when (filter) {
                Filter.ALL -> R.string.db_log_empty
                Filter.ERRORS -> R.string.db_log_no_errors
                Filter.DIAGNOSE -> R.string.db_log_no_diagnostics
            }
            Toast.makeText(this, empty, Toast.LENGTH_SHORT).show()
            return
        }
        val text = shown.ifBlank { getString(R.string.db_log_empty) }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.db_log_title), text))
        val lines = text.count { it == '\n' } + 1
        Toast.makeText(this, getString(R.string.db_log_copied_lines, lines), Toast.LENGTH_SHORT).show()
        BrowserLog.i(TAG, "复制日志 $lines 行 filter=$filter")
    }

    /**
     * 分享日志文件（不是纯文本）。
     * 整段日志粘进聊天窗口时，有些客户端会把以时间戳/数字开头的行当命令执行；
     * 这里把当前显示的内容写成 txt 再走系统分享，收件方看到的是附件。
     */
    private fun shareLog() {
        val text = displayed
        if (text.isBlank()) {
            val empty = when (filter) {
                Filter.ALL -> R.string.db_log_empty
                Filter.ERRORS -> R.string.db_log_no_errors
                Filter.DIAGNOSE -> R.string.db_log_no_diagnostics
            }
            Toast.makeText(this, empty, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val dir = java.io.File(cacheDir, "logs").apply { mkdirs() }
            val file = java.io.File(dir, "desktopbrowser-log.txt")
            file.writeText(text)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, getString(R.string.db_log_title))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.db_log_share)
                )
            )
            BrowserLog.i(TAG, "分享日志文件 ${file.length()}B")
        }.onFailure {
            Toast.makeText(
                this,
                getString(R.string.db_log_share_failed, it.message ?: it.javaClass.simpleName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_log_clear_confirm_title)
            .setMessage(R.string.db_log_clear_confirm_message)
            .setPositiveButton(R.string.db_log_clear) { _, _ ->
                BrowserLog.clear()
                render()
                Toast.makeText(this, R.string.db_log_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    companion object {
        private const val TAG = "Log"
        private const val MAX_LINES = 400
        private const val CRASH_MARK = "===== 未捕获异常"
        private const val EXIT_MARK = "!!! 上次异常退出"
        private const val END_MARK = "===== end ====="
        private const val DIAG_START = "===== 站点诊断"
        private const val DIAG_END = "===== 诊断结束"
        private const val KEY_FILTER = "log_filter"
    }
}
