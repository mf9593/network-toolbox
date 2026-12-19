package com.networktool.app.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;

import com.networktool.app.R;
import com.networktool.app.livetv.LiveTvActivity;
import com.networktool.app.activity.tool.AppManagerActivity;
import com.networktool.app.activity.tool.CastActivity;
import com.networktool.app.activity.tool.DnsActivity;
import com.networktool.app.activity.tool.DnsLookupActivity;
import com.networktool.app.activity.tool.DnsReverseActivity;
import com.networktool.app.activity.tool.DomainWhoisActivity;
import com.networktool.app.activity.tool.HttpDebugActivity;
import com.networktool.app.activity.tool.IconConverterActivity;
import com.networktool.app.activity.tool.IpCalculatorActivity;
import com.networktool.app.activity.tool.IpScanActivity;
import com.networktool.app.activity.tool.LanChatActivity;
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
import com.networktool.app.model.ToolItem;

import java.util.ArrayList;
import java.util.List;

/**
 * 工具目录与启动入口（工具页与首页「常用工具」共用）。
 *
 * <p>工具列表、常用收藏的读写、点击启动都集中在这里，
 * 避免工具页和首页各维护一份映射导致图标/标题/跳转不一致。</p>
 */
public final class ToolRegistry {

    /** 工具页偏好（常用/最近使用） */
    public static final String PREFS_NAME = "tools_prefs";
    /** 常用工具集合的 key（换行分隔） */
    public static final String KEY_FAVORITES = "favorite_tools";
    /** 常用工具上限 */
    public static final int MAX_FAVORITES = 10;

    /** 首次安装时预置的「我的常用」默认工具，顺序即展示顺序 */
    public static final String[] DEFAULT_FAVORITES = {
            "Ping", "IP 扫描", "端口扫描", "DNS 优选", "网络测速",
            "局域网聊天", "已保存网络", "IP 计算器", "HTTP 调试", "内置浏览器"
    };

    private ToolRegistry() {
    }

    /** 工具分类 */
    public static class Category {
        public final String title;
        public final List<ToolItem> tools;

        Category(String title, List<ToolItem> tools) {
            this.title = title;
            this.tools = tools;
        }
    }

    /** 构建全部工具分类（每次返回新的列表，ToolItem 可安全复用） */
    public static List<Category> categories() {
        List<Category> categories = new ArrayList<>();

        List<ToolItem> diagnose = new ArrayList<>();
        diagnose.add(tool("Ping", R.drawable.ic_ping, "测试主机连通性与延迟"));
        diagnose.add(tool("端口扫描", R.drawable.ic_port_scan, "检测目标主机的开放端口"));
        diagnose.add(tool("IP 扫描", R.drawable.ic_ip_scan, "发现同一网段内的主机"));
        diagnose.add(tool("路由追踪", R.drawable.ic_traceroute, "查看数据包经过的网络节点"));
        diagnose.add(tool("网络测速", R.drawable.ic_speed, "网页测速与网络延迟"));
        categories.add(new Category("网络诊断", diagnose));

        List<ToolItem> dns = new ArrayList<>();
        dns.add(tool("DNS 优选", R.drawable.ic_dns, "对比公共 DNS 的响应延迟"));
        dns.add(tool("DNS 反查", R.drawable.ic_dns_reverse, "根据 IP 查询关联域名"));
        dns.add(tool("域名解析", R.drawable.ic_net_protocol, "nslookup 域名解析，可指定 DNS"));
        dns.add(tool("域名查询", R.drawable.ic_scan_search, "查询域名 Whois 与注册信息"));
        dns.add(tool("IP 计算器", R.drawable.ic_ipcalculator, "子网掩码与网段计算"));
        categories.add(new Category("域名与 DNS", dns));

        List<ToolItem> wifi = new ArrayList<>();
        wifi.add(tool("导入 WiFi 数据", R.drawable.ic_import, "从文件或文本导入网络数据"));
        wifi.add(tool("导出 WiFi 数据", R.drawable.ic_export, "导出已保存的网络数据"));
        wifi.add(tool("数据库查询", R.drawable.ic_database, "搜索本地 WiFi 密码库"));
        wifi.add(tool("已保存网络", R.drawable.ic_saved_network, "查看系统已保存的网络"));
        wifi.add(tool("局域网聊天", R.drawable.ic_chat, "同一局域网内收发消息"));
        categories.add(new Category("WiFi 与局域网", wifi));

        List<ToolItem> camera = new ArrayList<>();
        camera.add(tool("ONVIF 调试", R.drawable.ic_webcam, "发现并调试 ONVIF 摄像头"));
        camera.add(tool("SADP 调试", R.drawable.ic_cctv, "海康设备发现与配置"));
        camera.add(tool("RTSP 预览", R.drawable.ic_rtsp, "播放 RTSP 视频流"));
        camera.add(tool("RTSP 地址生成器", R.drawable.ic_rtsp, "按品牌模板生成摄像头 RTSP 地址"));
        camera.add(tool("电视直播", R.drawable.ic_live_tv, "加载自定义直播源文件"));
        camera.add(tool("投屏", R.drawable.ic_cast, "投屏图片/视频/直播源到电视"));
        categories.add(new Category("摄像头与流媒体", camera));

        List<ToolItem> web = new ArrayList<>();
        web.add(tool("HTTP 调试", R.drawable.ic_http_debug, "发送 GET/POST 接口请求"));
        web.add(tool("网页调试", R.drawable.ic_web_debug, "抓取并解析网页内容"));
        web.add(tool("内置浏览器", R.drawable.ic_browser, "轻量网页浏览器"));
        categories.add(new Category("Web 与 HTTP", web));

        List<ToolItem> system = new ArrayList<>();
        system.add(tool("应用管理", R.drawable.ic_app_manager, "查看与导出已安装应用"));
        system.add(tool("MAC 地址查询", R.drawable.ic_mac, "查询 MAC 厂商与地址信息"));
        system.add(tool("图标转换", R.drawable.ic_swap, "SVG/PNG 图标格式转换"));
        system.add(tool("超级管理员", R.drawable.ic_key, "常见光猫超级管理员账号密码"));
        categories.add(new Category("系统与实验室", system));

        List<ToolItem> nativeSettings = new ArrayList<>();
        nativeSettings.add(tool("电池优化", R.drawable.ic_battery_optimization,
                "打开系统的电池优化（忽略）设置"));
        // Android 11+ 才有「所有文件访问」这个系统开关，低版本不显示这一项
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            nativeSettings.add(tool("所有文件访问", R.drawable.ic_folder,
                    "打开系统的所有文件访问（MANAGE_EXTERNAL_STORAGE）开关"));
        }
        categories.add(new Category("系统原生设置", nativeSettings));

        return categories;
    }

    private static ToolItem tool(String title, int iconResId, String description) {
        return new ToolItem(title, iconResId, description, null);
    }

    /** 按标题查找工具；找不到返回 null */
    public static ToolItem find(String title) {
        if (title == null) return null;
        for (Category category : categories()) {
            for (ToolItem item : category.tools) {
                if (title.equals(item.getTitle())) return item;
            }
        }
        return null;
    }

    /**
     * 读取工具页的「我的常用」标题列表。
     *
     * <p>首次安装还没写过配置时返回默认常用；用户手动清空则返回空列表。
     * 过滤掉目录里已经不存在的旧条目，最多 {@link #MAX_FAVORITES} 个。</p>
     */
    public static List<String> readFavoriteTitles(Context context) {
        List<String> result = new ArrayList<>();
        if (context == null) return result;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String value = prefs.getString(KEY_FAVORITES, null);
        List<String> raw = new ArrayList<>();
        if (value == null) {
            for (String title : DEFAULT_FAVORITES) raw.add(title);
        } else if (!value.isEmpty()) {
            for (String line : value.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) raw.add(trimmed);
            }
        }
        for (String title : raw) {
            if (result.size() >= MAX_FAVORITES) break;
            if (!result.contains(title) && find(title) != null) {
                result.add(title);
            }
        }
        return result;
    }

    /** 启动工具（工具页与首页共用），失败时提示并返回 false */
    public static boolean open(Context context, String title) {
        if (context == null || title == null) return false;
        try {
            Class<?> target = activityFor(title);
            if (target != null) {
                openActivity(context, target);
                return true;
            }
            switch (title) {
                case "网络测速":
                    UrlOpenHelper.openSpeedTest(context);
                    return true;
                case "内置浏览器":
                    UrlOpenHelper.openBrowser(context);
                    return true;
                case "电池优化":
                    return openBatteryOptimization(context);
                case "所有文件访问":
                    return openAllFilesAccess(context);
                default:
                    Toast.makeText(context, "无法打开该工具", Toast.LENGTH_SHORT).show();
                    return false;
            }
        } catch (Exception e) {
            Toast.makeText(context, "无法打开该工具", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private static Class<?> activityFor(String title) {
        switch (title) {
            case "Ping": return PingActivity.class;
            case "端口扫描": return PortScanActivity.class;
            case "IP 扫描": return IpScanActivity.class;
            case "路由追踪": return TracerouteActivity.class;
            case "DNS 优选": return DnsActivity.class;
            case "DNS 反查": return DnsReverseActivity.class;
            case "域名解析": return DnsLookupActivity.class;
            case "域名查询": return DomainWhoisActivity.class;
            case "IP 计算器": return IpCalculatorActivity.class;
            case "导入 WiFi 数据": return WifiImportActivity.class;
            case "导出 WiFi 数据": return WifiExportActivity.class;
            case "数据库查询": return WifiDatabaseActivity.class;
            case "已保存网络": return SavedNetworkActivity.class;
            case "局域网聊天": return LanChatActivity.class;
            case "ONVIF 调试": return OnvifActivity.class;
            case "SADP 调试": return SadpActivity.class;
            case "RTSP 预览": return RtspPlayerActivity.class;
            case "RTSP 地址生成器": return RtspUrlGeneratorActivity.class;
            case "电视直播": return LiveTvActivity.class;
            case "投屏": return CastActivity.class;
            case "HTTP 调试": return HttpDebugActivity.class;
            case "网页调试": return WebDebugActivity.class;
            case "应用管理": return AppManagerActivity.class;
            case "MAC 地址查询": return MacActivity.class;
            case "图标转换": return IconConverterActivity.class;
            case "超级管理员": return SuperAdminActivity.class;
            default: return null;
        }
    }

    private static void openActivity(Context context, Class<?> target) {
        Intent intent = new Intent(context, target);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    /**
     * 打开系统原生的「电池优化」页面（忽略电池优化列表）。
     * 部分定制系统裁掉了标准页面，按顺序退回应用详情页、系统设置首页。
     */
    private static boolean openBatteryOptimization(Context context) {
        Intent[] candidates = new Intent[]{
                new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + context.getPackageName())),
                new Intent(Settings.ACTION_SETTINGS)
        };
        return tryStart(context, candidates, "无法打开电池优化页面");
    }

    /** 打开系统原生的「所有文件访问」开关页（Android 11+） */
    private static boolean openAllFilesAccess(Context context) {
        Intent[] candidates = new Intent[]{
                new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + context.getPackageName())),
                new Intent(Settings.ACTION_SETTINGS)
        };
        return tryStart(context, candidates, "无法打开所有文件访问页面");
    }

    private static boolean tryStart(Context context, Intent[] candidates, String errorMessage) {
        for (Intent intent : candidates) {
            try {
                if (!(context instanceof Activity)) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                context.startActivity(intent);
                return true;
            } catch (Throwable ignored) {
                // 该 ROM 没有这个页面，继续尝试下一个
            }
        }
        Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show();
        return false;
    }
}
