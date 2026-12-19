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

        List<ToolItem> diagnose = new ArrayList<>();
        diagnose.add(new ToolItem("Ping", R.drawable.ic_ping, "测试主机连通性与延迟", this::onPing));
        diagnose.add(new ToolItem("端口扫描", R.drawable.ic_port_scan, "检测目标主机的开放端口", this::onPortScan));
        diagnose.add(new ToolItem("IP 扫描", R.drawable.ic_ip_scan, "发现同一网段内的主机", this::onIpScan));
        diagnose.add(new ToolItem("路由追踪", R.drawable.ic_traceroute, "查看数据包经过的网络节点", this::onTraceroute));
        diagnose.add(new ToolItem("网络测速", R.drawable.ic_speed, "网页测速与网络延迟", this::onSpeedTest));
        categories.add(new Category("网络诊断", diagnose));

        List<ToolItem> dns = new ArrayList<>();
        dns.add(new ToolItem("DNS 优选", R.drawable.ic_dns, "对比公共 DNS 的响应延迟", this::onDnsOptimize));
        dns.add(new ToolItem("DNS 反查", R.drawable.ic_dns_reverse, "根据 IP 查询关联域名", this::onDnsReverse));
        dns.add(new ToolItem("域名解析", R.drawable.ic_net_protocol, "nslookup 域名解析，可指定 DNS", this::onDnsLookup));
        dns.add(new ToolItem("域名查询", R.drawable.ic_scan_search, "查询域名 Whois 与注册信息", this::onDomainWhois));
        dns.add(new ToolItem("IP 计算器", R.drawable.ic_ipcalculator, "子网掩码与网段计算", this::onIpCalculator));
        categories.add(new Category("域名与 DNS", dns));

        List<ToolItem> wifi = new ArrayList<>();
        wifi.add(new ToolItem("导入 WiFi 数据", R.drawable.ic_import, "从文件或文本导入网络数据", this::onWifiImport));
        wifi.add(new ToolItem("导出 WiFi 数据", R.drawable.ic_export, "导出已保存的网络数据", this::onWifiExport));
        wifi.add(new ToolItem("数据库查询", R.drawable.ic_database, "搜索本地 WiFi 密码库", this::onDatabaseQuery));
        wifi.add(new ToolItem("已保存网络", R.drawable.ic_saved_network, "查看系统已保存的网络", this::onSavedNetwork));
        wifi.add(new ToolItem("局域网聊天", R.drawable.ic_chat, "同一局域网内收发消息", this::onLanChat));
        categories.add(new Category("WiFi 与局域网", wifi));

        List<ToolItem> camera = new ArrayList<>();
        camera.add(new ToolItem("ONVIF 调试", R.drawable.ic_webcam, "发现并调试 ONVIF 摄像头", this::onOnvifConsole));
        camera.add(new ToolItem("SADP 调试", R.drawable.ic_cctv, "海康设备发现与配置", this::onSadpDebug));
        camera.add(new ToolItem("RTSP 预览", R.drawable.ic_rtsp, "播放 RTSP 视频流", this::onRtspPlayer));
        camera.add(new ToolItem("RTSP 地址生成器", R.drawable.ic_rtsp, "按品牌模板生成摄像头 RTSP 地址", this::onRtspGenerator));
        camera.add(new ToolItem("电视直播", R.drawable.ic_live_tv, "加载自定义直播源文件", this::onLiveTv));
        camera.add(new ToolItem("投屏", R.drawable.ic_cast, "投屏图片/视频/直播源到电视", this::onCast));
        categories.add(new Category("摄像头与流媒体", camera));

        List<ToolItem> web = new ArrayList<>();
        web.add(new ToolItem("HTTP 调试", R.drawable.ic_http_debug, "发送 GET/POST 接口请求", this::onHttpDebug));
        web.add(new ToolItem("网页调试", R.drawable.ic_web_debug, "抓取并解析网页内容", this::onWebDebug));
        web.add(new ToolItem("内置浏览器", R.drawable.ic_browser, "轻量网页浏览器", this::onBrowser));
        categories.add(new Category("Web 与 HTTP", web));

        List<ToolItem> system = new ArrayList<>();
        system.add(new ToolItem("应用管理", R.drawable.ic_app_manager, "查看与导出已安装应用", this::onAppManager));
        system.add(new ToolItem("MAC 地址查询", R.drawable.ic_mac, "查询 MAC 厂商与地址信息", this::onMacQuery));
        system.add(new ToolItem("图标转换", R.drawable.ic_swap, "SVG/PNG 图标格式转换", this::onIconConverter));
        system.add(new ToolItem("超级管理员", R.drawable.ic_key, "常见光猫超级管理员账号密码", this::onSuperAdmin));
        categories.add(new Category("系统与实验室", system));

        List<ToolItem> nativeSettings = new ArrayList<>();
        nativeSettings.add(new ToolItem("电池优化", R.drawable.ic_battery_optimization,
                "打开系统的电池优化（忽略）设置", this::onBatteryOptimization));
        // Android 11+ 才有「所有文件访问」这个系统开关，低版本不显示这一项
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            nativeSettings.add(new ToolItem("所有文件访问", R.drawable.ic_folder,
                    "打开系统的所有文件访问（MANAGE_EXTERNAL_STORAGE）开关",
                    this::onAllFilesAccess));
        }
        categories.add(new Category("系统原生设置", nativeSettings));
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
        List<String> actions = new ArrayList<>();
        if (index > 0) actions.add("上移");
        if (index < favorites.size() - 1) actions.add("下移");
        actions.add("移出常用");
        new com.networktool.app.util.ThemedAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    String action = actions.get(which);
                    int current = favorites.indexOf(title);
                    if ("上移".equals(action) && current > 0) {
                        java.util.Collections.swap(favorites, current, current - 1);
                    } else if ("下移".equals(action) && current >= 0
                            && current < favorites.size() - 1) {
                        java.util.Collections.swap(favorites, current, current + 1);
                    } else if ("移出常用".equals(action)) {
                        favorites.remove(title);
                    }
                    saveSet(KEY_FAVORITES, new LinkedHashSet<>(favorites));
                    rebuildList();
                })
                .show();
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
        if (tool.getClickListener() != null) {
            tool.getClickListener().onToolClick(tool);
        }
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

    private void open(Class<?> target) {
        try {
            startActivity(new Intent(requireContext(), target));
        } catch (Exception e) {
            showToast("无法打开该工具");
        }
    }

    private void onWifiImport(ToolItem tool) {
        open(WifiImportActivity.class);
    }

    private void onWifiExport(ToolItem tool) {
        open(WifiExportActivity.class);
    }

    private void onDatabaseQuery(ToolItem tool) {
        open(WifiDatabaseActivity.class);
    }

    private void onSavedNetwork(ToolItem tool) {
        open(SavedNetworkActivity.class);
    }

    private void onSpeedTest(ToolItem tool) {
        // 网络测速并入内置浏览器：打开测速网页（测速模式，菜单可切换测速网站）
        com.networktool.app.util.UrlOpenHelper.openSpeedTest(requireContext());
    }

    private void onSuperAdmin(ToolItem tool) {
        open(SuperAdminActivity.class);
    }

    private void onPing(ToolItem tool) {
        open(PingActivity.class);
    }

    private void onPortScan(ToolItem tool) {
        open(PortScanActivity.class);
    }

    private void onIpScan(ToolItem tool) {
        open(IpScanActivity.class);
    }

    private void onMacQuery(ToolItem tool) {
        open(MacActivity.class);
    }

    private void onDnsOptimize(ToolItem tool) {
        open(DnsActivity.class);
    }

    private void onHttpDebug(ToolItem tool) {
        open(HttpDebugActivity.class);
    }

    private void onWebDebug(ToolItem tool) {
        open(WebDebugActivity.class);
    }

    private void onBrowser(ToolItem tool) {
        com.networktool.app.util.UrlOpenHelper.openBrowser(requireContext());
    }

    private void onRtspGenerator(ToolItem tool) {
        open(RtspUrlGeneratorActivity.class);
    }

    private void onRtspPlayer(ToolItem tool) {
        open(RtspPlayerActivity.class);
    }

    private void onLiveTv(ToolItem tool) {
        open(LiveTvActivity.class);
    }

    private void onCast(ToolItem tool) {
        open(CastActivity.class);
    }

    /**
     * 打开系统原生的「电池优化」页面（忽略电池优化列表）。
     *
     * <p>部分定制系统（MIUI、EMUI 等）裁掉了这个标准页面，按顺序退回应用详情页、
     * 系统设置首页，保证点了一定有反应。</p>
     */
    private void onBatteryOptimization(ToolItem tool) {
        Context context = getContext();
        if (context == null) return;
        String packageName = context.getPackageName();
        android.content.Intent[] candidates = new android.content.Intent[]{
                new android.content.Intent(
                        android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + packageName)),
                new android.content.Intent(android.provider.Settings.ACTION_SETTINGS)
        };
        for (android.content.Intent intent : candidates) {
            try {
                context.startActivity(intent);
                return;
            } catch (Throwable ignored) {
                // 该 ROM 没有这个页面，继续尝试下一个
            }
        }
        Toast.makeText(context, "无法打开电池优化页面", Toast.LENGTH_SHORT).show();
    }

    /**
     * 打开系统原生的「所有文件访问」开关页（MANAGE_EXTERNAL_STORAGE）。
     *
     * <p>Android 11 起才有这个开关。该权限只能跳系统页手动开，App 无法直接弹窗申请。
     * 标准页面被裁掉的 ROM 退回应用详情页、系统设置首页，保证点了一定有反应。</p>
     */
    private void onAllFilesAccess(ToolItem tool) {
        Context context = getContext();
        if (context == null) return;
        String packageName = context.getPackageName();
        android.content.Intent[] candidates = new android.content.Intent[]{
                // 标准「所有文件访问」管理页
                new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                // 退回应用详情页（部分 ROM 在这里也能开存储权限）
                new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + packageName)),
                new android.content.Intent(android.provider.Settings.ACTION_SETTINGS)
        };
        for (android.content.Intent intent : candidates) {
            try {
                context.startActivity(intent);
                return;
            } catch (Throwable ignored) {
                // 该 ROM 没有这个页面，继续尝试下一个
            }
        }
        Toast.makeText(context, "无法打开所有文件访问页面", Toast.LENGTH_SHORT).show();
    }

    private void onAppManager(ToolItem tool) {
        open(AppManagerActivity.class);
    }

    private void onOnvifConsole(ToolItem tool) {
        open(OnvifActivity.class);
    }

    private void onSadpDebug(ToolItem tool) {
        open(SadpActivity.class);
    }

    private void onLanChat(ToolItem tool) {
        open(LanChatActivity.class);
    }

    private void onTraceroute(ToolItem tool) {
        open(TracerouteActivity.class);
    }

    private void onDomainWhois(ToolItem tool) {
        open(DomainWhoisActivity.class);
    }

    private void onDnsReverse(ToolItem tool) {
        open(DnsReverseActivity.class);
    }

    private void onDnsLookup(ToolItem tool) {
        open(DnsLookupActivity.class);
    }

    private void onIpCalculator(ToolItem tool) {
        open(IpCalculatorActivity.class);
    }

    private void onIconConverter(ToolItem tool) {
        open(IconConverterActivity.class);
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
