package com.networktool.app.util;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.widget.Button;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 背景跟随主题色的 Material 对话框。
 *
 * <p>只是把创建/显示时机接住，统一走 {@link ThemeAccentTinter}，
 * 不改变原有 builder 的 API 和调用方式。</p>
 */
public class ThemedAlertDialogBuilder extends MaterialAlertDialogBuilder {

    public ThemedAlertDialogBuilder(Context context) {
        super(context);
    }

    public ThemedAlertDialogBuilder(Context context, int themeResId) {
        super(context, themeResId);
    }

    @Override
    public AlertDialog create() {
        AlertDialog dialog = super.create();
        applyTheme(dialog);
        // 有些调用方会 create() 后自己 dialog.show()，不经过 builder.show()；
        // 这里再挂一次 onShow，保证窗口真正显示时背景已经替换。
        dialog.setOnShowListener(d -> applyTheme(dialog));
        return dialog;
    }

    @Override
    public AlertDialog show() {
        AlertDialog dialog = super.show();
        applyTheme(dialog);
        return dialog;
    }

    private void applyTheme(AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        // 只做颜色遍历，不替换 AlertDialog 的窗口背景，保留 Material 原生圆角/阴影
        ThemeAccentTinter.apply(dialog.getWindow().getDecorView());
        applyButtonColors(dialog);
    }

    /**
     * 对话框按钮统一跟随运行时主题色。
     *
     * <p>Material3 的 TextButton 文字色用的是
     * {@code m3_text_button_foreground_color_selector}（有状态的 ColorStateList），
     * {@link ThemeAccentTinter} 只处理单状态颜色，会跳过它，结果「取消 / 确定」一直是
     * 主题里静态的青绿色，不跟用户选择的主题色走。这里直接给三个按钮重设文字色。</p>
     */
    private void applyButtonColors(AlertDialog dialog) {
        Context context = dialog.getContext();
        if (context == null) return;
        int accent = ThemeManager.getAccessibleThemeColor(context);
        // 禁用态保留 38% 透明度，和 Material 默认行为一致
        ColorStateList tint = new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{(accent & 0x00FFFFFF) | 0x61000000, accent});

        int[] buttonIds = {
                DialogInterface.BUTTON_POSITIVE,
                DialogInterface.BUTTON_NEGATIVE,
                DialogInterface.BUTTON_NEUTRAL
        };
        for (int id : buttonIds) {
            Button button = dialog.getButton(id);
            if (button == null) continue;
            button.setTextColor(tint);
            if (button instanceof MaterialButton) {
                ((MaterialButton) button).setIconTint(tint);
            }
        }
    }
}
