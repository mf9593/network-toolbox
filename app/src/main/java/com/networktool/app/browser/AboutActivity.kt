package com.networktool.app.browser

import com.networktool.app.R

import android.os.Bundle
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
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
        findViewById<TextView>(R.id.about_changelog).text =
            getString(R.string.db_changelog_text).replace("{{VERSION}}", com.networktool.app.BuildConfig.VERSION_NAME)

        BrowserLog.i(TAG, "打开关于 ${com.networktool.app.BuildConfig.VERSION_NAME} WebView=$webViewVersion")
    }

    private companion object {
        const val TAG = "About"
    }
}
