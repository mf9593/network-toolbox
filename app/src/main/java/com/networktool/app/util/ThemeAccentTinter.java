package com.networktool.app.util;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.shape.MaterialShapeDrawable;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;
import com.networktool.app.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 让界面上的「强调色」和「背景色」跟随用户选择的主题色。
 *
 * <p>布局 XML 里的 {@code ?attr/colorPrimary} / {@code ?attr/colorAccent}
 * 只在主题创建时解析一次（本应用的主题色是运行时套用的），用户切换主题色后这些控件
 * 会一直停在默认色上，看起来就是“强调色没有跟随主题”。</p>
 *
 * <p>背景同理：XML 里的 {@code ?android:attr/colorBackground} / {@code ?attr/colorSurface}
 * 是静态色值。这里在页面显示时遍历一次视图树，把颜色仍等于默认背景色的
 * {@link ColorDrawable} / {@link MaterialShapeDrawable} 换成当前主题色与
 * 白色/深色底混合出来的很淡背景色，保证页面、卡片、分区、弹窗都是同一套色系。</p>
 *
 * <p>只有颜色完全等于默认值时才替换，不会破坏业务里自定义的颜色。</p>
 */
public final class ThemeAccentTinter {

    private ThemeAccentTinter() {
    }

    /** 遍历并修正某个根视图下的强调色与背景色 */
    public static void apply(View root) {
        if (root == null) return;
        try {
            Context context = root.getContext();
            if (context == null) return;
            Activity activity = findActivity(context);
            // 内置浏览器（desktopbrowser）使用自己的纯白/纯黑主题，不参与主 App 的
            // 强调色调和。decorView 的 context 可能是 ContextThemeWrapper/ContextImpl，
            // 不能靠 context 判断，改用 Activity 类名（浏览器页都在
            // com.networktool.app.browser 包下）；弹窗不在该包里，正常参与调和。
            boolean browserRoot = activity != null
                    && activity.getClass().getName().startsWith("com.networktool.app.browser.");
            Palette palette = new Palette(context, browserRoot);
            walk(root, palette);
            // 只有 Activity 的 decor 才改系统栏；弹窗/局部 View 不要动 Activity 的窗口
            if (activity != null && root == activity.getWindow().getDecorView()) {
                applySystemBars(activity, palette);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void walk(View view, Palette palette) {
        if (view == null) return;
        try {
            tint(view, palette);
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                walk(group.getChildAt(i), palette);
            }
        }
    }

    private static void tint(View view, Palette palette) {
        // WebView 的页面背景属于网页自己，不能被应用的主题色调和逻辑改掉。
        // 内置浏览器要的是纯白/网页原色，不是页面底色掺主题色。
        if (view instanceof WebView) return;
        if (view instanceof TextView) {
            TextView textView = (TextView) view;
            ColorStateList mapped = remap(textView.getTextColors(), palette);
            if (mapped != null) {
                textView.setTextColor(mapped);
            }
        }
        if (view instanceof ImageView) {
            ImageView imageView = (ImageView) view;
            ColorStateList mapped = remap(imageView.getImageTintList(), palette);
            if (mapped != null) {
                imageView.setImageTintList(mapped);
            }
            if (ThemeManager.AVATAR_BG_TAG.equals(imageView.getTag())) {
                ThemeManager.applyAvatarBackground(imageView);
            }
        }
        if (view instanceof TextInputLayout) {
            ThemeManager.applyInputTheme((TextInputLayout) view, view.getContext());
        }
        if (view instanceof SwitchCompat) {
            ThemeManager.applySwitchTheme((SwitchCompat) view);
        }
        if (view instanceof EditText && !(view.getParent() instanceof TextInputLayout)) {
            ThemeManager.applyEditTextTheme((EditText) view, view.getContext());
        }
        if (view instanceof TabLayout) {
            TabLayout tabs = (TabLayout) view;
            Context context = view.getContext();
            int accent = palette.newAccent;
            int normal = ThemeManager.getOnSurfaceVariantColor(context);
            tabs.setSelectedTabIndicatorColor(accent);
            tabs.setTabTextColors(normal, accent);
            tabs.setTabRippleColor(ColorStateList.valueOf(
                    (accent & 0x00FFFFFF) | 0x33000000));
        }
        if (view instanceof ProgressBar) {
            ProgressBar bar = (ProgressBar) view;
            ColorStateList progress = remap(bar.getProgressTintList(), palette);
            if (progress != null) {
                bar.setProgressTintList(progress);
            }
            ColorStateList indeterminate = remap(bar.getIndeterminateTintList(), palette);
            if (indeterminate != null) {
                bar.setIndeterminateTintList(indeterminate);
            }
        }
        ColorStateList backgroundTint = remap(view.getBackgroundTintList(), palette);
        if (backgroundTint != null) {
            view.setBackgroundTintList(backgroundTint);
        }
        tintBackground(view, palette);
    }

    /** 把静态页面/表面背景换成主题色调和后的颜色 */
    private static void tintBackground(View view, Palette palette) {
        if (!palette.tintBackgrounds) return;
        Drawable background = view.getBackground();
        if (background != null) {
            tintDrawable(background, palette, 0);
        }
    }

    private static void tintDrawable(Drawable drawable, Palette palette, int depth) {
        if (drawable == null || depth > 4) return;
        if (drawable instanceof ColorDrawable) {
            ColorDrawable colorDrawable = (ColorDrawable) drawable;
            int color = colorDrawable.getColor();
            int mapped = palette.mapBackground(color);
            if (mapped != color) {
                colorDrawable.setColor(mapped);
            }
        } else if (drawable instanceof MaterialShapeDrawable) {
            MaterialShapeDrawable shape = (MaterialShapeDrawable) drawable;
            ColorStateList fill = shape.getFillColor();
            if (fill != null) {
                int color = fill.getDefaultColor();
                int mapped = palette.mapBackground(color);
                if (mapped != color) {
                    shape.setFillColor(ColorStateList.valueOf(mapped));
                }
            }
        } else if (drawable instanceof GradientDrawable) {
            // getColor() 是 API 24 才有的，低版本跳过；页面背景通常是 ColorDrawable
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                ColorStateList solid = ((GradientDrawable) drawable).getColor();
                if (solid != null) {
                    int color = solid.getDefaultColor();
                    int mapped = palette.mapBackground(color);
                    if (mapped != color) {
                        ((GradientDrawable) drawable).setColor(mapped);
                    }
                }
            }
        } else if (drawable instanceof InsetDrawable) {
            tintDrawable(((InsetDrawable) drawable).getDrawable(), palette, depth + 1);
        } else if (drawable instanceof LayerDrawable) {
            LayerDrawable layer = (LayerDrawable) drawable;
            for (int i = 0; i < layer.getNumberOfLayers(); i++) {
                tintDrawable(layer.getDrawable(i), palette, depth + 1);
            }
        }
    }

    /**
     * 状态栏/导航栏：只在当前颜色仍是主题默认静态色时替换，
     * 透明栏（主页面）和播放器/相机页保持原样。
     */
    private static void applySystemBars(Context context, Palette palette) {
        Activity activity = findActivity(context);
        if (activity == null) return;
        String name = activity.getClass().getSimpleName();
        if ("RtspPlayerActivity".equals(name) || "LiveTvActivity".equals(name)
                || "ScanActivity".equals(name)) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) return;
        try {
            // 内置浏览器保持纯白/纯黑，不把网页宿主染成主题色。
            if (!palette.tintBackgrounds) {
                int base = ThemeManager.getBrowserBackgroundColor(context);
                window.setBackgroundDrawable(new ColorDrawable(base));
                window.setStatusBarColor(base);
                window.setNavigationBarColor(base);
                return;
            }
            // 根布局如果是透明的，窗口背景会直接露出来，也统一成页面色
            window.setBackgroundDrawable(new ColorDrawable(palette.newPage));
            // 主页面是透明状态栏/导航栏，颜色由根布局透出，不强行覆盖
            if ("MainActivity".equals(name)) return;
            int status = window.getStatusBarColor();
            if (status == palette.oldPage || status == palette.oldSurface
                    || palette.oldPages.contains(status)
                    || palette.oldSurfaces.contains(status)) {
                window.setStatusBarColor(palette.newPage);
            }
            int navigation = window.getNavigationBarColor();
            if (navigation == palette.oldPage || navigation == palette.oldSurface
                    || palette.oldPages.contains(navigation)
                    || palette.oldSurfaces.contains(navigation)) {
                window.setNavigationBarColor(palette.newSurface);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 命中默认强调色时换成主题色，否则返回 null（表示不需要改动）。
     * 只处理状态单一的色值列表，避免破坏正常的状态色。
     */
    private static ColorStateList remap(ColorStateList source, Palette palette) {
        if (source == null || source.isStateful()) return null;
        int color = source.getDefaultColor();
        int mapped = color;
        if (color == palette.oldPrimary || color == palette.oldAccent) {
            mapped = withAlphaOf(color, palette.newAccent);
        } else if (color == palette.oldAccentContainer) {
            mapped = withAlphaOf(color, palette.newAccentContainer);
        }
        if (mapped == color) return null;
        return ColorStateList.valueOf(mapped);
    }

    /** 保留原颜色的透明度，只替换 RGB */
    private static int withAlphaOf(int original, int replacement) {
        return (original & 0xFF000000) | (replacement & 0x00FFFFFF);
    }

    /** 从 ContextThemeWrapper 等包装层里找到真正的 Activity */
    private static Activity findActivity(Context context) {
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return context instanceof Activity ? (Activity) context : null;
    }

    /** 一次遍历用到的旧/新颜色，避免每个控件都去查一遍资源 */
    private static final class Palette {
        /** false 时只换强调色，不动页面/卡片背景（内置浏览器用） */
        final boolean tintBackgrounds;
        final int oldPrimary;
        final int oldAccent;
        final int oldAccentContainer;
        final int newAccent;
        final int newAccentContainer;

        final int oldPage;
        final int newPage;
        final int oldSurface;
        final int newSurface;
        final int oldSurfaceContainer;
        final int newSurfaceContainer;
        final int oldSurfaceContainerLow;
        final int newSurfaceContainerLow;
        final int oldSurfaceContainerHigh;
        final int newSurfaceContainerHigh;
        final int oldSurfaceContainerHighest;
        final int newSurfaceContainerHighest;

        /** 本进程用过的旧主题色对应的调和色（不含当前色） */
        final List<Integer> oldPages = new ArrayList<>();
        final List<Integer> oldSurfaces = new ArrayList<>();
        final List<Integer> oldSurfaceContainers = new ArrayList<>();
        final List<Integer> oldSurfaceContainerLows = new ArrayList<>();
        final List<Integer> oldSurfaceContainerHighs = new ArrayList<>();
        final List<Integer> oldSurfaceContainerHighests = new ArrayList<>();

        Palette(Context context, boolean browser) {
            tintBackgrounds = !browser;
            oldPrimary = ContextCompat.getColor(context, R.color.colorPrimary);
            oldAccent = ContextCompat.getColor(context, R.color.colorAccent);
            oldAccentContainer = ContextCompat.getColor(context, R.color.colorPrimaryContainer);
            newAccent = ThemeManager.getAccessibleThemeColor(context);
            newAccentContainer = ThemeManager.getChipSurfaceColor(context);

            oldPage = ContextCompat.getColor(context, R.color.colorBackground);
            oldSurface = ContextCompat.getColor(context, R.color.colorSurface);
            oldSurfaceContainer = ContextCompat.getColor(context, R.color.colorSurfaceContainer);
            oldSurfaceContainerLow = ContextCompat.getColor(context, R.color.colorSurfaceContainerLow);
            oldSurfaceContainerHigh = ContextCompat.getColor(context, R.color.colorSurfaceContainerHigh);
            oldSurfaceContainerHighest = ContextCompat.getColor(context, R.color.colorSurfaceContainerHighest);

            newPage = ThemeManager.getPageBackgroundColor(context);
            newSurface = ThemeManager.getSurfaceColor(context);
            newSurfaceContainer = ThemeManager.getSurfaceContainerColor(context);
            newSurfaceContainerLow = ThemeManager.getSurfaceContainerLowColor(context);
            newSurfaceContainerHigh = ThemeManager.getSurfaceContainerHighColor(context);
            newSurfaceContainerHighest = ThemeManager.getSurfaceContainerHighestColor(context);

            // 旧窗口里可能已经是更早主题色的调和色，不是静态默认色。
            // 把所有用过的主题色都算一遍，连续切换多次也能统一到当前色。
            int current = ThemeManager.getThemeColor();
            boolean dark = ThemeManager.isDarkMode(context);
            int pageBase = dark ? 0xFF101315 : 0xFFFFFFFF;
            int surfaceBase = dark ? 0xFF181C1F : 0xFFFFFFFF;
            for (Integer used : ThemeManager.getUsedThemeColors()) {
                if (used == null || used == current) continue;
                oldPages.add(ThemeManager.blendColorWithBase(
                        used, pageBase, dark ? 20 : 14));
                oldSurfaces.add(ThemeManager.blendColorWithBase(
                        used, surfaceBase, dark ? 28 : 22));
                oldSurfaceContainers.add(ThemeManager.blendColorWithBase(
                        used, surfaceBase, dark ? 22 : 16));
                oldSurfaceContainerLows.add(ThemeManager.blendColorWithBase(
                        used, surfaceBase, dark ? 12 : 8));
                oldSurfaceContainerHighs.add(ThemeManager.blendColorWithBase(
                        used, surfaceBase, dark ? 32 : 24));
                oldSurfaceContainerHighests.add(ThemeManager.blendColorWithBase(
                        used, surfaceBase, dark ? 38 : 28));
            }
        }

        int mapBackground(int color) {
            if (color == oldPage || oldPages.contains(color)) return newPage;
            if (color == oldSurface || oldSurfaces.contains(color)) return newSurface;
            if (color == oldSurfaceContainer || oldSurfaceContainers.contains(color)) {
                return newSurfaceContainer;
            }
            if (color == oldSurfaceContainerLow || oldSurfaceContainerLows.contains(color)) {
                return newSurfaceContainerLow;
            }
            if (color == oldSurfaceContainerHigh || oldSurfaceContainerHighs.contains(color)) {
                return newSurfaceContainerHigh;
            }
            if (color == oldSurfaceContainerHighest
                    || oldSurfaceContainerHighests.contains(color)) {
                return newSurfaceContainerHighest;
            }
            return color;
        }
    }
}
