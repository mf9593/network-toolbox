package com.networktool.app.browser

import com.networktool.app.R

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * 顶部标签条（Chromium 式：可横向滚动、当前页高亮、每条带关闭按钮）
 */
class TabStripAdapter(
    private val onSelect: (Int) -> Unit,
    private val onClose: (Int) -> Unit
) : RecyclerView.Adapter<TabStripAdapter.Holder>() {

    var tabs: List<Tab> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    var currentIndex: Int = -1
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    /**
     * 标签条可用宽度（px）。所有标签**同宽**：
     * 条子放得下就均分（3 个标签 ≈ 128dp 一条，全部可见），放不下就固定 150dp 横向滚动。
     */
    var stripWidth: Int = 0
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view
        val favicon: ImageView = view.findViewById(R.id.tab_favicon)
        val title: TextView = view.findViewById(R.id.tab_title)
        val close: ImageButton = view.findViewById(R.id.tab_close)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.db_item_tab, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = tabs.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val tab = tabs[position]
        val selected = position == currentIndex

        holder.title.text = tab.title.ifBlank { tab.url.ifBlank { "新标签页" } }
        holder.title.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        holder.root.setBackgroundResource(
            if (selected) R.drawable.db_bg_tab_selected else R.drawable.db_bg_tab_unselected
        )
        // 未选中的标签用 INVISIBLE 而不是 GONE：留出 × 的位置，
        // 这样所有标签的文字可用宽度一致，切换标签时标题不会突然被截短
        holder.close.visibility =
            if (selected || tabs.size == 1) View.VISIBLE else View.INVISIBLE
        val icon = tab.favicon
        if (icon != null) holder.favicon.setImageBitmap(icon) else holder.favicon.setImageResource(R.drawable.db_ic_globe)

        // 标签宽度统一：不再按标题长度自适应（以前标题长短不同 → 每条宽度都不一样）。
        // 条子放得下就均分，放不下就固定 150dp 横向滚动；标题过长一律省略号截断。
        val dm = holder.itemView.resources.displayMetrics
        val maxW = (150 * dm.density).toInt()
        val minW = (96 * dm.density).toInt()
        val count = tabs.size.coerceAtLeast(1)
        val margins = (4 * dm.density).toInt() * count
        val width = if (stripWidth <= 0) {
            maxW
        } else {
            ((stripWidth - margins) / count).coerceIn(minW, maxW)
        }
        holder.root.layoutParams = holder.root.layoutParams.also { it.width = width }

        holder.root.setOnClickListener { onSelect(holder.bindingAdapterPosition) }
        holder.close.setOnClickListener { onClose(holder.bindingAdapterPosition) }
    }
}
