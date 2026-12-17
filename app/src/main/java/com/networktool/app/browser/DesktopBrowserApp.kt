package com.networktool.app.browser

import android.app.Application
import android.webkit.WebView
import androidx.appcompat.app.AppCompatDelegate

class DesktopBrowserApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 外观（跟随系统 / 浅色 / 深色）必须最早应用：晚了首帧会闪一下系统配色
        applyThemeMode(Prefs(this).themeMode)
        // 日志必须最先初始化：闪退钩子要能捕获之后的一切异常
        BrowserLog.init(this)
        // 调试版开放 DevTools（chrome://inspect），方便核对桌面渲染宽度
        if (com.networktool.app.BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
    }

    companion object {
        /**
         * 应用外观设置。0=跟随系统，1=浅色，2=深色。
         * AppCompat 会在模式变化时重建已启动的 Activity（主题走 XML，只能重建才能换色）。
         */
        fun applyThemeMode(mode: Int) {
            val night = when (mode) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (AppCompatDelegate.getDefaultNightMode() != night) {
                AppCompatDelegate.setDefaultNightMode(night)
            }
        }
    }
}
