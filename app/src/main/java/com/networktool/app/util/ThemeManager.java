package com.networktool.app.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.shape.MaterialShapeDrawable;
import com.networktool.app.NetworkToolApplication;
import com.networktool.app.R;

/**
 * 主题管理工具类
 *
 * 统一管理应用的主题色、深色模式和常用语义色。
 * 所有页面颜色应优先从这里获取，避免在 XML/Java 中硬编码。
 */
public class ThemeManager {

    /* SharedPreferences 存储键名 */
    private static final String PREF_NAME = "theme_prefs";
    private static final String PREF_KEY_THEME_COLOR = "theme_color";
    private static final String PREF_KEY_THEME_COLOR_DARK = "theme_color_dark";
    private static final String PREF_KEY_THEME_MODE = "theme_mode";

    /* 深色模式选项 */
    public static final int THEME_MODE_SYSTEM = 0;
    public static final int THEME_MODE_LIGHT = 1;
    public static final int THEME_MODE_DARK = 2;

    /* 默认主题色 - 经典绿 */
    public static final int DEFAULT_COLOR = 0xFF00DAC5;
    public static final int DEFAULT_COLOR_DARK = 0xFF00B5A1;

    /** 上一次主题色：用于把已经用旧主题色调和过的背景重新映射到新主题色 */
    private static int previousThemeColor;
    /** 本进程用过的主题色，用于切换多次后仍能把旧窗口的背景映射到最新颜色 */
    private static final java.util.LinkedHashSet<Integer> USED_THEME_COLORS =
            new java.util.LinkedHashSet<>();

    static {
        USED_THEME_COLORS.add(DEFAULT_COLOR);
    }

    /* 预设主题颜色数组 */
    public static final int[] PRESET_COLORS = {
            0xFF00DAC5, // 经典绿（默认）
            0xFF2196F3, // 蓝色
            0xFF005FB5, // 深蓝
            0xFF7943FC, // 紫色
            0xFFFE5722, // 红色
            0xFFFF8880, // 粉色
            0xFF8BC24A, // 绿色
            0xFF639D3B, // 深草绿
            0xFF00BCD4  // 青色
    };

    /* 预设主题颜色名称 */
    public static final String[] PRESET_COLOR_NAMES = {
            "经典绿",
            "蓝色",
            "深蓝",
            "紫色",
            "红色",
            "粉色",
            "绿色",
            "深草绿",
            "青色"
    };

    private static SharedPreferences prefs() {
        return NetworkToolApplication.getInstance()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    /**
     * 获取当前主题颜色
     */
    public static int getThemeColor() {
        return prefs().getInt(PREF_KEY_THEME_COLOR, DEFAULT_COLOR);
    }

    /**
     * 获取当前主题颜色的深色版本
     */
    public static int getThemeColorDark() {
        return prefs().getInt(PREF_KEY_THEME_COLOR_DARK, DEFAULT_COLOR_DARK);
    }

    /**
     * 设置主题颜色
     */
    public static void setThemeColor(int color) {
        previousThemeColor = getThemeColor();
        USED_THEME_COLORS.add(previousThemeColor);
        USED_THEME_COLORS.add(color);
        while (USED_THEME_COLORS.size() > 12) {
            java.util.Iterator<Integer> iterator = USED_THEME_COLORS.iterator();
            if (!iterator.hasNext()) break;
            iterator.next();
            iterator.remove();
        }
        int darkColor = darkenColor(color, 0.85f);
        prefs().edit()
                .putInt(PREF_KEY_THEME_COLOR, color)
                .putInt(PREF_KEY_THEME_COLOR_DARK, darkColor)
                .apply();
    }

    /**
     * 本进程用过的主题色（含当前色）。
     *
     * <p>用于背景调和色的反向映射：用户连续切换多次主题时，隐藏页面里可能还是
     * 更早的主题色，遍历时要能认出这些旧调和色并统一换到当前色。</p>
     */
    public static java.util.List<Integer> getUsedThemeColors() {
        USED_THEME_COLORS.add(getThemeColor());
        return new java.util.ArrayList<>(USED_THEME_COLORS);
    }

    /**
     * 上一次主题色（进程内有效）；0 表示本进程还没切过主题色。
     *
     * <p>页面/弹窗的背景色是用主题色调和出来的。切换主题色后，旧窗口里的背景
     * 已经是「旧主题色的调和色」，不再是静态默认色；遍历时要把旧调和色也映射到
     * 新主题色，所以需要记住上一次的主题色。</p>
     */
    public static int getPreviousThemeColor() {
        return previousThemeColor;
    }

    /**
     * 设置主题颜色（通过预设索引）
     */
    public static void setThemeColorByIndex(int index) {
        if (index >= 0 && index < PRESET_COLORS.length) {
            setThemeColor(PRESET_COLORS[index]);
        }
    }

    /**
     * 获取当前主题颜色的预设索引
     */
    public static int getCurrentColorIndex() {
        int currentColor = getThemeColor();
        for (int i = 0; i < PRESET_COLORS.length; i++) {
            if (PRESET_COLORS[i] == currentColor) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 获取深色模式设置
     */
    public static int getThemeMode() {
        return prefs().getInt(PREF_KEY_THEME_MODE, THEME_MODE_SYSTEM);
    }

    /**
     * 设置深色模式并立即应用
     */
    public static void setThemeMode(int mode) {
        int safeMode = (mode == THEME_MODE_LIGHT || mode == THEME_MODE_DARK)
                ? mode : THEME_MODE_SYSTEM;
        prefs().edit().putInt(PREF_KEY_THEME_MODE, safeMode).apply();
        applyThemeMode();
    }

    /**
     * 将保存的深色模式应用到 AppCompat
     */
    public static void applyThemeMode() {
        int nightMode;
        switch (getThemeMode()) {
            case THEME_MODE_LIGHT:
                nightMode = AppCompatDelegate.MODE_NIGHT_NO;
                break;
            case THEME_MODE_DARK:
                nightMode = AppCompatDelegate.MODE_NIGHT_YES;
                break;
            default:
                nightMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
                break;
        }
        AppCompatDelegate.setDefaultNightMode(nightMode);
    }

    /**
     * 获取深色模式文案
     */
    public static String getThemeModeLabel() {
        return getThemeModeLabel(getThemeMode());
    }

    public static String getThemeModeLabel(int mode) {
        switch (mode) {
            case THEME_MODE_LIGHT:
                return "浅色";
            case THEME_MODE_DARK:
                return "深色";
            default:
                return "跟随系统";
        }
    }

    /**
     * 底部导航栏颜色状态列表
     */
    public static ColorStateList getNavigationColorStateList(Context context) {
        int themeColor = getAccessibleThemeColor(context);
        int inactiveColor = getOnSurfaceVariantColor(context);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        int[] colors = new int[]{
                themeColor,
                inactiveColor
        };
        return new ColorStateList(states, colors);
    }

    /**
     * 主题色 ColorStateList
     */
    public static ColorStateList getThemeColorStateList(Context context) {
        return ColorStateList.valueOf(getThemeColor());
    }

    /**
     * 使颜色变暗
     */
    public static int darkenColor(int color, float factor) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[2] = hsv[2] * factor;
        return Color.HSVToColor(hsv);
    }

    /**
     * 使颜色变亮
     */
    public static int lightenColor(int color, float factor) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[2] = Math.min(1.0f, hsv[2] / factor);
        return Color.HSVToColor(hsv);
    }

    /**
     * 获取对比色（黑或白）
     *
     * 使用 WCAG 相对亮度比较黑/白两种前景的实际对比度，避免深色主题下
     * 仍然返回深色文字，导致按钮文字看不清。
     */
    public static int getContrastColor(int backgroundColor) {
        double luminance = relativeLuminance(backgroundColor);
        double whiteContrast = 1.05 / (luminance + 0.05);
        double blackContrast = (luminance + 0.05) / 0.05;
        return whiteContrast >= blackContrast ? Color.WHITE : Color.BLACK;
    }

    /**
     * 应用主题色到填充按钮，并同步文字和图标对比色。
     */
    public static void applyPrimaryButton(com.google.android.material.button.MaterialButton button) {
        if (button == null) return;
        int color = getThemeColor();
        int contrast = getContrastColor(color);
        button.setBackgroundTintList(ColorStateList.valueOf(color));
        button.setTextColor(contrast);
        button.setIconTint(ColorStateList.valueOf(contrast));
    }

    /**
     * 应用主题色到「强调（tonal）」按钮：淡主题底 + 主题色文字和图标。
     *
     * <p>tonal 按钮默认取的是主题里静态的 colorSecondaryContainer，
     * 用户换主题色后不会跟着变，所以这里按当前主题色重刷一遍。</p>
     */
    public static void applyTonalButton(com.google.android.material.button.MaterialButton button) {
        if (button == null) return;
        int accent = getAccessibleThemeColor(button.getContext());
        int background = blendColorWithBase(accent,
                isDarkTheme() ? 0xFF1D2124 : 0xFFFFFFFF,
                isDarkTheme() ? 60 : 34);
        button.setBackgroundTintList(ColorStateList.valueOf(background));
        button.setTextColor(accent);
        button.setIconTint(ColorStateList.valueOf(accent));
    }

    /**
     * 应用主题色到「大开关按钮」：开启=主题色实底+反色文字/对勾图标，
     * 关闭=淡主题底+主题色文字/叉号图标。用于自动扫描等开关类设置。
     */
    public static void applyToggleButton(com.google.android.material.button.MaterialButton button,
                                         boolean checked) {
        if (button == null) return;
        if (checked) {
            int color = getThemeColor();
            int contrast = getContrastColor(color);
            button.setBackgroundTintList(ColorStateList.valueOf(color));
            button.setTextColor(contrast);
            button.setIconTint(ColorStateList.valueOf(contrast));
            button.setIconResource(com.networktool.app.R.drawable.ic_check);
        } else {
            int accent = getAccessibleThemeColor(button.getContext());
            int background = blendColorWithBase(accent,
                    isDarkTheme() ? 0xFF1D2124 : 0xFFFFFFFF,
                    isDarkTheme() ? 60 : 34);
            button.setBackgroundTintList(ColorStateList.valueOf(background));
            button.setTextColor(accent);
            button.setIconTint(ColorStateList.valueOf(accent));
            button.setIconResource(com.networktool.app.R.drawable.ic_close);
        }
    }

    /**
     * 输入框跟随主题色：Material3 的 OutlinedBox 默认取主题里静态的 colorPrimary，
     * 用户切换主题色后描边和光标还是旧颜色，所以这里按运行时主题色重刷一遍。
     */
    public static void applyInputTheme(com.google.android.material.textfield.TextInputLayout layout,
                                       Context context) {
        if (layout == null || context == null) return;
        int accent = getAccessibleThemeColor(context);
        int variant = getOnSurfaceVariantColor(context);
        layout.setBoxStrokeColor(accent);
        layout.setHintTextColor(ColorStateList.valueOf(variant));
        layout.setDefaultHintTextColor(ColorStateList.valueOf(variant));
        android.widget.EditText editText = layout.getEditText();
        if (editText != null) {
            applyEditTextTheme(editText, context);
        }
    }

    /**
     * 普通 EditText（不在 TextInputLayout 里）的编辑高亮：文字、hint、光标、选区把手。
     */
    public static void applyEditTextTheme(EditText editText, Context context) {
        if (editText == null || context == null) return;
        int accent = getAccessibleThemeColor(context);
        int onSurface = getOnSurfaceColor(context);
        int variant = getOnSurfaceVariantColor(context);
        editText.setTextColor(onSurface);
        editText.setHintTextColor(variant);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            tintTextHandles(editText, accent);
        }
    }

    /**
     * Switch / MaterialSwitch 跟随主题色：选中轨道用主题色，滑块用对比色；
     * 未选中轨道用容器色、滑块用次要文字色。
     */
    public static void applySwitchTheme(SwitchCompat switchView) {
        if (switchView == null) return;
        Context context = switchView.getContext();
        int accent = getAccessibleThemeColor(context);
        int onAccent = getContrastColor(accent);
        int variant = getOnSurfaceVariantColor(context);
        int trackOff = getSurfaceContainerHighColor(context);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        switchView.setThumbTintList(new ColorStateList(states, new int[]{onAccent, variant}));
        switchView.setTrackTintList(new ColorStateList(states, new int[]{accent, trackOff}));
    }

    /** 头像背景标记：ThemeAccentTinter 看到这个 tag 会重刷成当前主题色 */
    public static final String AVATAR_BG_TAG = "avatar_theme_bg";

    /**
     * 头像圆形背景跟随主题色。头像矢量本身只保留头/身体/状态点，背景由这里画，
     * 换主题色后才能跟着变。
     */
    public static void applyAvatarBackground(ImageView avatar) {
        if (avatar == null) return;
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(getThemeColor());
        avatar.setBackground(background);
        avatar.setTag(AVATAR_BG_TAG);
    }

    /**
     * 把底部弹窗的 sheet 背景强制刷成当前主题的 surface 色。
     *
     * <p>不同页面的 BottomSheetDialog 主题来源可能不同（相机页/普通页），
     * 只靠遍历静态色不够稳；这里直接改 design_bottom_sheet 的填充色，
     * 保证所有底部弹窗背景一致。</p>
     */
    public static void applyBottomSheetSurface(BottomSheetDialog dialog) {
        if (dialog == null) return;
        try {
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet == null) return;
            // 只改填充色，保留 Material 底部弹窗自带的顶部圆角形状。
            // 内容布局不要再铺不透明根背景，否则会盖住圆角。
            setDialogDrawableFill(sheet.getBackground(),
                    getSurfaceColor(sheet.getContext()));
            // 内容根布局可能自己铺了方形背景（历史页面），把 sheet 裁到圆角轮廓，
            // 保证顶部圆角不会被内容盖住。以后新增弹窗也不用逐个记得改根背景。
            sheet.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把 AlertDialog 的窗口背景强制刷成当前主题的 surface 色。
     * 保留原有 MaterialShapeDrawable 的圆角/阴影形状，只改填充色。
     */
    public static void applyAlertDialogSurface(AlertDialog dialog) {
        if (dialog == null) return;
        try {
            Window window = dialog.getWindow();
            if (window == null) return;
            int color = getSurfaceColor(dialog.getContext());
            View decor = window.getDecorView();
            if (decor != null) {
                setDialogDrawableFill(decor.getBackground(), color);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setDialogDrawableFill(Drawable drawable, int color) {
        if (drawable == null) return;
        if (drawable instanceof MaterialShapeDrawable) {
            ((MaterialShapeDrawable) drawable).setFillColor(ColorStateList.valueOf(color));
        } else if (drawable instanceof GradientDrawable) {
            ((GradientDrawable) drawable).setColor(color);
        } else if (drawable instanceof InsetDrawable) {
            setDialogDrawableFill(((InsetDrawable) drawable).getDrawable(), color);
        } else if (drawable instanceof LayerDrawable) {
            LayerDrawable layer = (LayerDrawable) drawable;
            for (int i = 0; i < layer.getNumberOfLayers(); i++) {
                setDialogDrawableFill(layer.getDrawable(i), color);
            }
        }
    }

    /**
     * 光标和选区把手默认取主题里静态的 colorAccent，换主题色后还是旧颜色（常见是默认青色）。
     */
    private static void tintTextHandles(android.widget.EditText editText,
                                        int color) {
        android.graphics.drawable.Drawable cursor = editText.getTextCursorDrawable();
        if (cursor != null) {
            cursor = cursor.mutate();
            cursor.setTint(color);
            editText.setTextCursorDrawable(cursor);
        }
        android.graphics.drawable.Drawable handle = editText.getTextSelectHandle();
        if (handle != null) {
            handle = handle.mutate();
            handle.setTint(color);
            editText.setTextSelectHandle(handle);
        }
        android.graphics.drawable.Drawable handleLeft = editText.getTextSelectHandleLeft();
        if (handleLeft != null) {
            handleLeft = handleLeft.mutate();
            handleLeft.setTint(color);
            editText.setTextSelectHandleLeft(handleLeft);
        }
        android.graphics.drawable.Drawable handleRight = editText.getTextSelectHandleRight();
        if (handleRight != null) {
            handleRight = handleRight.mutate();
            handleRight.setTint(color);
            editText.setTextSelectHandleRight(handleRight);
        }
    }

    /**
     * 单选 / 复选跟随主题色：默认圆环也是主题里的静态色，不重刷会一直是灰紫。
     */
    public static void applyChoiceTheme(android.widget.CompoundButton button, Context context) {
        if (button == null || context == null) return;
        button.setButtonTintList(ColorStateList.valueOf(getAccessibleThemeColor(context)));
        button.setTextColor(getOnSurfaceColor(context));
    }

    /**
     * TabLayout 指示器与选中文字跟随主题色
     */
    public static void applyTabTheme(com.google.android.material.tabs.TabLayout tabLayout,
                                     Context context) {
        if (tabLayout == null || context == null) return;
        int accent = getAccessibleThemeColor(context);
        tabLayout.setSelectedTabIndicatorColor(accent);
        tabLayout.setTabTextColors(getOnSurfaceVariantColor(context), accent);
    }

    /**
     * 黑色视频层上的主题色：抬亮到能在黑底上看清，否则深色主题色会糊成一片。
     */
    public static int getOnVideoThemeColor(Context context) {
        int color = getAdaptiveThemeColor(context);
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[2] < 0.75f) {
            hsv[2] = Math.min(1f, hsv[2] + (0.75f - hsv[2]) * 0.9f);
            color = Color.HSVToColor(hsv);
        }
        return color;
    }

    /**
     * 获取柔和的主题背景色
     */
    public static int getSoftThemeBackground(int alpha) {        return blendColorWithWhite(getThemeColor(), alpha);
    }

    /**
     * 将颜色与白色混合
     */
    public static int blendColorWithWhite(int color, int alpha) {
        return blendColorWithBase(color, 0xFFFFFFFF, alpha);
    }

    /**
     * 将颜色与任意底色混合
     */
    public static int blendColorWithBase(int color, int baseColor, int alpha) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        int br = Color.red(baseColor);
        int bg = Color.green(baseColor);
        int bb = Color.blue(baseColor);
        float factor = alpha / 255.0f;
        int newR = Math.round(br + (r - br) * factor);
        int newG = Math.round(bg + (g - bg) * factor);
        int newB = Math.round(bb + (b - bb) * factor);
        return Color.rgb(
                Math.max(0, Math.min(255, newR)),
                Math.max(0, Math.min(255, newG)),
                Math.max(0, Math.min(255, newB))
        );
    }

    private static boolean isDarkTheme() {
        Configuration config = NetworkToolApplication.getInstance().getResources().getConfiguration();
        return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int getSurfaceBaseColor() {
        return isDarkTheme() ? 0xFF181C1F : 0xFFFFFFFF;
    }

    /**
     * 颜色值转十六进制字符串
     */
    public static String colorToHex(int color) {
        return "#" + Integer.toHexString(color).substring(2).toUpperCase();
    }

    /**
     * 是否为深色模式
     */
    public static boolean isDarkMode(Context context) {
        int nightMode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightMode == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * 获取适合作为小图标/文字/选中态的主题色。
     * 浅色模式下适当加深，深色模式下适当提亮，保证在表面色上有足够对比度。
     */
    public static int getAccessibleThemeColor(Context context) {
        int color = getThemeColor();
        boolean dark = isDarkMode(context);
        for (int i = 0; i < 16; i++) {
            double luminance = relativeLuminance(color);
            if (!dark && luminance <= 0.20) break;
            if (dark && luminance >= 0.35) break;
            float[] hsv = new float[3];
            Color.colorToHSV(color, hsv);
            hsv[2] = dark
                    ? Math.max(0.12f, Math.min(1f, hsv[2] * 1.12f))
                    : Math.max(0.12f, hsv[2] * 0.82f);
            color = Color.HSVToColor(hsv);
        }
        return color;
    }

    /**
     * WCAG 相对亮度
     */
    private static double relativeLuminance(int color) {
        double r = Color.red(color) / 255.0;
        double g = Color.green(color) / 255.0;
        double b = Color.blue(color) / 255.0;
        r = r <= 0.03928 ? r / 12.92 : Math.pow((r + 0.055) / 1.055, 2.4);
        g = g <= 0.03928 ? g / 12.92 : Math.pow((g + 0.055) / 1.055, 2.4);
        b = b <= 0.03928 ? b / 12.92 : Math.pow((b + 0.055) / 1.055, 2.4);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    /**
     * 获取适配深色模式的主题色
     */
    public static int getAdaptiveThemeColor(Context context) {
        int color = getThemeColor();
        if (isDarkMode(context)) {
            return lightenColor(color, 1.1f);
        }
        return color;
    }

    /**
     * 获取页面背景色：白色/深色底上掺入非常淡的主题色。
     *
     * <p>和卡片/弹窗的 {@link #getSurfaceColor(Context)} 分开：页面用更淡的
     * 5% 左右，卡片/弹窗约 9%，既有主题色又不会变成深色大色块。</p>
     */
    public static int getPageBackgroundColor(Context context) {
        int base = isDarkMode(context) ? 0xFF101315 : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 20 : 14);
    }

    /**
     * 获取卡片/气泡/弹窗背景色（白色/深色底 + 很淡的主题色）
     */
    public static int getSurfaceColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 28 : 22);
    }

    /**
     * 内置浏览器专用背景色：浅色纯白、深色纯黑。
     *
     * <p>浏览器要的是网页原色，不跟随应用主题色做调和；标题栏、底部导航栏、
     * 内容区和 WebView 的默认背景都用这个颜色。</p>
     */
    public static int getBrowserBackgroundColor(Context context) {
        return isDarkMode(context) ? Color.BLACK : Color.WHITE;
    }

    /**
     * 获取不掺入主题色的系统表面色，供二级页面状态栏使用
     */
    public static int getSurfaceBaseColor(Context context) {
        return isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
    }

    /**
     * 获取 Chip 背景色（比 Surface 略深）
     */
    public static int getChipSurfaceColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, 38);
    }

    /**
     * 获取次级容器色，用于页面分区、筛选栏背景
     */
    public static int getSurfaceContainerColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 22 : 16);
    }

    /**
     * 获取更明显的容器色
     */
    public static int getSurfaceContainerHighColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 32 : 24);
    }

    /**
     * 获取更淡的容器色（低优先级表面）
     */
    public static int getSurfaceContainerLowColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 12 : 8);
    }

    /**
     * 获取最高优先级容器色（输入框、菜单等）
     */
    public static int getSurfaceContainerHighestColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, isDarkMode(context) ? 38 : 28);
    }

    /**
     * 无参版本，自动适配深色模式
     */
    public static int getSurfaceColor() {
        return blendColorWithBase(getThemeColor(), getSurfaceBaseColor(),
                isDarkTheme() ? 28 : 22);
    }

    /**
     * 无参版本，自动适配深色模式
     */
    public static int getChipSurfaceColor() {
        return blendColorWithBase(getThemeColor(), getSurfaceBaseColor(), 38);
    }

    /**
     * 获取 onSurface 文本色
     */
    public static int getOnSurfaceColor(Context context) {
        return resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurface,
                isDarkMode(context) ? 0xFFE6E9EC : 0xFF171A1C);
    }

    /**
     * 获取 onSurfaceVariant 次要文本色
     */
    public static int getOnSurfaceVariantColor(Context context) {
        return resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant,
                isDarkMode(context) ? 0xFFAAB4BE : 0xFF5B6470);
    }

    /**
     * 获取分割线颜色
     */
    public static int getOutlineVariantColor(Context context) {
        return resolveThemeColor(context, com.google.android.material.R.attr.colorOutlineVariant,
                isDarkMode(context) ? 0xFF3A4248 : 0xFFD8DEE5);
    }


    /**
     * 获取「次要信息徽标」背景色（设备分类标签这类）。
     *
     * <p>不能用 {@link #getChipSurfaceColor}：那是给筛选 Chip 用的，
     * 只有 38/255 的掺色，铺在卡片上几乎和卡片底色一样，
     * 看起来像没有背景（实测两者只差 8/3/5 色阶，肉眼分辨不出来）。</p>
     *
     * <p>这里掺到 84/255，浅色主题下是明显的浅色块，深色主题下是深色块，
     * 再配合 {@link #getBadgeStrokeColor} 的描边和 {@link #getBadgeTextColor}
     * 的文字色，9 种预设主题都能看出标签边界。实测：
     * 底色/卡片 1.17~1.79，描边/卡片 3.09~8.0，文字/底色 4.24~8.4。</p>
     */
    public static int getBadgeSurfaceColor(Context context) {
        int base = isDarkMode(context) ? 0xFF181C1F : 0xFFFFFFFF;
        return blendColorWithBase(getThemeColor(), base, 84);
    }

    /**
     * 获取「次要信息徽标」描边色。
     *
     * <p>直接复用 {@link #getAccessibleThemeColor}：浅色模式会自动把主题色
     * 压暗到能看清的程度，深色模式会自动提亮，不用在调用方各写一套。</p>
     */
    public static int getBadgeStrokeColor(Context context) {
        return getAccessibleThemeColor(context);
    }

    /**
     * 获取「次要信息徽标」文字色。
     *
     * <p>描边用可读性达标的主题色，文字再往背景方向的反面推一点：
     * 浅色模式压暗、深色模式提亮，保证 10sp 的小字也读得清。</p>
     */
    public static int getBadgeTextColor(Context context) {
        int accent = getAccessibleThemeColor(context);
        return isDarkMode(context)
                ? blendColorWithBase(accent, 0xFFFFFFFF, 90)
                : blendColorWithBase(accent, 0xFF000000, 210);
    }

    /**
     * 统一给「筛选型」ChipGroup 上色：未选中背景透明（只留一圈淡描边），
     * 选中时填充主题色。这样切换主题色后所有页面的 chip 都跟着变。
     */
    public static void styleFilterChips(Context context,
                                        com.google.android.material.chip.ChipGroup group) {
        if (context == null || group == null) return;
        try {
            int themeColor = getThemeColor();
            int contrastColor = getContrastColor(themeColor);
            int outline = getOutlineVariantColor(context);
            int uncheckedText = getOnSurfaceVariantColor(context);

            int[][] states = new int[][]{
                    new int[]{android.R.attr.state_checked},
                    new int[]{-android.R.attr.state_checked}
            };
            // 未选中：完全透明；选中：主题色
            android.content.res.ColorStateList background =
                    new android.content.res.ColorStateList(states,
                            new int[]{themeColor, android.graphics.Color.TRANSPARENT});
            android.content.res.ColorStateList text =
                    new android.content.res.ColorStateList(states,
                            new int[]{contrastColor, uncheckedText});
            android.content.res.ColorStateList stroke =
                    new android.content.res.ColorStateList(states,
                            new int[]{themeColor, outline});
            float density = context.getResources().getDisplayMetrics().density;

            for (int i = 0; i < group.getChildCount(); i++) {
                android.view.View child = group.getChildAt(i);
                if (child instanceof com.google.android.material.chip.Chip) {
                    com.google.android.material.chip.Chip chip =
                            (com.google.android.material.chip.Chip) child;
                    chip.setChipBackgroundColor(background);
                    chip.setTextColor(text);
                    chip.setChipStrokeColor(stroke);
                    chip.setChipStrokeWidth(density);
                    chip.setCheckedIconTint(android.content.res.ColorStateList.valueOf(contrastColor));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 统一给「快捷入口型」chip 上色：背景透明 + 淡描边 */
    public static void styleAssistChips(Context context,
                                        com.google.android.material.chip.ChipGroup group) {
        if (context == null || group == null) return;
        try {
            int outline = getOutlineVariantColor(context);
            int textColor = getOnSurfaceVariantColor(context);
            float density = context.getResources().getDisplayMetrics().density;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.view.View child = group.getChildAt(i);
                if (child instanceof com.google.android.material.chip.Chip) {
                    com.google.android.material.chip.Chip chip =
                            (com.google.android.material.chip.Chip) child;
                    chip.setChipBackgroundColor(android.content.res.ColorStateList.valueOf(
                            android.graphics.Color.TRANSPARENT));
                    chip.setChipStrokeColor(android.content.res.ColorStateList.valueOf(outline));
                    chip.setChipStrokeWidth(density);
                    chip.setTextColor(textColor);
                    chip.setChipIconTint(android.content.res.ColorStateList.valueOf(textColor));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 解析主题属性颜色
     */
    private static int resolveThemeColor(Context context, int attr, int fallback) {
        try {
            TypedValue value = new TypedValue();
            if (context.getTheme().resolveAttribute(attr, value, true)) {
                if (value.resourceId != 0) {
                    return ContextCompat.getColor(context, value.resourceId);
                }
                if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT
                        && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                    return value.data;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * 统一设置 MaterialCardView 背景色
     */
    public static void setupResultCard(com.google.android.material.card.MaterialCardView card, Context context) {
        if (card != null) {
            card.setCardBackgroundColor(getSurfaceColor(context));
        }
    }

    /**
     * 成功状态色
     */
    public static int getSuccessColor() {
        return 0xFF2E7D32;
    }

    /**
     * 成功状态色（深色模式使用更亮的绿色）
     */
    public static int getSuccessColor(Context context) {
        return isDarkMode(context) ? 0xFF81C784 : 0xFF2E7D32;
    }

    /**
     * 错误状态色
     */
    public static int getErrorColor() {
        return 0xFFC62828;
    }

    /**
     * 错误状态色（深色模式使用更亮的红色）
     */
    public static int getErrorColor(Context context) {
        return isDarkMode(context) ? 0xFFEF9A9A : 0xFFC62828;
    }
}
