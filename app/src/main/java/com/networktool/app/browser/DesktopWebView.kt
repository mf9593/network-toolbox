package com.networktool.app.browser

import com.networktool.app.R

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlin.math.abs

/**
 * 桌面渲染的核心 WebView。
 *
 * 布局宽度（CSS px）由 HtmlInjector 注入的 viewport meta（width=1280）决定，
 * 这里只负责：
 *  1) useWideViewPort = true：让注入的 viewport 生效（媒体查询也按 1280 命中）；
 *  2) 桌面模式关闭捏合（缩放由菜单改画布尺寸完成）；手机模式保留原生捏合缩放；
 *  3) textZoom = 100：不被系统字体大小放大影响；
 *  4) 桌面 UA：让站点返回电脑版页面。
 */
// ViewConstructor：构造函数多带一个 Prefs（XML 预览用不到这个视图，只由代码创建）
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class DesktopWebView @JvmOverloads constructor(
    context: Context,
    private val prefs: Prefs,
    private val incognito: Boolean = false,
    attrs: AttributeSet? = null
) : WebView(context, attrs) {

    private val defaultUserAgent: String = settings.userAgentString

    /** 最近一次量到的真实排版宽度（CSS px），手机端模式下用来算「整页适应」 */
    private var measuredLayoutWidth = 0

    // ---------------- 禁止网页自己缩放（电脑模式） ----------------
    // 有些页面会自己改 viewport / 触发 scale，把整页放大成一团；
    // 我们自己 zoomBy 时用 programmaticZoom 标一下，避免误判。
    @Volatile private var programmaticZoom = false
    @Volatile private var scaleFixCount = 0
    @Volatile private var scaleFixAt = 0L
    private val clearProgrammatic = Runnable { programmaticZoom = false }

    private fun markProgrammaticZoom() {
        programmaticZoom = true
        removeCallbacks(clearProgrammatic)
        postDelayed(clearProgrammatic, 300)
    }

    /** 由 WebViewClient.onScaleChanged 调用：网页自己改 viewport/触发缩放时拉回画布比例 */
    fun checkPageScale(newScale: Float) {
        if (!prefs.forceScale || programmaticZoom) return
        val d = resources.displayMetrics.density
        val cur = if (d > 0) newScale / d else newScale
        val target = fitPageScale()
        if (target <= 0f || abs(cur - target) <= target * 0.08f) return
        // 网页自己改了 viewport / 触发缩放：拉回按画布宽度算出的比例（防死循环：10 秒最多 4 次）
        val now = SystemClock.uptimeMillis()
        if (now - scaleFixAt > 10_000) scaleFixCount = 0
        if (scaleFixCount >= 4) return
        scaleFixCount++
        scaleFixAt = now
        postDelayed({
            if (prefs.forceScale && width > 0) {
                markProgrammaticZoom()
                resetZoom()
            }
        }, 120)
    }

    init {
        // 背景跟着主题走：深色主题下用深色，否则新标签/换页首帧会闪一下白屏
        setBackgroundColor(ContextCompat.getColor(context, R.color.db_page_background))
        overScrollMode = OVER_SCROLL_NEVER
        isScrollbarFadingEnabled = false
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        applyDesktopSettings()
    }

    fun applyDesktopSettings() {
        settings.apply {
            javaScriptEnabled = true
            // 无痕窗口：DOM 存储 / 数据库 / 表单 / 缓存全部关掉，页面数据只存在内存里
            domStorageEnabled = !incognito
            databaseEnabled = !incognito
            @Suppress("DEPRECATION")
            setSaveFormData(!incognito)
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = prefs.loadImages
            blockNetworkImage = !prefs.loadImages
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            offscreenPreRaster = true
            allowFileAccess = false
            allowContentAccess = true
            // 桌面模式：缩放统一走菜单（画布尺寸变化，清晰不重排），关闭双指捏合；
            // 手机端模式仍保留 WebView 原生捏合缩放
            setSupportZoom(!prefs.forceScale)
            builtInZoomControls = !prefs.forceScale
            displayZoomControls = false
            // 字体大小用设置里的百分比（100 = 网页原字号），不被系统字体大小影响
            textZoom = prefs.currentFont()
            // 浏览器标识：null 表示保持系统默认（手机版）
            userAgentString = prefs.userAgent() ?: defaultUserAgent

            useWideViewPort = true
            // 电脑模式：关掉 loadWithOverviewMode（它会把整页高度也塞进视口，长页面被缩到 25%），
            // 由 MainActivity 显式把 page scale 对齐画布宽度。
            // 手机模式：必须开着，否则 980 / width=1280 这类宽页面不会被缩到屏幕宽，
            // 只能左右滑动才能看全（用户反馈的「横向显示不全」就是这个）。
            loadWithOverviewMode = !prefs.forceScale
        }
        updateInitialScale()
        // WebView 自带的「算法深色」：由渲染器给没做深色样式的页面加深色，
        // 不动页面 CSS，也不影响 position:fixed / 图片颜色
        applyDarkMode()
        CookieManager.getInstance().setAcceptCookie(true)
        // 无痕窗口不接收第三方 Cookie（跨站跟踪用它最多）
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, !incognito)
    }

    /**
     * 电脑模式的初始缩放。
     *
     * `setInitialScale` 的百分比是「相对设备宽度」，而且**不受 Chromium 0.25 最小缩放限制**，
     * 所以 1920 的虚拟桌面能完整塞进手机屏宽（用 zoomBy 会被夹到 0.25，右侧被裁 20%）。
     * 画布尺寸变了（换分辨率/缩放）后要重新算，下次加载才生效。
     */
    fun updateInitialScale() {
        if (!prefs.forceScale) {
            runCatching { setInitialScale(0) }
            return
        }
        val d = resources.displayMetrics.density
        val vw = if (width > 0) width else resources.displayMetrics.widthPixels
        if (d <= 0f || vw <= 0 || prefs.desktopWidth <= 0) return
        val pct = (100f * vw / (prefs.desktopWidth * d)).toInt().coerceIn(5, 100)
        runCatching { setInitialScale(pct) }
    }

    /** 缓存/非 200 等没走到注入时，也在页面里补一次桌面指纹（只改 navigator/screen/pointer） */
    fun applyDeviceShim() {
        runCatching {
            evaluateJavascript(
                HtmlInjector.deviceShim(prefs.desktopWidth, prefs.resolutionHeight),
                null
            )
        }
    }

    /** 当前是否深色主题（App 外观设置的最终结果都落在 uiMode 上） */
    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /**
     * 开/关 WebView 自带的算法深色（WebView 内置能力，不是 CSS 反色）。
     *
     * - Android 13+：只能走 `WebSettingsCompat.setAlgorithmicDarkeningAllowed`；
     * - Android 10~12：用 `WebSettings.setForceDark`（同一个底层开关）；
     * - 更低版本 WebView 没有这个能力，直接跳过（网页保持原配色）。
     * 页面自己声明了 `color-scheme: dark` 时渲染器会自动跳过，不会二次加深。
     */
    fun applyDarkMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val dark = isDarkTheme() && prefs.webDarkMode
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, dark)
            } else {
                @Suppress("DEPRECATION")
                settings.forceDark =
                    if (dark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
            }
        }.onFailure {
            BrowserLog.w(TAG, "算法深色设置失败 ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * WebView.getScale() 返回的是「page scale × 屏幕密度」（本机 dpr=3，整页适应屏幕时 getScale 是 0.90，
     * 而网页里 visualViewport.scale 是 0.30）。这里统一换算成和网页一致的视觉比例，再和 fitPageScale 比较。
     */
    private fun visualScale(): Float {
        val density = resources.displayMetrics.density
        val raw = scale
        return if (density > 0f) raw / density else raw
    }

    /**
     * 页面实际排版宽度（CSS px）。
     *  - 强制缩放开：固定是设置里的桌面宽度（注入的 viewport 就是它）；
     *  - 强制缩放关（手机端模式）：用页面自己量到的宽度（device-width 常见 360~430，
     *    没写 viewport 的页面是 980）。以前这里一律用 desktopWidth，导致手机端模式
     *    被当成 1280 宽去算「整页适应」，页面只铺满屏幕一半多点。
     */
    fun layoutWidth(): Int {
        val density = resources.displayMetrics.density
        val viewWidth = if (width > 0) width else resources.displayMetrics.widthPixels
        val deviceCss = if (density > 0f) (viewWidth / density).toInt() else 360
        return if (prefs.forceScale) prefs.desktopWidth
        else measuredLayoutWidth.takeIf { it > 0 } ?: deviceCss
    }

    /**
     * 整页适应屏幕宽度所需的 page scale。
     *
     * 两种模式基准不同，实测校准过：
     *  - 手机模式：WebView 就是屏宽，页面按 device-width 排版 → fit = (屏宽/dpr)/排版宽 ≈ 1.0；
     *  - 电脑模式：画布宽 = 桌面宽度的等比结果，页面按 1920 排版 → fit = 画布宽/排版宽
     *    （这里**不能**再除 dpr，否则算成 0.2，Chromium 会夹到最小 0.25，页面右侧被裁）。
     */
    fun fitPageScale(): Float {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density
        val ref = layoutWidth()
        if (w <= 0 || density <= 0f || ref <= 0) return 1f
        return (w / density) / ref.toFloat()
    }

    /** 清掉捏合放大，回到「整页适应屏幕」 */
    fun resetZoom() {
        val target = fitPageScale()
        val cur = visualScale()
        if (cur > 0f && abs(cur - target) > 0.005f) {
            markProgrammaticZoom()
            runCatching { zoomBy(target / cur) }
        }
    }

    /**
     * 设置缩放百分比（100 = 整页适应屏幕宽度）。
     *
     * 只调 page scale（和手指捏合同一路径），不碰 viewport，所以不重排、字号不变。
     * zoomBy 是相对倍率，这里每次都按「目标 scale / 当前 scale」算，避免连续拖动累积误差。
     */
    fun setZoomPercent(percent: Int) {
        val pct = percent.coerceIn(Prefs.ZOOM_MIN, Prefs.ZOOM_MAX)
        // 页面刚加载时 Chromium 的 page scale 还是 1.0（还没套「整页适应」），
        // 这时 zoomPercent() 会算成 332% 之类的假值。这种情况属于正常初始化，
        // 不该记成 W「缩放校正」，否则每开一个页面都有一条警告，看着像出错。
        val fresh = visualScale() >= 0.999f
        applyZoomTarget(pct)
        // 页面刚加载完时 WebView.getScale() 可能还没跟上（实测出现过要 200% 结果变成 500%），
        // 等一帧再量一次，偏差超过 5% 就纠回来
        post {
            val now = zoomPercent()
            if (abs(now - pct) > 5) {
                if (fresh) {
                    BrowserLog.d(TAG, "缩放初始化 ${now}% -> ${pct}%")
                } else {
                    BrowserLog.w(TAG, "缩放校正 ${now}% -> ${pct}%")
                }
                applyZoomTarget(pct)
            }
        }
    }

    private fun applyZoomTarget(pct: Int) {
        val target = fitPageScale() * (pct / 100f)
        val cur = visualScale()
        if (target <= 0f || cur <= 0f) return
        val factor = target / cur
        if (abs(factor - 1f) < 0.003f) return
        // 缩放后 Chromium 会把视野挪到中心，读起来「内容跑丢了」。
        // 这里记下左上角在网页里的位置（CSS px），缩完再滚回同一处，观感上就是「原地放大」。
        val unit = cur * resources.displayMetrics.density
        val anchorX = scrollX.toFloat() / unit
        val anchorY = scrollY.toFloat() / unit
        markProgrammaticZoom()
        runCatching { zoomBy(factor) }
            .onFailure { BrowserLog.w(TAG, "zoomBy 失败 factor=$factor cur=$cur") }
        post {
            val unit2 = visualScale() * resources.displayMetrics.density
            if (unit2 > 0f) {
                scrollTo(
                    (anchorX * unit2).toInt().coerceAtLeast(0),
                    (anchorY * unit2).toInt().coerceAtLeast(0)
                )
            }
        }
    }

    /** 当前实际缩放百分比（100 = 整页适应屏幕），用于对话框如实显示 */
    fun zoomPercent(): Int {
        val fit = fitPageScale()
        val cur = visualScale()
        if (fit <= 0f || cur <= 0f) return 100
        return Math.round(cur / fit * 100f).toInt()
    }

    /** 网页整体字体大小（%） */
    fun setFontPercent(percent: Int) {
        // 只改当前 WebView 的 textZoom；是否落盘由调用方决定（设置页落盘、更多菜单临时）
        settings.textZoom = percent.coerceIn(Prefs.FONT_MIN, Prefs.FONT_MAX)
    }

    /**
     * 页面加载完再套一次缩放：新页面会回到最小缩放（整页适应屏幕），
     * 用户设的放大比例得重新应用，否则每次跳转都「掉回 100%」。
     */
    fun applyZoomPercent() {
        whenLaidOut {
            // 100% = 整页适应屏幕，Chromium 加载完自己就是这个比例。
            // 这里再 zoomBy 一次，会看到「页面先放大显示一角，再缩回去并居中」的动画，
            // 所以 100% 时什么都不做；只有用户调过倍率才需要补回去。
            if (prefs.currentZoom() > Prefs.ZOOM_MIN) setZoomPercent(prefs.currentZoom())
        }
    }

    /** WebView 首次 attach 时还没尺寸，等第一次布局再加载，避免首屏用错缩放 */
    fun whenLaidOut(action: () -> Unit) {
        if (width > 0) {
            action()
            return
        }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (width > 0) {
                    v.removeOnLayoutChangeListener(this)
                    action()
                }
            }
        }
        addOnLayoutChangeListener(listener)
    }

    /** 当前页面真实排版宽度（CSS px），用于菜单/设置里如实显示 */
    fun measurePageInfo(callback: (PageInfo) -> Unit) {
        evaluateJavascript(SCRIPT_MEASURE) { result ->
            val raw = result?.trim()?.trim('"')?.replace("\\\"", "") ?: ""
            val parts = raw.split(",")
            val info = PageInfo(
                width = parts.getOrNull(0)?.toIntOrNull() ?: 0,
                dpr = parts.getOrNull(1)?.toFloatOrNull() ?: 0f,
                visualScale = parts.getOrNull(2)?.toFloatOrNull() ?: 0f,
                contentHeight = parts.getOrNull(3)?.toIntOrNull() ?: 0
            )
            // 手机端模式要靠它算「整页适应」，量到就记住
            if (info.width > 0) measuredLayoutWidth = info.width
            callback(info)
        }
    }

    data class PageInfo(
        val width: Int,
        val dpr: Float,
        val visualScale: Float,
        /** 页面内容总高度（CSS px）：整页适应时用 */
        val contentHeight: Int = 0
    )

    /**
     * 收集「这个页面到底长什么样」的诊断信息（JSON），用来排查某些站点排版/比例异常。
     * 内容全是只读查询，不修改页面。
     */
    fun collectDiagnostics(callback: (String) -> Unit) {
        evaluateJavascript(SCRIPT_DIAGNOSE) { result ->
            val json = runCatching {
                (org.json.JSONTokener(result).nextValue() as? String).orEmpty()
            }.getOrDefault("")
            callback(json)
        }
    }

    companion object {
        private const val TAG = "DesktopWebView"

        /** 诊断脚本：一次把页面/屏幕/设备三边的关键值都取出来 */
        private const val SCRIPT_DIAGNOSE =
            "(function(){try{var de=document.documentElement;var o={" +
                "ua:navigator.userAgent," +
                "vw:innerWidth,vh:innerHeight," +
                "cw:de.clientWidth,ch:de.clientHeight," +
                "sw:de.scrollWidth,sh:de.scrollHeight," +
                "dpr:window.devicePixelRatio," +
                "scw:screen.width,sch:screen.height," +
                "aw:screen.availWidth,ah:screen.availHeight," +
                "ow:outerWidth,oh:outerHeight," +
                "plat:navigator.platform," +
                "touch:navigator.maxTouchPoints," +
                "touchProp:('ontouchstart' in window)," +
                "scale:(window.visualViewport&&visualViewport.scale)||0," +
                "uad:(navigator.userAgentData?(navigator.userAgentData.mobile+'/'+" +
                "navigator.userAgentData.platform):'-')," +
                "meta:(function(){var m=document.querySelector('meta[name=viewport]');" +
                "return m?m.getAttribute('content'):'-'})()," +
                "ready:document.readyState," +
                "sx:window.scrollX,sy:window.scrollY," +
                "vwv:(window.visualViewport?visualViewport.width:0)," +
                "vwh:(window.visualViewport?visualViewport.height:0)};return JSON.stringify(o);" +
                "}catch(e){return '{}'}})()"

        private const val SCRIPT_MEASURE =
            "(function(){try{var de=document.documentElement;return [" +
                "Math.round(de.clientWidth),window.devicePixelRatio," +
                "(window.visualViewport?window.visualViewport.scale:1)," +
                "Math.round(de.scrollHeight),Math.round(de.clientHeight)].join(',')}" +
                "catch(e){return '0,0,0,0,0'}})()"
    }
}
