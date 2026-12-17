package com.networktool.app.browser

import com.networktool.app.R

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 清除浏览数据（对应 Chrome 的「清除浏览数据」页）。
 * 每类数据一个复选框，默认勾选浏览记录 / Cookie / 缓存，清除前再确认一次。
 */
class ClearDataActivity : AppCompatActivity() {

    private lateinit var container: LinearLayout
    private lateinit var inflater: LayoutInflater

    private val checks = LinkedHashMap<String, MaterialCheckBox>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_clear_data)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        container = findViewById(R.id.clear_container)
        inflater = LayoutInflater.from(this)

        item(KEY_HISTORY, R.string.db_clear_history, R.string.db_clear_history_sum, true)
        item(KEY_COOKIES, R.string.db_clear_cookies, R.string.db_clear_cookies_sum, true)
        item(KEY_CACHE, R.string.db_clear_cache, R.string.db_clear_cache_sum, true)
        item(KEY_SITE, R.string.db_clear_site_settings, R.string.db_clear_site_settings_sum, false)
        // 站点权限是我们自己落盘的（SitePermissions），WebView 那边清不到，单独一项
        item(KEY_PERM, R.string.db_clear_permissions, R.string.db_clear_permissions_sum, false)

        findViewById<MaterialButton>(R.id.btn_cancel).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btn_clear).setOnClickListener { confirm() }
    }

    private fun item(key: String, titleRes: Int, sumRes: Int, defaultChecked: Boolean) {
        val view = inflater.inflate(R.layout.db_item_setting_check, container, false)
        view.findViewById<TextView>(R.id.title).setText(titleRes)
        view.findViewById<TextView>(R.id.summary).apply {
            setText(sumRes)
            visibility = View.VISIBLE
        }
        val check = view.findViewById<MaterialCheckBox>(R.id.check)
        check.isChecked = defaultChecked
        view.setOnClickListener { check.toggle() }
        checks[key] = check
        container.addView(view)
    }

    private fun confirm() {
        if (checks.values.none { it.isChecked }) {
            Toast.makeText(this, R.string.db_clear_none, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_clear_confirm_title)
            .setMessage(R.string.db_clear_confirm_message)
            .setPositiveButton(R.string.db_clear_data_action) { _, _ -> clear() }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun clear() {
        val history = checks[KEY_HISTORY]?.isChecked == true
        val cookies = checks[KEY_COOKIES]?.isChecked == true
        val cache = checks[KEY_CACHE]?.isChecked == true
        val site = checks[KEY_SITE]?.isChecked == true
        val perms = checks[KEY_PERM]?.isChecked == true
        BrowserLog.i(
            TAG,
            "清除浏览数据 记录=$history Cookie=$cookies 缓存=$cache 站点=$site 权限=$perms"
        )
        val main = MainActivity.instance
        if (main != null) {
            main.clearBrowsingData(history, cookies, cache, site, perms)
        } else {
            // 浏览器实例可能已被系统回收（设置页还活着）：这里做一次不依赖 WebView 的兜底清理
            if (history) HistoryStore(this).clear()
            if (cookies) {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                // 同 MainActivity.clearBrowsingData：用户主动清 Cookie 后不能再恢复无痕前的快照
                MainActivity.dropCookieSnapshot()
            }
            if (site) {
                WebStorage.getInstance().deleteAllData()
                WebView.clearClientCertPreferences(null)
            }
            if (cache) {
                runCatching {
                    val wv = WebView(this)
                    wv.clearCache(true)
                    wv.destroy()
                }
            }
            if (perms) SitePermissions(this).clearAll()
            BrowserLog.i(
                TAG,
                "浏览器实例不存在，兜底清除 记录=$history Cookie=$cookies 缓存=$cache 站点=$site 权限=$perms"
            )
        }
        Toast.makeText(this, R.string.db_clear_done, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        private const val TAG = "ClearData"
        private const val KEY_HISTORY = "history"
        private const val KEY_COOKIES = "cookies"
        private const val KEY_CACHE = "cache"
        private const val KEY_SITE = "site"
        private const val KEY_PERM = "permissions"
    }
}
