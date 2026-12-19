package com.networktool.app.fragment;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.textfield.TextInputEditText;
import com.networktool.app.R;
import com.networktool.app.activity.tool.AppManagerActivity;
import com.networktool.app.activity.tool.DnsActivity;
import com.networktool.app.activity.tool.DnsLookupActivity;
import com.networktool.app.activity.tool.DnsReverseActivity;
import com.networktool.app.activity.tool.DomainWhoisActivity;
import com.networktool.app.activity.tool.HttpDebugActivity;
import com.networktool.app.activity.tool.IconConverterActivity;
import com.networktool.app.activity.tool.IpCalculatorActivity;
import com.networktool.app.activity.tool.IpScanActivity;
import com.networktool.app.activity.tool.LanChatActivity;
import com.networktool.app.activity.tool.CastActivity;
import com.networktool.app.livetv.LiveTvActivity;
import com.networktool.app.activity.tool.MacActivity;
import com.networktool.app.activity.tool.OnvifActivity;
import com.networktool.app.activity.tool.PingActivity;
import com.networktool.app.activity.tool.PortScanActivity;
import com.networktool.app.activity.tool.RtspPlayerActivity;
import com.networktool.app.activity.tool.RtspUrlGeneratorActivity;
import com.networktool.app.activity.tool.SadpActivity;
import com.networktool.app.activity.tool.SavedNetworkActivity;
import com.networktool.app.activity.tool.SuperAdminActivity;
import com.networktool.app.activity.tool.TracerouteActivity;
import com.networktool.app.activity.tool.WebDebugActivity;
import com.networktool.app.activity.tool.WifiDatabaseActivity;
import com.networktool.app.activity.tool.WifiExportActivity;
import com.networktool.app.activity.tool.WifiImportActivity;
import com.networktool.app.adapter.ToolAdapter;
import com.networktool.app.model.ToolItem;
import com.networktool.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 工具箱：搜索、分组、最近使用和收藏。
 */
public class ToolsFragment extends Fragment
        implements ToolAdapter.OnToolClickListener, ToolAdapter.OnToolLongClickListener {

    private static final String PREFS_NAME = "tools_prefs";
    private static final String KEY_RECENT = "recent_tools";
    private static final String KEY_FAVORITES = "favorite_tools";
    /** 常用工具上限 */
    private static final int MAX_FAVORITES = 10;

    private RecyclerView recyclerView;
    private TextInputEditText searchEdit;
    private View emptyView;
    private ToolAdapter adapter;
    private SharedPreferences prefs;
    private GridLayoutManager gridLayoutManager;

    private final List<Category> categories = new ArrayList<>();
    private final List<ToolItem> displayItems = new ArrayList<>();
    /** 常用（收藏）工具标题，顺序即展示顺序，最多 {@link #MAX_FAVORITES} 个 */
    private final List<String> favorites = new ArrayList<>();
    /** 顶部「我的常用」横向小卡片容器 */
    private LinearLayout favoriteSection;
    private LinearLayout favoriteStrip;
    private TextView favoriteTitle;
    private TextView favoriteHint;
    private final LinkedHashSet<String> recent = new LinkedHashSet<>();

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_tools, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadStoredSets();
        initViews(view);
        buildCatalog();
        seedDefaultFavorites();
        migrateFavorites();
        migrateFavoritesToTen();
        setupSearch();
        rebuildList();
    }

    /**
     * 老版本预置的「我的常用」里有「路由追踪」，实际使用频率很低。
     * 升级后把它换成「局域网聊天」：同位置替换，不打乱用户自己排的顺序。
     * 只执行一次，用户之后手动改回去不会再被覆盖。
     */
    private void migrateFavorites() {
        if (prefs == null) return;
        final String key = "migrated_traceroute_to_lanchat";
        if (prefs.getBoolean(key, false)) return;
        boolean changed = false;
        int index = favorites.indexOf("路由追踪");
        if (index >= 0 && findTool("局域网聊天") != null
                && !favorites.contains("局域网聊天")) {
            favorites.set(index, "局域网聊天");
            saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
            changed = true;
        }
        prefs.edit().putBoolean(key, true).apply();
        if (changed) renderFavoriteStrip(true);
    }

    private void initViews(View view) {
        recyclerView = view.findViewById(R.id.recyclerView);
        searchEdit = view.findViewById(R.id.searchEdit);
        emptyView = view.findViewById(R.id.emptyView);
        favoriteSection = view.findViewById(R.id.favoriteSection);
        favoriteStrip = view.findViewById(R.id.favoriteStrip);
        favoriteTitle = view.findViewById(R.id.favoriteTitle);
        favoriteHint = view.findViewById(R.id.favoriteHint);
        applySearchTheme(view);

        gridLayoutManager = new GridLayoutManager(requireContext(), toolGridSpanCount());
        gridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position < 0 || position >= displayItems.size()) {
                    return gridLayoutManager.getSpanCount();
                }
                return displayItems.get(position).isHeader()
                        ? gridLayoutManager.getSpanCount() : 1;
            }
        });
        recyclerView.setLayoutManager(gridLayoutManager);

        adapter = new ToolAdapter(new ArrayList<>(), this);
        adapter.setOnToolLongClickListener(this);
        recyclerView.setAdapter(adapter);
    }

    /**
     * 让搜索框的描边/提示/光标/选中高亮都跟随当前主题色。
     *
     * <p>XML 里的 ?attr/colorPrimary 只在主题创建时解析一次，用户切换主题色后
     * 不会自动更新，所以这里用代码重新设置一遍，并且区分聚焦/未聚焦两种状态。</p>
     */
    private void applySearchTheme(View view) {
        try {
            if (!isAdded()) return;
            Context context = requireContext();
            int accent = ThemeManager.getAccessibleThemeColor(context);
            int outline = ThemeManager.getOnSurfaceVariantColor(context);
            int onSurfaceVariant = ThemeManager.getOnSurfaceVariantColor(context);

            com.google.android.material.textfield.TextInputLayout layout =
                    view.findViewById(R.id.searchLayout);
            if (layout != null) {
                // 聚焦时用主题色描边，未聚焦用淡描边
                int[][] states = new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{}
                };
                layout.setBoxStrokeColorStateList(new android.content.res.ColorStateList(
                        states, new int[]{accent, outline}));
                // 提示文字：聚焦时主题色，其余时候次级文字色
                layout.setHintTextColor(new android.content.res.ColorStateList(
                        states, new int[]{accent, onSurfaceVariant}));
                layout.setStartIconTintList(android.content.res.ColorStateList.valueOf(accent));
                layout.setEndIconTintList(android.content.res.ColorStateList.valueOf(accent));
            }

            if (searchEdit != null) {
                searchEdit.setTextColor(ThemeManager.getOnSurfaceColor(context));
                searchEdit.setHintTextColor(onSurfaceVariant);
                // 长按选中的高亮色
                searchEdit.setHighlightColor((accent & 0x00FFFFFF) | 0x33000000);
                applyCursorColor(searchEdit, accent);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 光标颜色跟随主题色（Android 10 及以上可直接取到光标 drawable） */
    private void applyCursorColor(android.widget.EditText editText, int color) {
        try {
            if (editText == null) return;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                android.graphics.drawable.Drawable cursor = editText.getTextCursorDrawable();
                if (cursor != null) {
                    cursor = cursor.mutate();
                    cursor.setTint(color);
                    editText.setTextCursorDrawable(cursor);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private int toolGridSpanCount() {
        int widthDp = getResources().getConfiguration().screenWidthDp;
        if (widthDp >= 900) return 4;
        if (widthDp >= 600) return 3;
        return 2;
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (gridLayoutManager != null) {
            int spanCount = toolGridSpanCount();
            if (spanCount != gridLayoutManager.getSpanCount()) {
                gridLayoutManager.setSpanCount(spanCount);
                adapter.notifyDataSetChanged();
            }
        }
    }

    private void setupSearch() {
        if (searchEdit == null) return;
        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                rebuildList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void buildCatalog() {
        categories.clear();
        for (com.networktool.app.util.ToolRegistry.Category category
                : com.networktool.app.util.ToolRegistry.categories()) {
            categories.add(new Category(category.title, category.tools));
        }
    }

    private void rebuildList() {
        if (adapter == null) return;
        String query = searchEdit == null ? "" : searchEdit.getText().toString().trim().toLowerCase(Locale.CHINA);
        List<ToolItem> output = new ArrayList<>();

        if (query.isEmpty()) {
            // 常用工具在顶部以横向小卡片单独展示，网格里保持完整分类
            for (Category category : categories) {
                if (category.tools.isEmpty()) continue;
                output.add(ToolItem.header(category.title));
                output.addAll(category.tools);
            }
        } else {
            for (Category category : categories) {
                List<ToolItem> matched = new ArrayList<>();
                for (ToolItem tool : category.tools) {
                    if (matches(tool, query)) {
                        matched.add(tool);
                    }
                }
                if (!matched.isEmpty()) {
                    output.add(ToolItem.header(category.title));
                    output.addAll(matched);
                }
            }
        }

        renderFavoriteStrip(query.isEmpty());

        displayItems.clear();
        displayItems.addAll(output);
        adapter.setItems(output);
        adapter.setFavorites(new LinkedHashSet<>(favorites));
        if (emptyView != null) {
            emptyView.setVisibility(output.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /** 首次安装时预置的「我的常用」默认工具，顺序即展示顺序 */
    private static final String[] DEFAULT_FAVORITES = {
            "Ping", "IP 扫描", "端口扫描", "DNS 优选", "网络测速",
            "局域网聊天", "已保存网络", "IP 计算器", "HTTP 调试", "内置浏览器"
    };

    /** 首次安装时给「我的常用」预置高频工具，避免一片空白；预置到上限 10 个 */
    private void seedDefaultFavorites() {
        if (prefs == null || prefs.contains(KEY_FAVORITES)) return;
        for (String title : DEFAULT_FAVORITES) {
            if (favorites.size() >= MAX_FAVORITES) break;
            if (findTool(title) != null && !favorites.contains(title)) {
                favorites.add(title);
            }
        }
        saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
    }

    /**
     * 老版本只预置 5 个常用工具，升级后补到 10 个。
     * 只往后追加、不打乱用户已有顺序，也不会覆盖用户手动调过的排序；
     * 已经有 10 个时什么也不做。只执行一次，之后用户删掉哪个都不会被重新塞回来。
     */
    private void migrateFavoritesToTen() {
        if (prefs == null) return;
        final String key = "migrated_favorites_to_ten";
        if (prefs.getBoolean(key, false)) return;
        boolean changed = false;
        for (String title : DEFAULT_FAVORITES) {
            if (favorites.size() >= MAX_FAVORITES) break;
            if (findTool(title) != null && !favorites.contains(title)) {
                favorites.add(title);
                changed = true;
            }
        }
        if (changed) {
            saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
        }
        prefs.edit().putBoolean(key, true).apply();
        if (changed) renderFavoriteStrip(true);
    }

    /** 渲染顶部「我的常用」横向小卡片；搜索时隐藏，避免占用结果区域 */
    private void renderFavoriteStrip(boolean show) {
        if (favoriteSection == null || favoriteStrip == null) return;
        favoriteStrip.removeAllViews();
        if (!show || favorites.isEmpty()) {
            favoriteSection.setVisibility(View.GONE);
            return;
        }
        favoriteSection.setVisibility(View.VISIBLE);
        if (favoriteTitle != null) {
            favoriteTitle.setText("我的常用 · " + favorites.size() + "/" + MAX_FAVORITES);
            // 用主题的正文色（浅色主题下为黑色），深色主题下自动变浅，避免不可读
            favoriteTitle.setTextColor(ThemeManager.getOnSurfaceColor(requireContext()));
        }
        if (favoriteHint != null) {
            favoriteHint.setText(favorites.size() >= MAX_FAVORITES
                    ? "长按可调整" : "长按可调整 · 还能加 "
                            + (MAX_FAVORITES - favorites.size()) + " 个");
        }

        for (String title : favorites) {
            ToolItem tool = findTool(title);
            if (tool == null) continue;
            favoriteStrip.addView(buildFavoriteCard(tool));
        }
    }

    /** 单张常用小卡片：图标在上、名称在下，点击进入工具，长按弹出调整菜单 */
    private View buildFavoriteCard(ToolItem tool) {
        Context context = requireContext();
        com.google.android.material.card.MaterialCardView card =
                new com.google.android.material.card.MaterialCardView(context);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                dpToPx(78), LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.setMarginEnd(dpToPx(8));
        card.setLayoutParams(cardParams);
        card.setRadius(dpToPx(14));
        card.setCardElevation(0f);
        card.setStrokeWidth(dpToPx(1));
        // 描边用低透明度前景色，浅色/深色主题都协调
        card.setStrokeColor((ThemeManager.getOnSurfaceVariantColor(context) & 0x00FFFFFF) | 0x33000000);
        card.setCardBackgroundColor(ThemeManager.getSurfaceColor(context));
        card.setClickable(true);
        card.setFocusable(true);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        content.setPadding(dpToPx(8), dpToPx(10), dpToPx(8), dpToPx(10));

        ImageView icon = new ImageView(context);
        LinearLayout.LayoutParams iconParams =
                new LinearLayout.LayoutParams(dpToPx(22), dpToPx(22));
        icon.setLayoutParams(iconParams);
        icon.setImageResource(tool.getIconResId());
        icon.setColorFilter(ThemeManager.getAccessibleThemeColor(context),
                android.graphics.PorterDuff.Mode.SRC_IN);
        content.addView(icon);

        TextView name = new TextView(context);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nameParams.topMargin = dpToPx(6);
        name.setLayoutParams(nameParams);
        name.setText(tool.getTitle());
        name.setTextSize(11f);
        name.setGravity(android.view.Gravity.CENTER);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTextColor(ThemeManager.getOnSurfaceVariantColor(context));
        content.addView(name);

        card.addView(content);
        card.setOnClickListener(v -> onToolClick(tool));
        card.setOnLongClickListener(v -> {
            showFavoriteActions(tool.getTitle());
            return true;
        });
        return card;
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    /** 常用区条目的长按菜单：上移 / 下移 / 移出常用 */
    private void showFavoriteActions(String title) {
        if (title == null) return;
        int index = favorites.indexOf(title);
        if (index < 0) return;
        List<com.networktool.app.adapter.ScanOptionAdapter.Option> options = new ArrayList<>();
        if (index > 0) options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("up",
                "上移", "在常用区排到前一位"));
        if (index < favorites.size() - 1) options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("down",
                "下移", "在常用区排到后一位"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("remove",
                "移出常用", "从常用区移除，工具仍在列表里"));
        com.networktool.app.util.OptionSheets.show(requireContext(), title, "常用工具操作",
                options, null, option -> {
                    int current = favorites.indexOf(title);
                    if ("up".equals(option.key) && current > 0) {
                        java.util.Collections.swap(favorites, current, current - 1);
                    } else if ("down".equals(option.key) && current >= 0
                            && current < favorites.size() - 1) {
                        java.util.Collections.swap(favorites, current, current + 1);
                    } else if ("remove".equals(option.key)) {
                        favorites.remove(title);
                    }
                    saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
                    rebuildList();
                });
    }

    private boolean matches(ToolItem tool, String query) {
        String title = tool.getTitle() == null ? "" : tool.getTitle().toLowerCase(Locale.CHINA);
        String desc = tool.getDescription() == null ? "" : tool.getDescription().toLowerCase(Locale.CHINA);
        return title.contains(query) || desc.contains(query);
    }

    private ToolItem findTool(String title) {
        if (title == null) return null;
        for (Category category : categories) {
            for (ToolItem tool : category.tools) {
                if (title.equals(tool.getTitle())) {
                    return tool;
                }
            }
        }
        return null;
    }

    @Override
    public void onToolClick(ToolItem tool) {
        if (tool == null) return;
        recordRecent(tool.getTitle());
        com.networktool.app.util.ToolRegistry.open(requireContext(), tool.getTitle());
    }

    @Override
    public void onToolLongClick(ToolItem tool) {
        if (tool == null) return;
        String title = tool.getTitle();
        if (favorites.contains(title)) {
            favorites.remove(title);
            showToast("已移出常用：" + title);
        } else {
            if (favorites.size() >= MAX_FAVORITES) {
                showToast("常用最多 " + MAX_FAVORITES + " 个，先在「我的常用」里移出一个");
                return;
            }
            favorites.add(title);
            showToast("已加入常用：" + title);
        }
        saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
        rebuildList();
    }

    private void recordRecent(String title) {
        if (title == null) return;
        List<String> ordered = new ArrayList<>(recent);
        ordered.remove(title);
        ordered.add(0, title);
        while (ordered.size() > 5) {
            ordered.remove(ordered.size() - 1);
        }
        recent.clear();
        recent.addAll(ordered);
        saveSet(KEY_RECENT, recent);
    }

    private void loadStoredSets() {
        favorites.clear();
        favorites.addAll(loadSet(KEY_FAVORITES));
        recent.clear();
        recent.addAll(loadSet(KEY_RECENT));
    }

    private List<String> loadSet(String key) {
        List<String> result = new ArrayList<>();
        String value = prefs == null ? "" : prefs.getString(key, "");
        if (value == null || value.isEmpty()) return result;
        for (String line : value.split("\n")) {
            if (!line.trim().isEmpty()) {
                result.add(line.trim());
            }
        }
        return result;
    }

    private void saveSet(String key, LinkedHashSet<String> set) {
        if (prefs == null) return;
        StringBuilder builder = new StringBuilder();
        for (String value : set) {
            if (builder.length() > 0) builder.append('\n');
            builder.append(value);
        }
        prefs.edit().putString(key, builder.toString()).apply();
    }

    private void showToast(String message) {
        try {
            if (isAdded()) {
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // 主题色可能在别的页面被改过，回到工具页时重新套用一遍
        if (getView() != null) {
            applySearchTheme(getView());
            // 布局里写死的强调色也换成本地主题色
            com.networktool.app.util.ThemeAccentTinter.apply(getView());
        }
        if (adapter != null) {
            rebuildList();
        }
    }

    private static class Category {
        final String title;
        final List<ToolItem> tools;

        Category(String title, List<ToolItem> tools) {
            this.title = title;
            this.tools = tools;
        }
    }
}
