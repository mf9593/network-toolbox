package com.networktool.app.browser

import com.networktool.app.R

import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 菜单和设置页共用的弹窗。
 *
 * 「桌面宽度」原来有两份实现：设置页是单选列表（点一下立即生效），更多菜单是自己拼的
 * RadioGroup + 「当前排版宽度」信息 + 应用按钮。同一个设置两个样子，用户容易以为功能不同，
 * 所以合并成这一份（以设置页那份为准），两边都调这里，不会再各写各的。
 */
object AppDialogs {

    private const val TAG = "DesktopBrowser"

    /**
     * 桌面分辨率：只是「网页排版用的虚拟窗口宽×高」，跟手机物理方向无关。
     * 竖屏手机上选 1920×1080，页面就按 1920×1080 的桌面窗口排版、等比缩到屏幕宽度，
     * 只占上半部分（下面留白），放大能看全——不拉伸、也不强行转横屏。
     */
    fun showWidth(activity: AppCompatActivity, onApplied: () -> Unit = {}) {
        val prefs = Prefs(activity)
        val items = Prefs.RESOLUTIONS
        val current = Prefs.currentResolution(prefs.desktopWidth, prefs.resolutionHeight)
        val index = items.indexOf(current).coerceAtLeast(0)
        val labels = items.map { it.label }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.db_setting_desktop_width)
            .setSingleChoiceItems(labels, index) { dialog, which ->
                dialog.dismiss()
                val picked = items[which]
                BrowserLog.i(
                    TAG,
                    "桌面分辨率 ${prefs.desktopWidth}×${prefs.resolutionHeight} -> ${picked.label}"
                )
                // 自适应也要写宽度（固定 AUTO_WIDTH，见 Prefs.AUTO_WIDTH 的说明）：
                // 只有竖屏满屏这一档是无高度限制的，排版宽度再用 2560 会让正文小到看不清。
                prefs.desktopWidth = picked.width
                prefs.resolutionHeight = picked.height
                // 虚拟窗口尺寸变了：重建标签（排版宽度和 WebView 高度都要跟着变）
                MainActivity.instance?.rebuildTabsForSettings()
                onApplied()
            }
            .setNegativeButton(R.string.db_cancel, null)
            .show()
    }


}
