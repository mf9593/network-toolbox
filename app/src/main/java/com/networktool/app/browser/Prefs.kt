package com.networktool.app.browser

import android.content.Context
import androidx.core.content.edit

/**
 * 轻量设置存储：全部放 SharedPreferences，不引入 Room/DataStore。
 */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("desktop_browser", Context.MODE_PRIVATE)

    /** 桌面逻辑宽度（CSS px），默认 1280，和桌面显示器一致 */
    var desktopWidth: Int
        get() = sp.getInt(KEY_WIDTH, DEFAULT_WIDTH)
        set(value) = sp.edit().putInt(KEY_WIDTH, value).apply()

    /**
     * 虚拟桌面窗口的高度（CSS px）。0 表示不限制（按屏幕比例自适应）。
     * 设了它以后，WebView 的物理高度会被反算成「让页面正好按 width×height 排版」，
     * 这样竖屏手机上看横屏分辨率就是「上半部分 + 下面留白」，而不是被拉高。
     */
    var resolutionHeight: Int
        get() = sp.getInt(KEY_RESOLUTION_HEIGHT, DEFAULT_HEIGHT)
        set(value) = sp.edit().putInt(KEY_RESOLUTION_HEIGHT, value.coerceAtLeast(0)).apply()

    /** 强制缩放：忽略网页 viewport，按桌面宽度渲染后再缩到屏幕宽度 */
    var forceScale: Boolean
        get() = sp.getBoolean(KEY_FORCE_SCALE, true)
        set(value) = sp.edit().putBoolean(KEY_FORCE_SCALE, value).apply()

    /**
     * 浏览器标识（UA）预设，见 [UA_PRESETS]。
     * 老版本只有一个「桌面版 UA」开关（KEY_DESKTOP_UA），读不到新键时按老开关迁移。
     */
    var uaPreset: Int
        get() = if (sp.contains(KEY_UA_PRESET)) {
            sp.getInt(KEY_UA_PRESET, UA_DESKTOP_CHROME)
        } else {
            if (sp.getBoolean(KEY_DESKTOP_UA, true)) UA_DESKTOP_CHROME else UA_ANDROID
        }
        set(value) = sp.edit().putInt(KEY_UA_PRESET, value).apply()

    /** 自定义 UA 字符串（uaPreset == [UA_CUSTOM] 时生效） */
    var uaCustom: String
        get() = sp.getString(KEY_UA_CUSTOM, "") ?: ""
        set(value) = sp.edit().putString(KEY_UA_CUSTOM, value).apply()

    /** 当前要用的 UA；null 表示保持系统默认（手机版） */
    fun userAgent(): String? = when (uaPreset) {
        UA_DESKTOP_CHROME -> DESKTOP_UA
        UA_DESKTOP_SAFARI -> DESKTOP_SAFARI_UA
        UA_DESKTOP_EDGE -> DESKTOP_EDGE_UA
        UA_IPHONE -> IPHONE_UA
        UA_TABLET -> TABLET_UA
        UA_CUSTOM -> uaCustom.takeIf { it.isNotBlank() } ?: DESKTOP_UA
        else -> null
    }

    /** 设置页「浏览器标识」右侧显示的当前值 */
    fun uaPresetLabel(): String {
        if (uaPreset == UA_CUSTOM) {
            val ua = uaCustom.trim()
            return when {
                ua.isEmpty() -> "自定义（未设置）"
                // 设置页只有一行位置，太长就截断（完整 UA 在弹窗里看）
                ua.length > 42 -> "自定义：" + ua.take(42) + "…"
                else -> "自定义：$ua"
            }
        }
        return UA_PRESETS.firstOrNull { it.first == uaPreset }?.second ?: "Android 手机（默认）"
    }

    /** 当前 UA 是否像电脑（自定义 UA 按有没有 Mobile/Android 判断） */
    fun isDesktopUa(): Boolean = when (uaPreset) {
        UA_DESKTOP_CHROME, UA_DESKTOP_SAFARI, UA_DESKTOP_EDGE -> true
        UA_CUSTOM -> {
            val ua = userAgent() ?: ""
            !ua.contains("Mobile", true) && !ua.contains("Android", true)
        }
        else -> false
    }

    /**
     * 设备型号模拟：0=电脑，1=手机，2=平板。
     * 影响浏览器标识（UA）和 Client Hints（sec-ch-ua-mobile / platform / model 等），
     * 让网站以为你用的是对应设备。
     */
    var deviceModel: Int
        get() = sp.getInt(KEY_DEVICE_MODEL, DEVICE_COMPUTER)
        set(value) = sp.edit().putInt(KEY_DEVICE_MODEL, value).apply()

    /**
     * 忽略 HTTPS 证书错误：证书无效时也直接继续访问。
     * 默认关（正常走「继续/返回」确认框）；开着等于放弃中间人防护，只建议调试用。
     */
    var ignoreSslErrors: Boolean
        get() = sp.getBoolean(KEY_IGNORE_SSL, false)
        set(value) = sp.edit().putBoolean(KEY_IGNORE_SSL, value).apply()

    /** 加载图片（省流量时可关） */
    var loadImages: Boolean
        get() = sp.getBoolean(KEY_LOAD_IMAGES, true)
        set(value) = sp.edit().putBoolean(KEY_LOAD_IMAGES, value).apply()

    /** 关闭标签时弹确认（防误触 ×），默认开 */
    var confirmCloseTab: Boolean
        get() = sp.getBoolean(KEY_CONFIRM_CLOSE, true)
        set(value) = sp.edit().putBoolean(KEY_CONFIRM_CLOSE, value).apply()

    /** 沉浸模式：隐藏状态栏 / 导航栏，网页铺满整屏（横屏看视频、看长页面更爽） */
    var immersive: Boolean
        get() = sp.getBoolean(KEY_IMMERSIVE, false)
        set(value) = sp.edit().putBoolean(KEY_IMMERSIVE, value).apply()

    /** 横屏时隐藏状态栏：多出一行显示面积（导航栏保留，方便手势/返回） */
    var hideStatusBarInLandscape: Boolean
        get() = sp.getBoolean(KEY_HIDE_STATUSBAR_LANDSCAPE, true)
        set(value) = sp.edit().putBoolean(KEY_HIDE_STATUSBAR_LANDSCAPE, value).apply()

    /**
     * 网页深色模式：深色主题下，给「自己没做深色样式」的网页强制反色。
     * 关掉则完全按网页自己的配色显示（很多网页没有深色样式，会白得刺眼）。
     */
    var webDarkMode: Boolean
        get() = sp.getBoolean(KEY_WEB_DARK, true)
        set(value) = sp.edit().putBoolean(KEY_WEB_DARK, value).apply()

    /** 新手引导是否已经弹过（只弹一次） */
    var onboarded: Boolean
        get() = sp.getBoolean(KEY_ONBOARDED, false)
        set(value) = sp.edit().putBoolean(KEY_ONBOARDED, value).apply()

    /** 外观主题：0=跟随系统，1=浅色，2=深色 */
    var themeMode: Int
        get() = sp.getInt(KEY_THEME_MODE, 0)
        set(value) = sp.edit().putInt(KEY_THEME_MODE, value).apply()

    /**
     * 屏幕方向：0=跟随系统，1=锁定竖屏，2=锁定横屏。
     * 调试/看桌面版页面时不用真把手机转过来。
     */
    var screenOrientation: Int
        get() = sp.getInt(KEY_SCREEN_ORIENTATION, 0)
        set(value) = sp.edit().putInt(KEY_SCREEN_ORIENTATION, value).apply()

    /** 正在下载 / 已下载完成的更新：下载 ID（-1 表示没有），跨页面重建也能接着提示安装 */
    var pendingUpdateId: Long
        get() = sp.getLong(KEY_PENDING_UPDATE_ID, -1L)
        set(value) = sp.edit { putLong(KEY_PENDING_UPDATE_ID, value) }

    var pendingUpdateVersion: String
        get() = sp.getString(KEY_PENDING_UPDATE_VERSION, "") ?: ""
        set(value) = sp.edit { putString(KEY_PENDING_UPDATE_VERSION, value) }

    var pendingUpdateFile: String
        get() = sp.getString(KEY_PENDING_UPDATE_FILE, "") ?: ""
        set(value) = sp.edit { putString(KEY_PENDING_UPDATE_FILE, value) }

    /** 主页，留空使用内置起始页 */
    var homeUrl: String
        get() = sp.getString(KEY_HOME, "") ?: ""
        set(value) = sp.edit().putString(KEY_HOME, value).apply()

    var lastUrl: String
        get() = sp.getString(KEY_LAST_URL, "") ?: ""
        set(value) = sp.edit().putString(KEY_LAST_URL, value).apply()

    /**
     * 网页缩放百分比：相对「整页适应屏幕宽度」的倍率，100 = 刚好铺满屏幕宽度。
     * 只改视觉缩放（page scale），不重排、不改字号——和手指捏合同一个效果。
     */
    var zoomPercent: Int
        get() = sp.getInt(KEY_ZOOM_PERCENT, DEFAULT_ZOOM).coerceIn(ZOOM_MIN, ZOOM_MAX)
        set(value) = sp.edit().putInt(KEY_ZOOM_PERCENT, value.coerceIn(ZOOM_MIN, ZOOM_MAX)).apply()

    /** 右下角缩略图拖动灵敏度（10~100%）；默认 30%，避免轻扫就飞很远 */
    var minimapSensitivity: Int
        get() = sp.getInt(KEY_MINIMAP_SENSITIVITY, DEFAULT_MINIMAP_SENSITIVITY)
            .coerceIn(MINIMAP_SENSITIVITY_MIN, MINIMAP_SENSITIVITY_MAX)
        set(value) = sp.edit()
            .putInt(KEY_MINIMAP_SENSITIVITY, value.coerceIn(MINIMAP_SENSITIVITY_MIN, MINIMAP_SENSITIVITY_MAX))
            .apply()

    /**
     * 重置所有设置：只清空本设置文件（书签、浏览记录、下载记录、站点权限各自独立存储，不受影响），
     * 并把本次运行的临时缩放 / 字号一并清掉。用于「安装新版本后想回到出厂默认」的场景。
     */
    @android.annotation.SuppressLint("ApplySharedPref")
    fun resetAll() {
        // commit 而不是 apply：调用方紧接着会重启界面，必须保证已经写盘
        sp.edit().clear().commit()
        resetSessionZoom()
        resetSessionFont()
    }

    /** 网页整体字体大小百分比（WebView textZoom），100 = 网页原本的字号；这是设置里的默认值 */
    var fontPercent: Int
        get() = sp.getInt(KEY_FONT_PERCENT, 100).coerceIn(FONT_MIN, FONT_MAX)
        set(value) = sp.edit().putInt(KEY_FONT_PERCENT, value.coerceIn(FONT_MIN, FONT_MAX)).apply()

    // ---------------- 本次运行的临时缩放 / 字号 ----------------
    // 更多菜单里的「缩放与字体」是临时预览：不落盘，进程重启后回到设置里的默认值。
    // 设置页里改的才是持久值（zoomPercent / fontPercent）。

    /** 当前会话缩放：菜单改过就用菜单的值，否则用设置里的默认值 */
    fun currentZoom(): Int = sessionZoom.takeIf { it > 0 } ?: zoomPercent

    fun setSessionZoom(pct: Int) {
        sessionZoom = pct.coerceIn(ZOOM_MIN, ZOOM_MAX)
    }

    /** 回到设置里的默认缩放 */
    fun resetSessionZoom() {
        sessionZoom = 0
    }

    /** 当前会话字号：菜单改过就用菜单的值，否则用设置里的默认值 */
    fun currentFont(): Int = sessionFont.takeIf { it > 0 } ?: fontPercent

    fun setSessionFont(pct: Int) {
        sessionFont = pct.coerceIn(FONT_MIN, FONT_MAX)
    }

    fun resetSessionFont() {
        sessionFont = 0
    }

    companion object {
        /** 默认虚拟桌面：2560×1080（带鱼屏），新装 / 清除数据后默认选中 */
        const val DEFAULT_WIDTH = 2560

        /**
         * 自适应（竖屏满屏）用的排版宽度。
         *
         * 竖屏时画布只有屏幕宽（约 400 CSS px），排版宽度越大、字号缩得越小：
         * 2560 排版的 16px 正文缩到屏上只有 2.6 CSS px，等于看不清；
         * 1280 排版在默认 200% 缩放时的实际观感和横屏 2560 排版 200% 接近。
         */
        const val AUTO_WIDTH = 1280

        /** 默认虚拟桌面高度：2560×1080（带鱼屏） */
        const val DEFAULT_HEIGHT = 1080

        /** 缩放范围：低于 100 会小于「整页适应屏幕」，Chromium 会夹回去，所以从 100 起 */
        const val ZOOM_MIN = 100
        const val ZOOM_MAX = 400

        /** 新装 / 清除数据后的默认缩放 */
        const val DEFAULT_ZOOM = 200

        /** 缩略图拖动灵敏度范围与默认值（百分比）；默认 30% 比最初手感慢一半以上 */
        const val MINIMAP_SENSITIVITY_MIN = 10
        const val MINIMAP_SENSITIVITY_MAX = 100
        const val DEFAULT_MINIMAP_SENSITIVITY = 30

        /** 字体大小范围（%） */
        const val FONT_MIN = 50
        const val FONT_MAX = 200
        val WIDTH_PRESETS = listOf(
            1024 to "紧凑 1024",
            1280 to "标准 1280",
            1440 to "宽屏 1440",
            1920 to "超宽 1920"
        )

        /**
         * 桌面分辨率（虚拟桌面窗口的宽×高，CSS px）。
         *
         * 注意：这里的「横屏/竖屏」是**网页排版用的虚拟窗口比例**，跟手机物理方向无关——
         * 竖屏手机上选 1920×1080 时，页面按 1920×1080 的桌面窗口排版，再等比缩到屏幕宽度，
         * 只占屏幕上半部分、下面留白（放大能看全），不会拉伸、也不会强行把 App 转横屏。
         */
        /**
         * 桌面分辨率预设。[name] 非空时用自定义名称（带鱼屏 / 超宽）。
         * [height] = 0 表示「自适应（竖屏满屏）」：不限制高度，画布铺满整屏。
         */
        data class Resolution(val width: Int, val height: Int, val name: String = "") {
            val auto: Boolean get() = height <= 0
            val landscape: Boolean get() = !auto && width >= height
            val label: String get() = when {
                auto -> "自适应（竖屏满屏）"
                name.isNotEmpty() -> name
                else -> "${width}×${height}（${if (landscape) "横屏" else "竖屏"}）"
            }
        }

        val RESOLUTIONS = listOf(
            Resolution(1600, 900),
            Resolution(1920, 1080),
            Resolution(2560, 1080, "2560×1080（带鱼屏）"),
            Resolution(3840, 1080, "3840×1080（超宽1080P）"),
            // 自适应：高度不限（画布铺满竖屏），宽度固定用 AUTO_WIDTH。
            // 不能用 2560：竖屏屏幕只有 400 多 CSS px 宽，2560 的排版等比缩下来
            // 字号只剩 1/6，默认 200% 也只有横屏的一半大小，看着「网页很小」。
            // 1280 是标准桌面宽度（媒体查询仍然命中电脑版），200% 时的观感与横屏 200% 接近。
            Resolution(AUTO_WIDTH, 0)
        )

        fun currentResolution(width: Int, height: Int): Resolution? =
            if (height <= 0) {
                RESOLUTIONS.firstOrNull { it.auto }
            } else {
                RESOLUTIONS.firstOrNull { it.width == width && it.height == height }
                    ?: RESOLUTIONS.firstOrNull { it.width == width }
            }

        /** 把 width/height 吸附到预设（老版本只存宽度，会留下 1920×800 这种不存在的组合） */
        fun normalize(width: Int, height: Int): Resolution {
            // 已下线的预设（1024×768 / 1280×720）：小分辨率在手机上没有实际用处，
            // 统一迁到标准 1920×1080，免得设置页显示一个列表里已经不存在的组合
            if ((width == 1024 && height == 768) || (width == 1280 && height == 720)) {
                return Resolution(1920, 1080)
            }
            if (height <= 0) {
                // 自适应模式：高度 0 = 铺满竖屏，宽度统一归到 AUTO_WIDTH
                return Resolution(AUTO_WIDTH, 0)
            }
            return RESOLUTIONS.firstOrNull { it.width == width && it.height == height }
                ?: RESOLUTIONS.firstOrNull { it.width == width }
                ?: RESOLUTIONS.firstOrNull { it.width == DEFAULT_WIDTH }
                ?: RESOLUTIONS[0]
        }

        /** 设置页那一行的显示文案 */
        fun resolutionSummary(width: Int, height: Int): String =
            currentResolution(width, height)?.label ?: "$width px"

        /** 桌面 Chrome（Windows）UA */
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** 桌面 Safari（macOS）UA：部分站点（Apple、部分政府/银行站）只认 Safari */
        const val DESKTOP_SAFARI_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/17.4 Safari/605.1.15"

        /** 桌面 Edge（Windows）UA */
        const val DESKTOP_EDGE_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"

        /** iPhone UA */
        const val IPHONE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1"

        // UA 预设 id
        const val UA_DESKTOP_CHROME = 0
        const val UA_DESKTOP_SAFARI = 1
        const val UA_DESKTOP_EDGE = 2
        const val UA_ANDROID = 3
        const val UA_IPHONE = 4
        const val UA_TABLET = 6

        /** 设备型号模拟 */
        const val DEVICE_COMPUTER = 0
        const val DEVICE_PHONE = 1
        const val DEVICE_TABLET = 2

        /** 平板 UA：Android 平板不带 Mobile 标记 */
        const val TABLET_UA =
            "Mozilla/5.0 (Linux; Android 13; SM-T870) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** 型号模拟对应的 UA 预设 */
        fun uaPresetForDevice(model: Int): Int = when (model) {
            DEVICE_PHONE -> UA_ANDROID
            DEVICE_TABLET -> UA_TABLET
            else -> UA_DESKTOP_CHROME
        }
        const val UA_CUSTOM = 5

        /** 设置页下拉用的 UA 预设（id 与显示名） */
        val UA_PRESETS = listOf(
            UA_DESKTOP_CHROME to "桌面 Chrome（Windows）",
            UA_DESKTOP_SAFARI to "桌面 Safari（macOS）",
            UA_DESKTOP_EDGE to "桌面 Edge（Windows）",
            UA_ANDROID to "Android 手机（默认）",
            UA_IPHONE to "iPhone（Safari）",
            UA_TABLET to "Android 平板",
            UA_CUSTOM to "自定义…"
        )

        const val SEARCH_URL = "https://cn.bing.com/search?q="

        private const val KEY_WIDTH = "desktop_width"
        private const val KEY_RESOLUTION_HEIGHT = "resolution_height"
        private const val KEY_FORCE_SCALE = "force_scale"
        private const val KEY_DESKTOP_UA = "desktop_ua"
        private const val KEY_UA_PRESET = "ua_preset"
        private const val KEY_UA_CUSTOM = "ua_custom"
        private const val KEY_PENDING_UPDATE_ID = "pending_update_id"
        private const val KEY_PENDING_UPDATE_VERSION = "pending_update_version"
        private const val KEY_PENDING_UPDATE_FILE = "pending_update_file"
        private const val KEY_LOAD_IMAGES = "load_images"
        private const val KEY_CONFIRM_CLOSE = "confirm_close_tab"
        private const val KEY_IMMERSIVE = "immersive"
        private const val KEY_HIDE_STATUSBAR_LANDSCAPE = "hide_statusbar_landscape"
        private const val KEY_SCREEN_ORIENTATION = "screen_orientation"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_WEB_DARK = "web_dark_mode"
        private const val KEY_IGNORE_SSL = "ignore_ssl_errors"
        private const val KEY_DEVICE_MODEL = "device_model"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_HOME = "home_url"
        private const val KEY_LAST_URL = "last_url"
        /** 本次运行的临时缩放（0 = 用设置里的默认值）；不落盘 */
        @Volatile
        private var sessionZoom = 0

        /** 本次运行的临时字号（0 = 用设置里的默认值）；不落盘 */
        @Volatile
        private var sessionFont = 0

        private const val KEY_ZOOM_PERCENT = "zoom_percent"
        private const val KEY_FONT_PERCENT = "font_percent"
        private const val KEY_MINIMAP_SENSITIVITY = "minimap_sensitivity"
    }
}
