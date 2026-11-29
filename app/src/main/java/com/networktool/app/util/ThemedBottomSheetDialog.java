package com.networktool.app.util;

import android.content.Context;
import android.view.View;
import android.view.ViewTreeObserver;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * 背景跟随主题色的底部弹窗。
 *
 * <p>Material 的底部弹窗默认用 {@code colorSurfaceContainerLow}（浅紫灰），
 * 这里在 show 之后交给 {@link ThemeAccentTinter} 统一切成当前主题色调和色。</p>
 */
public class ThemedBottomSheetDialog extends BottomSheetDialog {

    public ThemedBottomSheetDialog(Context context) {
        super(context);
    }

    public ThemedBottomSheetDialog(Context context, int theme) {
        super(context, theme);
    }

    @Override
    public void show() {
        super.show();
        if (getWindow() != null) {
            ThemeAccentTinter.apply(getWindow().getDecorView());
        }
        // BottomSheetBehavior 在第一次 onLayoutChild 时才把自带的 MaterialShapeDrawable
        // 设成 sheet 背景（白色、圆角），会覆盖掉 show() 里刚设置的颜色。
        // 所以必须等第一次布局完成后再刷填充色。
        View sheet = findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet == null) {
            ThemeManager.applyBottomSheetSurface(this);
            return;
        }
        final View sheetView = sheet;
        sheetView.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        ViewTreeObserver observer = sheetView.getViewTreeObserver();
                        if (observer.isAlive()) {
                            observer.removeOnGlobalLayoutListener(this);
                        }
                        ThemeManager.applyBottomSheetSurface(ThemedBottomSheetDialog.this);
                    }
                });
    }
}
