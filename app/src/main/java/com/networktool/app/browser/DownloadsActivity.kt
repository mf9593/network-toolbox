package com.networktool.app.browser

import com.networktool.app.R

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale

/**
 * 下载管理（二级页面）：列出本 App 发起的下载任务（走系统 DownloadManager），
 * 显示进度/大小，支持打开和删除（运行中的删除即取消）。
 */
class DownloadsActivity : AppCompatActivity() {

    private data class Row(
        val id: Long,
        val title: String,
        val status: Int,
        val soFar: Long,
        val total: Long,
        val uri: String?,
        val mime: String?
    )

    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var stats: TextView
    private val rows = mutableListOf<Row>()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_downloads)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        recycler = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        stats = findViewById(R.id.stats)
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        rows.clear()
        val ids = Downloads.ids(this)
        if (ids.isNotEmpty()) {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            runCatching {
                dm.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { c ->
                    while (c.moveToNext()) {
                        rows.add(
                            Row(
                                id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)),
                                title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE))
                                    ?: "下载",
                                status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                                soFar = c.getLong(
                                    c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                                ),
                                total = c.getLong(
                                    c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                                ),
                                uri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)),
                                mime = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE))
                            )
                        )
                    }
                }
            }.onFailure { BrowserLog.w(TAG, "查询下载失败 ${it.message}") }
        }
        adapter.notifyDataSetChanged()
        val isEmpty = rows.isEmpty()
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recycler.visibility = if (isEmpty) View.GONE else View.VISIBLE
        stats.text = getString(R.string.db_downloads_stats, rows.size)
        BrowserLog.i(TAG, "下载管理 ${rows.size} 项")
    }

    private fun statusText(row: Row): String = when (row.status) {
        DownloadManager.STATUS_PENDING -> getString(R.string.db_download_status_pending)
        DownloadManager.STATUS_RUNNING -> {
            val pct = if (row.total > 0) (row.soFar * 100 / row.total).toInt() else 0
            getString(R.string.db_download_status_running, pct)
        }
        DownloadManager.STATUS_PAUSED -> getString(R.string.db_download_status_paused)
        DownloadManager.STATUS_SUCCESSFUL -> getString(R.string.db_download_status_success)
        else -> getString(R.string.db_download_status_failed)
    }

    private fun sizeText(row: Row): String {
        val total = if (row.total > 0) row.total else row.soFar
        if (total <= 0) return ""
        return when {
            total < 1024 -> String.format(Locale.US, "%d B", total)
            total < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", total / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", total / 1024.0 / 1024.0)
        }
    }

    /** 保存位置：file:// 直接显示真实路径；content://（分区存储）显示「下载文件夹 + 文件名」 */
    private fun pathText(row: Row): String {
        val raw = row.uri
        if (raw.isNullOrBlank()) return getString(R.string.db_download_path_unknown, row.title)
        if (raw.startsWith("file://")) {
            val path = runCatching { Uri.decode(raw.removePrefix("file://")) }.getOrNull()
            if (!path.isNullOrBlank()) return path
        }
        return getString(R.string.db_download_path_unknown, row.title)
    }

    private fun open(row: Row) {
        val raw = row.uri
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, R.string.db_download_open_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse(raw)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, row.mime ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, R.string.db_download_open_failed, Toast.LENGTH_SHORT).show()
            }
    }

    private fun confirmDelete(row: Row) {
        val running = row.status == DownloadManager.STATUS_RUNNING ||
            row.status == DownloadManager.STATUS_PENDING ||
            row.status == DownloadManager.STATUS_PAUSED
        MaterialAlertDialogBuilder(this)
            .setTitle(if (running) R.string.db_download_cancel_title else R.string.db_download_delete_title)
            .setMessage(row.title)
            .setPositiveButton(R.string.db_download_delete) { _, _ ->
                Downloads.remove(this, row.id)
                Toast.makeText(this, R.string.db_download_deleted, Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.dl_title)
            val status: TextView = view.findViewById(R.id.dl_status)
            val path: TextView = view.findViewById(R.id.dl_path)
            val progress: LinearProgressIndicator = view.findViewById(R.id.dl_progress)
            val open: MaterialButton = view.findViewById(R.id.dl_open)
            val delete: MaterialButton = view.findViewById(R.id.dl_delete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.db_item_download, parent, false))

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val size = sizeText(row)
            holder.title.text = row.title
            holder.status.text = listOf(statusText(row), size).filter { it.isNotBlank() }
                .joinToString(" · ")
            holder.path.text = pathText(row)

            val total = row.total
            when {
                row.status == DownloadManager.STATUS_SUCCESSFUL -> {
                    holder.progress.visibility = View.GONE
                }
                total > 0 -> {
                    holder.progress.visibility = View.VISIBLE
                    holder.progress.isIndeterminate = false
                    holder.progress.max = 100
                    holder.progress.progress = (row.soFar * 100 / total).toInt().coerceIn(0, 100)
                }
                else -> {
                    holder.progress.visibility = View.VISIBLE
                    holder.progress.isIndeterminate = true
                }
            }

            val done = row.status == DownloadManager.STATUS_SUCCESSFUL
            holder.open.isEnabled = done
            holder.open.alpha = if (done) 1f else DISABLED_ALPHA
            holder.open.setOnClickListener { if (done) open(row) }
            holder.delete.setOnClickListener { confirmDelete(row) }
        }
    }

    private companion object {
        const val TAG = "Downloads"
        const val DISABLED_ALPHA = 0.35f
    }
}
