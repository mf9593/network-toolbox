package com.networktool.app.util;

import android.content.Context;

import androidx.appcompat.app.AlertDialog;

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
    }
}
