package com.networktool.app.browser

import com.networktool.app.R
import com.networktool.app.adapter.ScanOptionAdapter
import com.networktool.app.util.OptionSheets

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

/**
 * 设置页（独立页面，不再是挤在对话框里的长列表）。
 *
 * 结构照 Chrome Android 的设置页：分组标题 + 每项一行（开关 / 单选 / 二级入口），
 * 横屏竖屏都只有一列，滚动自然，不会再出现「对话框只露两行」的问题。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var container: LinearLayout
    private lateinit var inflater: LayoutInflater

    /** 自定义字号弹窗关闭后刷新「网页字体大小」这一行的说明 */
    private var fontRowRefresh: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.db_activity_settings)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        container = findViewById(R.id.settings_container)
        inflater = LayoutInflater.from(this)
        build()
    }

    private fun build() {
        container.removeAllViews()

        section(R.string.db_section_render)
        switchItem(
            R.string.db_setting_force_scale,
            R.string.db_setting_force_scale_sum,
            prefs.forceScale
        ) { checked ->
            prefs.forceScale = checked
            // 桌面排版 / 手机排版 的「整页适应」基准宽度完全不同（1280 vs 屏幕宽度）。
            // 回到电脑模式时用出厂默认 200%：重置成 100% 在竖屏 1280 排版 / 横屏窗口下
            // 整页只有一点点大，看起来像「小窗口太小」；手机模式缩放不使用，记 100% 即可
            prefs.zoomPercent = if (checked) Prefs.DEFAULT_ZOOM else Prefs.ZOOM_MIN
            prefs.resetSessionZoom()
            // 设备型号、浏览器标识、排版方式必须成对，否则一定错位：
            //  桌面 UA + 手机排版 → 站点返回电脑版 HTML，却按 386px 排 → 网格被压成一列、长文本截断；
            //  手机 UA + 桌面排版 → 站点返回手机版 HTML，按 1280 排 → 内容被拉成一坨。
            // 型号下拉会同时改三项；手动切「电脑模式」开关也要同步另外两项，
            // 否则会出现「手机版排版 + 设备型号：电脑（Windows）」，或者平板 UA 切回电脑模式后
            // 仍用平板 UA 排桌面宽度的问题。
            if (checked) {
                prefs.deviceModel = Prefs.DEVICE_COMPUTER
                if (prefs.uaPreset != Prefs.UA_CUSTOM) {
                    prefs.uaPreset = Prefs.UA_DESKTOP_CHROME
                    toast(R.string.db_ua_switch_to_desktop)
                }
            } else {
                prefs.deviceModel = Prefs.DEVICE_PHONE
                if (prefs.uaPreset == Prefs.UA_DESKTOP_CHROME ||
                    prefs.uaPreset == Prefs.UA_DESKTOP_SAFARI ||
                    prefs.uaPreset == Prefs.UA_DESKTOP_EDGE
                ) {
                    prefs.uaPreset = Prefs.UA_ANDROID
                    toast(R.string.db_ua_switch_to_mobile)
                }
            }
            BrowserLog.i(
                TAG,
                "电脑模式=$checked 浏览器标识=${prefs.uaPresetLabel()}，缩放=${prefs.zoomPercent}%"
            )
            // WebView 的密度改不了，只能重建标签
            MainActivity.instance?.rebuildTabsForSettings()
            build()
        }
        dropdownItem(
            R.string.db_setting_device_model,
            { modelName(prefs.deviceModel) },
            { getString(R.string.db_setting_device_model_sum) },
            listOf(
                Prefs.DEVICE_COMPUTER to getString(R.string.db_model_computer),
                Prefs.DEVICE_PHONE to getString(R.string.db_model_phone),
                Prefs.DEVICE_TABLET to getString(R.string.db_model_tablet)
            ),
            { prefs.deviceModel }
        ) { value ->
            prefs.deviceModel = value
            // 型号、浏览器标识、排版方式必须成对：站点先看 UA，再看 Client Hints；
            // 选手机/平板时同时关掉「电脑模式」，页面按手机宽度排版
            prefs.uaPreset = Prefs.uaPresetForDevice(value)
            prefs.forceScale = value == Prefs.DEVICE_COMPUTER
            prefs.zoomPercent = if (prefs.forceScale) Prefs.DEFAULT_ZOOM else Prefs.ZOOM_MIN
            prefs.resetSessionZoom()
            BrowserLog.i(
                TAG,
                "设备型号模拟=${modelName(value)} UA=${prefs.uaPresetLabel()} 电脑模式=${prefs.forceScale}"
            )
            MainActivity.instance?.rebuildTabsForSettings()
            build()
        }
        linkItem(
            R.string.db_setting_ua,
            prefs.uaPresetLabel()
        ) { showUaDialog() }
        switchItem(
            R.string.db_setting_load_images,
            R.string.db_setting_load_images_sum,
            prefs.loadImages
        ) { checked ->
            prefs.loadImages = checked
            BrowserLog.i(TAG, "加载图片=$checked")
            MainActivity.instance?.reloadForSettings()
        }
        linkItem(
            R.string.db_setting_desktop_width,
            getString(
                if (prefs.forceScale) R.string.db_setting_width_value
                else R.string.db_setting_width_value_mobile,
                Prefs.resolutionSummary(prefs.desktopWidth, prefs.resolutionHeight)
            )
        ) { showWidthDialog() }

        section(R.string.db_section_display)
        switchItem(
            R.string.db_setting_immersive,
            R.string.db_setting_immersive_sum,
            prefs.immersive
        ) { checked ->
            prefs.immersive = checked
            BrowserLog.i(TAG, "沉浸模式=$checked")
            MainActivity.instance?.refreshSystemBars()
        }
        switchItem(
            R.string.db_setting_hide_statusbar,
            R.string.db_setting_hide_statusbar_sum,
            prefs.hideStatusBarInLandscape
        ) { checked ->
            prefs.hideStatusBarInLandscape = checked
            BrowserLog.i(TAG, "横屏隐藏状态栏=$checked")
            MainActivity.instance?.refreshSystemBars()
        }
        switchItem(
            R.string.db_setting_confirm_close,
            R.string.db_setting_confirm_close_sum,
            prefs.confirmCloseTab
        ) { checked ->
            prefs.confirmCloseTab = checked
            BrowserLog.i(TAG, "关闭标签时确认=$checked")
        }
        // 缩放（核心设置，落盘）：菜单里的缩放是临时预览，这里改的才是默认值
        val zoomOptions = listOf(
            100 to "100%（整页适应）",
            125 to "125%",
            150 to "150%",
            200 to "200%",
            250 to "250%",
            300 to "300%",
            400 to "400%"
        )
        dropdownItem(
            R.string.db_setting_zoom_scale,
            { "${prefs.zoomPercent}%" },
            {
                getString(
                    if (prefs.forceScale) R.string.db_setting_zoom_scale_sum
                    else R.string.db_setting_zoom_scale_sum_mobile
                )
            },
            zoomOptions,
            { prefs.zoomPercent }
        ) { value ->
            val main = MainActivity.instance
            if (main != null) {
                main.applyDefaultZoom(value)
            } else {
                prefs.zoomPercent = value
                prefs.setSessionZoom(value)
            }
            BrowserLog.i(TAG, "默认缩放=$value%")
        }

        // 字体大小：下拉选预设，选「自定义…」再输入 px
        val fontOptions = mutableListOf(
            85 to getString(R.string.db_font_small),
            100 to getString(R.string.db_font_normal),
            125 to getString(R.string.db_font_large),
            150 to getString(R.string.db_font_huge),
            FONT_CUSTOM to getString(R.string.db_font_custom)
        )
        fontRowRefresh = dropdownItem(
            R.string.db_setting_font_scale,
            { fontValue() },
            { getString(R.string.db_setting_font_scale_sum) },
            fontOptions,
            { currentFontOption() }
        ) { value ->
            if (value == FONT_CUSTOM) showCustomFontDialog() else applyFontPercent(value)
        }

        section(R.string.db_section_appearance)
        // 主题色/深色模式统一跟随「网络工具箱 → 设置 → 深色模式」，
        // 这里不再单独提供浏览器外观设置，避免两处开关互相覆盖。
        switchItem(
            R.string.db_setting_web_dark,
            R.string.db_setting_web_dark_sum,
            prefs.webDarkMode
        ) { checked ->
            prefs.webDarkMode = checked
            BrowserLog.i(TAG, "网页深色模式=$checked")
            MainActivity.instance?.applyWebDark()
        }
        dropdownItem(
            R.string.db_setting_orientation,
            { orientationName(prefs.screenOrientation) },
            { getString(R.string.db_setting_orientation_sum) },
            listOf(
                0 to getString(R.string.db_orientation_follow),
                1 to getString(R.string.db_orientation_portrait),
                2 to getString(R.string.db_orientation_landscape)
            ),
            { prefs.screenOrientation }
        ) { value ->
            prefs.screenOrientation = value
            BrowserLog.i(TAG, "屏幕方向=$value")
            MainActivity.instance?.applyOrientationFromSettings()
        }
        // 弹在当前设置页上（主界面在它下面，弹在主界面会被设置页挡住看不见）
        linkItem(
            R.string.db_setting_onboarding,
            getString(R.string.db_setting_onboarding_sum)
        ) {
            Onboarding.show(this)
        }
        linkItem(
            R.string.db_setting_home,
            prefs.homeUrl.ifBlank { getString(R.string.db_setting_home_sum) }
        ) { showHomeDialog() }

        section(R.string.db_section_privacy)
        switchItem(
            R.string.db_setting_ignore_ssl,
            R.string.db_setting_ignore_ssl_sum,
            prefs.ignoreSslErrors
        ) { checked ->
            prefs.ignoreSslErrors = checked
            BrowserLog.i(TAG, "忽略证书错误=$checked")
        }
        linkItem(
            R.string.db_setting_site_permissions,
            getString(R.string.db_setting_site_permissions_sum)
        ) { startActivity(Intent(this, SitePermissionsActivity::class.java)) }
        linkItem(
            R.string.db_setting_clear_data,
            getString(R.string.db_setting_clear_data_sum)
        ) { startActivity(Intent(this, ClearDataActivity::class.java)) }

        section(R.string.db_section_reset)
        linkItem(
            R.string.db_setting_reset_all,
            getString(R.string.db_setting_reset_all_sum)
        ) { confirmResetAll() }

        section(R.string.db_section_about)
        // 内置测试页：调试页面显示 / UI 用的通用模板（横向、竖向滚动、主题、交互自检）
        linkItem(
            R.string.db_setting_test_page,
            getString(R.string.db_setting_test_page_sum)
        ) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_TEST_PAGE
                    // CLEAR_TOP + SINGLE_TOP：回到已有的浏览器实例，不会叠出第二个
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
        }
        // 「关于」是完整二级页面，更新日志也合并在里面，不再单独放一个入口
        linkItem(R.string.db_setting_about, getString(R.string.db_setting_about_sum)) {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        // 开源地址：用内置浏览器打开电脑浏览器项目的 Gitee 仓库
        linkItem(R.string.db_setting_open_source, OPEN_SOURCE_URL) {
            openUrl(OPEN_SOURCE_URL)
        }
        linkItem(R.string.db_log_title, getString(R.string.db_setting_log_sum)) {
            startActivity(Intent(this, LogActivity::class.java))
        }
    }

    /** 用内置浏览器打开开源地址：CLEAR_TOP 回到已有浏览器实例，新开一个标签页 */
    private fun openUrl(url: String) {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = url.toUri()
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
    }

    /**
     * 重置所有设置：安装新版本后想回到出厂默认时用。
     * 只清设置（书签/历史/下载在独立存储），确认后重启主界面让默认值全部生效。
     */
    private fun confirmResetAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_reset_all_confirm_title)
            .setMessage(R.string.db_reset_all_confirm_message)
            .setPositiveButton(R.string.db_reset_all_confirm_ok) { _, _ ->
                prefs.resetAll()
                BrowserLog.i(TAG, "重置所有设置")
                // 重启任务：分辨率 / 缩放 / 排版 / 沉浸等全部按新默认值重新初始化
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                )
                finish()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    // ---------- 行构造 ----------

    /**
     * 动态生成的设置行共用同一套布局，View ID 重复（多个 switch_widget / title / summary）。
     * 主题切换 / 旋转 / 进程恢复时 Android 会按 ID 保存并恢复 View 状态：重复 ID 会把
     * 某一行开关的状态恢复给所有行，还会触发监听把 true 写回 prefs
     * （已实测：切换深浅色后「沉浸模式」被误打开，状态栏消失）。
     * 设置行的值每次 onCreate 都从 prefs 重新生成，不需要 View 状态恢复，禁用整棵子树。
     */
    private fun <T : View> inflateRow(layoutRes: Int): T {
        val view = inflater.inflate(layoutRes, container, false) as T
        disableStateRestore(view)
        return view
    }

    private fun disableStateRestore(view: View) {
        view.isSaveEnabled = false
        view.isSaveFromParentEnabled = false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) disableStateRestore(view.getChildAt(i))
        }
    }

    private fun section(titleRes: Int) {
        val view = inflateRow<View>(R.layout.db_item_section_header)
        view.findViewById<TextView>(R.id.section_title).setText(titleRes)
        container.addView(view)
    }

    private fun switchItem(titleRes: Int, sumRes: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
        val view = inflateRow<View>(R.layout.db_item_setting_switch)
        view.findViewById<TextView>(R.id.title).setText(titleRes)
        view.findViewById<TextView>(R.id.summary).apply {
            setText(sumRes)
            visibility = View.VISIBLE
        }
        val switch = view.findViewById<MaterialSwitch>(R.id.switch_widget)
        switch.isChecked = checked
        switch.setOnCheckedChangeListener { _, value -> onChange(value) }
        view.setOnClickListener { switch.toggle() }
        container.addView(view)
    }

    /** 二级入口：标题 + 当前值 + 箭头 */
    private fun linkItem(
        titleRes: Int,
        summary: String,
        onClick: () -> Unit = {}
    ) {
        val view = inflateRow<View>(R.layout.db_item_setting_link)
        view.findViewById<TextView>(R.id.title).setText(titleRes)
        view.findViewById<TextView>(R.id.summary).apply {
            text = summary
            visibility = if (summary.isBlank()) View.GONE else View.VISIBLE
        }
        view.findViewById<View>(R.id.chevron).visibility = View.VISIBLE
        view.setOnClickListener { onClick() }
        container.addView(view)
    }

    /**
     * 下拉选择项：标题与当前值同一行（右侧显示值 + ▼），点整行弹出列表选择，选中即生效。
     * [value] / [summary] / [selected] 都是取值函数，选完（含异步的自定义字号弹窗）重新调用刷新。
     */
    private fun dropdownItem(
        titleRes: Int,
        value: () -> String,
        summary: () -> String,
        options: List<Pair<Int, String>>,
        selected: () -> Int,
        onPick: (Int) -> Unit
    ): () -> Unit {
        val view = inflateRow<View>(R.layout.db_item_setting_dropdown)
        view.findViewById<TextView>(R.id.title).setText(titleRes)
        val sumView = view.findViewById<TextView>(R.id.summary)
        val valueView = view.findViewById<TextView>(R.id.value)

        fun refresh() {
            valueView.text = value()
            sumView.text = summary()
            sumView.visibility = if (sumView.text.isBlank()) View.GONE else View.VISIBLE
        }
        refresh()

        view.setOnClickListener {
            val current = options.indexOfFirst { it.first == selected() }
            showOptionPopup(view, options.map { it.second }, current) { position ->
                onPick(options[position].first)
                refresh()
            }
        }

        container.addView(view)
        // 返回刷新函数：自定义字号是异步弹窗，回来时调用它刷新这一行的值
        return { refresh() }
    }

    /**
     * 下拉列表弹层：锚在设置行下方，左右各留 10dp 内缩（和行等宽时圆角会贴着页面边线，
     * 看着像一整块白条），样式和「更多菜单」一致
     * （bg_menu_popup 圆角 12dp + 表面色 + 8dp 阴影，选中项前面打勾并变主色）。
     */
    private fun showOptionPopup(
        anchor: View,
        labels: List<String>,
        selected: Int,
        onPick: (Int) -> Unit
    ) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        lateinit var popup: PopupWindow
        labels.forEachIndexed { index, text ->
            val row = inflater.inflate(R.layout.db_item_dropdown_option, container, false)
            disableStateRestore(row)
            row.findViewById<TextView>(R.id.option_text).apply {
                setText(text)
                setTextColor(
                    getColor(if (index == selected) R.color.db_brand_primary else R.color.db_on_surface)
                )
            }
            row.findViewById<ImageView>(R.id.option_check).visibility =
                if (index == selected) View.VISIBLE else View.INVISIBLE
            row.setOnClickListener {
                popup.dismiss()
                onPick(index)
            }
            container.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        }
        // 宽度：比行窄一点（左右各留 10dp），横屏再限制到 420dp 并右对齐到「值 + ▼」那边，
        // 否则横屏会出现一条几乎铺满屏幕的超宽弹层
        val gap = dp(10)
        val contentH = dp(48) * labels.size + dp(12)
        val width = minOf(anchor.width - gap * 2, dp(420))
        // 高度：按锚点上方/下方实际可用空间取，横屏时下面放不下就往上弹，
        // 不再用「屏幕一半」这种会把最后一项切掉的粗暴上限
        val screenH = resources.displayMetrics.heightPixels
        // 注意：anchor.bottom / anchor.top 是相对父容器（列表）的，滚动后完全不准，
        // 必须用 getLocationOnScreen 拿屏幕坐标
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val anchorTop = loc[1]
        val anchorBottom = anchorTop + anchor.height
        val spaceBelow = screenH - anchorBottom - dp(24)
        val spaceAbove = anchorTop - dp(24)
        val openUp = spaceBelow < contentH && spaceAbove > spaceBelow
        val maxH = (if (openUp) spaceAbove else spaceBelow).coerceAtLeast(dp(48))
        // 高度取整行：放得下就用内容高度，放不下就只显示整行（剩下的在弹层里滚动），
        // 免得出现「最后一项只露半行」的尴尬
        val rows = ((maxH - dp(12)).coerceAtLeast(0)) / dp(48)
        val height = if (contentH <= maxH) contentH else dp(12) + rows * dp(48)

        popup = PopupWindow(this).apply {
            contentView = ScrollView(this@SettingsActivity).apply { addView(container) }
            setBackgroundDrawable(
                ContextCompat.getDrawable(this@SettingsActivity, R.drawable.db_bg_menu_popup)
            )
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(8).toFloat()
            this.width = width
            this.height = height.coerceAtLeast(dp(48))
        }
        BrowserLog.d(
            TAG,
            "下拉弹层 width=$width height=$height 向上=$openUp 下=$spaceBelow 上=$spaceAbove 锚点y=$anchorTop"
        )
        val xoff = anchor.width - width - gap
        if (openUp) {
            // 向上弹：y 偏移 = 自身高度 + 锚点高度 + 间距（负值往上）
            popup.showAsDropDown(anchor, xoff, -(popup.height + anchor.height + dp(4)))
        } else {
            popup.showAsDropDown(anchor, xoff, dp(4))
        }
    }

    /** 网页字号按「基准 16px」换算：百分比 → 约等于多少 px */
    private fun fontPx(percent: Int): Int = (percent * 16f / 100f).roundToInt()

    private fun fontName(percent: Int): String = when (percent) {
        85 -> getString(R.string.db_font_small)
        100 -> getString(R.string.db_font_normal)
        125 -> getString(R.string.db_font_large)
        150 -> getString(R.string.db_font_huge)
        else -> getString(R.string.db_font_custom_name)
    }

    /** 右侧显示的值：命中预设就显示名字，否则显示「自定义 125%（约 20 px）」 */
    private fun fontValue(): String {
        val pct = prefs.fontPercent
        return if (pct in listOf(85, 100, 125, 150)) {
            fontName(pct)
        } else {
            getString(R.string.db_font_custom_value, pct, fontPx(pct))
        }
    }

    private fun modelName(model: Int): String = when (model) {
        Prefs.DEVICE_PHONE -> getString(R.string.db_model_phone)
        Prefs.DEVICE_TABLET -> getString(R.string.db_model_tablet)
        else -> getString(R.string.db_model_computer)
    }

    private fun orientationName(mode: Int): String = when (mode) {
        1 -> getString(R.string.db_orientation_portrait)
        2 -> getString(R.string.db_orientation_landscape)
        else -> getString(R.string.db_orientation_follow)
    }

    /** 当前字号命中某个预设就选它，否则算「自定义」 */
    private fun currentFontOption(): Int =
        if (prefs.fontPercent in listOf(85, 100, 125, 150)) prefs.fontPercent else FONT_CUSTOM

    private fun applyFontPercent(percent: Int) {
        prefs.fontPercent = percent
        BrowserLog.i(TAG, "网页字体大小=$percent%（约 ${fontPx(percent)} px）")
        MainActivity.instance?.applyFontPercent(percent)
    }

    /** 自定义字号：输入 px，换算成 textZoom 的百分比 */
    private fun showCustomFontDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(fontPx(prefs.fontPercent).toString())
            setSelection(text.length)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
            addView(
                TextView(this@SettingsActivity).apply {
                    text = getString(R.string.db_font_custom_tip)
                    textSize = 13f
                    setTextColor(getColor(R.color.db_on_surface_variant))
                    setPadding(0, dp(8), 0, 0)
                }
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_font_custom_title)
            .setView(wrap)
            .setPositiveButton(R.string.db_save) { _, _ ->
                val px = input.text.toString().trim().toFloatOrNull()
                if (px == null || px < 8f || px > 32f) {
                    toast(R.string.db_font_custom_invalid)
                    return@setPositiveButton
                }
                val percent = (px * 100f / 16f).roundToInt()
                    .coerceIn(Prefs.FONT_MIN, Prefs.FONT_MAX)
                applyFontPercent(percent)
                fontRowRefresh?.invoke()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    // ---------- 二级对话框 ----------

    private fun showWidthDialog() {
        // 与更多菜单共用同一份弹窗（AppDialogs），改完刷新本页摘要
        AppDialogs.showWidth(this) { build() }
    }

    private fun showUaDialog() {
        val options = Prefs.UA_PRESETS.map {
            ScanOptionAdapter.Option(it.first.toString(), it.second, "")
        }
        OptionSheets.show(this, getString(R.string.db_setting_ua),
            "选择浏览器标识", options, prefs.uaPreset.toString()) { option ->
            val id = option.key.toInt()
            if (id == Prefs.UA_CUSTOM) showCustomUaDialog()
            else applyUaPreset(id)
        }
    }

    private fun showCustomUaDialog() {
        val input = EditText(this).apply {
            setText(prefs.uaCustom.ifBlank { Prefs.DESKTOP_UA })
            setSingleLine(false)
            minLines = 3
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_ua_custom_title)
            .setView(wrap)
            .setPositiveButton(R.string.db_save) { _, _ ->
                val ua = input.text.toString().trim()
                if (ua.isEmpty()) {
                    toast(R.string.db_ua_empty)
                } else {
                    prefs.uaCustom = ua
                    applyUaPreset(Prefs.UA_CUSTOM)
                }
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun applyUaPreset(preset: Int) {
        prefs.uaPreset = preset
        // 桌面 UA + 手机排版 = 站点返回电脑版页面、却按 ~386px 排版，页面会挤成一坨
        // （实测：4 列网格被压到只露一列、长文本直接截断），所以选桌面 UA 时自动打开桌面排版
        val desktopUa = prefs.isDesktopUa()
        // 型号跟着 UA 预设同步；自定义 UA 没有固定档位，按是否像桌面 UA 归类
        prefs.deviceModel = when {
            preset == Prefs.UA_TABLET -> Prefs.DEVICE_TABLET
            preset == Prefs.UA_ANDROID || preset == Prefs.UA_IPHONE -> Prefs.DEVICE_PHONE
            preset == Prefs.UA_CUSTOM -> if (desktopUa) Prefs.DEVICE_COMPUTER else Prefs.DEVICE_PHONE
            else -> Prefs.DEVICE_COMPUTER
        }
        BrowserLog.i(
            TAG,
            "浏览器标识=${prefs.uaPresetLabel()} 设备型号=${modelName(prefs.deviceModel)} 桌面UA=$desktopUa"
        )
        if (desktopUa && !prefs.forceScale) {
            prefs.forceScale = true
            prefs.zoomPercent = Prefs.DEFAULT_ZOOM
            prefs.resetSessionZoom()
            toast(R.string.db_ua_desktop_layout_on)
            MainActivity.instance?.rebuildTabsForSettings()
        } else if (!desktopUa && prefs.forceScale) {
            // 反向同理：选手机 UA 时把桌面排版关掉，否则手机版 HTML 被按 1280 排版
            prefs.forceScale = false
            prefs.zoomPercent = Prefs.ZOOM_MIN
            prefs.resetSessionZoom()
            toast(R.string.db_ua_mobile_layout_on)
            MainActivity.instance?.rebuildTabsForSettings()
        } else {
            MainActivity.instance?.reloadForSettings()
        }
        build()
    }

    private fun showHomeDialog() {
        val input = EditText(this).apply {
            setText(prefs.homeUrl)
            hint = "https://"
            setSingleLine(true)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.db_setting_home)
            .setView(wrap)
            .setPositiveButton(R.string.db_save) { _, _ ->
                prefs.homeUrl = input.text.toString().trim()
                build()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }

    private fun themeName(mode: Int): String = when (mode) {
        1 -> getString(R.string.db_theme_light)
        2 -> getString(R.string.db_theme_dark)
        else -> getString(R.string.db_theme_follow)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAG = "Settings"

        /** 字体大小下拉里的「自定义…」：不是真实百分比，选它弹输入框 */
        private const val FONT_CUSTOM = -1

        /** 电脑浏览器开源地址（Gitee） */
        const val OPEN_SOURCE_URL = "https://gitee.com/mfkun/computer-browser"
    }
}
