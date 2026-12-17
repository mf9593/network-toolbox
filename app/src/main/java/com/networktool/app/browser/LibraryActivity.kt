package com.networktool.app.browser

import com.networktool.app.R

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout

/**
 * 书签与历史（二级页面）。
 *
 * 以前「书签」是菜单里弹一个列表对话框，历史压根没有落盘记录。
 * 现在两者共用这个页面：顶部两个标签切换，点条目在当前标签页打开，右侧垃圾桶删单条，
 * 右上「清空」清空当前标签对应的那一份数据（二次确认）。
 */
class LibraryActivity : AppCompatActivity() {

    private enum class Mode { BOOKMARKS, HISTORY }

    private lateinit var bookmarks: BookmarkStore
    private lateinit var history: HistoryStore

    private lateinit var tabLayout: TabLayout
    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var stats: TextView
    private lateinit var btnClear: MaterialButton
    private lateinit var adapter: LibraryAdapter

    private var mode = Mode.BOOKMARKS

    /** 无痕窗口打开时：不显示普通窗口的浏览历史 */
    private var noHistory = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_library)

        bookmarks = BookmarkStore(this)
        history = HistoryStore(this)
        noHistory = intent?.getBooleanExtra(EXTRA_NO_HISTORY, false) == true

        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        tabLayout = findViewById(R.id.tabs)
        recycler = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        stats = findViewById(R.id.stats)
        btnClear = findViewById(R.id.btn_clear)

        adapter = LibraryAdapter(
            onClick = { row -> openInBrowser(row.url) },
            onDelete = { row -> confirmDelete(row) }
        )
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        btnClear.setOnClickListener { confirmClear() }

        tabLayout.addTab(tabLayout.newTab())
        tabLayout.addTab(tabLayout.newTab())
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                mode = if (tab.position == 0) Mode.BOOKMARKS else Mode.HISTORY
                BrowserLog.i(TAG, "打开${if (mode == Mode.BOOKMARKS) "书签" else "历史"}标签")
                render()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        // 从网页「添加书签」再回来时数据变了，onResume 里重新读
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val bookmarkCount = bookmarks.all().size
        val historyCount = history.all().size
        // 标签文字带条数，一眼看出哪边有东西
        tabLayout.getTabAt(0)?.text = getString(R.string.db_library_tab_bookmarks, bookmarkCount)
        // 无痕窗口里历史条数也显示 0，避免「显示 0 条却能看到列表」这种矛盾
        tabLayout.getTabAt(1)?.text = getString(
            R.string.db_library_tab_history,
            if (noHistory) 0 else historyCount
        )

        val rows = when (mode) {
            Mode.BOOKMARKS -> bookmarks.all().map { LibraryAdapter.Row(it.title, it.url) }
            Mode.HISTORY ->
                if (noHistory) emptyList()
                else history.all().map { LibraryAdapter.Row(it.title, it.url, it.time) }
        }
        adapter.submit(rows)

        val isEmpty = rows.isEmpty()
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recycler.visibility = if (isEmpty) View.GONE else View.VISIBLE
        empty.text = getString(
            when {
                mode == Mode.BOOKMARKS -> R.string.db_library_empty_bookmarks
                noHistory -> R.string.db_library_history_incognito
                else -> R.string.db_library_empty_history
            }
        )
        stats.text = getString(R.string.db_library_count, rows.size)
        btnClear.isEnabled = !isEmpty
        btnClear.alpha = if (isEmpty) 0.35f else 1f
        btnClear.text = getString(
            when (mode) {
                Mode.BOOKMARKS -> R.string.db_library_clear_bookmarks
                Mode.HISTORY -> R.string.db_library_clear_history
            }
        )
    }

    /** 在当前标签页打开；浏览器已不在（被系统回收）时用 VIEW intent 重新拉起来 */
    private fun openInBrowser(url: String) {
        val main = MainActivity.instance
        if (main != null) {
            main.openUrlInCurrentTab(url)
            finish()
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                setClassName(packageName, MainActivity::class.java.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            finish()
        }.onFailure {
            Toast.makeText(this, R.string.db_library_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(row: LibraryAdapter.Row) {
        val name = row.title.ifBlank { row.url }.let { if (it.length > 40) it.take(40) + "…" else it }
        MaterialAlertDialogBuilder(this)
            .setTitle(
                if (mode == Mode.BOOKMARKS) R.string.db_library_delete_bookmark_title
                else R.string.db_library_delete_history_title
            )
            .setMessage(getString(R.string.db_library_delete_message, name))
            .setPositiveButton(R.string.db_library_delete) { _, _ ->
                when (mode) {
                    Mode.BOOKMARKS -> bookmarks.remove(row.url)
                    Mode.HISTORY -> history.remove(row.url)
                }
                BrowserLog.i(TAG, "删除${if (mode == Mode.BOOKMARKS) "书签" else "历史"} ${row.url}")
                render()
                Toast.makeText(this, R.string.db_library_deleted, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun confirmClear() {
        val count = when (mode) {
            Mode.BOOKMARKS -> bookmarks.all().size
            Mode.HISTORY -> history.all().size
        }
        if (count == 0) return
        MaterialAlertDialogBuilder(this)
            .setTitle(
                if (mode == Mode.BOOKMARKS) R.string.db_library_clear_bookmarks_confirm
                else R.string.db_library_clear_history_confirm
            )
            .setMessage(getString(R.string.db_library_clear_message, count))
            .setPositiveButton(R.string.db_library_clear) { _, _ ->
                when (mode) {
                    Mode.BOOKMARKS -> bookmarks.clear()
                    Mode.HISTORY -> history.clear()
                }
                BrowserLog.i(TAG, "清空${if (mode == Mode.BOOKMARKS) "书签" else "历史"} $count 条")
                render()
                Toast.makeText(this, R.string.db_library_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    companion object {
        private const val TAG = "Library"

        /** 无痕窗口打开时传 true：不显示普通窗口的浏览历史 */
        const val EXTRA_NO_HISTORY = "no_history"
    }
}
