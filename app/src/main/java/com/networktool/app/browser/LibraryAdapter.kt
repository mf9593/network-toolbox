package com.networktool.app.browser

import com.networktool.app.R

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

/**
 * 书签 / 历史共用的列表适配器。
 *
 * 两种数据只是「有没有时间」的区别，所以合并成一个适配器 + 一个 subtitle 字段，
 * 免得两套几乎一样的布局和 ViewHolder 各写一遍、样式慢慢漂移。
 */
class LibraryAdapter(
    private val onClick: (Row) -> Unit,
    private val onDelete: (Row) -> Unit
) : RecyclerView.Adapter<LibraryAdapter.VH>() {

    /** [time] = 0 表示书签（不显示时间） */
    data class Row(val title: String, val url: String, val time: Long = 0L)

    private val items = mutableListOf<Row>()

    fun submit(list: List<Row>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.db_item_library_entry, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = items[position]
        holder.title.text = row.title.ifBlank { row.url }
        holder.url.text = row.url
        if (row.time > 0) {
            holder.time.visibility = View.VISIBLE
            holder.time.text = formatTime(row.time)
        } else {
            holder.time.visibility = View.GONE
        }
        holder.card.setOnClickListener { onClick(row) }
        holder.delete.setOnClickListener { onDelete(row) }
    }

    /** 「今天 14:32」「昨天」「12月10日」这种，比裸时间戳好读 */
    private fun formatTime(time: Long): String = DateUtils.getRelativeTimeSpanString(
        time,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE
    ).toString()

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val card: MaterialCardView = view as MaterialCardView
        val title: TextView = view.findViewById(R.id.entry_title)
        val url: TextView = view.findViewById(R.id.entry_url)
        val time: TextView = view.findViewById(R.id.entry_time)
        val delete: ImageButton = view.findViewById(R.id.entry_delete)
    }
}
