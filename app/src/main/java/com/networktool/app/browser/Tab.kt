package com.networktool.app.browser

import android.graphics.Bitmap

/** 一个标签页：持有自己的 WebView，切换标签只是换 View，不重新加载 */
class Tab(val webView: DesktopWebView) {
    var title: String = ""
    var url: String = ""
    var favicon: Bitmap? = null
    var isStartPage: Boolean = false
    var renderedWidth: Int = 0
    var loading: Boolean = false

    /** 本次主框架加载是否失败过：失败面板要等新页面确认加载成功后才收起，避免闪出原生错误页 */
    var mainFrameError: Boolean = false
}
