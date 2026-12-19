package com.networktool.app.browser

import com.networktool.app.R

import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.google.android.material.appbar.MaterialToolbar

/** 关于电脑浏览器（二级页面）：应用信息 + 渲染方式 + 更新日志 */
class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.db_activity_about)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        val prefs = Prefs(this)
        val pkg = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.getOrNull()
        val stamp = pkg?.lastUpdateTime?.let {
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date(it))
        } ?: "未知"
        val webViewVersion = runCatching {
            WebView.getCurrentWebViewPackage()?.versionName
        }.getOrNull() ?: "未知"
        val res = Prefs.normalize(prefs.desktopWidth, prefs.resolutionHeight)

        findViewById<TextView>(R.id.about_version).text = getString(
            R.string.db_about_version,
            com.networktool.app.BuildConfig.VERSION_NAME,
            stamp
        )
        findViewById<TextView>(R.id.about_webview).text =
            getString(R.string.db_about_webview, webViewVersion)
        findViewById<TextView>(R.id.about_ua).text =
            getString(R.string.db_about_ua, prefs.uaPresetLabel())
        findViewById<TextView>(R.id.about_resolution).text = getString(
            R.string.db_about_resolution,
            res.label,
            if (prefs.forceScale) "开" else "关"
        )
        findViewById<TextView>(R.id.about_render).text = getString(
            R.string.db_about_render,
            prefs.desktopWidth,
            prefs.resolutionHeight
        )
        findViewById<TextView>(R.id.about_open_source).apply {
            text = getString(R.string.db_about_open_source, OPEN_SOURCE_URL)
            setOnClickListener { openUrl() }
        }
        findViewById<TextView>(R.id.about_changelog).text =
            getString(R.string.db_changelog_text).replace("{{VERSION}}", com.networktool.app.BuildConfig.VERSION_NAME)

        BrowserLog.i(TAG, "打开关于 ${com.networktool.app.BuildConfig.VERSION_NAME} WebView=$webViewVersion")
    }

    /** 用内置浏览器打开开源地址：CLEAR_TOP 回到已有浏览器实例，新开一个标签页 */
    private fun openUrl() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = OPEN_SOURCE_URL.toUri()
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
    }

    private companion object {
        const val TAG = "About"
        const val OPEN_SOURCE_URL = "https://gitee.com/mfkun/computer-browser"
    }
}
