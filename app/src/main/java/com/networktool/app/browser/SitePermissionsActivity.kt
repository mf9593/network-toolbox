package com.networktool.app.browser

import com.networktool.app.R
import com.networktool.app.adapter.ScanOptionAdapter
import com.networktool.app.util.OptionSheets

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout

/**
 * 网站权限（照 Chrome 的「网站设置 → 权限」）。
 *
 * 三个标签对应位置 / 相机 / 麦克风：上面是全局默认（询问 / 允许 / 阻止），
 * 下面是「被单独设置过」的站点列表。点站点可改成 询问 / 允许 / 阻止，垃圾桶删掉该站点的设置。
 * 网页真正请求时由 MainActivity 的 WebChromeClient 查这里（[SitePermissions]）。
 */
class SitePermissionsActivity : AppCompatActivity() {

    private lateinit var store: SitePermissions
    private lateinit var tabLayout: TabLayout
    private lateinit var group: RadioGroup
    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var stats: TextView
    private lateinit var btnClear: MaterialButton
    private lateinit var adapter: SiteAdapter

    private var type = SitePermissions.TYPE_LOCATION

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_site_permissions)

        store = SitePermissions(this)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        tabLayout = findViewById(R.id.tabs)
        group = findViewById(R.id.default_group)
        recycler = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        stats = findViewById(R.id.stats)
        btnClear = findViewById(R.id.btn_clear)

        adapter = SiteAdapter(
            onClick = { origin -> showSiteDialog(origin) },
            onDelete = { origin -> confirmRemoveSite(origin) }
        )
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        SitePermissions.TYPES.forEach {
            tabLayout.addTab(tabLayout.newTab().setText(SitePermissions.tabLabel(it)))
        }
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                type = SitePermissions.TYPES[tab.position]
                BrowserLog.i(TAG, "网站权限：${SitePermissions.label(type)}")
                render()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        // 勾选默认值（点哪个就是哪个，立即生效）
        val onPick = View.OnClickListener { view ->
            val state = when (view.id) {
                R.id.default_allow -> SitePermissions.ALLOW
                R.id.default_block -> SitePermissions.BLOCK
                else -> SitePermissions.ASK
            }
            if (state != store.default(type)) {
                store.setDefault(type, state)
                BrowserLog.i(
                    TAG,
                    "${SitePermissions.label(type)} 默认=${SitePermissions.stateLabel(state)}"
                )
                render()
            }
        }
        findViewById<RadioButton>(R.id.default_ask).setOnClickListener(onPick)
        findViewById<RadioButton>(R.id.default_allow).setOnClickListener(onPick)
        findViewById<RadioButton>(R.id.default_block).setOnClickListener(onPick)

        btnClear.setOnClickListener { confirmClear() }
        render()
    }

    private fun render() {
        // 全局默认
        val def = store.default(type)
        group.check(
            when (def) {
                SitePermissions.ALLOW -> R.id.default_allow
                SitePermissions.BLOCK -> R.id.default_block
                else -> R.id.default_ask
            }
        )
        val sites = store.sites(type)
        adapter.submit(sites)
        empty.text = getString(R.string.db_site_perm_empty, SitePermissions.label(type))
        empty.visibility = if (sites.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (sites.isEmpty()) View.GONE else View.VISIBLE
        stats.text = getString(R.string.db_site_perm_count, sites.size)
        btnClear.isEnabled = sites.isNotEmpty()
        btnClear.alpha = if (sites.isEmpty()) 0.35f else 1f
    }

    /** 点站点：改成 询问 / 允许 / 阻止（和 Chrome 的单站点设置一样） */
    private fun showSiteDialog(origin: String) {
        val current = store.siteState(type, origin)
        val options = listOf(
            ScanOptionAdapter.Option("ask", getString(R.string.db_site_perm_ask), ""),
            ScanOptionAdapter.Option("allow", getString(R.string.db_site_perm_allow), ""),
            ScanOptionAdapter.Option("block", getString(R.string.db_site_perm_block), "")
        )
        val currentKey = when (current) {
            SitePermissions.ALLOW -> "allow"
            SitePermissions.BLOCK -> "block"
            else -> "ask"
        }
        OptionSheets.show(this, getString(R.string.db_site_perm_site_title, SitePermissions.siteLabel(origin)),
            null, options, currentKey) { option ->
            val state = when (option.key) {
                "allow" -> SitePermissions.ALLOW
                "block" -> SitePermissions.BLOCK
                else -> SitePermissions.ASK
            }
            store.setSiteState(type, origin, state)
            BrowserLog.i(
                TAG,
                "站点设置 $origin ${SitePermissions.label(type)}=${SitePermissions.stateLabel(state)}"
            )
            render()
        }
    }

    private fun confirmRemoveSite(origin: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_site_perm_remove_title)
            .setMessage(getString(R.string.db_site_perm_remove_message, SitePermissions.siteLabel(origin)))
            .setPositiveButton(R.string.db_site_perm_remove) { _, _ ->
                store.removeSite(origin)
                BrowserLog.i(TAG, "移除站点设置 $origin")
                render()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun confirmClear() {
        val count = store.sites(type).size
        if (count == 0) return
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.db_site_perm_clear_confirm, SitePermissions.label(type)))
            .setMessage(getString(R.string.db_site_perm_clear_message, count))
            .setPositiveButton(R.string.db_site_perm_clear) { _, _ ->
                store.clearType(type)
                BrowserLog.i(TAG, "清空${SitePermissions.label(type)}站点设置 $count 条")
                render()
                Toast.makeText(this, R.string.db_site_perm_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private class SiteAdapter(
        private val onClick: (String) -> Unit,
        private val onDelete: (String) -> Unit
    ) : RecyclerView.Adapter<SiteAdapter.VH>() {

        private val items = mutableListOf<Pair<String, Int>>()

        fun submit(list: List<Pair<String, Int>>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.db_item_permission_site, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (origin, state) = items[position]
            holder.title.text = SitePermissions.siteLabel(origin)
            holder.state.text = holder.itemView.context.getString(
                R.string.db_site_perm_site_state,
                SitePermissions.stateLabel(state)
            )
            holder.card.setOnClickListener { onClick(origin) }
            holder.delete.setOnClickListener { onDelete(origin) }
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val card: MaterialCardView = view as MaterialCardView
            val title: TextView = view.findViewById(R.id.site_title)
            val state: TextView = view.findViewById(R.id.site_state)
            val delete: ImageButton = view.findViewById(R.id.site_delete)
        }
    }

    companion object {
        private const val TAG = "SitePermissions"
    }
}
