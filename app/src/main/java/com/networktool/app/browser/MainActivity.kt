package com.networktool.app.browser

import com.networktool.app.R
import com.networktool.app.adapter.ScanOptionAdapter
import com.networktool.app.util.OptionSheets

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import java.net.URLEncoder

open class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var bookmarks: BookmarkStore
    private lateinit var historyStore: HistoryStore
    private lateinit var sitePermissions: SitePermissions

    private lateinit var content: FrameLayout
    private lateinit var miniMap: MiniMapView
    private lateinit var urlBar: EditText
    private lateinit var urlIcon: ImageView
    private lateinit var progressBar: ProgressBar
    private lateinit var loadingView: ProgressBar
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnMenu: ImageButton
    private lateinit var btnBookmark: ImageButton
    private lateinit var btnHome: ImageButton
    private lateinit var btnExitFullscreen: ImageButton
    private lateinit var toolbar: View
    private lateinit var errorPanel: View
    private lateinit var errorUrlText: TextView
    private lateinit var errorReason: TextView
    private lateinit var errorHint: TextView
    private lateinit var errorCodeText: TextView
    private lateinit var errorHttp: MaterialButton
    private lateinit var errorSslRetry: MaterialButton

    /** 失败面板当前展示的地址（重试 / 改用 http / 复制都用它） */
    private var errorUrlValue = ""
    private lateinit var tabStrip: RecyclerView
    private lateinit var tabAdapter: TabStripAdapter

    private val tabs = mutableListOf<Tab>()
    private var current: Tab? = null

    /** 关闭标签的确认弹窗（同一时刻只允许一个，避免连点堆叠） */
    private var closeConfirmDialog: androidx.appcompat.app.AlertDialog? = null

    /** 全屏（临时状态，不持久化）：隐藏工具栏 + 系统栏，网页铺满整屏 */
    private var fullscreen = false

    /** 按「桌面宽度」算出密度的 Context，交给 WebView 决定 CSS 逻辑宽度 */
    private var webContext: Context = this

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null

    /** 网页请求定位时，等 Android 定位权限结果的回调 */
    private var pendingGeo: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String? = null

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    /**
     * 无痕窗口：独立 task 里的另一个 MainActivity 实例。
     *
     * 窗口级隔离（不再「进入/退出各清一次全局数据」）：
     *  - 标签的 WebView 构造时就关掉 DOM 存储 / 数据库 / 表单 / 缓存（见 DesktopWebView）；
     *  - 进入前把普通窗口各标签的 Cookie 暂存下来再清空，退出时清掉本次数据并恢复，
     *    普通窗口不会被登出（Cookie 存储全进程只有一份，只能这样近似隔离）；
     *  - 不写浏览历史 / lastUrl，无痕下载不留记录，站点权限不落盘。
     */
    private var incognito = false

    /** 网络测速模式：从「网络测速」入口进入时为 true，菜单里多出「切换测速网站」 */
    private var speedTestMode = false

    /** 渲染相关设置的指纹：用来发现「另一个窗口（无痕/普通）改了设置」 */
    private var settingsFingerprint = ""

    /** 清除浏览记录后，缓存刷新会重新触发 onPageFinished；这之前不要立刻把历史写回去 */
    private var suppressHistoryUntil = 0L

    /** 上次应用的「网页深色模式」：另一个窗口改过时，回来要补一次 */
    private var lastWebDark = true


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        instance = this
        // 先定方向再 setContentView，避免启动后先竖屏再转一次的闪动
        applyOrientation()
        setupEdgeToEdge()
        setContentView(R.layout.db_activity_main)

        // 老版本只存了宽度（比如 1920 配默认 800），启动时吸附成一个真实存在的分辨率
        val fixed = Prefs.normalize(prefs.desktopWidth, prefs.resolutionHeight)
        if (fixed.width != prefs.desktopWidth || fixed.height != prefs.resolutionHeight) {
            BrowserLog.i(TAG, "分辨率归一 ${prefs.desktopWidth}×${prefs.resolutionHeight} -> ${fixed.label}")
            prefs.desktopWidth = fixed.width
            prefs.resolutionHeight = fixed.height
        }
        settingsFingerprint = currentSettingsFingerprint()
        bookmarks = BookmarkStore(this)
        historyStore = HistoryStore(this)
        sitePermissions = SitePermissions(this)
        webContext = buildWebContext()
        applySystemBars()

        bindViews()
        applyWindowInsets()
        setupTabStrip()
        setupToolbar()
        setupBackHandling()

        // 无痕窗口：全新开始，不恢复普通窗口的标签
        incognito = intent?.getBooleanExtra(EXTRA_INCOGNITO, false) == true
        speedTestMode = intent?.getBooleanExtra(EXTRA_SPEED_TEST, false) == true
        if (incognito) {
            findViewById<TextView>(R.id.incognito_badge).visibility = View.VISIBLE
            // 正常入口已在 startIncognito() 里清过 Cookie；这里只有「进程被回收后恢复无痕任务」才走到，
            // 此时不能清（会把普通窗口的登录态一起清掉且无法恢复），只记一条日志
            BrowserLog.i(TAG, "无痕窗口启动（冷启动不清理全局数据）")
            Toast.makeText(this, R.string.db_incognito_on, Toast.LENGTH_SHORT).show()
        }

        // 重建（切深浅色、系统主题变化、配置变更）后恢复标签，别把用户正在看的页面丢了
        val savedTabs = savedInstanceState?.getStringArray(KEY_SAVED_TABS)
        val startUrl = intent?.dataString
        if (!savedTabs.isNullOrEmpty()) {
            savedTabs.forEach { createTab(it.ifBlank { null }) }
            // 索引可能越界（保存后标签被关掉/系统重建），兜底选第一个，别让界面停在「有标签但没选中」
            (tabs.getOrNull(savedInstanceState.getInt(KEY_SAVED_INDEX)) ?: tabs.firstOrNull())
                ?.let { selectTab(it, force = true) }
            refreshTabStrip()
            BrowserLog.i(TAG, "恢复标签 ${savedTabs.size} 个")
        } else if (intent?.action == Intent.ACTION_VIEW && !startUrl.isNullOrBlank()) {
            newTab(startUrl)
        } else {
            newTab(null)
        }
        // 第一次使用弹一次新手引导（双指轻扫 / 缩略图）
        if (!prefs.onboarded) showOnboarding()
        // 设置页「内置测试页」冷启动（进程被回收后直接点）。
        // 处理完必须把 action 清掉：否则主题切换 / 旋转重建时 onCreate 又会开一个标签。
        if (intent?.action == ACTION_TEST_PAGE) {
            intent?.action = null
            openTestPageInNewTab()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 起始页存空串，恢复时再走 loadStartPage（宽度可能已经变了）
        outState.putStringArray(
            KEY_SAVED_TABS,
            tabs.map { if (it.isStartPage) "" else it.url }.toTypedArray()
        )
        outState.putInt(KEY_SAVED_INDEX, tabs.indexOf(current))
    }

    /**
     * 边到边（沉浸）：
     *  - decorFitsSystemWindows = false：内容铺到状态栏 / 导航栏 / 横屏刘海区域，
     *    解决横屏时顶部那条黑边（旧写法让窗口缩在安全区内，露出系统底色）；
     *  - 状态栏 / 导航栏透明，工具栏自身背景画到状态栏下面；
     *  - 刘海模式 shortEdges：横屏时窗口可以铺到挖孔区，靠 insets 给工具栏留边。
     */
    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
        }
        // 深色主题下系统栏图标要用浅色，否则深底 + 深图标等于看不见
        val night = isDarkTheme()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    /** 系统栏 / 刘海 insets 交给工具栏，网页区域铺满（只让出底部导航栏，避免挡住页面底部） */
    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.root)
        val toolbar = findViewById<View>(R.id.toolbar_container)
        val baseToolbarTop = toolbar.paddingTop
        val baseContentLeft = content.paddingLeft
        val baseContentRight = content.paddingRight
        val baseContentBottom = content.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            toolbar.updatePadding(
                left = bars.left,
                // 状态栏隐藏后 bars.top 变 0，至少留 6dp，免得标签条贴着屏幕边缘
                top = baseToolbarTop + maxOf(bars.top, dp(6)),
                right = bars.right
            )
            // 横屏时导航栏在右侧，网页区也要让开，否则页面右边会被导航栏盖住
            content.updatePadding(
                left = baseContentLeft + bars.left,
                right = baseContentRight + bars.right,
                bottom = baseContentBottom + bars.bottom
            )
            // 缩略图贴着屏幕右下角，让开导航栏 / 侧边刘海
            if (::miniMap.isInitialized) {
                val lp = miniMap.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(
                    miniMap.layoutParams.width, miniMap.layoutParams.height
                )
                lp.marginEnd = dp(12) + bars.right
                lp.bottomMargin = dp(12) + bars.bottom
                miniMap.layoutParams = lp
                updateFullscreenButtonPosition()
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /**
     * 系统栏可见性，三种情况：
     * 1. 全屏按钮 / 设置里的「沉浸模式」→ 状态栏 + 导航栏全隐藏；
     * 2. 横屏且开了「横屏隐藏状态栏」（默认开）→ 只隐藏状态栏，导航栏留着（手势/返回更顺手）；
     * 3. 其它 → 全部显示。
     * 隐藏后从屏幕边缘滑动可临时唤出。
     */
    private fun applySystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val hideAll = fullscreen || prefs.immersive
        val hideStatusOnly = !hideAll && isLandscape() && prefs.hideStatusBarInLandscape
        when {
            hideAll -> {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            hideStatusOnly -> {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.show(WindowInsetsCompat.Type.navigationBars())
                controller.hide(WindowInsetsCompat.Type.statusBars())
            }
            else -> controller.show(WindowInsetsCompat.Type.systemBars())
        }
        // 系统栏状态每次窗口变化都会被调用，只在真正变化时记一行，避免刷屏
        val barState = "横屏=${isLandscape()} 全隐藏=$hideAll 只隐藏状态栏=$hideStatusOnly"
        if (barState != lastBarState) {
            lastBarState = barState
            BrowserLog.i(TAG, "系统栏 $barState")
        }
    }

    /** 应用「屏幕方向」设置：0=跟随系统，1=锁定竖屏，2=锁定横屏（调试时不用真转手机） */
    private fun applyOrientation() {
        val target = when (prefs.screenOrientation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
            BrowserLog.i(TAG, "屏幕方向=${prefs.screenOrientation}（0跟随/1竖屏/2横屏）")
        }
    }

    /** 当前是否深色主题（跟随系统的深浅色 + 设置里的「外观」覆盖，最终都反映在 uiMode 上） */
    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** 当前是否横屏（优先看配置，配置拿不到时按窗口宽高比兜底） */
    private fun isLandscape(): Boolean = when (resources.configuration.orientation) {
        Configuration.ORIENTATION_LANDSCAPE -> true
        Configuration.ORIENTATION_PORTRAIT -> false
        else -> windowBounds().let { it.width() > it.height() }
    }

    /**
     * 全屏开关：隐藏标签条 + 工具条 + 系统栏，网页铺满整屏；
     * 退出靠右上角悬浮按钮或返回键（工具栏隐藏后按钮不可见，必须留出口）。
     */
    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        BrowserLog.i(TAG, "全屏=$fullscreen")
        toolbar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        btnExitFullscreen.visibility = if (fullscreen) View.VISIBLE else View.GONE
        updateFullscreenButtonPosition()
        applySystemBars()
        ViewCompat.requestApplyInsets(window.decorView)
    }

    private fun exitFullscreen(): Boolean {
        if (!fullscreen) return false
        toggleFullscreen()
        return true
    }

    /**
     * 首页按钮（原全屏按钮的位置）：把当前标签页切回起始页。
     * 起始页是本地 html，不算一次网页导航，所以不会往历史里塞一条。
     */
    private fun goHome() {
        val tab = current
        if (tab == null) {
            newTab(null)
            return
        }
        val home = prefs.homeUrl.trim()
        BrowserLog.i(
            TAG,
            when {
                home.isNotEmpty() -> "首页按钮：回到主页 $home"
                tab.isStartPage -> "首页按钮：重载起始页"
                else -> "首页按钮：回到起始页 <- ${tab.url}"
            }
        )
        loadHome(tab)
        refreshUi()
    }

    private fun bindViews() {
        content = findViewById(R.id.content)
        miniMap = findViewById(R.id.minimap)
        miniMap.sensitivity = prefs.minimapSensitivity / 100f
        miniMap.onPanTo = { x, y -> (content as? PanLayout)?.panCenterTo(x, y) }
        (content as? PanLayout)?.onPanChanged = { updateMiniMap() }
        urlBar = findViewById(R.id.url_bar)
        urlIcon = findViewById(R.id.url_icon)
        progressBar = findViewById(R.id.progress)
        loadingView = findViewById(R.id.loading)
        btnBack = findViewById(R.id.btn_back)
        btnForward = findViewById(R.id.btn_forward)
        btnReload = findViewById(R.id.btn_reload)
        btnMenu = findViewById(R.id.btn_menu)
        btnBookmark = findViewById(R.id.btn_bookmark)
        btnHome = findViewById(R.id.btn_home)
        btnExitFullscreen = findViewById(R.id.btn_exit_fullscreen)
        // 缩略图本身会按画布比例变成长方形；它的高度一变，退出按钮就要重新贴到它上方
        miniMap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateFullscreenButtonPosition()
        }
        btnExitFullscreen.post { updateFullscreenButtonPosition() }
        bindErrorPanel()
        toolbar = findViewById(R.id.toolbar_container)
        tabStrip = findViewById(R.id.tab_strip)
        findViewById<ImageButton>(R.id.btn_new_tab).setOnClickListener { newTab(null) }
        btnBookmark.setOnClickListener { toggleBookmark() }
        btnHome.setOnClickListener { goHome() }
        // 虚拟桌面高度是按「屏幕宽 / 桌面宽」反算的，屏幕尺寸一变（旋转/分屏）要重算
        content.clipChildren = true
        content.clipToPadding = true
        // 平移画布前先问网页：手指下是不是某个 overflow 容器（横向卡片条 / 竖向滚动框）
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyCanvasLayout()
        }
        btnExitFullscreen.setOnClickListener { toggleFullscreen() }
    }

    private fun setupTabStrip() {
        tabAdapter = TabStripAdapter(
            onSelect = { index -> tabs.getOrNull(index)?.let { selectTab(it) } },
            onClose = { index -> tabs.getOrNull(index)?.let { closeTab(it) } }
        )
        tabStrip.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        tabStrip.adapter = tabAdapter
        // 标签条宽度变化（旋转、分屏）后重新均分标签宽度
        tabStrip.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val changed = tabAdapter.stripWidth != v.width
            tabAdapter.stripWidth = v.width
            // 每条标签的宽度是按条子总宽均分的：旋转/分屏后当前标签可能被挤出屏幕，重新滚回来
            if (changed && tabAdapter.currentIndex >= 0) {
                scrollTabStripTo(tabAdapter.currentIndex)
            }
        }
    }

    private fun setupToolbar() {
        btnBack.setOnClickListener { current?.webView?.let { if (it.canGoBack()) it.goBack() } }
        btnForward.setOnClickListener { current?.webView?.let { if (it.canGoForward()) it.goForward() } }
        btnReload.setOnClickListener {
            val tab = current ?: return@setOnClickListener
            if (tab.loading) {
                tab.webView.stopLoading()
                if (errorPanel.isVisible) {
                    // 重试中途点 × 取消：保留原来的失败面板，别露出原生错误页
                    tab.mainFrameError = true
                    tab.loading = false
                    refreshUi()
                }
            } else {
                tab.mainFrameError = false
                tab.webView.reload()
            }
        }
        btnMenu.setOnClickListener { showMenu() }

        urlBar.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                navigateTo(urlBar.text.toString())
                true
            } else {
                false
            }
        }
        urlBar.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) refreshUi()
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 全屏时返回键先退出全屏，而不是退网页
                if (exitFullscreen()) return
                val tab = current
                when {
                    tab == null -> finish()
                    tab.webView.canGoBack() -> tab.webView.goBack()
                    tabs.size > 1 -> closeTab(tab)
                    else -> finish()
                }
            }
        })
    }

    // ---------------------------------------------------------------- tabs

    /**
     * 目前 WebView 的 dsf 取自 Display（不读 Context 密度），所以这里不做密度覆盖；
     * 桌面宽度由 DesktopWebView 的 initialScale 控制。保留此函数便于以后换方案。
     */
    private fun buildWebContext(): Context = this

    /**
     * 新建标签。[navigate] = false 表示「只创建、不导航」：
     * Chromium 硬性规定 —— 交给 popup transport 的 WebView 不能已经导航过，
     * 否则抛 IllegalArgumentException: New WebView for popup window must not have been
     * previously navigated（百度点 hao123 之类 target=_blank 的链接就是这么闪退的）。
     */
    private fun createTab(url: String?, navigate: Boolean = true): Tab {
        val webView = DesktopWebView(webContext, prefs, incognito)
        // 画布尺寸必须在页面加载前定好：页面加载时按当时的可视尺寸算 ICB，之后再改尺寸不会重排
        webView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        val tab = Tab(webView)
        attachClients(tab)
        tabs.add(tab)
        applyCanvasLayout()
        val lp = webView.layoutParams
        BrowserLog.d(
            TAG,
            "标签视口 宽=${prefs.desktopWidth} 高=${prefs.resolutionHeight} " +
                "WebView=${lp.width}x${lp.height} 屏宽=${windowBounds().width()}"
        )
        if (!navigate) return tab
        if (url.isNullOrBlank()) {
            loadHome(tab)
        } else if (url.startsWith(TEST_BASE)) {
            // 恢复标签 / 从历史打开内置测试页：内容在 assets 里，不能真去请求这个假域名
            loadTestPage(tab)
        } else {
            whenCanvasReady(webView) {
                if (!tabs.contains(tab)) return@whenCanvasReady
                // 加载前按当前画布宽度重算 initial scale（200% 时画布比窗口大，构造时算的是窗口宽）
                webView.updateInitialScale()
                webView.loadUrl(url)
            }
        }
        return tab
    }

    private fun newTab(url: String?): Tab {
        val tab = createTab(url)
        selectTab(tab, force = true)
        return tab
    }

    /** 改桌面宽度 / 开关强制缩放后，按新密度重建全部标签（WebView 的密度不能改） */
    private fun rebuildTabs() {
        BrowserLog.i(TAG, "rebuildTabs width=${prefs.desktopWidth} forceScale=${prefs.forceScale}")
        val urls = tabs.map { if (it.isStartPage) null else it.url }
        val index = tabs.indexOf(current).coerceAtLeast(0)
        tabs.forEach {
            content.removeView(it.webView)
            it.webView.stopLoading()
            it.webView.destroy()
        }
        tabs.clear()
        current = null
        webContext = buildWebContext()
        urls.forEach { createTab(it) }
        tabs.getOrNull(index)?.let { selectTab(it, force = true) }
        refreshTabStrip()
    }

    /** 打开主页：设置里填了主页就用它，留空才用内置起始页 */
    private fun loadHome(tab: Tab) {
        val home = prefs.homeUrl.trim()
        if (home.isNotEmpty()) {
            val url = normalizeUrl(home)
            if (url.isNotBlank()) {
                tab.mainFrameError = false
                tab.isStartPage = false
                tab.title = home
                tab.url = url
                tab.loading = true
                tab.favicon = null
                if (current === tab) loadingView.visibility = View.VISIBLE
                whenCanvasReady(tab.webView) {
                    if (tabs.contains(tab)) {
                        tab.webView.updateInitialScale()
                        tab.webView.loadUrl(url)
                    }
                }
                if (current === tab) refreshTabStrip()
                return
            }
        }
        loadStartPage(tab)
    }

    private fun loadStartPage(tab: Tab) {
        val desktop = prefs.forceScale
        val html = try {
            assets.open("start.html").bufferedReader().use { it.readText() }
                // 手机排版时 viewport 必须用 device-width，否则起始页会按 1280 宽排版再缩到屏幕（字小到看不清）
                .replace("{{VIEWPORT}}", if (desktop) prefs.desktopWidth.toString() else "device-width")
                .replace(
                    "{{TAGLINE}}",
                    if (desktop) {
                        "桌面级排版 · ${prefs.desktopWidth} 逻辑宽度 · 菜单缩放不重排"
                    } else {
                        "手机宽度排版 · 双指放大不重排"
                    }
                )
                .replace(
                    "{{MODE}}",
                    if (desktop) {
                        "页面按 <b>${prefs.desktopWidth} CSS px</b> 桌面宽度渲染，整体等比缩小到屏幕"
                    } else {
                        "页面按<b>手机宽度</b>排版（电脑模式已关闭）"
                    }
                )
                .replace("{{DARK}}", if (isDarkTheme()) "dark" else "")
        } catch (e: Exception) {
            ""
        }
        tab.mainFrameError = false
        tab.isStartPage = true
        tab.title = "新标签页"
        tab.url = ""
        tab.loading = true
        // 关键：把上一个页面的图标清掉，否则点「首页」后标签条还挂着旧站点的 favicon
        tab.favicon = null
        if (current === tab) loadingView.visibility = View.VISIBLE
        whenCanvasReady(tab.webView) {
            if (tabs.contains(tab)) {
                tab.webView.loadDataWithBaseURL(START_BASE, html, "text/html", "utf-8", null)
            }
        }
        if (current === tab) refreshTabStrip()
    }

    /**
     * 内置测试页（assets/testpage.html）：横向滚动条 + 竖向滚动框 + 只有桌面宽度放得下的布局。
     * 用 loadDataWithBaseURL 从本地加载，base 用假域名 [TEST_BASE]，点击起始页里的链接就到这里。
     */
    private fun loadTestPage(tab: Tab) {
        val html = try {
            assets.open("testpage.html").bufferedReader().use { it.readText() }
                // 和起始页一样：桌面排版用设置里的宽度，手机排版用 device-width
                .replace(
                    "{{VIEWPORT}}",
                    if (prefs.forceScale) prefs.desktopWidth.toString() else "device-width"
                )
                .replace("{{DARK}}", if (isDarkTheme()) "dark" else "")
                .replace("{{MODE_CLASS}}", if (prefs.forceScale) "" else "mobile")
        } catch (e: Exception) {
            BrowserLog.e(TAG, "读取内置测试页失败", e)
            ""
        }
        tab.isStartPage = false
        tab.mainFrameError = false
        tab.title = "内置测试页 · 横向 / 竖向滚动"
        tab.url = TEST_BASE
        tab.loading = true
        if (current === tab) loadingView.visibility = View.VISIBLE
        whenCanvasReady(tab.webView) {
            if (tabs.contains(tab)) {
                tab.webView.loadDataWithBaseURL(TEST_BASE, html, "text/html", "utf-8", null)
            }
        }
        BrowserLog.i(TAG, "打开内置测试页 $TEST_BASE")
    }

    /** 设置页「内置测试页」：新标签打开，别把用户正在看的页面顶掉 */
    private fun openTestPageInNewTab() {
        val tab = createTab(url = null, navigate = false)
        loadTestPage(tab)
        selectTab(tab, force = true)
    }

    private fun selectTab(tab: Tab, force: Boolean = false) {
        if (!force && current === tab) return
        current?.let {
            content.removeView(it.webView)
            it.webView.onPause()
        }
        current = tab
        if (tab.webView.parent == null) {
            content.addView(tab.webView, 0)
        }
        tab.webView.onResume()
        (content as? PanLayout)?.resetPan()
        hideLoadError()
        refreshUi()
    }

    private fun closeTab(tab: Tab) {
        // 默认先确认（防误触 ×），设置里可以关掉
        if (!prefs.confirmCloseTab) {
            doCloseTab(tab)
            return
        }
        if (closeConfirmDialog?.isShowing == true) return
        val last = tabs.size == 1
        val name = tab.title.trim().ifBlank {
            if (tab.isStartPage) "新标签页" else tab.url.ifBlank { "空白页" }
        }.let { if (it.length > 60) it.take(60) + "…" else it }
        val message = if (last) {
            getString(R.string.db_tab_close_confirm_last, name)
        } else {
            getString(R.string.db_tab_close_confirm_msg, name)
        }
        closeConfirmDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_tab_close_confirm_title)
            .setMessage(message)
            .setPositiveButton(R.string.db_tab_close_confirm_ok) { _, _ ->
                // 弹窗期间标签可能已经被别的路径关掉
                if (tabs.contains(tab)) doCloseTab(tab)
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun doCloseTab(tab: Tab) {
        if (tabs.size == 1) {
            finish()
            return
        }
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        content.removeView(tab.webView)
        tab.webView.stopLoading()
        tab.webView.destroy()
        if (current === tab) {
            current = null
            tabs.getOrNull(index.coerceAtMost(tabs.size - 1))?.let { selectTab(it, force = true) }
        }
        refreshTabStrip()
    }

    private fun refreshTabStrip() {
        val list = tabs.toList()
        val index = tabs.indexOf(current)
        // 数量或当前项变了才滚：refreshUi 调用很频繁，每次都滚会打断用户自己滑动标签条
        val focusChanged = list.size != tabAdapter.tabs.size || index != tabAdapter.currentIndex
        tabAdapter.tabs = list
        tabAdapter.currentIndex = index
        if (focusChanged && index >= 0) scrollTabStripTo(index)
    }

    /** 把当前标签滚进可视区：新建/切换标签后不用再手动横向滑标签条去找它 */
    private fun scrollTabStripTo(index: Int) {
        tabStrip.post {
            val lm = tabStrip.layoutManager as? LinearLayoutManager ?: return@post
            val padStart = tabStrip.paddingStart
            val viewportEnd = tabStrip.width - tabStrip.paddingEnd
            val holder = tabStrip.findViewHolderForAdapterPosition(index)
            if (holder == null) {
                lm.scrollToPositionWithOffset(index, padStart)
                return@post
            }
            val left = holder.itemView.left
            val right = holder.itemView.right
            when {
                left < padStart -> lm.scrollToPositionWithOffset(index, padStart)
                right > viewportEnd ->
                    lm.scrollToPositionWithOffset(index, viewportEnd - holder.itemView.width)
            }
        }
    }

    private fun refreshUi() {
        val tab = current
        refreshTabStrip()
        if (tab == null) {
            btnBack.isEnabled = false
            btnForward.isEnabled = false
            btnBack.alpha = DISABLED_ALPHA
            btnForward.alpha = DISABLED_ALPHA
            return
        }
        // 没有历史时按钮是禁用的：必须同时压暗，否则外观和可用时一模一样，
        // 用户点了没反应会以为按钮坏了（「返回/前进点了没反应」就是这个）
        val canBack = tab.webView.canGoBack()
        val canForward = tab.webView.canGoForward()
        btnBack.isEnabled = canBack
        btnBack.alpha = if (canBack) 1f else DISABLED_ALPHA
        btnForward.isEnabled = canForward
        btnForward.alpha = if (canForward) 1f else DISABLED_ALPHA
        val shown = if (tab.isStartPage) "" else tab.url
        if (!urlBar.hasFocus() && urlBar.text.toString() != shown) {
            urlBar.setText(shown)
        }
        progressBar.visibility = if (tab.loading) View.VISIBLE else View.INVISIBLE
        progressBar.progress = tab.webView.progress
        btnReload.setImageResource(if (tab.loading) R.drawable.db_ic_close else R.drawable.db_ic_reload)

        // 收藏星标：有地址才可点，已收藏显示实心 + 主色
        val hasUrl = !tab.isStartPage && tab.url.isNotBlank()
        val marked = hasUrl && bookmarks.contains(tab.url)
        btnBookmark.isEnabled = hasUrl
        btnBookmark.alpha = if (hasUrl) 1f else DISABLED_ALPHA
        btnBookmark.setImageResource(
            if (marked) R.drawable.db_ic_star else R.drawable.db_ic_star_outline
        )
        btnBookmark.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                this,
                if (marked) R.color.db_brand_primary else R.color.db_on_surface_variant
            )
        )
    }

    // ---------------------------------------------------------------- clients

    /** 阿里 fireyejs 监控脚本：老 WebView 的桌面版淘宝加载它后会静默闪退，直接拦掉 */
    private fun isCrashingFireyeScript(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        if (host != "alicdn.com" && !host.endsWith(".alicdn.com")) return false
        val path = uri.path?.lowercase() ?: return false
        return path.contains("/fireyejs/") || path.endsWith("fireyejs.js")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attachClients(tab: Tab) {
        val webView = tab.webView

        webView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                // 兼容性拦截：淘宝桌面页会加载阿里 fireyejs 监控脚本，老版本 WebView（实测 95）
                // 加载后几秒会把整个应用进程直接带崩（无 Java 异常、也收不到 onRenderProcessGone）。
                // 它只是错误上报脚本，返回空 JS 跳过即可，页面其它功能不受影响。
                if (isCrashingFireyeScript(request.url)) {
                    BrowserLog.i(TAG, "兼容性拦截 fireyejs ${request.url}")
                    return WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        200,
                        "OK",
                        mapOf("Cache-Control" to "no-store"),
                        java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                if (!prefs.forceScale) return null
                return HtmlInjector.intercept(
                    request,
                    prefs.desktopWidth,
                    isDarkTheme(),
                    isDesktopMode(),
                    prefs.resolutionHeight,
                    prefs.ignoreSslErrors,
                    prefs.deviceModel
                )
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                // 内置测试页：假域名，本地 assets 加载
                if (url.startsWith(TEST_BASE)) {
                    if (tabs.contains(tab)) loadTestPage(tab)
                    return true
                }
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    // 电脑模式：页面自己跳/搜索结果直接给手机版地址（m.*、/mobile）时改回桌面版，
                    // 这样地址栏和内容都是桌面版；同一站点 10 秒内只改一次，防止和站点来回跳
                    if (request.isForMainFrame && prefs.forceScale && isDesktopMode()) {
                        HtmlInjector.rewriteMobileUrl(url)?.let { desk ->
                            BrowserLog.w(TAG, "手机版地址改回桌面版 $url -> $desk")
                            view.loadUrl(desk)
                            return true
                        }
                    }
                    return false
                }
                // 非 http(s)：intent://、market://、tel:、weixin:// 这类会跳外部 App，
                // 也要按站点权限放行（否则网页一开就往外蹦 App）
                val origin = SitePermissions.originOf(view.url)
                if (sitePermissions.siteState(SitePermissions.TYPE_EXTERNAL, origin) ==
                    SitePermissions.BLOCK
                ) {
                    BrowserLog.i(TAG, "外部跳转被阻止 $origin -> $url")
                    return true
                }
                askSitePermission(SitePermissions.TYPE_EXTERNAL, origin) { allowed ->
                    if (allowed) openExternal(url)
                    else BrowserLog.i(TAG, "外部跳转被拒绝 $origin -> $url")
                }
                return true
            }

            /**
             * 页面即将首次绘制：在这里就把缩放套上去（>100% 时），
             * 比在 onPageFinished 里再 zoomBy 少一次「加载完又缩一下」的可见动画。
             * 桌面模式下「放大」是切换铺满画布，不再额外叠 page scale。
             */
            override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                // 电脑模式：网页自己缩放（改 viewport 等）时拉回画布比例
                (view as? DesktopWebView)?.checkPageScale(newScale)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                if (!tabs.contains(tab)) return
                if (prefs.currentZoom() > Prefs.ZOOM_MIN && !desktopCanvasZoomActive()) {
                    (view as? DesktopWebView)?.setZoomPercent(prefs.currentZoom())
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!tabs.contains(tab)) return
                BrowserLog.d(TAG, "onPageStarted $url")
                // 电脑型号：补一次桌面指纹（注入没走到时也生效），和 UA / Client Hints 保持一致
                if (isDesktopMode() && prefs.deviceModel == Prefs.DEVICE_COMPUTER) {
                    tab.webView.applyDeviceShim()
                }
                // 换页时先清掉旧 favicon，避免新页面加载期间标签条还显示上一个站点的图标
                if (tab.favicon != null) {
                    tab.favicon = null
                    if (current === tab) refreshTabStrip()
                }
                tab.isStartPage = url?.startsWith(START_BASE) == true
                tab.url = if (tab.isStartPage) "" else url ?: ""
                tab.loading = true
                tab.mainFrameError = false
                if (current === tab) {
                    // 不在这里收起失败面板：WebView 里还是上一次的 Chromium 原生错误页，
                    // 立刻收起会闪一下原生「网页无法打开」；等 onPageFinished 确认成功后统一隐藏
                    loadingView.visibility = if (tab.isStartPage) View.VISIBLE else View.GONE
                    refreshUi()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!tabs.contains(tab)) return
                tab.loading = false
                if (tab.isStartPage) {
                    tab.title = "新标签页"
                } else {
                    tab.title = view.title?.takeIf { it.isNotBlank() } ?: tab.title
                    if (!url.isNullOrBlank()) {
                        tab.url = url
                        if (!incognito) prefs.lastUrl = url
                    }
                    // 落盘历史（书签与历史页要读它）；HistoryStore 内部只收 http(s)。
                    // 无痕窗口不写历史，也不记 lastUrl。
                    if (!incognito && SystemClock.uptimeMillis() >= suppressHistoryUntil &&
                        !tab.url.startsWith(TEST_BASE)) {
                        historyStore.record(tab.title, tab.url)
                    }
                }
                tab.webView.measurePageInfo { info ->
                    if (!tabs.contains(tab)) return@measurePageInfo
                    tab.renderedWidth = info.width
                    // 每页只留一行关键结果（起始页不记），细节要看去「诊断当前页」
                    if (!tab.isStartPage) {
                        // 带上标题：手机上常见「地址是 www、内容却是手机版」，标题/排版宽度一起看更容易判断
                        BrowserLog.i(
                            TAG,
                            "页面 排版=${info.width} 缩放=${String.format(java.util.Locale.US, "%.2f", info.visualScale)} " +
                                "标题=${tab.title.take(24)} url=${tab.webView.url}"
                        )
                    }
                    // 注入没走到（缓存 / 非 200 / POST）时排版宽度会退回 980，只记日志，不再用 JS 兜底
                    if (prefs.forceScale && !tab.isStartPage &&
                        info.width > 0 && info.width != prefs.desktopWidth
                    ) {
                        BrowserLog.w(
                            TAG,
                            "注入未生效：排版宽度 ${info.width} != ${prefs.desktopWidth} url=${tab.webView.url}"
                        )
                        if (diagnosedUrls.add(tab.webView.url ?: "")) {
                            collectDiagnostics(tab, "注入未生效")
                        }
                    }
                    if (current === tab) refreshUi()
                }
                // 新页面会回到最小缩放（整页适应屏幕），把用户设的缩放比例补回去。
                // 桌面模式下放大态（铺满画布）本身就是适应新宽度，不再额外叠 page scale。
                if (prefs.forceScale) {
                    // 电脑模式：画布就是「虚拟显示器」，100% 时整块 1920×1080 完整显示在窗口里，
                    // 页面按画布宽度等比缩放（fit-width），和电脑上看到的一致。
                    // 必须等一帧：onPageFinished 当下 Chromium 还在套初始 scale，立刻 zoomBy 会被覆盖。
                    if (prefs.currentZoom() > Prefs.ZOOM_MIN) {
                        tab.webView.postDelayed({
                            if (!tabs.contains(tab)) return@postDelayed
                            tab.webView.resetZoom()
                            // 放大后每次加载都水平居中、回顶部（没放大时自动回到左上角）
                            if (current === tab) (content as? PanLayout)?.focusTop()
                        }, 150)
                    }
                } else if (!desktopCanvasZoomActive()) {
                    tab.webView.applyZoomPercent()
                }
                if (current === tab) {
                    loadingView.visibility = View.GONE
                    // 加载完成：成功才收起失败面板；失败则保留面板（onReceivedError 已刷新内容）
                    if (!tab.mainFrameError) hideLoadError()
                    refreshUi()
                }
                if (current === tab) maybeToastPanHint(tab)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (!url.isNullOrBlank() && !url.startsWith(START_BASE)) {
                    tab.url = url
                }
                if (current === tab) refreshUi()
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (!request.isForMainFrame) return
                if (!tabs.contains(tab)) return
                tab.loading = false
                if (current === tab) loadingView.visibility = View.GONE
                BrowserLog.w(TAG, "onReceivedError ${error.errorCode} ${error.description} url=${request.url}")
                tab.mainFrameError = true
                if (current === tab) {
                    // 只弹 toast 的话用户不知道下一步该干什么，改成「原因 + 可点动作」的面板
                    showLoadError(
                        request.url.toString(),
                        error.errorCode,
                        error.description?.toString().orEmpty()
                    )
                    refreshUi()
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                if (prefs.ignoreSslErrors) {
                    // 设置里开了「忽略 HTTPS 证书错误」：直接放行（调试/自签证书场景）
                    BrowserLog.w(TAG, "忽略证书错误 ${error.primaryError} url=${error.url}")
                    handler.proceed()
                    return
                }
                val reason = sslErrorReason(error)
                BrowserLog.w(TAG, "证书校验失败 $reason ${error.url}")
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.db_ssl_dialog_title)
                    .setMessage(getString(R.string.db_ssl_dialog_message, reason, error.url))
                    .setPositiveButton(R.string.db_ssl_dialog_continue) { _, _ -> handler.proceed() }
                    .setNegativeButton(R.string.db_ssl_dialog_back) { _, _ ->
                        handler.cancel()
                        tab.mainFrameError = true
                        if (current === tab) showSslErrorPanel(error.url, reason)
                    }
                    .setOnCancelListener {
                        handler.cancel()
                        tab.mainFrameError = true
                        if (current === tab) showSslErrorPanel(error.url, reason)
                    }
                    .show()
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView,
                handler: HttpAuthHandler,
                host: String,
                realm: String
            ) {
                showHttpAuthDialog(handler, host, realm)
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                val url = tab.url
                BrowserLog.e(
                    TAG,
                    "onRenderProcessGone didCrash=${detail.didCrash()} " +
                        "priority=${detail.rendererPriorityAtExit()} url=$url"
                )
                if (!tabs.contains(tab)) return true
                closeTabAfterCrash(tab)
                if (url.isNotBlank()) newTab(url) else newTab(null)
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (current !== tab) return
                tab.loading = newProgress < 100
                progressBar.visibility = if (tab.loading) View.VISIBLE else View.INVISIBLE
                progressBar.progress = newProgress
                btnReload.setImageResource(if (tab.loading) R.drawable.db_ic_close else R.drawable.db_ic_reload)
                if (newProgress > 20) loadingView.visibility = View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!tab.isStartPage && !title.isNullOrBlank()) {
                    tab.title = title
                    if (current === tab) refreshTabStrip()
                }
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                tab.favicon = icon
                if (current === tab) refreshTabStrip()
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    val intent = params.createIntent()
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    startActivityForResult(intent, REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                // 先按「网站权限」里的设置决定放不放行（询问时弹对话框并记住选择），
                // 放行后再走 Android 运行时权限（没授权的话系统再弹一次）
                val origin = SitePermissions.originOf(request.origin?.toString())
                val resources = request.resources.toList()
                val decided = BooleanArray(resources.size) { true }

                fun finish() {
                    if (decided.all { it }) {
                        grantWithAndroidPermission(request)
                    } else {
                        BrowserLog.i(TAG, "网页权限被拒绝 $origin ${resources.joinToString(",")}")
                        runCatching { request.deny() }
                    }
                }

                fun step(i: Int) {
                    if (i >= resources.size) {
                        finish()
                        return
                    }
                    val type = when (resources[i]) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> SitePermissions.TYPE_CAMERA
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> SitePermissions.TYPE_MIC
                        else -> null
                    }
                    if (type == null || origin.isEmpty()) {
                        step(i + 1)
                    } else {
                        askSitePermission(type, origin) { ok ->
                            decided[i] = ok
                            step(i + 1)
                        }
                    }
                }
                step(0)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                // retain=false：不在 WebView 内部记，统一由 SitePermissions 记
                val site = SitePermissions.originOf(origin).ifBlank { origin }
                askSitePermission(SitePermissions.TYPE_LOCATION, site) { ok ->
                    BrowserLog.i(TAG, "定位权限 $site -> $ok")
                    if (!ok) {
                        runCatching { callback.invoke(origin, false, false) }
                    } else if (hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                        runCatching { callback.invoke(origin, true, false) }
                    } else {
                        // 站点允许了，但 App 自己还没拿到系统定位权限：先申请，结果回 onRequestPermissionsResult
                        pendingGeo = callback
                        pendingGeoOrigin = origin
                        requestPermissions(
                            arrayOf(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ),
                            REQ_LOCATION
                        )
                    }
                }
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message
            ): Boolean {
                BrowserLog.d(TAG, "onCreateWindow dialog=$isDialog gesture=$isUserGesture url=${view.url}")
                if (isDialog) return false
                // 用户自己点的链接（target=_blank）直接开新标签，和 Chrome 一致；
                // 脚本发起的弹窗要过「网站权限 → 弹窗与重定向」，否则会被广告刷屏。
                if (!isUserGesture) {
                    val origin = SitePermissions.originOf(view.url)
                    if (sitePermissions.siteState(SitePermissions.TYPE_POPUP, origin) ==
                        SitePermissions.BLOCK
                    ) {
                        BrowserLog.i(TAG, "弹窗被阻止 $origin")
                        return false
                    }
                    // 先占住消息（返回 true），弹框决定后再真正建标签
                    askSitePermission(SitePermissions.TYPE_POPUP, origin) { allowed ->
                        if (allowed) createPopupTab(resultMsg) else {
                            BrowserLog.i(TAG, "弹窗被拒绝 $origin")
                        }
                    }
                    return true
                }
                return createPopupTab(resultMsg)
            }

            /** 真正给 window.open 建标签：把「没导航过」的 WebView 交给 transport */
            private fun createPopupTab(resultMsg: android.os.Message): Boolean {
                var tab: Tab? = null
                return try {
                    // 关键：新标签不能先导航（见 createTab 注释），否则闪退
                    tab = createTab(url = null, navigate = false)
                    // 先挂进视图树，再把「没导航过」的 WebView 交给 transport。
                    // 必须等这一帧布局完成：200% 时画布比窗口大得多，若在布局前就开始导航，
                    // 页面会按旧的 WebView 尺寸算 ICB，加载出来是错的比例（表现为「打不开」）。
                    if (tab.webView.parent == null) content.addView(tab.webView, 0)
                    tab.title = "新窗口"
                    val pending = tab
                    var started = false
                    fun startNavigation() {
                        if (started || !tabs.contains(pending)) return
                        started = true
                        val transport = resultMsg.obj as WebView.WebViewTransport
                        transport.webView = pending.webView
                        resultMsg.sendToTarget()
                        selectTab(pending, force = true)
                    }
                    // 等 WebView 真正按画布尺寸布局完再交给 transport：
                    // 200% 时画布比窗口大得多，布局前导航会按错误尺寸算 ICB，页面会渲染成空白。
                    pending.webView.addOnLayoutChangeListener(
                        object : View.OnLayoutChangeListener {
                            override fun onLayoutChange(
                                v: View, l: Int, t: Int, r: Int, b: Int,
                                ol: Int, ot: Int, or: Int, ob: Int
                            ) {
                                if (v.width > 0 && v.height > 0) {
                                    v.removeOnLayoutChangeListener(this)
                                    // 不能在布局回调里直接改视图层级（selectTab 会 add/remove WebView，
                                    // FrameLayout 正在遍历 children 数组，会 NPE 闪退），post 到队列
                                    v.post { startNavigation() }
                                }
                            }
                        }
                    )
                    pending.webView.postDelayed({ startNavigation() }, 300)
                    BrowserLog.i(TAG, "onCreateWindow -> 新标签页（等布局后导航）")
                    true
                } catch (t: Throwable) {
                    BrowserLog.e(TAG, "onCreateWindow 失败", t)
                    tab?.let { runCatching { doCloseTab(it) } }
                    false
                }
            }

            override fun onJsAlert(
                view: WebView,
                url: String,
                message: String,
                result: android.webkit.JsResult
            ): Boolean {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(view.title ?: "网页提示")
                    .setMessage(message)
                    .setPositiveButton("确定") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(
                view: WebView,
                url: String,
                message: String,
                result: android.webkit.JsResult
            ): Boolean {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(view.title ?: "网页提示")
                    .setMessage(message)
                    .setPositiveButton("确定") { _, _ -> result.confirm() }
                    .setNegativeButton("取消") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsPrompt(
                view: WebView,
                url: String,
                message: String,
                defaultValue: String?,
                result: android.webkit.JsPromptResult
            ): Boolean {
                val input = EditText(this@MainActivity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    setText(defaultValue ?: "")
                    setSelection(text.length)
                }
                val container = FrameLayout(this@MainActivity).apply {
                    setPadding(dp(20), dp(8), dp(20), 0)
                    addView(
                        input,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(message)
                    .setView(container)
                    .setPositiveButton("确定") { _, _ -> result.confirm(input.text.toString()) }
                    .setNegativeButton("取消") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                content.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            override fun onHideCustomView() {
                customView?.let { content.removeView(it) }
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            // 无痕窗口的下载不写进「下载管理」，避免留下访问痕迹（文件本身照常保存）
            Downloads.enqueue(this, url, userAgent, contentDisposition, mimeType, record = !incognito)
        }
    }

    private fun closeTabAfterCrash(tab: Tab) {
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        content.removeView(tab.webView)
        tab.webView.destroy()
        if (current === tab) current = null
        if (tabs.isEmpty()) {
            // 交给后面的 newTab 重新建
            refreshTabStrip()
            return
        }
        if (current == null) {
            tabs.getOrNull(index.coerceAtMost(tabs.size - 1))?.let { selectTab(it, force = true) }
        }
        refreshTabStrip()
    }

    // ------------------------------------------------------------ 加载失败提示

    /**
     * 一次失败的加载：原因 + 建议 + 是否证书类（给「忽略证书错误后重试」）+ 换 http 有没有意义。
     * DNS 解析失败、没网、地址不可达这类换协议也没用，就不摆「改用 http 打开」误导用户。
     */
    private data class LoadErrorInfo(
        val reason: String,
        val hint: String,
        val cert: Boolean = false,
        val httpLikely: Boolean = true
    )

    private fun bindErrorPanel() {
        errorPanel = findViewById(R.id.error_panel)
        errorUrlText = findViewById(R.id.error_url)
        errorReason = findViewById(R.id.error_reason)
        errorHint = findViewById(R.id.error_hint)
        errorCodeText = findViewById(R.id.error_code)
        errorHttp = findViewById(R.id.error_http)
        errorSslRetry = findViewById(R.id.error_ssl_retry)
        findViewById<MaterialButton>(R.id.error_retry).setOnClickListener { retryFailedLoad() }
        errorHttp.setOnClickListener { retryFailedLoad(toHttp = true) }
        findViewById<MaterialButton>(R.id.error_copy).setOnClickListener {
            if (errorUrlValue.isBlank()) return@setOnClickListener
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("url", errorUrlValue))
            Toast.makeText(this, R.string.db_error_link_copied, Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialButton>(R.id.error_external).setOnClickListener {
            if (errorUrlValue.isNotBlank()) openExternal(errorUrlValue)
        }
        errorSslRetry.setOnClickListener {
            // 证书类失败：把全局开关打开再重试（只影响证书校验，TLS 握手失败仍然无解）
            prefs.ignoreSslErrors = true
            BrowserLog.i(TAG, "错误页开启忽略证书错误并重试 $errorUrlValue")
            Toast.makeText(this, R.string.db_error_ssl_enabled, Toast.LENGTH_SHORT).show()
            retryFailedLoad()
        }
        findViewById<MaterialButton>(R.id.error_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun hideLoadError() {
        errorUrlValue = ""
        if (::errorPanel.isInitialized && errorPanel.visibility != View.GONE) {
            errorPanel.visibility = View.GONE
        }
    }

    private fun retryFailedLoad(toHttp: Boolean = false) {
        val failed = errorUrlValue
        if (failed.isBlank()) return
        val target = if (toHttp && failed.startsWith("https://", true)) {
            "http://" + failed.substring("https://".length)
        } else {
            failed
        }
        val tab = current ?: newTab(target).also { return }
        tab.mainFrameError = false
        BrowserLog.i(TAG, "错误页重试 $target")
        tab.isStartPage = false
        tab.url = target
        tab.loading = true
        tab.webView.loadUrl(target)
        refreshUi()
    }

    /**
     * 把 Chromium 的 net::ERR_* 翻成「人话 + 下一步」。
     *
     * 以前失败只弹一个 toast，用户只知道「打不开」，不知道下一步能做什么。
     * 尤其 https 握手被拒（ERR_SSL_UNRECOGNIZED_NAME_ALERT）这类失败，
     * 「忽略 HTTPS 证书错误」开关**根本帮不上忙**（证书校验还没开始就断了），
     * 必须写清楚，否则用户会以为开关失效。
     */
    private fun describeLoadError(description: String, url: String): LoadErrorInfo {
        val code = description.uppercase()
        return when {
            code.contains("ERR_NAME_NOT_RESOLVED") -> LoadErrorInfo(
                "域名解析失败（DNS 找不到这个域名）",
                "这个域名在当前网络解析不出来：可能是域名换了地址，或被当前网络 / DNS 拦截了。\n" +
                    "换个网络、关掉代理或 VPN 再试；如果只有这个站打不开，也可能是站点本身已停用。",
                httpLikely = false
            )
            code.contains("ERR_INTERNET_DISCONNECTED") -> LoadErrorInfo(
                "当前没有网络连接",
                "检查 Wi-Fi / 移动数据是否可用，恢复后点「重试」。",
                httpLikely = false
            )
            code.contains("ERR_CONNECTION_TIMED_OUT") -> LoadErrorInfo(
                "连接超时（服务器一直没有响应）",
                "先换个网络再试；如果只有这个站点打不开，通常是线路被屏蔽或站点已经下线。"
            )
            code.contains("ERR_CONNECTION_REFUSED") -> LoadErrorInfo(
                "服务器拒绝连接",
                "站点端口没开放或被防火墙拦住，换网络再试。"
            )
            code.contains("ERR_CONNECTION_RESET") || code.contains("ERR_CONNECTION_CLOSED") ||
                code.contains("ERR_CONNECTION_ABORTED") || code.contains("ERR_EMPTY_RESPONSE") ->
                LoadErrorInfo(
                    "连接被中途断开（服务器没返回内容）",
                    "网络中间设备可能重置了连接，换网络 / 关代理再试；站点本身也可能在维护。"
                )
            code.contains("ERR_ADDRESS_UNREACHABLE") -> LoadErrorInfo(
                "地址不可达",
                "当前网络走不到这个地址，换网络再试。",
                httpLikely = false
            )
            code.contains("ERR_SSL_UNRECOGNIZED_NAME_ALERT") -> LoadErrorInfo(
                "服务器不认这个域名（TLS 握手直接被拒绝）",
                "这一步发生在证书校验之前，所以打开「忽略 HTTPS 证书错误」也帮不上忙。\n" +
                    "同一个站点一般用 http 还能打开，点「改用 http 打开」试试。"
            )
            code.contains("ERR_SSL_PROTOCOL_ERROR") -> LoadErrorInfo(
                "TLS 握手失败（服务器拒绝了加密连接）",
                "证书校验还没开始就断了，和「忽略证书错误」无关。\n" +
                    "可以点「改用 http 打开」，或用其它浏览器对比。"
            )
            code.contains("ERR_SSL_VERSION_OR_CIPHER_MISMATCH") -> LoadErrorInfo(
                "站点的 TLS 版本 / 加密方式太旧，系统已不支持",
                "这种老协议没有开关能打开，一般只能换设备浏览器；也可以先试「改用 http 打开」。"
            )
            code.contains("ERR_CERT") || code.contains("ERR_SSL_CLIENT_AUTH_CERT") -> LoadErrorInfo(
                "HTTPS 证书校验失败",
                "确认信任该站点再继续；需要临时放行可以点「忽略证书错误后重试」，" +
                    "或在 设置 → 隐私与安全 里打开「忽略 HTTPS 证书错误」。",
                cert = true,
                httpLikely = false
            )
            code.contains("ERR_TOO_MANY_REDIRECTS") -> LoadErrorInfo(
                "重定向次数过多",
                "站点配置有问题（常见于 http→https 来回跳），可以试「改用 http 打开」或稍后再试。"
            )
            code.contains("ERR_BLOCKED_BY") -> LoadErrorInfo(
                "请求被拦截",
                "可能被系统、网络或站点自身的安全策略拦住了。"
            )
            else -> LoadErrorInfo(
                "加载失败",
                "点「重试」重新加载；一直失败可以把链接复制到其它浏览器对比，或点「设置」检查代理 / 证书选项。"
            )
        }.let { info ->
            // http 地址上没有「改用 http」这条路，文案里也别再提，避免用户找不到按钮
            if (!url.startsWith("https://", true) && info.hint.contains("http 打开")) {
                info.copy(hint = "换一个网络、关掉代理或 VPN 再试；也可以复制链接到其它浏览器对比。")
            } else {
                info
            }
        }
    }

    private fun showLoadError(url: String, errorCode: Int, description: String) {
        if (url.isBlank()) return
        val info = describeLoadError(description, url)
        val https = url.startsWith("https://", true)
        errorUrlValue = url
        errorUrlText.text = url
        errorReason.text = info.reason
        val hint = if (info.cert && prefs.ignoreSslErrors) {
            "设置里的「忽略 HTTPS 证书错误」已经开启但仍未通过，说明不是单纯的证书校验问题。" +
                "可以点「重试」，或用「其它浏览器」对比。"
        } else {
            info.hint
        }
        if (hint.isBlank()) {
            errorHint.visibility = View.GONE
        } else {
            errorHint.text = hint
            errorHint.visibility = View.VISIBLE
        }
        errorCodeText.text = getString(R.string.db_error_code_line, errorCode, description)
        errorHttp.visibility = if (https && info.httpLikely) View.VISIBLE else View.GONE
        errorSslRetry.visibility = if (info.cert && !prefs.ignoreSslErrors) View.VISIBLE else View.GONE
        loadingView.visibility = View.GONE
        errorPanel.visibility = View.VISIBLE
    }

    /** 证书校验失败被用户取消：也走失败面板，而不是留下一张 Chromium 错误页 */
    private fun showSslErrorPanel(url: String, reason: String) {
        errorUrlValue = url
        errorUrlText.text = url
        errorReason.text = getString(R.string.db_error_cert_panel_reason, reason)
        errorHint.text = "继续访问等于接受可能被窃听或篡改的风险。信任这个站点时可以点下面的按钮放行。"
        errorHint.visibility = View.VISIBLE
        errorCodeText.text = getString(R.string.db_error_cert_panel_code, SslError.SSL_UNTRUSTED)
        errorHttp.visibility = View.GONE
        errorSslRetry.visibility = if (prefs.ignoreSslErrors) View.GONE else View.VISIBLE
        loadingView.visibility = View.GONE
        errorPanel.visibility = View.VISIBLE
    }

    /** 证书错误原因的人话版本（用于失败面板和弹窗） */
    private fun sslErrorReason(error: SslError): String = when (error.primaryError) {
        SslError.SSL_DATE_INVALID -> getString(R.string.db_ssl_reason_date)
        SslError.SSL_EXPIRED -> getString(R.string.db_ssl_reason_expired)
        SslError.SSL_IDMISMATCH -> getString(R.string.db_ssl_reason_mismatch)
        SslError.SSL_NOTYETVALID -> getString(R.string.db_ssl_reason_notyet)
        SslError.SSL_UNTRUSTED -> getString(R.string.db_ssl_reason_untrusted)
        SslError.SSL_INVALID -> getString(R.string.db_ssl_reason_invalid)
        else -> getString(R.string.db_ssl_reason_unknown)
    }

    // ------------------------------------------------------------------ 导航

    private fun navigateTo(input: String) {
        val url = normalizeUrl(input)
        if (url.isBlank()) return
        val tab = current ?: newTab(url).also { return }
        tab.isStartPage = false
        tab.mainFrameError = false
        tab.webView.loadUrl(url)
        urlBar.clearFocus()
        hideKeyboard()
    }

    private fun normalizeUrl(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) return ""
        if (text.startsWith("http://") || text.startsWith("https://") ||
            text.startsWith("file:") || text.startsWith("about:")
        ) {
            return text
        }
        return if (HOST_LIKE.matches(text)) {
            "https://$text"
        } else {
            Prefs.SEARCH_URL + URLEncoder.encode(text, "UTF-8")
        }
    }

    private fun openExternal(url: String): Boolean {
        return try {
            val intent = if (url.startsWith("intent:")) {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            startActivity(intent)
            true
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开该链接", Toast.LENGTH_SHORT).show()
            true
        }
    }

    // ------------------------------------------------------------------ 菜单

    /**
     * 菜单：锚在「⋮」按钮上的紧凑下拉（不是全屏底部弹窗，避免挡住大半个页面）。
     * 列数自适应：单列放得下且不超过可用高度 3/4 用单列；否则横屏用 2~3 列网格，
     * 让 10~14 个条目一屏看全、不用滚动；实在放不下才在弹窗内滚动。
     */
    private fun showMenu() {
        val tab = current
        val hasUrl = tab != null && !tab.isStartPage && tab.url.isNotBlank()
        val bookmarked = hasUrl && bookmarks.contains(tab!!.url)

        // 主菜单只放常用功能（8 项左右）：缩放/重置比例/桌面宽度/书签/全屏/更多工具/设置/退出。
        // 低频工具收进「更多工具」二级菜单，避免菜单又长又难找；
        // 新建标签页在标签条右侧「+」、刷新在 omnibox，菜单里不重复放；
        // 菜单项不加「…」（看起来像文字被截断）。
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (speedTestMode) {
            actions += "切换测速网站" to { showSpeedTestPicker() }
        }
        actions += "缩放与字体" to { showZoomDialog() }
        actions += "重置默认比例" to { resetDefaultZoom() }
        actions += "桌面分辨率" to { AppDialogs.showWidth(this) }
        actions += (if (fullscreen) "退出沉浸" else "全屏沉浸") to { toggleFullscreen() }
        if (hasUrl) {
            actions += (if (bookmarked) "移除书签" else "添加书签") to { toggleBookmark() }
        }
        actions += "书签与历史" to {
            startActivity(
                Intent(this, LibraryActivity::class.java).apply {
                    // 无痕窗口里不该看到普通窗口的浏览历史
                    putExtra(LibraryActivity.EXTRA_NO_HISTORY, incognito)
                }
            )
        }
        actions += "更多工具" to { showToolsMenu() }
        actions += "设置" to { startActivity(Intent(this, SettingsActivity::class.java)) }
        // 退出放一级菜单：不用再进「更多工具」里找；无痕窗口则提供「退出无痕模式」
        if (incognito) {
            actions += "退出无痕模式" to { confirmExitIncognito() }
        } else {
            actions += "退出" to { confirmExit() }
        }
        showActionPopup(actions)
    }

    /** 测速模式下拉出测速站点列表（assets/speed_test_sites.json），选中后当前标签切换到该测速网页 */
    private fun showSpeedTestPicker() {
        val sites = loadSpeedTestSites()
        if (sites.isEmpty()) {
            Toast.makeText(this, "未找到测速网站列表", Toast.LENGTH_SHORT).show()
            return
        }
        val options = sites.map { ScanOptionAdapter.Option(it.second, it.first, it.second) }
        val currentUrl = current?.url
        OptionSheets.show(this, "切换测速网站", "选择要打开的测速网页", options, currentUrl) { option ->
            BrowserLog.i(TAG, "切换测速网站 ${option.title} ${option.key}")
            navigateTo(option.key)
        }
    }

    /** 读取 assets/speed_test_sites.json 里的测速站点列表 */
    private fun loadSpeedTestSites(): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        try {
            val json = assets.open("speed_test_sites.json").bufferedReader().use { it.readText() }
            val arr = org.json.JSONObject(json).optJSONArray("sites") ?: return result
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                val url = o.optString("url").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) result.add(name to url)
            }
        } catch (e: Exception) {
            BrowserLog.w(TAG, "读取测速站点列表失败: ${e.message}")
        }
        return result
    }

    /** 「更多工具」二级菜单：低频但偶尔要用的功能 */
    private fun showToolsMenu() {
        val tab = current
        val hasUrl = tab != null && !tab.isStartPage && tab.url.isNotBlank()
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (hasUrl) {
            actions += "分享网页" to { shareUrl() }
            actions += "复制链接" to { copyUrl() }
            actions += "用系统浏览器打开" to { tab?.url?.let { if (it.isNotBlank()) openExternal(it) } }
        }
        // 诊断当前页：把页面/屏幕/设备三边的实测值写进运行日志，方便把「异常站点」发出去排查
        actions += "诊断当前页" to { diagnoseCurrentPage() }
        // 下载管理：列出本 App 发起的下载（进度 / 打开 / 删除），接管浏览器下载功能
        actions += "下载管理" to { startActivity(Intent(this, DownloadsActivity::class.java)) }
        actions += "运行日志" to { startActivity(Intent(this, LogActivity::class.java)) }
        // 无痕模式：独立窗口，标签关掉本地存储/数据库/表单/缓存，不写历史；
        // 进入时快照并清空 Cookie（退出后恢复）。退出已移到一级菜单，这里不再重复。
        if (!incognito) {
            actions += "无痕模式" to { confirmStartIncognito() }
        }
        showActionPopup(actions)
    }

    /** 重置为默认比例：回到「设置里的默认缩放」，并回到左上角 */
    private fun resetDefaultZoom() {
        val tab = current ?: return
        prefs.resetSessionZoom()
        val pct = prefs.currentZoom()
        if (prefs.forceScale) {
            applyZoomLayout(tab)
        } else {
            tab.webView.resetZoom()
            (content as? PanLayout)?.resetPan()
        }
        tab.webView.postDelayed({ if (current === tab) tab.webView.resetZoom() }, 120)
        Toast.makeText(this, "已恢复默认比例 $pct%", Toast.LENGTH_SHORT).show()
        BrowserLog.i(TAG, "重置默认比例 -> $pct%")
    }

    /** 弹出更多菜单 / 二级工具菜单（锚在「⋮」上，能单列就单列，放不下才分列/滚动） */
    private fun showActionPopup(actions: List<Pair<String, () -> Unit>>) {
        if (actions.isEmpty()) return
        val landscape = isLandscape()
        // 横屏屏幕矮：行高和上下内边距收紧（44dp/4dp → 36dp/0dp）。
        val normalRow = dp(if (landscape) 36 else 44)
        val vPad = dp(if (landscape) 0 else 4)
        val extra = vPad * 2
        val available = availableHeightBelow(btnMenu)
        val maxWidth = windowBounds().width() - dp(48)
        // 列数：**能单列显示完整就单列**（用户明确要求，两列虽然更矮但不好扫读）。
        // 单列放不下时先把行高往下压（横屏最紧 28dp，再小就不好点了），
        // 压到极限还放不下才改用两列/三列。
        val minRow = dp(if (landscape) 28 else 36)
        val oneColRow = (available - extra) / actions.size
        val columns: Int
        val rowHeight: Int
        when {
            oneColRow >= minRow -> {
                columns = 1
                rowHeight = minOf(normalRow, oneColRow)
            }
            (actions.size + 1) / 2 * normalRow + extra <= available -> {
                columns = 2
                rowHeight = normalRow
            }
            else -> {
                columns = 3
                rowHeight = normalRow
            }
        }
        val popupWidth = minOf(
            when (columns) {
                1 -> dp(232)
                2 -> dp(340)
                else -> dp(500)
            },
            maxWidth
        )

        lateinit var popup: PopupWindow
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, vPad, 0, vPad)
        }
        val rowCount = (actions.size + columns - 1) / columns
        for (r in 0 until rowCount) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until columns) {
                val idx = r * columns + c
                val cell: View = if (idx < actions.size) {
                    val (title, action) = actions[idx]
                    (layoutInflater.inflate(R.layout.db_item_menu_action, line, false) as TextView).apply {
                        text = title
                        if (columns > 1) setPadding(dp(14), 0, dp(14), 0)
                        setOnClickListener {
                            popup.dismiss()
                            action()
                        }
                    }
                } else {
                    View(this)
                }
                val lp = LinearLayout.LayoutParams(0, rowHeight, 1f)
                if (c > 0) lp.marginStart = dp(4)
                line.addView(cell, lp)
            }
            container.addView(line)
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            addView(container)
        }
        popup = PopupWindow(this).apply {
            contentView = scroll
            setBackgroundDrawable(
                ContextCompat.getDrawable(this@MainActivity, R.drawable.db_bg_menu_popup)
            )
            isOutsideTouchable = true
            isFocusable = true
            elevation = 8 * dp(1).toFloat()
            width = popupWidth
        }
        // 高度按整行算，超出部分在弹窗内滚动（不会露出半行字）
        val contentHeight = rowCount * rowHeight + extra
        popup.height = if (contentHeight <= available) {
            contentHeight
        } else {
            val rows = ((available - extra) / rowHeight).coerceAtLeast(2)
            rows * rowHeight + extra
        }
        // 右对齐到「⋮」按钮，别飘到屏幕外
        popup.showAsDropDown(btnMenu, -(popup.width - btnMenu.width), 0)
        BrowserLog.d(
            TAG,
            "菜单 ${actions.size} 项 ${columns} 列 行高=${rowHeight}px 高=${popup.height}/$contentHeight 可用=$available"
        )
    }

    /** 当前窗口实际尺寸（横竖屏切换后 decorView 的尺寸可能是旧值，这里直接问 WindowManager） */
    private fun windowBounds(): android.graphics.Rect {
        val wm = window.windowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds
        } else {
            @Suppress("DEPRECATION")
            val size = android.graphics.Point().also { wm.defaultDisplay.getRealSize(it) }
            android.graphics.Rect(0, 0, size.x, size.y)
        }
    }

    /** 锚点下方到窗口底部还有多少可用高度（给弹出菜单截断用） */
    private fun availableHeightBelow(anchor: View): Int {
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        // 底部留 12dp，让弹窗圆角完整露出来、不贴着屏幕边缘被裁
        return (windowBounds().height() - loc[1] - anchor.height - dp(12)).coerceAtLeast(dp(120))
    }

    /**
     * 缩放与字体弹窗：两条滑块，拖动即时生效。
     *
     * 缩放走 page scale（和手指捏合同一路径，只改视觉大小、不重排、字号不变），
     * 100% = 整页适应屏幕宽度；字体大小走 WebView textZoom，会真正改变网页字号。
     */
    private fun showZoomDialog() {
        val tab = current ?: return
        val landscape = isLandscape()

        // 竖屏：缩放 / 字体上下排；横屏：左右两列，一屏看全不用滚动
        val row = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val zoomSection = layoutInflater.inflate(R.layout.db_view_zoom_section, row, false)
        val fontSection = layoutInflater.inflate(R.layout.db_view_font_section, row, false)
        if (landscape) {
            row.addView(
                zoomSection,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.addView(
                fontSection,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(20)
                }
            )
        } else {
            row.addView(
                zoomSection,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            row.addView(
                layoutInflater.inflate(R.layout.db_view_divider, row, false),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(10)
                }
            )
            row.addView(
                fontSection,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            )
        }

        // 缩略图拖动灵敏度：和缩放/字体同属「看页面」的调节，放同一个弹窗里
        val radarSection = layoutInflater.inflate(R.layout.db_view_radar_section, row, false)

        val hint = TextView(this).apply {
            setText(if (prefs.forceScale) R.string.db_zoom_hint else R.string.db_zoom_hint_mobile)
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.db_on_surface_variant))
            setPadding(0, dp(8), 0, 0)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                layoutInflater.inflate(R.layout.db_view_divider, this, false),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(10)
                }
            )
            addView(
                radarSection,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            )
            addView(
                hint,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val zoomBar = root.findViewById<Slider>(R.id.zoom_bar)
        val zoomValue = root.findViewById<TextView>(R.id.zoom_value)
        val zoomActual = root.findViewById<TextView>(R.id.zoom_actual)
        val fontBar = root.findViewById<Slider>(R.id.font_bar)
        val fontValue = root.findViewById<TextView>(R.id.font_value)
        val radarBar = root.findViewById<Slider>(R.id.radar_bar)
        val radarValue = root.findViewById<TextView>(R.id.radar_value)

        zoomBar.setLabelFormatter { "${it.toInt()}%" }
        fontBar.setLabelFormatter { "${it.toInt()}%" }
        zoomBar.value = prefs.currentZoom().toFloat()
        zoomValue.text = "${prefs.currentZoom()}%"
        fontBar.value = prefs.currentFont().toFloat()
        fontValue.text = "${prefs.currentFont()}%"
        radarBar.value = prefs.minimapSensitivity.toFloat()
        radarValue.text = "${prefs.minimapSensitivity}%"
        radarBar.setLabelFormatter { "${it.toInt()}%" }

        fun showActual() {
            // 桌面模式显示和滑块一致的画布缩放级别；手机端模式显示 WebView 实际缩放
            val shown = if (prefs.forceScale) prefs.currentZoom() else tab.webView.zoomPercent()
            zoomActual.text = getString(
                if (prefs.forceScale) R.string.db_zoom_actual else R.string.db_zoom_actual_mobile,
                shown,
                tab.webView.layoutWidth()
            )
        }

        // 拖动过程中不打日志（一秒几十行会把日志刷满），松手时再记一条
        fun applyZoom(pct: Int, log: Boolean = false) {
            // 菜单里的缩放是临时的：只改本次运行，重启回到设置里的默认值
            prefs.setSessionZoom(pct)
            zoomValue.text = "$pct%"
            if (prefs.forceScale) {
                // 桌面模式：按百分比等比放大画布（100% = 顶部完整横屏页面）
                applyZoomLayout(tab)
                if (pct <= Prefs.ZOOM_MIN) {
                    // 回到 100% 时画布会缩回顶部，再清一次 WebView 内部缩放/滚动，确保真正复位
                    tab.webView.postDelayed({
                        tab.webView.resetZoom()
                        tab.webView.scrollTo(0, 0)
                    }, 100)
                }
            } else {
                tab.webView.setZoomPercent(pct)
            }
            // 缩放异步生效，等一帧再读实际值
            zoomActual.postDelayed({ showActual() }, 200)
            if (log) BrowserLog.i(TAG, "缩放=${pct}%")
        }

        fun applyFont(pct: Int, log: Boolean = false) {
            // 同上：菜单里改的字号也是临时的，设置页里改的才落盘
            applyFontPercent(pct, persist = false, log = log)
            fontValue.text = "$pct%"
        }

        showActual()

        zoomBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) applyZoom(value.toInt()) else zoomValue.text = "${value.toInt()}%"
        }
        zoomBar.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                BrowserLog.i(TAG, "缩放=${slider.value.toInt()}%")
            }
        })
        fontBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) applyFont(value.toInt()) else fontValue.text = "${value.toInt()}%"
        }
        fontBar.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                BrowserLog.i(TAG, "字体大小=${slider.value.toInt()}%")
            }
        })
        // 灵敏度是设置项（落盘），拖动即时生效：拖动缩略图立刻就能感觉到快慢
        radarBar.addOnChangeListener { _, value, fromUser ->
            val pct = value.toInt()
            radarValue.text = "$pct%"
            if (fromUser) {
                prefs.minimapSensitivity = pct
                miniMap.sensitivity = pct / 100f
            }
        }
        radarBar.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                BrowserLog.i(TAG, "缩略图灵敏度=${slider.value.toInt()}%")
            }
        })

        // 弹窗内容包一层 ScrollView：小屏 / 大字体下提示文字不会被底部按钮裁掉
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_zoom_title)
            .setView(scroll)
            // 重置后弹窗保持打开：滑块、数字立刻回到 100%，用户能接着调，
            // 不用「重置→再开一次弹窗」。（监听在 show 之后单独挂，系统按钮才会自动关闭弹窗）
            .setNeutralButton(R.string.db_reset, null)
            .setPositiveButton(R.string.db_done, null)
            .create()

        // 缩放预设：程序改滑块值不会带 fromUser，得自己再应用一次
        fun preset(id: Int, bar: Slider, pct: Int, apply: (Int) -> Unit) {
            root.findViewById<MaterialButton>(id).setOnClickListener {
                bar.value = pct.toFloat()
                apply(pct)
                BrowserLog.i(TAG, "预设=${pct}%")
            }
        }
        preset(R.id.preset_fit, zoomBar, Prefs.ZOOM_MIN, ::applyZoom)
        preset(R.id.preset_125, zoomBar, 125, ::applyZoom)
        preset(R.id.preset_150, zoomBar, 150, ::applyZoom)
        preset(R.id.preset_200, zoomBar, 200, ::applyZoom)

        // 字体预设
        preset(R.id.font_85, fontBar, 85, ::applyFont)
        preset(R.id.font_100, fontBar, 100, ::applyFont)
        preset(R.id.font_125, fontBar, 125, ::applyFont)
        preset(R.id.font_150, fontBar, 150, ::applyFont)

        dialog.show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener {
                // 恢复成「设置里的默认缩放 / 默认字号」，不是硬编码 100
                val z = prefs.zoomPercent
                val f = prefs.fontPercent
                zoomBar.value = z.toFloat()
                fontBar.value = f.toFloat()
                applyZoom(z, log = true)
                applyFont(f, log = true)
                // 灵敏度也回到默认（写回设置，不只是滑块归位）
                val r = Prefs.DEFAULT_MINIMAP_SENSITIVITY
                radarBar.value = r.toFloat()
                radarValue.text = "$r%"
                prefs.minimapSensitivity = r
                miniMap.sensitivity = r / 100f
            }
        // 横屏屏幕矮但很宽：对话框撑到 95% 宽，两列才不至于把预设按钮挤成省略号
        if (landscape) {
            dialog.window?.setLayout(
                (windowBounds().width() * 0.95f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun toggleBookmark() {
        val tab = current ?: return
        if (tab.url.isBlank()) {
            Toast.makeText(this, "当前页面没有可收藏的地址", Toast.LENGTH_SHORT).show()
            return
        }
        if (bookmarks.contains(tab.url)) {
            bookmarks.remove(tab.url)
            Toast.makeText(this, "已移除书签", Toast.LENGTH_SHORT).show()
        } else {
            bookmarks.add(tab.title, tab.url)
            Toast.makeText(this, "已添加书签", Toast.LENGTH_SHORT).show()
        }
        refreshUi()
    }

    /** 桌面模式下「画布缩放」是否生效（100% 以上才按比例放大画布） */
    private fun desktopCanvasZoomActive(): Boolean =
        prefs.forceScale && prefs.currentZoom() > Prefs.ZOOM_MIN

    /**
     * 画布尺寸：宽度决定页面视觉比例（放大 = 画布变宽、页面等比放大），
     * **高度最多等于可视区高度**，不随放大继续拉高。
     *
     * 高度封顶的原因：WebView 的排版视口高度 = 画布物理高 / 页面缩放比，
     * 把画布一起拉高会让 100vh 类页面被撑成好几屏、内容刚好塞满超大 WebView，
     * 单指上下滑不动（只能双指拖画布），竖屏满屏 / 竖屏分辨率放大后都会遇到。
     * 高度固定后垂直滚动交还给网页自己（单指上下滑），画布只负责左右平移。
     *
     *  - 强制缩放关闭（手机端模式）：宽高 MATCH_PARENT 铺满；
     *  - 自适应（竖屏满屏，resolutionHeight=0）：100% 铺满可视区；>100% 只按比例加宽；
     *  - 固定分辨率：100% 把分辨率矩形完整放进内容区（contain）；
     *    >100% 先按原曲线把宽度放大（横屏 200% 铺满高度），再继续放大只加宽，高度封顶。
     */
    private fun canvasDims(): Pair<Int, Int>? {
        if (content.width <= 0 || content.height <= 0) return null
        val innerW = content.width - content.paddingLeft - content.paddingRight
        val innerH = content.height - content.paddingTop - content.paddingBottom
        if (innerW <= 0 || innerH <= 0) return null
        if (!prefs.forceScale || prefs.desktopWidth <= 0) {
            return ViewGroup.LayoutParams.MATCH_PARENT to ViewGroup.LayoutParams.MATCH_PARENT
        }
        val pct = prefs.currentZoom().coerceAtLeast(100)
        // 自适应（竖屏满屏）：100% 铺满内容区；放大只加宽，高度保持可视区高度
        if (prefs.resolutionHeight <= 0) {
            if (pct <= 100) return ViewGroup.LayoutParams.MATCH_PARENT to
                ViewGroup.LayoutParams.MATCH_PARENT
            val w = Math.ceil(innerW * (pct / 100.0)).toInt().coerceAtLeast(1)
            return w to innerH
        }
        // 100%：把分辨率矩形完整放进内容区（contain）。
        // 横屏分辨率（1280×800）宽贴边、下方留白；竖屏分辨率（720×1280）高贴边、左右居中。
        val contain = minOf(
            innerW.toDouble() / prefs.desktopWidth,
            innerH.toDouble() / prefs.resolutionHeight
        )
        val baseW = Math.ceil(prefs.desktopWidth * contain).toInt().coerceAtLeast(1)
        val baseH = Math.ceil(prefs.resolutionHeight * contain).toInt().coerceAtLeast(1)
        if (pct <= 100) return baseW to baseH

        // 横屏分辨率 baseH < innerH：100%~200% 逐步长到铺满高度，200% 刚好铺满；
        // 竖屏分辨率 baseH >= innerH：100% 已经铺满高度，直接按百分比继续放大。
        val fillScale = innerH.toDouble() / baseH
        // 竖屏分辨率 baseH≈innerH（可能因取整略大/略小），要按百分比直接放大；
        // 只有明显没铺满（横屏分辨率）才走 100%~200% 长到铺满的曲线。
        val needsFill = fillScale > 1.05
        val factor = when {
            pct <= 200 && needsFill ->
                1.0 + (fillScale - 1.0) * (pct - 100) / 100.0
            pct <= 200 -> pct / 100.0
            needsFill -> fillScale * (1.0 + (pct - 200) / 100.0)
            else -> pct / 100.0
        }
        val rawH = Math.ceil(baseH * factor).toInt().coerceAtLeast(1)
        val rawW = Math.ceil(rawH.toDouble() * prefs.desktopWidth / prefs.resolutionHeight)
            .toInt().coerceAtLeast(1)
        return rawW to rawH.coerceAtMost(innerH)
    }

    /** 把画布尺寸套到所有标签的 WebView 上；返回是否真的改了尺寸 */
    private fun applyCanvasLayout(): Boolean {
        val dims = canvasDims() ?: return false
        val w = dims.first
        val h = dims.second
        val innerW = content.width - content.paddingLeft - content.paddingRight
        val innerH = content.height - content.paddingTop - content.paddingBottom
        var changed = false
        tabs.forEach { tab ->
            val lp = tab.webView.layoutParams as? FrameLayout.LayoutParams
                ?: FrameLayout.LayoutParams(w, h)
            val g = if (w <= innerW) {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            } else {
                Gravity.TOP or Gravity.START
            }
            if (lp.width != w || lp.height != h || lp.gravity != g) {
                lp.width = w
                lp.height = h
                lp.gravity = g
                tab.webView.layoutParams = lp
                changed = true
            }
        }
        BrowserLog.d(
            TAG,
            "画布缩放=${prefs.currentZoom()}% 可用=${innerW}x${innerH} " +
                "WebView=${w}x${h} 比例=${prefs.desktopWidth}x${prefs.resolutionHeight}"
        )
        updateMiniMap()
        return changed
    }

    /**
     * 页面加载完如果画布比可视区宽（横屏分辨率放大后右侧被裁），提示用户左右滑动查看。
     * 只在「确实显示不全」时提示，整页放得下就不打扰。
     */
    /** 新手引导（首次启动自动弹一次；设置页里可以重新查看） */
    fun showOnboarding() {
        Onboarding.show(this) { prefs.onboarded = true }
    }

    /** 右下角缩略图：只有画布超出可视区（放大后）才显示，并同步视口框 */
    private fun updateMiniMap() {
        val pan = content as? PanLayout ?: return
        if (!::miniMap.isInitialized) return
        val show = pan.canPan() && pan.canvasWidth() > 0 && pan.canvasHeight() > 0
        miniMap.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            miniMap.update(
                pan.canvasWidth(), pan.canvasHeight(),
                content.width, content.height,
                content.scrollX, content.scrollY
            )
        }
        updateFullscreenButtonPosition()
    }

    /**
     * 全屏退出按钮固定在屏幕右下角：缩略图可见时贴在缩略图正上方，
     * 缩略图隐藏时回到右下角（让开导航栏）。
     */
    private fun updateFullscreenButtonPosition() {
        if (!::btnExitFullscreen.isInitialized || !::miniMap.isInitialized) return
        val lp = btnExitFullscreen.layoutParams as? FrameLayout.LayoutParams ?: return
        val mmLp = miniMap.layoutParams as? FrameLayout.LayoutParams
        val endMargin: Int
        val bottomMargin: Int
        if (miniMap.visibility == View.VISIBLE && mmLp != null) {
            val mmHeight = if (miniMap.height > 0) miniMap.height else mmLp.height.coerceAtLeast(0)
            endMargin = mmLp.marginEnd
            bottomMargin = mmLp.bottomMargin + mmHeight + dp(8)
        } else {
            endMargin = content.paddingRight + dp(12)
            bottomMargin = content.paddingBottom + dp(12)
        }
        if (lp.marginEnd != endMargin || lp.bottomMargin != bottomMargin) {
            lp.marginEnd = endMargin
            lp.bottomMargin = bottomMargin
            btnExitFullscreen.layoutParams = lp
        }
    }

    private fun maybeToastPanHint(tab: Tab) {
        if (!prefs.forceScale || tab.isStartPage) return
        // 只提示一次（进程内）：每次加载都弹太吵
        if (panHintShown) return
        val innerW = content.width - content.paddingLeft - content.paddingRight
        if (innerW <= 0) return
        // 等这一帧布局结束再量，避免拿到缩放前的旧宽度
        content.post {
            if (current !== tab) return@post
            if (tab.webView.width > innerW + dp(2) && !panHintShown) {
                panHintShown = true
                BrowserLog.i(TAG, "提示左右滑动（仅一次） 画布=${tab.webView.width} 可视=$innerW")
                Toast.makeText(this, R.string.db_pan_hint_cropped, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 缩放弹窗/重置后应用画布尺寸；桌面模式走画布等比缩放，
     * 手机端模式仍走 WebView 原生 page scale（不重排）。
     */
    private fun applyZoomLayout(tab: Tab) {
        val changed = applyCanvasLayout()
        if (changed) {
            // 画布变大/变小后，页面要重新按新画布宽度等比缩放（否则 200% 时页面只占左半边）
            if (prefs.forceScale) tabs.forEach { t ->
                t.webView.postDelayed({ if (tabs.contains(t)) t.webView.resetZoom() }, 80)
            }
            // 双指缩放会在 WebView 内部留下 scrollX/scrollY 偏移；画布尺寸变了以后
            // 这段内部偏移会占掉平移范围，表现为「左边/上下滑不到边」。
            // 画布切换后统一回到网页左上角，让 PanLayout 的 [0, 画布-视口] 范围完整可用。
            tabs.forEach { it.webView.scrollTo(0, 0) }
            // 新画布尺寸要等这一帧布局完才生效：等 WebView 尺寸变化后再决定居中 / 回左上角。
            // 否则这里读到的还是旧宽度，100%→200% 时 canPan() 还是 false，居中会失效；
            // 另外设置页可能在后台改默认缩放，布局会推迟到回到前台，用 layout listener 兜住。
            val pan = content as? PanLayout
            if (pan != null) {
                val centerOnLayout = object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        v: View, l: Int, t: Int, r: Int, b: Int,
                        ol: Int, ot: Int, or: Int, ob: Int
                    ) {
                        if (!tabs.contains(tab) || v.width <= 0 || v.height <= 0) return
                        v.removeOnLayoutChangeListener(this)
                        v.post {
                            if (!tabs.contains(tab)) return@post
                            tab.webView.scrollTo(0, 0)
                            pan.focusTop()
                        }
                    }
                }
                tab.webView.addOnLayoutChangeListener(centerOnLayout)
                // 兜底：极端情况下 layout 回调没来（尺寸没变等）
                tab.webView.postDelayed({
                    if (!tabs.contains(tab)) return@postDelayed
                    pan.focusTop()
                }, 100)
            }
            // 拖动滑块时每一帧都会走到这里，只进 logcat，不落盘（否则一次拖动刷几百行）
            BrowserLog.d(TAG, "画布缩放 ${prefs.currentZoom()}%")
        }
    }

    /**
     * 等画布尺寸真正套到 WebView 上之后再加载页面。
     *
     * 必须等尺寸稳定才 loadUrl/loadData：页面首次加载时按当时 WebView 尺寸算 ICB，
     * 之后再改尺寸 Chromium 不会重排，虚拟桌面就会变成错的 1280×2647 之类。
     */
    private fun whenCanvasReady(webView: View, action: () -> Unit) {
        fun ready(): Boolean {
            if (content.width <= 0 || content.height <= 0) return false
            val dims = canvasDims() ?: return false
            val w = dims.first
            val h = dims.second
            val lp = webView.layoutParams ?: return false
            if (webView.width <= 0 || webView.height <= 0) return false
            return if (w == ViewGroup.LayoutParams.MATCH_PARENT) {
                webView.width > 0 && webView.height > 0
            } else {
                lp.width == w && lp.height == h && webView.width == w && webView.height == h
            }
        }
        if (ready()) {
            action()
            return
        }
        if (content.width <= 0 || content.height <= 0) {
            val contentWaiter = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, l: Int, t: Int, r: Int, b: Int,
                    ol: Int, ot: Int, or: Int, ob: Int
                ) {
                    if (content.width > 0 && content.height > 0) {
                        content.removeOnLayoutChangeListener(this)
                        // 不能在布局回调里直接改 LayoutParams（会被这次布局吞掉），post 到消息队列
                        content.post { applyCanvasLayout() }
                    }
                }
            }
            content.addOnLayoutChangeListener(contentWaiter)
        }
        webView.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int,
                ol: Int, ot: Int, or: Int, ob: Int
            ) {
                if (ready()) {
                    v.removeOnLayoutChangeListener(this)
                    action()
                }
            }
        })
    }

    // ------------------------------------------------------------------ 站点诊断

    /** 上次记录的系统栏状态，用来去重 */
    private var lastBarState = ""

    /** 「页面比屏幕宽，左右滑动查看」是否已经提示过（进程内只提示一次） */
    private var panHintShown = false

    /** 已经收集过诊断的地址，避免同一页反复写日志 */
    private val diagnosedUrls = mutableSetOf<String>()

    private fun diagnoseCurrentPage() {
        val tab = current ?: return
        if (tab.isStartPage) {
            Toast.makeText(this, "起始页不需要诊断", Toast.LENGTH_SHORT).show()
            return
        }
        collectDiagnostics(tab, "手动诊断")
        Toast.makeText(this, R.string.db_diagnose_done, Toast.LENGTH_SHORT).show()
    }

    private fun collectDiagnostics(tab: Tab, reason: String) {
        tab.webView.collectDiagnostics { json ->
            runCatching { logDiagnostics(tab, reason, json) }
        }
    }

    /**
     * 把诊断结果写进运行日志（BrowserLog 会落盘，日志页可「复制」发给开发者）。
     * 记录：页面实测尺寸、横向溢出、屏幕/窗口/设备三边的伪装值、缩放与排版宽度是否一致。
     */
    private fun logDiagnostics(tab: Tab, reason: String, json: String) {
        val o = runCatching { org.json.JSONObject(json) }.getOrNull()
        fun v(key: String): String = o?.opt(key)?.toString() ?: "-"
        val overflow = (o?.optInt("sw", 0) ?: 0) - (o?.optInt("cw", 0) ?: 0)
        val res = Prefs.normalize(prefs.desktopWidth, prefs.resolutionHeight)
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        listOf(
            "===== 站点诊断 $time（$reason）=====",
            "url: ${tab.url}",
            "title: ${tab.title}",
            "设置: 电脑模式=${prefs.forceScale} 分辨率=${res.label} UA=${prefs.uaPresetLabel()} " +
                "字号=${prefs.currentFont()}% 缩放=${prefs.currentZoom()}%",
            "外壳: 版本=${com.networktool.app.BuildConfig.VERSION_NAME}(${com.networktool.app.BuildConfig.VERSION_CODE}) " +
                "WebView=${android.webkit.WebView.getCurrentWebViewPackage()?.versionName ?: "-"} " +
                "密度=${resources.displayMetrics.density}",
            "页面: client=${v("cw")}×${v("ch")} scroll=${v("sw")}×${v("sh")} 横向溢出=$overflow " +
                "ready=${v("ready")} meta=${v("meta")}",
            "页面滚动: scrollX=${v("sx")} scrollY=${v("sy")}",
            "窗口: inner=${v("vw")}×${v("vh")} outer=${v("ow")}×${v("oh")} dpr=${v("dpr")}",
            "屏幕: screen=${v("scw")}×${v("sch")} avail=${v("aw")}×${v("ah")}",
            "设备: platform=${v("plat")} maxTouchPoints=${v("touch")} " +
                "ontouchstart=${v("touchProp")} uaData=${v("uad")}",
            "可视: visualViewport=${v("vwv")}×${v("vwh")} scale=${v("scale")}",
            "画布: WebView=${tab.webView.width}×${tab.webView.height} " +
                "内容区=${content.width}×${content.height} 平移=${content.scrollX},${content.scrollY}",
            "排版: 期望=${prefs.desktopWidth} 实测=${tab.renderedWidth} " +
                "visualViewport=${v("scale")}",
            "UA: ${v("ua")}",
            "===== 诊断结束 ====="
        ).forEach { BrowserLog.i(TAG, it) }
    }

    /** 渲染相关设置指纹：值变了说明别的窗口动过设置 */
    private fun currentSettingsFingerprint(): String = listOf(
        prefs.forceScale,
        prefs.desktopWidth,
        prefs.resolutionHeight,
        prefs.uaPreset,
        prefs.uaCustom,
        prefs.loadImages,
        prefs.fontPercent
    ).joinToString("|")

    // ------------------------------------------------------------------ 无痕模式

    private fun confirmStartIncognito() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_incognito_enter_title)
            .setMessage(R.string.db_incognito_enter_message)
            .setPositiveButton(R.string.db_incognito_enter) { _, _ -> startIncognito() }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    /**
     * 开一个独立 task 的无痕窗口。
     *
     * WebView 全进程只有一份 Cookie 存储，所以要让无痕窗口「从没登录过」开始，必须先清空 Cookie。
     * 为了不把普通窗口登出，清空前把普通窗口各标签的 Cookie 暂存下来（退出无痕时恢复）。
     */
    private fun startIncognito() {
        // 已经有无痕窗口在跑（从普通窗口又点了一次）时不能重新快照：
        // 此刻 Cookie 已经被清空 / 换成了无痕会话的，重新快照会把普通窗口的登录态彻底覆盖掉
        if (cookieSnapshot.isEmpty()) {
            cookieSnapshot = snapshotCookies()
            BrowserLog.i(TAG, "进入无痕模式：暂存 ${cookieSnapshot.size} 个标签的 Cookie，随后清空")
            clearCookies { openIncognitoWindow() }
            return
        }
        BrowserLog.i(TAG, "进入无痕模式：已有会话快照，复用并不再清空 Cookie")
        openIncognitoWindow()
    }

    private fun openIncognitoWindow() {
        runCatching {
            startActivity(
                Intent(this, IncognitoActivity::class.java).apply {
                    putExtra(EXTRA_INCOGNITO, true)
                    // 独立 task：普通窗口的标签不会被顶掉
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    /**
     * 记下普通窗口的 Cookie（退出无痕时按 name=value 恢复）。
     *
     * 除了当前开着的标签，历史里最近访问过的站点也一起快照：
     * Cookie 存储是全进程共享的，进入无痕必须清空，如果只快照「开着的标签」，
     * 其它站点的登录态就被永久清掉了（用户视角就是「进一次无痕，一堆网站要重新登录」）。
     */
    private fun snapshotCookies(): List<Pair<String, String>> {
        val cm = CookieManager.getInstance()
        val urls = LinkedHashSet<String>()
        tabs.forEach { if (!it.isStartPage && it.url.startsWith("http")) urls.add(it.url) }
        runCatching { historyStore.all().take(HISTORY_SNAPSHOT_LIMIT) }
            .getOrNull().orEmpty()
            .forEach { if (it.url.startsWith("http")) urls.add(it.url) }
        runCatching { bookmarks.all() }
            .getOrNull().orEmpty()
            .forEach { if (it.url.startsWith("http")) urls.add(it.url) }
        return urls.mapNotNull { url ->
            cm.getCookie(url)?.takeIf { it.isNotBlank() }?.let { url to it }
        }
    }

    /**
     * 恢复进入无痕前暂存的 Cookie。
     * WebView 不回传 Path / HttpOnly / Secure 等属性，只能按 name=value + path=/ 还原，
     * 对普通站点的登录态足够（拿不到的属性本来也无法从 API 里读出来）。
     */
    private fun restoreCookies() {
        if (cookieSnapshot.isEmpty()) return
        val cm = CookieManager.getInstance()
        var restored = 0
        cookieSnapshot.forEach { (url, raw) ->
            // 同一个站点可能有同名 Cookie（不同 path），getCookie 会把它们都拼出来；
            // 全部按 path=/ 写回就变成两条同名 Cookie，服务器会收到重复的 Cookie 头。
            val seen = HashSet<String>()
            raw.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
                val name = pair.substringBefore('=')
                if (!seen.add(name)) return@forEach
                cm.setCookie(url, "$pair; path=/")
                restored++
            }
        }
        cm.flush()
        BrowserLog.i(TAG, "恢复普通窗口 Cookie：$restored 条")
        cookieSnapshot = emptyList()
    }

    /** 清空 Cookie（异步），完成后再执行 [onDone] */
    private fun clearCookies(onDone: (() -> Unit)? = null) {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            runCatching { cm.flush() }
            if (onDone != null) runOnUiThread { onDone() }
        }
    }

    /** 退出浏览器：只关闭浏览器页面回到打开它的页面，数据不清。
     *  不能用 finishAffinity()：浏览器和主界面在同一个任务里，会把整个 App 一起退出。 */
    private fun confirmExit() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_exit_title)
            .setMessage(R.string.db_exit_message)
            .setPositiveButton(R.string.db_exit_ok) { _, _ ->
                BrowserLog.i(TAG, "退出浏览器")
                finish()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun confirmExitIncognito() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_incognito_exit_title)
            .setMessage(R.string.db_incognito_exit_message)
            .setPositiveButton(R.string.db_incognito_exit) { _, _ -> finish() }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }


    /** 从「书签与历史」页打开链接（那里没有 WebView，统一回调到这里） */
    fun openUrlInCurrentTab(url: String) {
        val tab = current
        if (tab == null) {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            return
        }
        if (url.startsWith(TEST_BASE)) {
            loadTestPage(tab)
            return
        }
        tab.isStartPage = false
        tab.webView.loadUrl(url)
        BrowserLog.i(TAG, "从书签/历史打开 $url")
    }

    private fun shareUrl() {
        val url = current?.url ?: return
        if (url.isBlank()) return
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                },
                "分享链接"
            )
        )
    }

    private fun copyUrl() {
        val url = current?.url ?: return
        if (url.isBlank()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------ 设置页回调

    /** 设置页改了桌面宽度 / 强制缩放：WebView 密度改不了，只能按新密度重建标签 */
    fun rebuildTabsForSettings() {
        rebuildTabs()
        settingsFingerprint = currentSettingsFingerprint()
    }

    /** 设置页改了「网页深色模式」：所有标签重新套一次（WebView 自带算法深色，立即重绘） */
    fun applyWebDark() {
        lastWebDark = prefs.webDarkMode
        tabs.forEach { it.webView.applyDarkMode() }
    }

    /** 设置页改了桌面版 UA / 加载图片：设置重应用后重新加载当前页 */
    fun reloadForSettings() {
        tabs.forEach {
            it.webView.applyDesktopSettings()
            it.webView.applyDarkMode()
            if (!it.isStartPage) it.webView.reload()
        }
        settingsFingerprint = currentSettingsFingerprint()
    }

    /**
     * 网页整体字体大小。
     * [persist] = true（设置页）会写盘，重启后仍生效；false（更多菜单）只改本次运行。
     */
    fun applyFontPercent(pct: Int, persist: Boolean = true, log: Boolean = true) {
        if (persist) {
            prefs.fontPercent = pct
            prefs.resetSessionFont()
        } else {
            prefs.setSessionFont(pct)
        }
        tabs.forEach { it.webView.setFontPercent(pct) }
        settingsFingerprint = currentSettingsFingerprint()
        if (log) BrowserLog.i(TAG, "字体大小=${pct}%${if (persist) "" else "（临时）"}")
    }

    /** 设置页改了默认缩放：落盘 + 立即套用到当前画布（菜单里的缩放仍是临时的） */
    fun applyDefaultZoom(pct: Int) {
        prefs.zoomPercent = pct
        prefs.setSessionZoom(pct)
        current?.let { applyZoomLayout(it) } ?: applyCanvasLayout()
        BrowserLog.i(TAG, "默认缩放=${pct}%")
    }

    /** 设置页改了沉浸模式 / 横屏隐藏状态栏：立刻重新压系统栏 */
    fun refreshSystemBars() = applySystemBars()

    /** 设置页改了屏幕方向 */
    fun applyOrientationFromSettings() = applyOrientation()

    /**
     * 清除浏览数据（设置页 → 清除浏览数据）。
     * 历史记录只能逐个 WebView 清，所以走这里而不是直接在页面里清。
     */
    fun clearBrowsingData(
        history: Boolean,
        cookies: Boolean,
        cache: Boolean,
        siteSettings: Boolean,
        permissions: Boolean = false
    ) {
        // 站点权限（相机/麦克风/位置/弹窗）是我们自己落盘的，WebView 那边清不到
        if (permissions) sitePermissions.clearAll()
        // 「浏览记录」有两份：每个标签页的返回历史，和「书签与历史」里那份落盘记录
        if (history) {
            historyStore.clear()
            // 清完记录后紧接着会 reload（清缓存），onPageFinished 不能把当前页又写回历史
            suppressHistoryUntil = SystemClock.uptimeMillis() + 10000
        }
        tabs.forEach { tab ->
            if (history) tab.webView.clearHistory()
            if (cache) tab.webView.clearCache(true)
        }
        if (cookies) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            android.webkit.WebStorage.getInstance().deleteAllData()
            // 用户主动「清除 Cookie」时不能再把进入无痕前的快照恢复回去，否则清了等于没清
            cookieSnapshot = emptyList()
        }
        if (siteSettings) {
            android.webkit.WebStorage.getInstance().deleteAllData()
            android.webkit.WebView.clearClientCertPreferences(null)
            tabs.forEach {
                it.webView.clearFormData()
                it.webView.clearSslPreferences()
            }
        }
        if (cache) tabs.forEach { if (!it.isStartPage) it.webView.reload() }
        BrowserLog.i(
            TAG,
            "清除浏览数据 记录=$history Cookie=$cookies 缓存=$cache 站点=$siteSettings 权限=$permissions"
        )
    }

    /** 桌面模式：强制缩放 + 桌面 UA。两者都成立才伪装触摸/Client Hints，手机排版不动 */
    private fun isDesktopMode(): Boolean = prefs.forceScale && prefs.isDesktopUa()

    // ------------------------------------------------------------------ 网站权限

    /**
     * 网页要相机/麦克风：网站权限放行后，还要确认 Android 运行时权限。
     * 已授权就直接 grant，否则弹系统权限框（结果在 onRequestPermissionsResult 里接着处理）。
     */
    private fun grantWithAndroidPermission(request: PermissionRequest) {
        val needed = mutableListOf<String>()
        request.resources.forEach { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    if (!hasPermission(Manifest.permission.CAMERA)) {
                        needed.add(Manifest.permission.CAMERA)
                    }
                PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                        needed.add(Manifest.permission.RECORD_AUDIO)
                    }
            }
        }
        if (needed.isEmpty()) {
            request.grant(request.resources)
        } else {
            pendingPermission = request
            requestPermissions(needed.distinct().toTypedArray(), REQ_PERMISSION)
        }
    }

    /**
     * 按「网站权限」的设置决定是否放行：允许→直接给，阻止→直接拒，询问→弹框并记住选择。
     * 和 Chrome 一样，选过的站点不会再问（可在设置 → 网站权限 里改）。
     */
    private fun askSitePermission(type: Int, origin: String, onResult: (Boolean) -> Unit) {
        val label = SitePermissions.label(type)
        val verb = SitePermissions.verb(type)
        when (sitePermissions.siteState(type, origin)) {
            SitePermissions.ALLOW -> onResult(true)

            SitePermissions.BLOCK -> {
                Toast.makeText(
                    this,
                    getString(R.string.db_site_perm_blocked, SitePermissions.siteLabel(origin), verb),
                    Toast.LENGTH_SHORT
                ).show()
                onResult(false)
            }

            else -> MaterialAlertDialogBuilder(this)
                .setTitle(
                    getString(
                        R.string.db_site_perm_prompt_title,
                        SitePermissions.siteLabel(origin),
                        verb
                    )
                )
                .setMessage(R.string.db_site_perm_prompt_message)
                .setPositiveButton(R.string.db_site_perm_allow) { _, _ ->
                    // 无痕窗口不记站点权限：否则这次授权会泄漏到普通窗口
                    if (incognito) {
                        BrowserLog.i(TAG, "网页权限 $origin $label=允许（无痕，不记住）")
                    } else {
                        sitePermissions.setSiteState(type, origin, SitePermissions.ALLOW)
                        BrowserLog.i(TAG, "网页权限 $origin $label=允许（已记住）")
                    }
                    onResult(true)
                }
                .setNegativeButton(R.string.db_site_perm_block) { _, _ ->
                    if (incognito) {
                        BrowserLog.i(TAG, "网页权限 $origin $label=阻止（无痕，不记住）")
                    } else {
                        sitePermissions.setSiteState(type, origin, SitePermissions.BLOCK)
                        BrowserLog.i(TAG, "网页权限 $origin $label=阻止（已记住）")
                    }
                    onResult(false)
                }
                .setOnCancelListener { onResult(false) }
                .show()
        }
    }

    // ------------------------------------------------------------------ 其它

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    private fun showHttpAuthDialog(handler: HttpAuthHandler, host: String, realm: String) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val user = EditText(this).apply { hint = "用户名" }
        val pass = EditText(this).apply {
            hint = "密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(user)
        container.addView(pass)
        MaterialAlertDialogBuilder(this)
            .setTitle(host)
            .setMessage(realm.ifBlank { "需要登录" })
            .setView(container)
            .setPositiveButton("登录") { _, _ -> handler.proceed(user.text.toString(), pass.text.toString()) }
            .setNegativeButton("取消") { _, _ -> handler.cancel() }
            .setOnCancelListener { handler.cancel() }
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            )
            fileCallback = null
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            val callback = pendingGeo ?: return
            val origin = pendingGeoOrigin ?: ""
            pendingGeo = null
            pendingGeoOrigin = null
            val granted = grantResults.isNotEmpty() && grantResults.any {
                it == PackageManager.PERMISSION_GRANTED
            }
            BrowserLog.i(TAG, "系统定位权限 -> $granted")
            runCatching { callback.invoke(origin, granted, false) }
            return
        }
        if (requestCode != REQ_PERMISSION) return
        val request = pendingPermission ?: return
        pendingPermission = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            request.grant(request.resources)
        } else {
            request.deny()
        }
    }

    override fun onPause() {
        super.onPause()
        tabs.forEach { it.webView.onPause() }
        CookieManagerFlush()
    }

    override fun onResume() {
        super.onResume()
        // 无痕窗口关掉后 instance 会被置空，回到普通窗口时重新注册
        instance = this
        // 另一个窗口改了渲染相关设置（宽度/UA/排版/图片/字号）时，本窗口的 WebView 还是旧的，
        // 这里按设置指纹重建一次标签，避免「设置只在刚改的那个窗口生效」
        if (prefs.webDarkMode != lastWebDark) {
            // 轻量同步：只重套深色注入，不重建 WebView
            applyWebDark()
        }
        val fp = currentSettingsFingerprint()
        if (fp != settingsFingerprint) {
            settingsFingerprint = fp
            if (tabs.isNotEmpty()) {
                BrowserLog.i(TAG, "设置已变化，重建本窗口标签")
                rebuildTabs()
            }
        }
        current?.webView?.onResume()
        applySystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // activity 声明了 configChanges，旋转不会重建，这里自己重新压系统栏
        BrowserLog.i(TAG, "配置变化 横屏=${isLandscape()}")
        applySystemBars()
        ViewCompat.requestApplyInsets(window.decorView)
        // 旋转后屏幕宽度变了，「整页适应」的比例也跟着变：重新量一次排版宽度再套缩放，
        // 否则手机端模式会沿用竖屏算出的比例，页面被放得过大或过小
        current?.webView?.postDelayed({
            if (desktopCanvasZoomActive()) {
                applyCanvasLayout()
            } else {
                current?.webView?.measurePageInfo { current?.webView?.applyZoomPercent() }
            }
        }, 400)
        // 设置对话框是按旧尺寸算的，旋转后重算，否则会被裁掉一半
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 系统在弹窗/输入法后会恢复系统栏，这里重新压下去
        if (hasFocus && ::prefs.isInitialized) applySystemBars()
    }

    override fun onDestroy() {
        // 只有真正关闭窗口（不是切主题/旋转重建）时才清无痕数据
        if (incognito && isFinishing) {
            // 无痕窗口没写过 DOM 存储 / 数据库 / 表单（构造时已关），这里只需要清 Cookie、缓存、
            // 表单残留和缓存的 HTTP 认证，再把进入前暂存的普通窗口 Cookie 恢复，普通窗口不会被登出。
            // 注意：这里**不能**调用 WebStorage.deleteAllData()——它是全进程共享的，
            // 会把普通窗口的 localStorage 一起删掉（无痕窗口根本没写过）。
            clearCookies { restoreCookies() }
            runCatching {
                tabs.forEach {
                    it.webView.clearCache(true)
                    it.webView.clearHistory()
                    it.webView.clearFormData()
                }
                android.webkit.WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword()
            }
            BrowserLog.i(TAG, "退出无痕模式：已清除 Cookie / 缓存 / 表单 / HTTP 认证")
            Toast.makeText(this, R.string.db_incognito_off, Toast.LENGTH_SHORT).show()
        }
        if (instance === this) instance = null
        runCatching { fileCallback?.onReceiveValue(null) }
        fileCallback = null
        runCatching { pendingPermission?.deny() }
        pendingPermission = null
        pendingGeo?.let { runCatching { it.invoke(pendingGeoOrigin ?: "", false, false) } }
        pendingGeo = null
        pendingGeoOrigin = null
        runCatching { customViewCallback?.onCustomViewHidden() }
        customViewCallback = null
        customView = null
        tabs.forEach { runCatching { it.webView.destroy() } }
        tabs.clear()
        super.onDestroy()
    }

    private fun CookieManagerFlush() {
        try {
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val action = intent.action
        // 同样把 action 清掉，避免之后重建时重复打开
        if (action == ACTION_TEST_PAGE) intent.action = null
        setIntent(intent)
        if (action == Intent.ACTION_VIEW) {
            speedTestMode = intent.getBooleanExtra(EXTRA_SPEED_TEST, false)
        }
        val url = intent.dataString
        when {
            // 设置页「内置测试页」：CLEAR_TOP + SINGLE_TOP 回到这里
            action == ACTION_TEST_PAGE -> openTestPageInNewTab()
            action == Intent.ACTION_VIEW && !url.isNullOrBlank() -> newTab(url)
        }
    }

    companion object {
        private const val TAG = "DesktopBrowser"

        /** 进入无痕时顺带快照的历史站点条数（再多的站点它也未必登录过） */
        private const val HISTORY_SNAPSHOT_LIMIT = 50

        /** 禁用态图标透明度：让「不可点」看得见，避免用户以为按钮坏了 */
        private const val DISABLED_ALPHA = 0.35f

        /**
         * 进入无痕前普通窗口各标签的 Cookie（进程内共享：无痕窗口是同一个进程的另一个 Activity）。
         * 退出无痕时用来恢复，避免「进一次无痕，普通窗口全掉登录」。
         */
        private var cookieSnapshot: List<Pair<String, String>> = emptyList()

        /** 主界面实例已被回收时，设置页仍可能清了 Cookie：通知这里丢掉快照，别在退出无痕时写回去 */
        fun dropCookieSnapshot() {
            cookieSnapshot = emptyList()
        }

        /** 当前前台浏览器实例（设置页 / 清除数据页要回调它，WebView 都握在它手里） */
        var instance: MainActivity? = null
            private set
        private const val KEY_SAVED_TABS = "saved_tabs"
        private const val KEY_SAVED_INDEX = "saved_tab_index"
        private const val START_BASE = "https://start.desktopbrowser/"

        /** 内置测试页的假地址（真内容在 assets/testpage.html） */
        private const val TEST_BASE = "https://test.desktopbrowser/"

        /** 设置页「内置测试页」用的 action */
        const val ACTION_TEST_PAGE = "com.networktool.app.browser.OPEN_TEST_PAGE"

        /** 无痕窗口标记：MainActivity 收到这个 extra 就走无痕逻辑 */
        const val EXTRA_INCOGNITO = "incognito"

        /** 测速模式标记：从「网络测速」入口进入时带上，菜单显示「切换测速网站」 */
        const val EXTRA_SPEED_TEST = "speed_test_mode"
        private const val REQ_FILE = 1001
        private const val REQ_PERMISSION = 1002
        private const val REQ_LOCATION = 1003
        private val HOST_LIKE = Regex("^[\\w-]+(\\.[\\w-]+)+(/.*)?$")
    }
}
