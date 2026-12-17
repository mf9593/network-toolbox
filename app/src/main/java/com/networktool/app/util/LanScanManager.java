package com.networktool.app.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.networktool.app.util.ScanSpeedConfig;
import com.networktool.app.model.DeviceInfo;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 局域网设备扫描管理器（优化版 - 防闪退）
 * 
 * 优化策略：
 * 1. 使用单一线程池，所有任务排队执行
 * 2. 发现服务分批启动，避免同时创建大量Socket
 * 3. 所有Socket操作都有完善的异常处理
 * 4. 使用 try-with-resources 自动关闭资源
 */
public class LanScanManager {
    
    private static final String TAG = "LanScanManager";

    // 扫描模式
    public static final String MODE_ACTIVE = "active";
    public static final String MODE_PASSIVE = "passive";
    public static final String MODE_QUIET = "quiet";

    // 扫描速度配置（秒）
    public static final long DISCOVERY_TIME_FAST = 3;
    public static final long DISCOVERY_TIME_STANDARD = 5;
    public static final long DISCOVERY_TIME_SLOW = 10;
    
    // 设备名称与排序优先级（数字越小优先级越高，越靠前显示）
    // mDNS > NetBIOS > 路由器 > SADP > SSDP > ARP/UDP广播 > HTTP/Ping > ONVIF
    // 说明：mDNS 由设备自身广播、名称最准确，故置顶；
    //      ONVIF 通常返回「【ONVIF】摄像头」这类占位标题，故置底，仅作兜底。
    public static final int PRIORITY_MDNS = 1;
    public static final int PRIORITY_NETBIOS = 2;
    public static final int PRIORITY_ROUTER = 3;
    public static final int PRIORITY_SADP = 4;
    public static final int PRIORITY_SSDP = 5;
    public static final int PRIORITY_ARP = 6;
    public static final int PRIORITY_UDP = 7;
    public static final int PRIORITY_HTTP = 8;
    public static final int PRIORITY_PING = 9;
    public static final int PRIORITY_IPV6 = 10;
    public static final int PRIORITY_SERVICE = 11;
    public static final int PRIORITY_ONVIF = 12;
    /** WS-Discovery 发现的非 ONVIF 设备（如 Windows 电脑） */
    public static final int PRIORITY_WSD = 13;

    private static final java.util.Map<Integer, String> PROTOCOL_LABELS = new java.util.HashMap<>();
    static {
        PROTOCOL_LABELS.put(PRIORITY_ONVIF, "ONVIF");
        PROTOCOL_LABELS.put(PRIORITY_WSD, "WSD");
        PROTOCOL_LABELS.put(PRIORITY_SADP, "SADP");
        PROTOCOL_LABELS.put(PRIORITY_ROUTER, "路由器");
        PROTOCOL_LABELS.put(PRIORITY_SSDP, "SSDP");
        PROTOCOL_LABELS.put(PRIORITY_MDNS, "mDNS");
        PROTOCOL_LABELS.put(PRIORITY_NETBIOS, "NetBIOS");
        PROTOCOL_LABELS.put(PRIORITY_ARP, "ARP表");
        PROTOCOL_LABELS.put(PRIORITY_UDP, "UDP广播");
        PROTOCOL_LABELS.put(PRIORITY_HTTP, "HTTP");
        PROTOCOL_LABELS.put(PRIORITY_PING, "Ping探测");
        PROTOCOL_LABELS.put(PRIORITY_IPV6, "IPv6");
        PROTOCOL_LABELS.put(PRIORITY_SERVICE, "端口探测");
    }
    
    // 上下文和配置
    private final Context context;
    private final String gateway;
    private final String subnetPrefix;
    /** 本次扫描的目标主机地址（按真实子网掩码推导，/16~/23 的网段也能覆盖到） */
    private final List<String> targetHosts = new ArrayList<>();
    private String scanSpeed;
    private String scanMode;
    private long discoveryTime;
    
    // 线程管理 - 使用多线程池，提高扫描效率
    private ExecutorService executorService;
    private ExecutorService pingExecutor;      // Ping专用线程池
    private ExecutorService httpExecutor;      // HTTP专用线程池
    private Handler mainHandler;
    private volatile boolean isScanning = false;
    
    // 设备列表和名称缓存
    private final List<DeviceInfo> deviceList = new ArrayList<>();

    /** 最近一次扫描到的设备快照，供主页「局域网设备」直接展示，避免重复扫描 */
    private static volatile List<DeviceInfo> cachedDevices = new ArrayList<>();

    /**
     * 快照变化监听：设备页是边扫边出设备的（一次扫描要十几秒），
     * 主页的「局域网设备」数量靠它实时跟随，而不是等 5 秒轮询。
     */
    public interface OnSnapshotChangedListener {
        void onSnapshotChanged(List<DeviceInfo> devices);
    }

    private static final java.util.List<OnSnapshotChangedListener> snapshotListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addSnapshotListener(OnSnapshotChangedListener listener) {
        if (listener != null && !snapshotListeners.contains(listener)) {
            snapshotListeners.add(listener);
        }
    }

    public static void removeSnapshotListener(OnSnapshotChangedListener listener) {
        if (listener != null) {
            snapshotListeners.remove(listener);
        }
    }

    private static void notifySnapshotChanged(List<DeviceInfo> devices) {
        if (snapshotListeners.isEmpty()) return;
        List<DeviceInfo> copy = (devices == null)
                ? new ArrayList<>() : new ArrayList<>(devices);
        for (OnSnapshotChangedListener listener : snapshotListeners) {
            try {
                listener.onSnapshotChanged(copy);
            } catch (Throwable ignored) {
            }
        }
    }

    private static final String PREF_SCAN_CACHE = "lan_scan_cache";
    /** 上一次落盘的快照指纹，避免每次刷新都写盘 */
    private static String lastSnapshotSignature;
    private static final String KEY_SCAN_CACHE = "devices";

    /**
     * 取上次扫描到的设备快照（可能为空：从未扫描过）
     */
    public static List<DeviceInfo> getCachedDevices() {
        return new ArrayList<>(cachedDevices);
    }

    /**
     * 设备页把「当前展示的列表」同步给主页快照。
     * 设备页会对标题做本地识别（路由器网关、本机设备、路由器品牌等），
     * 主页直接读快照才能和设备页保持一致；标题或描述变化时顺带落盘。
     */
    public static void syncCachedDevices(Context context, List<DeviceInfo> devices) {
        if (devices == null) return;
        List<DeviceInfo> snapshot = new ArrayList<>(devices);
        StringBuilder signature = new StringBuilder();
        for (DeviceInfo device : snapshot) {
            signature.append(device.getIp()).append('#')
                    .append(device.getTitle()).append('#')
                    .append(device.getDescription()).append('#')
                    .append(device.getWebHost()).append(';');
        }
        cachedDevices = snapshot;
        // 先通知：设备页边扫边加设备，主页要立刻跟着变；
        // 下面的「指纹没变就不落盘」只是省写盘，不能挡住通知
        notifySnapshotChanged(snapshot);
        if (signature.toString().equals(lastSnapshotSignature)) {
            return;
        }
        lastSnapshotSignature = signature.toString();
        persistDevices(context, snapshot);
    }

    /** 把扫描结果落到 SharedPreferences，进程重启后主页仍能显示上次扫描结果 */
    private void persistCachedDevices() {
        persistDevices(context, deviceList);
    }

    private static void persistDevices(Context context, List<DeviceInfo> devices) {
        if (context == null || devices == null) return;
        try {
            org.json.JSONArray array = new org.json.JSONArray();
            for (DeviceInfo device : devices) {
                org.json.JSONObject item = new org.json.JSONObject();
                item.put("ip", device.getIp());
                item.put("title", device.getTitle());
                item.put("desc", device.getDescription());
                item.put("icon", device.getIconType());
                item.put("webHost", device.getWebHost());
                array.put(item);
            }
            context.getSharedPreferences(PREF_SCAN_CACHE, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SCAN_CACHE, array.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 读取上次扫描结果的持久化快照 */
    public static List<DeviceInfo> loadPersistedDevices(Context context) {
        List<DeviceInfo> list = new ArrayList<>();
        if (context == null) return list;
        try {
            String json = context.getSharedPreferences(PREF_SCAN_CACHE, Context.MODE_PRIVATE)
                    .getString(KEY_SCAN_CACHE, null);
            if (json == null || json.isEmpty()) return list;
            org.json.JSONArray array = new org.json.JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.getJSONObject(i);
                DeviceInfo device = new DeviceInfo();
                device.setIp(item.optString("ip"));
                device.setTitle(item.optString("title"));
                device.setDescription(item.optString("desc"));
                device.setIconType(item.optInt("icon"));
                device.setWebHost(item.optString("webHost"));
                list.add(device);
            }
        } catch (Exception ignored) {
        }
        return list;
    }
    private final Map<String, String> deviceNames = new HashMap<>();
    private final Map<String, Integer> devicePriorities = new HashMap<>();
    private final Map<String, Boolean> scannedIps = new HashMap<>();
    /** 协议名 → 标题优先级权重（越小越优先，来自用户在设置里的排序） */
    private final Map<String, Integer> protocolRanks = new HashMap<>();
    
    // 路由器列表
    private final List<RouterInfo> routerList = new ArrayList<>();
    
    /**
     * 路由器信息
     */
    public static class RouterInfo {
        public String brand;
        public String link;
        
        public RouterInfo(String brand, String link) {
            this.brand = brand;
            this.link = link;
        }
    }
    
    // 回调
    private OnScanListener listener;
    
    public interface OnScanListener {
        void onDeviceFound(DeviceInfo device);
        void onDeviceUpdated(DeviceInfo device);
        void onProgress(String status, int progress, int total);
        void onScanComplete(int deviceCount);
        void onError(String error);
    }
    
    public LanScanManager(Context context, String gateway, OnScanListener listener) {
        this(context, gateway, null, listener);
    }

    /**
     * @param localIp 本机 IPv4 地址。优先用本机地址推导 /24 网段，
     *                避免网关与设备不在同一 /24 时扫错网段。
     */
    public LanScanManager(Context context, String gateway, String localIp,
                          OnScanListener listener) {
        this.context = context.getApplicationContext(); // 使用Application Context防止内存泄漏
        this.gateway = gateway;
        this.listener = listener;
        this.mainHandler = new Handler(Looper.getMainLooper());

        // 优先使用本机 IPv4 推导子网，网关地址仅作为兜底
        String addressForSubnet = isValidIpv4(localIp) ? localIp : gateway;
        if (isValidIpv4(addressForSubnet)) {
            int lastDot = addressForSubnet.lastIndexOf(".");
            this.subnetPrefix = addressForSubnet.substring(0, lastDot + 1);
        } else {
            this.subnetPrefix = "192.168.1.";
        }

        buildTargetHosts(isValidIpv4(localIp) ? localIp : gateway);

        loadScanSpeed();
        loadScanMode();
        loadRouterList();
        loadTitlePriorities();
    }

    /** 读取用户配置的标题优先级（扫描期间不变，避免每次设备更新都读 SharedPreferences） */
    private void loadTitlePriorities() {
        protocolRanks.clear();
        java.util.List<String> order = TitlePriorityConfig.getOrder(context);
        for (int i = 0; i < order.size(); i++) {
            protocolRanks.put(order.get(i), i);
        }
    }

    /**
     * 按本机 IP 的真实子网掩码生成扫描目标。
     *
     * <p>以前固定扫 xxx.xxx.xxx.1~255，遇到 /23、/22 这类网段（例如 192.168.0.0/23）
     * 就会漏掉另一半地址段里的设备，有线网络尤其明显。现在优先按掩码枚举主机，
     * 主机数超过上限（1024）时退回只扫本机所在 /24，避免扫描过久。</p>
     */
    private void buildTargetHosts(String localIp) {
        targetHosts.clear();
        int prefixLength = 24;
        long ipValue = ipToLong(localIp);
        if (ipValue > 0) {
            prefixLength = prefixLengthForIp(localIp);
        }
        int hostBits = 32 - prefixLength;
        long hostCount = hostBits >= 0 ? (1L << hostBits) - 2 : 254;
        if (hostBits < 0 || hostCount <= 0 || hostCount > 1024) {
            // 掩码过大（如 /16）或拿不到掩码：只扫本机所在 /24
            String prefix = isValidIpv4(localIp)
                    ? localIp.substring(0, localIp.lastIndexOf('.') + 1)
                    : subnetPrefix;
            for (int i = 1; i <= 254; i++) {
                targetHosts.add(prefix + i);
            }
            return;
        }
        long mask = prefixLength == 0 ? 0 : (0xFFFFFFFFL << hostBits) & 0xFFFFFFFFL;
        long network = ipValue & mask;
        for (long i = 1; i <= hostCount; i++) {
            targetHosts.add(longToIp(network + i));
        }
    }

    /**
     * 追加一个额外扫描网段（例如通过路由器可以访问到的上级网段）。
     *
     * <p>广播/多播过不了路由器，但 Ping、TCP 单播可以路由过去，
     * 所以把目标主机直接加进扫描列表即可，本网段的发现流程不受影响。</p>
     *
     * @param subnetOrIp 形如 "192.168.1.0/24" 或 "192.168.1.1"（按 /24 处理）
     * @return 实际新增的主机数量
     */
    public int addExtraSubnet(String subnetOrIp) {
        if (subnetOrIp == null) return 0;
        String value = subnetOrIp.trim();
        int slash = value.indexOf('/');
        if (slash > 0) value = value.substring(0, slash);
        String[] parts = value.split("\\.");
        if (parts.length < 3) return 0;
        String prefix;
        try {
            for (int i = 0; i < 3; i++) {
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) return 0;
            }
            prefix = parts[0] + "." + parts[1] + "." + parts[2] + ".";
        } catch (NumberFormatException e) {
            return 0;
        }
        int added = 0;
        for (int i = 1; i <= 254; i++) {
            String host = prefix + i;
            if (!targetHosts.contains(host)) {
                targetHosts.add(host);
                added++;
            }
        }
        return added;
    }

    /** 找到本机地址对应的子网掩码前缀长度（拿不到就按 /24） */
    private static int prefixLengthForIp(String localIp) {
        try {
            java.util.Enumeration<java.net.NetworkInterface> interfaces =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                java.net.NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;
                for (java.net.InterfaceAddress address : networkInterface.getInterfaceAddresses()) {
                    java.net.InetAddress inetAddress = address.getAddress();
                    if (inetAddress instanceof java.net.Inet4Address
                            && localIp.equals(inetAddress.getHostAddress())) {
                        int prefix = address.getNetworkPrefixLength();
                        if (prefix > 0 && prefix <= 32) return prefix;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return 24;
    }

    private long ipToLong(String ip) {
        if (!isValidIpv4(ip)) return -1;
        String[] parts = ip.split("\\.");
        long value = 0;
        for (String part : parts) {
            value = (value << 8) | (Integer.parseInt(part) & 0xFF);
        }
        return value;
    }

    private String longToIp(long value) {
        return ((value >> 24) & 0xFF) + "." + ((value >> 16) & 0xFF) + "."
                + ((value >> 8) & 0xFF) + "." + (value & 0xFF);
    }

    private boolean isValidIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        for (String part : parts) {
            try {
                int value = Integer.parseInt(part);
                if (value < 0 || value > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }
    
    /**
     * 加载扫描速度配置
     */
    private void loadScanSpeed() {
        scanSpeed = ScanSpeedConfig.getScanSpeed(context);
        switch (scanSpeed) {
            case ScanSpeedConfig.SPEED_FAST:
                discoveryTime = DISCOVERY_TIME_FAST;
                break;
            case ScanSpeedConfig.SPEED_SLOW:
                discoveryTime = DISCOVERY_TIME_SLOW;
                break;
            default:
                discoveryTime = DISCOVERY_TIME_STANDARD;
                break;
        }
    }
    
    /**
     * 加载扫描模式配置
     */
    private void loadScanMode() {
        String mode = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                .getString("scan_mode", MODE_ACTIVE);
        if (mode == null || (!mode.equals(MODE_ACTIVE) && !mode.equals(MODE_PASSIVE) && !mode.equals(MODE_QUIET))) {
            scanMode = MODE_ACTIVE;
        } else {
            scanMode = mode;
        }
    }

    /**
     * 加载路由器列表（用户配置优先，没有配置时用 assets 默认值）。
     */
    private void loadRouterList() {
        routerList.clear();
        for (RouterDomainStore.Entry entry : RouterDomainStore.load(context)) {
            routerList.add(new RouterInfo(entry.brand, entry.link));
        }
    }
    
    /**
     * 开始扫描
     */
    public void startScan() {
        if (isScanning) {
            stopScan();
        }

        loadScanSpeed();
        loadScanMode();
        
        // 清理旧数据
        deviceList.clear();
        deviceNames.clear();
        devicePriorities.clear();
        scannedIps.clear();
        
        // 创建多个线程池，提高并发能力
        int pingThreads = ScanSpeedConfig.getPingConcurrency(scanSpeed);
        int httpThreads = ScanSpeedConfig.getHttpConcurrency(scanSpeed);
        
        // 主线程池：用于发现服务
        executorService = Executors.newCachedThreadPool();
        // Ping专用线程池：控制Ping并发数
        pingExecutor = Executors.newFixedThreadPool(pingThreads);
        // HTTP专用线程池：控制HTTP并发数
        httpExecutor = Executors.newFixedThreadPool(httpThreads);
        
        isScanning = true;
        
        reportProgress("正在启动扫描服务...", 0, 255);
        
        // 在子线程中执行扫描
        executorService.execute(() -> {
            try {
                // 第一步：分批启动发现服务
                startDiscoveryServicesInBatches();
                
                // 第二步：IP 扫描（使用多线程）
                if (isScanning) {
                    startIpScanMultiThread();
                }

                // Ping 扫描会促发 ARP 解析，结束时再读一次以补全设备 MAC
                if (isScanning) {
                    scanArpTable();
                }
                if (isScanning) {
                    scanNdpTable();
                }
            } catch (Exception e) {
                android.util.Log.e(TAG, "扫描异常: " + e.getMessage(), e);
                reportError("扫描异常: " + e.getMessage());
            } finally {
                // 确保完成扫描
                if (isScanning) {
                    finishScan();
                }
            }
        });
    }
    
    /**
     * 分批启动发现服务，避免同时创建大量Socket
     * 根据扫描模式（被动/主动/安静）决定发现策略
     */
    private void startDiscoveryServicesInBatches() {
        long batchDelay = getBatchDelay();

        // === 所有模式通用：ARP表 + NDP表（简单读取，无网络IO） ===
        if (isScanning) {
            reportProgress("扫描ARP表...", 0, 255);
            safeRun(() -> scanArpTable());
            sleep(batchDelay);
        }
        if (isScanning) {
            safeRun(() -> scanNdpTable());
            sleep(batchDelay);
        }

        // === SSDP 多播发现（IPv4 + IPv6） ===
        if (isScanning) {
            reportProgress("SSDP搜索...", 0, 255);
            safeRun(() -> searchSsdpDevices());
            safeRun(() -> searchSsdpDevicesV6());
            sleep(batchDelay);
        }

        // === mDNS 多播发现（IPv4 + IPv6） ===
        if (isScanning) {
            reportProgress("mDNS搜索...", 0, 255);
            safeRun(() -> searchMdnsDevices());
            safeRun(() -> searchMdnsDevicesV6());
            sleep(batchDelay);
        }

        if (scanMode.equals(MODE_PASSIVE)) {
            // 被动模式：仅靠表和多播监听，不做任何主动探测
            return;
        }

        // === 以下为主动扫描（ACTIVE / QUIET 模式） ===

        // ONVIF + SADP 搜索（主动多播探测）
        if (isScanning) {
            reportProgress("ONVIF搜索...", 0, 255);
            safeRun(() -> searchOnvifDevices());
            safeRun(() -> searchOnvifDevicesV6());
            sleep(batchDelay);
        }
        if (isScanning) {
            reportProgress("SADP搜索...", 0, 255);
            safeRun(() -> searchSadpDevices());
            sleep(batchDelay);
        }

        // UDP 广播发现
        if (isScanning) {
            reportProgress("UDP发现...", 0, 255);
            safeRun(() -> searchUdpDevices());
            sleep(batchDelay);
        }

        // 路由器后台扫描：主动模式解析域名 + 探测 80/443；安静模式只做 DNS
        // 解析和内网过滤，不发 HTTP；被动模式在上面的 return 已经跳过。
        if (isScanning && !routerList.isEmpty()) {
            reportProgress("扫描路由器后台...", 0, routerList.size());
            boolean probeHttp = !scanMode.equals(MODE_QUIET);
            safeRun(() -> scanRouterBackends(probeHttp));
            sleep(batchDelay);
        }

        // NetBIOS 搜索（安静模式跳过）
        if (isScanning && !scanMode.equals(MODE_QUIET)) {
            reportProgress("NetBIOS搜索...", 0, 255);
            safeRun(() -> searchNetBiosDevices());
            sleep(batchDelay);
        }
    }

    /**
     * 获取分批启动延迟
     */
    private long getBatchDelay() {
        switch (scanSpeed) {
            case ScanSpeedConfig.SPEED_FAST:
                return 200;  // 快速：200ms
            case ScanSpeedConfig.SPEED_SLOW:
                return 500;  // 慢速：500ms
            default:
                return 300;  // 标准：300ms
        }
    }
    
    /**
     * 安全执行任务
     */
    private void safeRun(Runnable task) {
        try {
            task.run();
        } catch (Exception e) {
            DebugLogger.logDiscovery("safeRun", "异常", e.getClass().getSimpleName() + ": " + e.getMessage());
            android.util.Log.w(TAG, "任务执行异常: " + e.getMessage());
        }
    }
    
    /**
     * 安全延迟
     */
    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
    
    /**
     * 开始 IP 扫描（多线程版本）
     * 根据扫描模式决定策略：
     * - 被动模式：跳过IP扫描
     * - 安静模式：仅Ping探测，不HTTP获取标题
     * - 主动模式：Ping + HTTP 完整扫描（含IPv6）
     */
    private void startIpScanMultiThread() {
        if (scanMode.equals(MODE_PASSIVE)) return;

        boolean doHttp = !scanMode.equals(MODE_QUIET);

        // IPv4 Ping 扫描
        final int totalHosts = Math.max(targetHosts.size(), 1);
        reportProgress("正在扫描设备...", 0, totalHosts);

        final AtomicInteger progress = new AtomicInteger(0);
        final CountDownLatch latch = new CountDownLatch(totalHosts);
        
        for (String host : targetHosts) {
            if (!isScanning) {
                for (int j = 0; j < latch.getCount(); j++) {
                    latch.countDown();
                }
                break;
            }

            final String ip = host;
            
            pingExecutor.execute(() -> {
                try {
                    if (!isScanning) return;
                    
                    boolean alreadyFound;
                    synchronized (scannedIps) {
                        alreadyFound = scannedIps.containsKey(ip);
                    }
                    
                    if (!alreadyFound && pingHost(ip)) {
                        addDeviceWithPriority(ip, "局域网设备", DeviceInfo.ICON_PING, PRIORITY_PING);
                        if (doHttp) {
                            fetchDeviceTitleMultiThread(ip);
                        }
                    }
                } catch (Exception e) {
                    android.util.Log.w(TAG, "IP扫描异常: " + e.getMessage());
                } finally {
                    int current = progress.incrementAndGet();
                    reportProgress("正在扫描 " + current + "/" + totalHosts, current, totalHosts);
                    latch.countDown();
                }
            });
        }
        
        try {
            // 主机越多给的时间越长，至少 30 秒
            long timeoutSeconds = Math.max(30, totalHosts / 10);
            boolean finished = latch.await(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                android.util.Log.w(TAG, "IP扫描超时，已完成 "
                        + (totalHosts - latch.getCount()) + "/" + totalHosts);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // IPv6 Ping 扫描（所有非被动模式都执行）
        if (!isScanning) return;
        scanIpv6Neighbors();
    }
    
    /**
     * 获取设备标题（每IP串行尝试常见端口，避免洪泛httpExecutor）
     */
    private void fetchDeviceTitleMultiThread(String ip) {
        final int[] httpPorts = {80, 8080, 443};
        httpExecutor.execute(() -> {
            for (int port : httpPorts) {
                if (!isScanning) return;
                String[] result = httpFetchTitle(ip, port);
                if (result != null) {
                    String title = result[0];
                    // 标题里不拼「on port 80」：端口已经单独记录在 DeviceInfo 里，
                    // 详情页和列表都能看到，混进标题只会让名称又长又难认
                    String label = (title != null && !title.trim().isEmpty())
                            ? title.trim()
                            : "网页管理界面";
                    addDeviceWithPriority(ip, label, null,
                            DeviceInfo.ICON_HTTP, PRIORITY_HTTP, null, port);
                    break;
                }
            }
            if (isScanning) {
                probeCommonServices(ip);
            }
        });
    }

    /**
     * 常见局域网服务端口探测，补充 HTTP/Ping 识别不到的电脑、摄像头、
     * 打印机和 NAS。
     */
    private void probeCommonServices(String ip) {
        int[] ports = {22, 445, 554, 631, 3389, 5000};
        int[] icons = {
                DeviceInfo.ICON_COMPUTER,
                DeviceInfo.ICON_COMPUTER,
                DeviceInfo.ICON_CAMERA,
                DeviceInfo.ICON_PRINTER,
                DeviceInfo.ICON_COMPUTER,
                DeviceInfo.ICON_UNKNOWN
        };
        String[] labels = {
                "SSH 服务", "SMB 共享", "RTSP 摄像头",
                "网络打印机", "远程桌面", "NAS 管理"
        };
        for (int i = 0; i < ports.length; i++) {
            if (!isScanning) return;
            if (!isPortOpen(ip, ports[i], 250)) continue;
            RuntimeLogStore.record(RuntimeLogStore.P_SERVICE, ip,
                    "端口开放", "TCP " + ports[i] + " 连接成功");

            String label = labels[i];
            int icon = icons[i];
            // 554 端口开放不等于就是摄像头：发一条 RTSP OPTIONS 确认对面真的是 RTSP 服务，
            // 不是的话只标「554 端口开放」，避免把随便开着 554 的设备误判成摄像头
            if (ports[i] == 554 && !isRtspServer(ip, ports[i])) {
                label = "554 端口开放（未见 RTSP 响应）";
                icon = DeviceInfo.ICON_UNKNOWN;
            }
            // 记录发现的开放端口，供列表展示
            addDeviceWithPriority(ip, label, null, icon, PRIORITY_SERVICE, null, ports[i]);
        }
    }

    /**
     * 用 RTSP OPTIONS 请求确认目标是不是真正的 RTSP 服务（摄像头 / NVR / 流媒体）。
     * 只要首行以 RTSP/1.0 开头（含 401 需要认证的情况）就认定是 RTSP。
     */
    private boolean isRtspServer(String ip, int port) {
        java.net.Socket socket = null;
        try {
            socket = new java.net.Socket();
            socket.connect(new java.net.InetSocketAddress(ip, port), 400);
            socket.setSoTimeout(800);
            String request = "OPTIONS rtsp://" + ip + ":" + port + "/ RTSP/1.0\r\n"
                    + "CSeq: 1\r\n"
                    + "User-Agent: NetworkToolbox\r\n\r\n";
            RuntimeLogStore.record(RuntimeLogStore.P_SERVICE, ip,
                    "发送 RTSP OPTIONS", request.trim());
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            byte[] buffer = new byte[512];
            int read = socket.getInputStream().read(buffer);
            if (read <= 0) {
                RuntimeLogStore.record(RuntimeLogStore.P_SERVICE, ip,
                        "RTSP 未响应", "OPTIONS 请求未收到任何数据（800ms 超时）");
                return false;
            }
            String head = new String(buffer, 0, read, StandardCharsets.UTF_8).trim();
            RuntimeLogStore.record(RuntimeLogStore.P_SERVICE, ip, "收到 RTSP 响应", head);
            return head.startsWith("RTSP/1.0") || head.startsWith("RTSP/2.0");
        } catch (Exception e) {
            RuntimeLogStore.record(RuntimeLogStore.P_SERVICE, ip,
                    "RTSP 探测异常",
                    e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private boolean isPortOpen(String ip, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * HTTP 获取网页标题（同步，超时1秒）
     *
     * @return String[2] {title, server} 或 null（端口不可达）
     */
    private String[] httpFetchTitle(String ip, int port) {
        return httpFetchTitle(ip, port, null);
    }

    /**
     * HTTP 获取网页标题，可指定 {@code Host} 头。
     *
     * <p>路由器域名解析到内网 IP 后，用 {@code Host: melogin.cn} 访问该 IP，
     * 路由器会按虚拟主机返回对应品牌的管理页；这就是绕过 DNS 污染识别品牌的方式。</p>
     *
     * @param hostHeader 需要伪装的 Host（域名）；null 表示按 IP 访问
     */
    private String[] httpFetchTitle(String ip, int port, String hostHeader) {
        OkHttpClient client = null;
        try {
            OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    // 只允许解析到内网地址：域名被污染时，重定向到公网会在 DNS
                    // 解析阶段直接失败，不会把请求带到外部网站。
                    .dns(hostname -> {
                        List<InetAddress> addresses = resolvePrivateAddresses(hostname);
                        if (addresses.isEmpty()) {
                            throw new java.net.UnknownHostException("非内网域名: " + hostname);
                        }
                        return addresses;
                    });
            // 局域网 HTTPS 使用宽松 SSL（自签名证书常见）
            if (port == 443) {
                try {
                    javax.net.ssl.TrustManager[] trustAll = new javax.net.ssl.TrustManager[]{
                        new javax.net.ssl.X509TrustManager() {
                            public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                            public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                            public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
                        }
                    };
                    javax.net.ssl.SSLContext sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
                    sslContext.init(null, trustAll, new java.security.SecureRandom());
                    builder.sslSocketFactory(sslContext.getSocketFactory(), (javax.net.ssl.X509TrustManager) trustAll[0]);
                    builder.hostnameVerifier((hostname, session) -> true);
                } catch (Exception ignored) {}
            }
            client = builder.build();
            Request.Builder requestBuilder = new Request.Builder()
                    .url((port == 443 ? "https" : "http") + "://" + ip + ":" + port);
            if (hostHeader != null && !hostHeader.isEmpty()) {
                // OkHttp 的 BridgeInterceptor 只在没有 Host 时才按 URL 生成，
                // 这里显式指定后可以访问路由器按域名区分的后台页面。
                requestBuilder.header("Host", hostHeader);
            }
            Request request = requestBuilder.build();
            try (Response response = client.newCall(request).execute()) {
                if (response.body() == null) return null;
                byte[] bodyBytes = response.body().bytes();
                // 电信/光猫管理页常只在 meta 里写 gb2312，HTTP 头不带字符集，
                // 一律按 UTF-8 解会把中文标题变成乱码
                String content = decodeHttpBody(bodyBytes, response.header("Content-Type"));
                Document doc = Jsoup.parse(content);
                String server = response.header("Server");
                // 标题：<title> 为空时依次退到 og:site_name / h1 / 厂商特征 / Server
                String title = extractHttpPageTitle(doc, content, server);
                // 记录原始 HTML 与解析出的标题，便于核对标题截取是否正确
                StringBuilder raw = new StringBuilder();
                raw.append("HTTP ").append(response.code()).append(" ")
                   .append(response.message()).append("\n");
                if (server != null) raw.append("Server: ").append(server).append("\n");
                raw.append("解析出的标题: [").append(title == null ? "" : title).append("]\n");
                raw.append("响应体(前2000字符):\n")
                   .append(content.length() > 2000 ? content.substring(0, 2000) : content);
                DebugLogger.logBroadcast("HTTP", ip + ":" + port, raw.toString());
                if (title != null && !title.isEmpty()) {
                    return new String[]{title, server};
                }
                return new String[]{"网页管理界面", server};
            }
        } catch (Exception e) {
            // 端口不可达或非HTTP
        } finally {
            if (client != null) {
                client.dispatcher().executorService().shutdown();
                client.connectionPool().evictAll();
            }
        }
        return null;
    }
    
    /**
     * 判断主机是否在线
     * 使用系统 ping 命令（ICMP），不需要 root，比 TCP 端口探测更可靠。
     * 探测结果（延迟 + 原始输出）会记入运行报文，方便核对。
     */
    private boolean pingHost(String ip) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec("ping -c 1 -W 1 " + ip);
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            int exitCode = process.waitFor();
            String text = output.toString().trim();
            if (exitCode == 0) {
                String latency = parsePingLatency(text);
                StringBuilder detail = new StringBuilder();
                detail.append("延迟 ").append(latency == null ? "未知" : latency + " ms");
                if (!text.isEmpty()) {
                    detail.append('\n').append(text);
                }
                // 记入运行报文：设备详情里点「Ping探测」标签时能看到延迟和原始输出
                RuntimeLogStore.record(RuntimeLogStore.P_PING, ip, "响应", detail.toString());
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }

    /** 从 ping 输出里取 time=xx ms（兼容 time<1 ms） */
    private static String parsePingLatency(String output) {
        if (output == null || output.isEmpty()) return null;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("time[=<]\\s*([0-9.]+)\\s*ms")
                .matcher(output);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * IPv6 Ping 探测
     */
    private boolean ping6Host(String ip) {
        try {
            Process process = Runtime.getRuntime().exec("ping6 -c 1 -W 1 " + ip);
            int exitCode = process.waitFor();
            return exitCode == 0;
        } catch (Exception e) {
            // ping6 可能不存在，尝试 ping -6
            try {
                Process process = Runtime.getRuntime().exec("ping -6 -c 1 -W 1 " + ip);
                int exitCode = process.waitFor();
                return exitCode == 0;
            } catch (Exception e2) {
                return false;
            }
        }
    }

    /**
     * IPv6 全节点组播探测（ff02::1），用于触发 NDP 邻居表更新。
     * 需要绑定到有 IPv6 地址的 WiFi/以太网接口。
     */
    private void pingIpv6AllNodes() {
        String iface = findIpv6InterfaceName();
        if (iface == null) return;
        try {
            Process process = Runtime.getRuntime().exec(new String[]{
                    "ping6", "-I", iface, "-c", "1", "-W", "1", "ff02::1"
            });
            process.waitFor();
        } catch (Exception e) {
            try {
                Process process = Runtime.getRuntime().exec(new String[]{
                        "ping", "-6", "-I", iface, "-c", "1", "-W", "1", "ff02::1"
                });
                process.waitFor();
            } catch (Exception ignored) {
            }
        }
    }

    private String findIpv6InterfaceName() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                String name = networkInterface.getName().toLowerCase(Locale.US);
                if (!networkInterface.isUp() || networkInterface.isLoopback()
                        || name.startsWith("rmnet") || name.startsWith("pdp")
                        || name.startsWith("ccmni")) {
                    continue;
                }
                Enumeration<InetAddress> addresses = networkInterface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address.getAddress().length == 16 && !address.isLoopbackAddress()) {
                        return networkInterface.getName();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean isUsableIpv6(String address) {
        if (address == null || !address.contains(":")) return false;
        String lower = address.toLowerCase(Locale.US);
        return !lower.equals("::") && !lower.equals("::1")
                && !lower.startsWith("ff");
    }

    /**
     * 扫描 IPv6 邻居（从 NDP 表获取列表并 Ping 验证存活）
     */
    private void scanIpv6Neighbors() {
        try {
            // 先主动触发 IPv6 邻居解析：向链路所有节点发送一次探测
            pingIpv6AllNodes();

            // 从 NDP 表读取 IPv6 邻居地址（包括 fe80、ULA 和全球地址）
            List<String> ipv6Candidates = new ArrayList<>();
            BufferedReader reader = null;
            try {
                reader = new BufferedReader(new FileReader("/proc/net/ndisc"));
                String line;
                reader.readLine();
                while ((line = reader.readLine()) != null) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 1 && isUsableIpv6(parts[0])) {
                        ipv6Candidates.add(parts[0]);
                    }
                }
            } catch (Exception e) {
                // 尝试 ip -6 neigh
                try {
                    Process process = Runtime.getRuntime().exec("ip -6 neigh show");
                    BufferedReader ipReader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                    String ipLine;
                    while ((ipLine = ipReader.readLine()) != null) {
                        String[] ipParts = ipLine.trim().split("\\s+");
                        if (ipParts.length >= 1 && isUsableIpv6(ipParts[0])) {
                            ipv6Candidates.add(ipParts[0]);
                        }
                    }
                    ipReader.close();
                } catch (Exception ignored) {}
            } finally {
                if (reader != null) try { reader.close(); } catch (Exception ignored) {}
            }

            // Ping 验证每个邻居
            for (String ipv6 : ipv6Candidates) {
                if (!isScanning) break;
                if (ping6Host(ipv6)) {
                    addDeviceWithPriority(ipv6, "IPv6设备", DeviceInfo.ICON_PING, PRIORITY_IPV6);
                }
            }
        } catch (Exception e) {
            android.util.Log.w(TAG, "IPv6邻居扫描失败: " + e.getMessage());
        }
    }
    
    // ==================== 高优先级发现服务 ====================
    
    /**
     * ARP 表扫描
     */
    private void scanArpTable() {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/net/arp"));
            String line;
            reader.readLine(); // 跳过标题
            
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 4) {
                    String ip = parts[0];
                    String mac = parts[3].toUpperCase();
                    
                    if (!mac.equals("00:00:00:00:00:00")) {
                        String vendor = getVendorFromMac(mac);
                        String title = vendor.isEmpty() ? "局域网设备" : vendor + " 设备";
                        addDeviceWithPriority(ip, title, DeviceInfo.ICON_ARP,
                                PRIORITY_ARP, mac);
                    }
                }
            }
        } catch (Exception e) {
            // /proc/net/arp 在部分 Android 版本不可读，尝试 ip neigh 命令
            try {
                Process process = Runtime.getRuntime().exec("ip neigh show");
                BufferedReader ipReader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                String ipLine;
                while ((ipLine = ipReader.readLine()) != null) {
                    String[] parts = ipLine.trim().split("\\s+");
                    if (parts.length < 5) continue;
                    String ip = parts[0];
                    String mac = "";
                    for (int k = 1; k < parts.length - 1; k++) {
                        if ("lladdr".equals(parts[k])) {
                            mac = parts[k + 1].toUpperCase();
                            break;
                        }
                    }
                    if (mac.isEmpty() || mac.equals("00:00:00:00:00:00")) continue;
                    String vendor = getVendorFromMac(mac);
                    String title = vendor.isEmpty() ? "局域网设备" : vendor + " 设备";
                    addDeviceWithPriority(ip, title, DeviceInfo.ICON_ARP,
                            PRIORITY_ARP, mac);
                }
                ipReader.close();
            } catch (Exception e2) {
                android.util.Log.w(TAG, "ip neigh 读取失败: " + e2.getMessage());
            }
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Exception e) {}
            }
        }
    }
    
    /**
     * IPv6 NDP 邻居表扫描（类似 ARP 表，读取内核邻居缓存）
     * 文件格式: /proc/net/ndisc 或 /proc/net/ipv6_neigh
     * /proc/net/ndisc 每行: IPV6地址 dev mac flags
     */
    private void scanNdpTable() {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader("/proc/net/ndisc"));
            String line;
            reader.readLine(); // 跳过标题

            while ((line = reader.readLine()) != null) {
                String[] parts = line.trim().split("\\s+");
                // 格式: fe80::xxx dev wlan0 lladdr xx:xx:xx:xx:xx:xx router STALE
                if (parts.length >= 3 && isUsableIpv6(parts[0])) {
                    String ipv6 = parts[0];
                    String mac = "";
                    for (int k = 1; k < parts.length - 1; k++) {
                        if ("lladdr".equals(parts[k])) {
                            mac = parts[k + 1].toUpperCase(Locale.US);
                            break;
                        }
                    }

                    if (!mac.equals("00:00:00:00:00:00") && !mac.equals("(INCOMPLETE)")) {
                        String vendor = getVendorFromMac(mac);
                        String title = vendor.isEmpty() ? "IPv6局域网设备" : vendor + " 设备";
                        addDeviceWithPriority(ipv6, title, DeviceInfo.ICON_ARP,
                                PRIORITY_IPV6, mac);
                    }
                }
            }
        } catch (Exception e) {
            // /proc/net/ndisc 可能不存在，尝试 ip -6 neigh
            try {
                Process process = Runtime.getRuntime().exec("ip -6 neigh show");
                BufferedReader ipReader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                String ipLine;
                while ((ipLine = ipReader.readLine()) != null) {
                    String[] ipParts = ipLine.trim().split("\\s+");
                    // 格式: fe80::xxx dev wlan0 lladdr xx:xx:xx:xx:xx:xx REACHABLE
                    // 或: fe80::xxx lladdr xx:xx:xx:xx:xx:xx dev wlan0 REACHABLE
                    if (ipParts.length >= 3 && isUsableIpv6(ipParts[0])) {
                        String ipv6 = ipParts[0];
                        String mac = "";
                        for (int k = 1; k < ipParts.length - 1; k++) {
                            if ("lladdr".equals(ipParts[k]) && k + 1 < ipParts.length) {
                                mac = ipParts[k + 1].toUpperCase();
                                break;
                            }
                        }

                        String vendor = getVendorFromMac(mac);
                        String title = vendor.isEmpty() ? "IPv6局域网设备" : vendor + " 设备";
                        addDeviceWithPriority(ipv6, title, DeviceInfo.ICON_ARP,
                                PRIORITY_IPV6, mac);
                    }
                }
                ipReader.close();
            } catch (Exception e2) {
                android.util.Log.w(TAG, "NDP表扫描失败: " + e2.getMessage());
            }
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Exception e) {}
            }
        }
    }

    private String getVendorFromMac(String mac) {
        if (mac == null || mac.length() < 8) return "";
        
        String prefix = mac.substring(0, 8).toUpperCase();
        
        Map<String, String> vendors = new HashMap<>();
        vendors.put("00:1A:2B", "华为");
        vendors.put("00:23:8B", "小米");
        vendors.put("00:1B:44", "TP-Link");
        vendors.put("00:1D:0F", "D-Link");
        vendors.put("00:17:31", "Apple");
        vendors.put("8C:79:F5", "Samsung");
        vendors.put("B0:6E:BF", "Dell");
        vendors.put("00:18:F8", "Netgear");
        vendors.put("00:26:F2", "Microsoft");
        
        return vendors.getOrDefault(prefix, "");
    }
    
        /**
     * ONVIF 设备搜索（双协议 + 支持有线网络）
     * 发送天视通专用 Probe（空类型）和标准 ONVIF Probe（tds:Device）两种协议
     * 使用 DatagramSocket 广播方式，兼容 WiFi 和有线网络
     */
    private void searchOnvifDevices() {
        // 与 ONVIF 工具一致：有线 / WiFi 分别绑定网络探测，避免插网线后探测包走错网卡
        java.util.List<LanNetworkHelper.LanNetwork> lans = LanNetworkHelper.getLanNetworks(context);
        if (lans.isEmpty()) {
            probeOnvifOnNetwork(null);
            return;
        }
        for (LanNetworkHelper.LanNetwork lan : lans) {
            probeOnvifOnNetwork(lan);
        }
    }

    /** 在单个网络（或 null = 默认网络）上发送 ONVIF Probe 并接收响应 */
    private void probeOnvifOnNetwork(LanNetworkHelper.LanNetwork lan) {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.setSoTimeout(1500);
            if (lan != null) {
                LanNetworkHelper.bindSocket(lan, socket);
                LanNetworkHelper.bindLocal(lan, socket, 0);
            }

            // 天视通专用 Probe（空类型）
            String probeSkysight =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" \n" +
                "             xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" \n" +
                "             xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\">\n" +
                "  <s:Header>\n" +
                "    <a:MessageID>uuid:scan-" + System.currentTimeMillis() + "-skysight</a:MessageID>\n" +
                "    <a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>\n" +
                "    <a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>\n" +
                "  </s:Header>\n" +
                "  <s:Body>\n" +
                "    <d:Probe>\n" +
                "      <d:Scopes></d:Scopes>\n" +
                "      <d:Types></d:Types>\n" +
                "    </d:Probe>\n" +
                "  </s:Body>\n" +
                "</s:Envelope>\n";

            // 标准 ONVIF Probe（带 tds:Device 类型）
            String probeStandard =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" \n" +
                "             xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" \n" +
                "             xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\">\n" +
                "  <s:Header>\n" +
                "    <a:MessageID>uuid:scan-" + System.currentTimeMillis() + "-std</a:MessageID>\n" +
                "    <a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>\n" +
                "    <a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>\n" +
                "  </s:Header>\n" +
                "  <s:Body>\n" +
                "    <d:Probe>\n" +
                "      <d:Types>tds:Device</d:Types>\n" +
                "    </d:Probe>\n" +
                "  </s:Body>\n" +
                "</s:Envelope>\n";

            InetAddress group = InetAddress.getByName("239.255.255.250");

            // 发送天视通专用 Probe
            byte[] buffer1 = probeSkysight.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet1 = new DatagramPacket(buffer1, buffer1.length, group, 3702);
            socket.send(packet1);

            // 发送标准 ONVIF Probe
            byte[] buffer2 = probeStandard.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet2 = new DatagramPacket(buffer2, buffer2.length, group, 3702);
            socket.send(packet2);

            // 接收所有响应
            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String responseStr = new String(response.getData(), 0, response.getLength());
                    String senderIp = response.getAddress().getHostAddress();
                    DebugLogger.logDiscovery("ONVIF", "收到响应", senderIp + " | " + responseStr.substring(0, Math.min(300, responseStr.length())));
                    DebugLogger.logBroadcast("ONVIF", senderIp, responseStr);

                    // 只有真正像 ONVIF 设备的应答才登记；Windows 电脑的 WS-Discovery
                    // 应答（pub:Computer）走下面的电脑分支，避免被误标成摄像头
                    WsdDeviceKind kind = classifyWsdResponse(responseStr);
                    if (kind == null) continue;
                    if (kind.kind == WsdDeviceKind.COMPUTER) {
                        // 电脑：不抢 mDNS/SMB 给出的名称，仅在没别的名字时用 IP 兜底
                        // 标题给「电脑」即可：WS-Discovery 在名称优先级里是最低档，
                        // mDNS/NetBIOS 拿到准确主机名时会自动覆盖掉这个占位。
                        // 协议标签用 WS-Discovery 而不是 ONVIF——电脑不是 ONVIF 设备，
                        // 否则详情页会冒出「ONVIF 调试」入口，筛选器也会把它算进 ONVIF
                        addDeviceWithPriority(senderIp, "电脑",
                                null, DeviceInfo.ICON_COMPUTER, PRIORITY_WSD, null,
                                extractOnvifPort(responseStr));
                        continue;
                    }
                    if (kind.kind == WsdDeviceKind.PRINTER) {
                        // 打印机同样不是 ONVIF 设备，协议标签走 WSD，
                        // 否则详情页会冒出不相关的「ONVIF 调试」入口
                        addDeviceWithPriority(senderIp, kind.label, null,
                                DeviceInfo.ICON_PRINTER, PRIORITY_WSD, null,
                                extractOnvifPort(responseStr));
                        continue;
                    }
                    String title = extractOnvifTitle(responseStr);
                    if (title == null) {
                        // 标题不再带「【ONVIF】」分类前缀：分类改由列表右侧的
                        // 分类标签展示，标题只放设备本身的名称，避免同一信息重复两遍
                        title = kind.label == null ? "ONVIF 设备" : kind.label;
                    }
                    Integer onvifPort = extractOnvifPort(responseStr);
                    addDeviceWithPriority(senderIp, title, kind.label,
                        DeviceInfo.ICON_ONVIF, PRIORITY_ONVIF, null, onvifPort);
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
        } catch (Exception e) {
            DebugLogger.logDiscovery("ONVIF", "搜索失败", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * ONVIF IPv6 多播发现
     * 发送WS-Discovery Probe到 ff02::c:3702
     */
    private void searchOnvifDevicesV6() {
        // IPv6 同样按网络绑定；无 LAN 网络时退回默认网络
        java.util.List<LanNetworkHelper.LanNetwork> lans = LanNetworkHelper.getLanNetworks(context);
        if (lans.isEmpty()) {
            probeOnvifV6OnNetwork(null);
            return;
        }
        for (LanNetworkHelper.LanNetwork lan : lans) {
            probeOnvifV6OnNetwork(lan);
        }
    }

    /** 在单个网络（或 null = 默认网络）上发送 IPv6 WS-Discovery Probe 并接收响应 */
    private void probeOnvifV6OnNetwork(LanNetworkHelper.LanNetwork lan) {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setReuseAddress(true);
            socket.setTimeToLive(2);
            socket.setSoTimeout(1500);
            if (lan != null) {
                LanNetworkHelper.bindSocket(lan, socket);
                LanNetworkHelper.setMulticastInterface(socket, lan);
            }

            InetAddress group = InetAddress.getByName("ff02::c");
            socket.joinGroup(group);

            String probeSkysight =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" \n" +
                "             xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" \n" +
                "             xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\">\n" +
                "  <s:Header>\n" +
                "    <a:MessageID>uuid:scan-" + System.currentTimeMillis() + "-v6-skysight</a:MessageID>\n" +
                "    <a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>\n" +
                "    <a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>\n" +
                "  </s:Header>\n" +
                "  <s:Body>\n" +
                "    <d:Probe>\n" +
                "      <d:Scopes></d:Scopes>\n" +
                "      <d:Types></d:Types>\n" +
                "    </d:Probe>\n" +
                "  </s:Body>\n" +
                "</s:Envelope>\n";

            String probeStandard =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" \n" +
                "             xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" \n" +
                "             xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\">\n" +
                "  <s:Header>\n" +
                "    <a:MessageID>uuid:scan-" + System.currentTimeMillis() + "-v6-std</a:MessageID>\n" +
                "    <a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>\n" +
                "    <a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>\n" +
                "  </s:Header>\n" +
                "  <s:Body>\n" +
                "    <d:Probe>\n" +
                "      <d:Types>tds:Device</d:Types>\n" +
                "    </d:Probe>\n" +
                "  </s:Body>\n" +
                "</s:Envelope>\n";

            byte[] buffer1 = probeSkysight.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet1 = new DatagramPacket(buffer1, buffer1.length, group, 3702);
            socket.send(packet1);

            byte[] buffer2 = probeStandard.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet2 = new DatagramPacket(buffer2, buffer2.length, group, 3702);
            socket.send(packet2);

            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String responseStr = new String(response.getData(), 0, response.getLength());
                    String senderIp = response.getAddress().getHostAddress();
                    DebugLogger.logDiscovery("ONVIF_IPv6", "收到响应", senderIp + " | " + responseStr.substring(0, Math.min(300, responseStr.length())));
                    DebugLogger.logBroadcast("ONVIF_IPv6", senderIp, responseStr);

                    WsdDeviceKind kindV6 = classifyWsdResponse(responseStr);
                    if (kindV6 == null) continue;
                    if (kindV6.kind == WsdDeviceKind.COMPUTER) {
                        addDeviceWithPriority(senderIp, "电脑",
                                null, DeviceInfo.ICON_COMPUTER, PRIORITY_WSD, null,
                                extractOnvifPort(responseStr));
                        continue;
                    }
                    if (kindV6.kind == WsdDeviceKind.PRINTER) {
                        addDeviceWithPriority(senderIp, kindV6.label, null,
                                DeviceInfo.ICON_PRINTER, PRIORITY_IPV6, null,
                                extractOnvifPort(responseStr));
                        continue;
                    }
                    String titleV6 = extractOnvifTitle(responseStr);
                    if (titleV6 == null) {
                        titleV6 = kindV6.label == null
                                ? "ONVIF 设备 (IPv6)" : kindV6.label + " (IPv6)";
                    }
                    Integer onvifPortV6 = extractOnvifPort(responseStr);
                    addDeviceWithPriority(senderIp, titleV6, kindV6.label,
                        DeviceInfo.ICON_ONVIF, PRIORITY_IPV6, null, onvifPortV6);
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
        } catch (Exception e) {
            DebugLogger.logDiscovery("ONVIF_IPv6", "搜索失败", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.leaveGroup(InetAddress.getByName("ff02::c")); } catch (Exception ignored) {}
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * SADP 设备搜索
     */
    private void searchSadpDevices() {
        // 与 SADP 工具一致：按网络绑定探测，并补发定向广播（有线设备可能只回广播）
        java.util.List<LanNetworkHelper.LanNetwork> lans = LanNetworkHelper.getLanNetworks(context);
        if (lans.isEmpty()) {
            probeSadpOnNetwork(null);
            return;
        }
        for (LanNetworkHelper.LanNetwork lan : lans) {
            probeSadpOnNetwork(lan);
        }
    }

    /** 在单个网络（或 null = 默认网络）上发送 SADP Probe 并接收响应 */
    private void probeSadpOnNetwork(LanNetworkHelper.LanNetwork lan) {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(1500);
            if (lan != null) {
                LanNetworkHelper.bindSocket(lan, socket);
                LanNetworkHelper.bindLocal(lan, socket, 0);
            }

            String message =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<Probe>\n" +
                "<Uuid>SADP-SCAN-" + System.currentTimeMillis() + "</Uuid>\n" +
                "<Types>inquiry</Types>\n" +
                "</Probe>";

            byte[] buffer = message.getBytes(StandardCharsets.UTF_8);
            InetAddress group = InetAddress.getByName("239.255.255.250");
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length, group, 37020);
            socket.send(packet);

            // 有线网络里有些设备只回广播、不回多播：补发一次定向广播
            if (lan != null && lan.ipv4 != null) {
                InetAddress broadcast = LanNetworkHelper.broadcastAddress(lan.ipv4, lan.prefixLength);
                if (broadcast != null) {
                    DatagramPacket bPacket = new DatagramPacket(
                            buffer, buffer.length, broadcast, 37020);
                    socket.send(bPacket);
                }
            }

            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String responseStr = new String(response.getData(), 0, response.getLength());
                    String senderIp = response.getAddress().getHostAddress();
                    DebugLogger.logDiscovery("SADP", "收到响应", senderIp + " | " + responseStr.substring(0, Math.min(300, responseStr.length())));
                    DebugLogger.logBroadcast("SADP", senderIp, responseStr);

                    String serial = extractXmlValue(responseStr, "DeviceSN");
                    String model = extractXmlValue(responseStr, "DeviceModel");
                    String title = "";
                    if (model != null && !model.isEmpty()) {
                        title += model;
                    } else {
                        title += "海康设备";
                    }
                    if (serial != null && !serial.isEmpty()) {
                        title += " (" + serial + ")";
                    }
                    // 用 SADP 专属图标，不要借用 ONVIF 的：SADP 是海康私有协议，
                    // 借用会让详情页把它当成 ONVIF 设备而显示「ONVIF 调试」入口
                    addDeviceWithPriority(senderIp, title,
                            DeviceInfo.ICON_SADP, PRIORITY_SADP);
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
        } catch (Exception e) {
            DebugLogger.logDiscovery("SADP", "搜索失败", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * 按网页真实字符集解码正文。
     *
     * <p>先看响应头 {@code Content-Type}，再看 HTML 头部 {@code <meta>} 里的
     * {@code charset=}；都没有就按 UTF-8 解，若解出大量替换符再退回 GBK。</p>
     */
    private static String decodeHttpBody(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) return "";
        java.util.regex.Pattern charsetPattern = java.util.regex.Pattern.compile(
                "charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)",
                java.util.regex.Pattern.CASE_INSENSITIVE);

        String charset = null;
        if (contentType != null) {
            java.util.regex.Matcher m = charsetPattern.matcher(contentType);
            if (m.find()) charset = m.group(1);
        }
        if (charset == null) {
            int sniffLen = Math.min(bytes.length, 4096);
            String head = new String(bytes, 0, sniffLen, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher m = charsetPattern.matcher(head);
            if (m.find()) charset = m.group(1);
        }
        if (charset != null) {
            try {
                return new String(bytes, java.nio.charset.Charset.forName(charset));
            } catch (Exception ignored) {
            }
        }

        String utf8 = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        int bad = 0;
        for (int i = 0; i < utf8.length(); i++) {
            if (utf8.charAt(i) == '\uFFFD') bad++;
        }
        if (bad * 200 > utf8.length()) {   // 超过 0.5% 是替换符，说明其实不是 UTF-8
            try {
                return new String(bytes, java.nio.charset.Charset.forName("GBK"));
            } catch (Exception ignored) {
            }
        }
        return utf8;
    }

    /**
     * 从网页里提取设备标题。
     *
     * <p>不少路由/录像机/NAS 的首页 {@code <title></title>} 是空的（标题由 JS 动态写入），
     * 直接取 doc.title() 会得到空串，设备就变成「HTTP Server」。这里按可靠度依次回退：
     * {@code <title>} → {@code og:site_name} / {@code application-name} 等 meta →
     * 首个 {@code <h1>} → 页面特征串识别厂商型号 → Server 头产品名。</p>
     */
    private String extractHttpPageTitle(Document doc, String content, String server) {
        if (doc != null) {
            String title = doc.title();
            if (title != null && !title.trim().isEmpty()) return title.trim();

            String[] metaSelectors = {
                    "meta[property=og:site_name]", "meta[name=og:site_name]",
                    "meta[name=application-name]", "meta[name=apple-mobile-web-app-title]",
                    "meta[property=og:title]", "meta[name=twitter:title]"
            };
            for (String selector : metaSelectors) {
                try {
                    Element meta = doc.selectFirst(selector);
                    if (meta != null) {
                        String value = meta.attr("content");
                        if (value != null && !value.trim().isEmpty()) return value.trim();
                    }
                } catch (Exception ignored) {
                }
            }

            try {
                Element h1 = doc.selectFirst("h1");
                if (h1 != null) {
                    String text = h1.text();
                    if (text != null && !text.trim().isEmpty() && text.trim().length() <= 40) {
                        return text.trim();
                    }
                }
                Element logoAlt = doc.selectFirst("img[alt]");
                if (logoAlt != null) {
                    String alt = logoAlt.attr("alt");
                    if (alt != null && !alt.trim().isEmpty() && alt.trim().length() <= 30) {
                        return alt.trim();
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // <title> 为空时，很多设备会把名字写在 meta description 或标题类标签里
        if (doc != null) {
            String[] textSelectors = {"h2", "h3", "legend", ".title", ".page-title", ".panel-title"};
            try {
                Element metaDesc = doc.selectFirst("meta[name=description]");
                if (metaDesc != null) {
                    String value = metaDesc.attr("content");
                    if (value != null) {
                        String cleaned = cleanPageText(value);
                        if (cleaned != null) return cleaned;
                    }
                }
                for (String selector : textSelectors) {
                    Element element = doc.selectFirst(selector);
                    if (element == null) continue;
                    String cleaned = cleanPageText(element.text());
                    if (cleaned != null) return cleaned;
                }
            } catch (Exception ignored) {
            }
        }

        // 前端框架常把设备名写在脚本变量里（var productName = "XXX"）
        String scriptTitle = extractTitleFromScript(content);
        if (scriptTitle != null) return scriptTitle;

        String brand = detectWebUiBrand(content);
        if (brand != null) return brand;

        // Server 头兜底：取产品名（"Boa/0.94.14rc21" → Boa）
        if (server != null && !server.trim().isEmpty()) {
            String product = server.split("[ /]")[0].trim();
            if (!product.isEmpty()) return "网页管理界面 (" + product + ")";
        }
        return "网页管理界面";
    }

    /**
     * 清洗从页面里抓到的候选标题：去掉多余空白，过滤掉纯装饰性文本。
     *
     * @return 可用的标题；太短、太长或明显不是名称时返回 null
     */
    private String cleanPageText(String text) {
        if (text == null) return null;
        String value = text.replace('\u00A0', ' ').trim()
                .replaceAll("\\s+", " ");
        if (value.length() < 2 || value.length() > 40) return null;
        // 纯符号或纯数字（版本号、时间之类）不是设备名
        if (value.matches("^[\\p{Punct}\\d\\s]+$")) return null;
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        // 登录框里的通用文案不是设备名
        String[] noise = {"login", "登录", "user name", "username", "password",
                "密码", "用户名", "sign in", "copyright", "版权所有"};
        for (String word : noise) {
            if (lower.equals(word)) return null;
        }
        return value;
    }

    /**
     * 从内联脚本里找设备名。
     *
     * <p>很多国产设备的登录页 {@code <title>} 是空的，名字写在脚本里，形如
     * {@code var productName = "XXX";} 或 {@code document.title = 'XXX';}。</p>
     *
     * @return 提取到的名称；找不到返回 null
     */
    private String extractTitleFromScript(String content) {
        if (content == null || content.isEmpty()) return null;
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "(?:productName|productTitle|deviceName|devName|sysName|systemName|"
                        + "document\\.title|pageTitle)\\s*=\\s*['\"]([^'\"]{2,40})['\"]",
                java.util.regex.Pattern.CASE_INSENSITIVE);
        java.util.regex.Matcher matcher = pattern.matcher(content);
        while (matcher.find()) {
            String cleaned = cleanPageText(matcher.group(1));
            if (cleaned != null) return cleaned;
        }
        return null;
    }

    /**
     * 把扫描特征映射到 RTSP 品牌表里的标准名称。
     *
     * <p>设备页和 RTSP 地址生成器必须能一一对应：品牌表里有可靠中文名就用中文，
     * 没有就保留英文原名（例如 iCamera），不能另造一个「安佳威视设备」。</p>
     */
    private static String cameraBrandLabel(String catalogName, String fallback) {
        RtspBrandCatalog.Brand brand = RtspBrandCatalog.find(catalogName);
        if (brand == null) return fallback;
        return brand.shortName();
    }

    /** 用页面特征串判断 Web 管理界面属于哪家设备（命中就返回可读名称） */
    private String detectWebUiBrand(String content) {
        if (content == null || content.isEmpty()) return null;
        String lower = content.toLowerCase(java.util.Locale.ROOT);
        String[][] signatures = {
                {"hikvision", cameraBrandLabel("Hikvision", "海康威视设备")},
                {"dahua", cameraBrandLabel("Dahua", "大华设备")},
                {"seetong", "天视通设备"},
                {"xmeye", cameraBrandLabel("XMEye / Xiongmai", "雄迈(XMEye)设备")},
                {"tplink", "TP-LINK 设备"},
                {"tplogin", "TP-LINK 设备"},
                {"miwifi", "小米路由"},
                {"huawei", "华为设备"},
                {"ruijie", "锐捷设备"},
                {"hik", cameraBrandLabel("Hikvision", "海康威视设备")},
                {"uniview", cameraBrandLabel("Uniview (UNV)", "宇视设备")},
                {"synology", "群晖 NAS"},
                {"qnap", "QNAP NAS"},
                {"openwrt", "OpenWrt 路由"},
                {"luci", "OpenWrt 路由"},
                {"asus", "华硕路由"},
                {"netgear", "网件设备"},
                {"vstarcam", cameraBrandLabel("Vstarcam", "威视达康设备")},
                {"v380", "V380 摄像头"},
                // 这几个品牌的登录页 <title> 是空的，靠页面里的插件名 / 官网域名辨认：
                // 天地伟业页面引用 conf/conf.js（内容 theme:"tiandy"）和 Swallow.exe 插件
                {"swallow.exe", cameraBrandLabel("Tiandy", "天地伟业设备")},
                {"tiandy", cameraBrandLabel("Tiandy", "天地伟业设备")},
                // iCamera 的插件下载地址指向 www.icamra.com；没有可靠中文名，
                // 设备标题统一用英文 iCamera，和 RTSP 品牌表保持一一对应。
                {"icamra", cameraBrandLabel("iCamera", "iCamera")},
                // 中维世纪用 <title data-i18n-l="jovision">，标题文本由前端 i18n 填充
                {"jovision", cameraBrandLabel("Jovision", "中维世纪设备")},
                // 电信/联通光猫、智能网关常见首页：标题为空，靠这些特征串辨认
                {"version_switch.gch", "天翼网关（光猫）"},
                {"registercountrycode", "天翼网关（光猫）"},
                {"echolife", "华为光猫"},
                {"chinanet", "中国电信网关"},
                {"fiberhome", "烽火设备"},
                {"hg8245", "华为光猫"},
                {"hg8145", "华为光猫"},
                {"tenda", "腾达设备"},
                {"mercury", "水星设备"},
                {"fastcom", "迅捷设备"},
                {"zte", "中兴设备"},
                // 泛称放最后：品牌名更具体，先让上面那些命中。
                // 很多摄像头页面都写着 IPCamera/IPC，放前面会把品牌名盖掉
                {"nvr", "网络录像机(NVR)"},
                {"ipc", "网络摄像机(IPC)"},
        };
        for (String[] signature : signatures) {
            if (lower.contains(signature[0])) return signature[1];
        }
        return null;
    }

    /**
     * 从 UPnP 的 SERVER 头里取「产品名」。
     *
     * <p>UPnP 规范格式为 {@code OS/版本 UPnP/版本 产品/版本}，例如
     * {@code vxWorks/5.5 UPnP/1.0 TL-WDR5660千兆版/5.0} 应得到
     * {@code TL-WDR5660千兆版}。旧实现直接按 "/" 切分取最后一段，
     * 结果只拿到版本号 "5.0"。</p>
     */
    private static String parseUpnpServerName(String server) {
        if (server == null) return "SSDP设备";
        String text = server.trim();
        if (text.isEmpty()) return "SSDP设备";

        String candidate = null;

        // ① 优先取 "UPnP/版本" 之后的产品段
        int upnpIndex = text.toUpperCase(java.util.Locale.ROOT).indexOf("UPNP/");
        if (upnpIndex >= 0) {
            String after = text.substring(upnpIndex + 5).trim();
            int space = after.indexOf(' ');
            if (space >= 0) {
                candidate = after.substring(space + 1).trim();
            }
        }
        // ② 没有 UPnP 段时退回整串
        if (candidate == null || candidate.isEmpty()) {
            candidate = text;
        }

        // 去掉产品名尾巴上的 "/版本"
        int slash = candidate.indexOf('/');
        if (slash > 0) {
            candidate = candidate.substring(0, slash).trim();
        }
        // 去掉修饰性符号（部分是 "Linux, UPnP/1.0, Private Upnp SDK" 这种写法）
        candidate = candidate.replaceAll("^[,\\s]+", "").replaceAll("[,\\s]+$", "").trim();

        // 只剩纯版本号 / 纯 upnp 字样就没意义，退回整串 Server
        if (candidate.isEmpty()
                || candidate.matches("^[0-9.]+$")
                || "upnp".equalsIgnoreCase(candidate)) {
            return text;
        }
        return candidate;
    }

    /**
     * NetBIOS 设备搜索（并行扫描，超时控制）
     */
    private void searchNetBiosDevices() {
        int scanRange = getNetBiosScanRange();
        int concurrency = 20;  // 最多20个并发
        final Semaphore semaphore = new Semaphore(concurrency);
        final AtomicInteger progress = new AtomicInteger(0);
        // 目标按真实子网生成，最多取前 scanRange 个，避免大网段扫太久
        List<String> netBiosTargets = new ArrayList<>(targetHosts);
        if (netBiosTargets.size() > scanRange) {
            netBiosTargets = new ArrayList<>(netBiosTargets.subList(0, scanRange));
        }
        final int netBiosTotal = netBiosTargets.size();
        final CountDownLatch latch = new CountDownLatch(netBiosTotal);

        for (String host : netBiosTargets) {
            if (!isScanning) {
                // 如果扫描被停止，释放所有剩余的latch
                for (int j = 0; j < latch.getCount(); j++) {
                    latch.countDown();
                }
                break;
            }
            
            final String ip = host;

            try {
                semaphore.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // 中断时释放所有latch
                for (int j = 0; j < latch.getCount(); j++) {
                    latch.countDown();
                }
                break;
            }
            
            executorService.execute(() -> {
                try {
                    if (isScanning) {
                        String netbiosName = getNetBiosName(ip);
                        if (netbiosName != null && !netbiosName.isEmpty()) {
                            addDeviceWithPriority(ip, netbiosName,
                                DeviceInfo.ICON_COMPUTER, PRIORITY_NETBIOS);
                        }
                    }
                } catch (Exception e) {
                    android.util.Log.w(TAG, "NetBIOS扫描异常: " + e.getMessage());
                } finally {
                    semaphore.release();
                    progress.incrementAndGet();
                    latch.countDown();
                }
            });
        }
        
        // 等待所有任务完成，最多等待30秒
        try {
            boolean finished = latch.await(30, TimeUnit.SECONDS);
            if (!finished) {
                android.util.Log.w(TAG, "NetBIOS扫描超时，已完成 " + (scanRange - latch.getCount()) + "/" + scanRange);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 获取NetBIOS扫描范围
     */
    private int getNetBiosScanRange() {
        switch (scanSpeed) {
            case ScanSpeedConfig.SPEED_FAST:
                return 255;  // 快速：全部IP
            case ScanSpeedConfig.SPEED_SLOW:
                return 100;  // 慢速：前100个
            default:
                return 255;  // 标准：全部IP
        }
    }

    private String getNetBiosName(String ip) {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setSoTimeout(400);
            
            byte[] query = new byte[] {
                (byte)0x80, (byte)0x94, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x20, 0x43, 0x4B, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
                0x41, 0x41, 0x41, 0x41, 0x41, 0x00, 0x00, 0x21,
                0x00, 0x01
            };
            
            InetAddress address = InetAddress.getByName(ip);
            DatagramPacket packet = new DatagramPacket(query, query.length, address, 137);
            socket.send(packet);
            
            byte[] buffer = new byte[512];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            socket.receive(response);
            DebugLogger.logDiscovery("NetBIOS", "收到响应", response.getAddress().getHostAddress() + " | 长度=" + response.getLength());
            
            return parseNetBiosName(buffer, response.getLength());
        } catch (Exception e) {
            return null;
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }
    
    private String parseNetBiosName(byte[] buffer, int length) {
        String name = parseNbstatComputerName(buffer, length);
        if (name == null || name.isEmpty()) {
            DebugLogger.logDiscovery("NetBIOS", "解析失败",
                    "报文长度=" + length + "，未找到 NBSTAT 计算机名");
            return null;
        }
        DebugLogger.logDiscovery("NetBIOS", "解析名称", name);
        return name;
    }

    /**
     * 解析 NBSTAT（节点状态应答）里的计算机名。
     *
     * <p>应答结构：12 字节头 → 问题区 → 若干资源记录（Answer）。
     * NBSTAT 记录的 RDATA 是「1 字节名称数量 + N×(15 字节名称 + 1 字节后缀 + 2 字节标志）」。
     * 旧实现按固定偏移 57/73 硬读，压缩指针或问题区长度不同的报文就会读空，
     * 于是日志里有「收到响应」却没有标题。</p>
     */
    private String parseNbstatComputerName(byte[] buffer, int length) {
        if (buffer == null || length < 12) return null;
        try {
            int qdCount = readUShort(buffer, 4, length);
            int anCount = readUShort(buffer, 6, length);
            int offset = 12;

            // 跳过问题区
            for (int i = 0; i < qdCount && offset < length; i++) {
                offset = skipDnsName(buffer, offset, length);
                offset += 4; // QTYPE + QCLASS
            }

            String best = null;
            int bestScore = -1;
            for (int i = 0; i < anCount && offset + 10 <= length; i++) {
                offset = skipDnsName(buffer, offset, length);
                if (offset + 10 > length) break;
                int type = readUShort(buffer, offset, length);
                int rdLength = readUShort(buffer, offset + 8, length);
                int rdataStart = offset + 10;
                if (rdLength <= 0 || rdataStart + rdLength > length) break;

                if (type == 0x0021) { // NBSTAT
                    int nameCount = buffer[rdataStart] & 0xFF;
                    int pos = rdataStart + 1;
                    for (int n = 0; n < nameCount && pos + 18 <= rdataStart + rdLength; n++, pos += 18) {
                        String name = decodeNetBiosName(buffer, pos);
                        if (name == null || name.isEmpty()) continue;
                        int suffix = buffer[pos + 15] & 0xFF;
                        int flags = readUShort(buffer, pos + 16, length);
                        boolean group = (flags & 0x8000) != 0;
                        int score;
                        if (group) {
                            score = 0;              // 工作组/域，不能当主机名
                        } else if (suffix == 0x00) {
                            score = 3;              // 工作站名，最准
                        } else {
                            // 0x20 文件服务名（路由器/NAS 的共享服务常见）、0x03 信使名、
                            // 0x1B/0x1C 域控名等都不是主机名，不能拿来当标题
                            score = 0;
                        }
                        if (score > bestScore) {
                            bestScore = score;
                            best = name;
                        }
                    }
                }
                offset = rdataStart + rdLength;
            }

            if (best == null || bestScore <= 0) return null;
            // 只拿到工作组名时不当作标题
            if (isWorkgroupName(best)) return null;
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** 读取无符号 16 位整数 */
    private int readUShort(byte[] buffer, int offset, int length) {
        if (offset < 0 || offset + 1 >= length) return 0;
        return ((buffer[offset] & 0xFF) << 8) | (buffer[offset + 1] & 0xFF);
    }

    /** 跳过 DNS 名字（含压缩指针），返回名字之后的偏移 */
    private int skipDnsName(byte[] buffer, int offset, int length) {
        while (offset < length) {
            int len = buffer[offset] & 0xFF;
            if (len == 0) {
                offset++;
                break;
            }
            if ((len & 0xC0) == 0xC0) { // 压缩指针
                offset += 2;
                break;
            }
            offset += len + 1;
        }
        return offset;
    }

    /** 15 字节 NetBIOS 名称：ASCII、右补空格或 \0 */
    private String decodeNetBiosName(byte[] buffer, int offset) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 15; i++) {
            int value = buffer[offset + i] & 0xFF;
            if (value == 0) break;
            if (value < 32 || value >= 127) continue;
            sb.append((char) value);
        }
        return cleanNetBiosName(sb.toString());
    }

    /**
     * 清洗 NetBIOS 名称。
     *
     * <p>NetBIOS 名字只有 15 字节，很多机器直接把自己的 IP 塞进去，
     * 于是列表里会出现「192」这种残缺数字；还有设备塞了一堆特殊符号。
     * 规则和 mDNS 一致：去掉控制字符/特殊符号，剩下的如果全是数字、
     * 形如 IP、或短到没有意义，就当成没有名字。</p>
     */
    private static String cleanNetBiosName(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean allowed = Character.isLetterOrDigit(c) || c == ' ' || c == '-'
                    || c == '_' || c == '.' || c == '(' || c == ')'
                    || c == '[' || c == ']' || c == '+' || c == '&';
            if (allowed) sb.append(c);
        }
        String name = sb.toString().replaceAll("\\s{2,}", " ").trim();
        if (name.isEmpty()) return null;

        // 全是数字 / 形如 IP → 是设备把 IP 当名字了，不是有效主机名
        int letters = 0;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isLetter(name.charAt(i))) letters++;
        }
        if (letters == 0) return null;
        if (name.matches("\\d{1,3}(\\.\\d{1,3}){0,3}")) return null;
        // 只有一个字母（"x"、"A" 之类）也没什么用
        if (name.length() < 2) return null;
        if (name.length() > 30) name = name.substring(0, 30).trim();
        return name.isEmpty() ? null : name;
    }

    /**
     * 判断是否是常见的工作组名
     */
    private boolean isWorkgroupName(String name) {
        if (name == null || name.isEmpty()) return false;
        
        String[] workgroupNames = {
            "WORKGROUP", "WORKGROUP", "MSHOME", "HOME", "DOMAIN",
            "WORK", "HOME", "LAN", "NETWORK", "LOCAL"
        };
        
        for (String workgroup : workgroupNames) {
            if (name.equalsIgnoreCase(workgroup)) {
                return true;
            }
        }
        
        return false;
    }
    
    /**
     * SSDP 设备搜索
     */
    private void searchSsdpDevices() {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setTimeToLive(2);
            socket.setSoTimeout(1500);
            
            InetAddress group = InetAddress.getByName("239.255.255.250");
            socket.joinGroup(group);
            
            String discoverMessage = "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: ssdp:all\r\n" +
                    "\r\n";
            
            byte[] buffer = discoverMessage.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length, group, 1900);
            socket.send(packet);
            
            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String responseStr = new String(response.getData(), 0, response.getLength());
                    String senderIp = response.getAddress().getHostAddress();
                    String location = extractHeaderValue(responseStr, "LOCATION");
                    String deviceIp = location != null ? extractHostFromLocation(location) : null;
                    String displayIp = deviceIp != null ? deviceIp : senderIp;
                    DebugLogger.logDiscovery("SSDP", "收到响应", displayIp + " | " + responseStr.substring(0, Math.min(400, responseStr.length())).replace("\r\n", " | "));
                    DebugLogger.logBroadcast("SSDP", displayIp, responseStr);

                    String server = extractHeaderValue(responseStr, "Server");
                    String name = server != null ? server : "SSDP设备";
                    Integer ssdpPort = null;
                    String upnpSerial = null;
                    String upnpMac = null;

                    // 抓取 UPnP 设备描述，取友好名/型号/序列号/MAC/端口
                    String[] desc = fetchUpnpDescription(location);
                    if (desc != null) {
                        String friendly = desc[0];
                        String model = desc[1];
                        String manufacturer = desc[2];
                        upnpSerial = desc[3];
                        upnpMac = desc[4];
                        try { ssdpPort = Integer.parseInt(desc[5]); } catch (Exception ignored) {}

                        StringBuilder sb = new StringBuilder();
                        if (friendly != null) sb.append(friendly);
                        if (model != null && (friendly == null || !friendly.contains(model))) {
                            if (sb.length() > 0) sb.append(" · ");
                            sb.append(model);
                        }
                        if (sb.length() > 0) {
                            name = sb.toString();
                        } else if (manufacturer != null) {
                            name = manufacturer;
                        }
                    }

                    if (name.equals(server) || name.equals("SSDP设备")) {
                        // 描述抓取失败时退回用 Server 头分类
                        if (responseStr.contains("Windows")) {
                            name = "Windows 设备";
                        } else if (responseStr.contains("DLNA")) {
                            name = "DLNA 设备";
                        } else if (server != null) {
                            name = parseUpnpServerName(server);
                        }
                    }

                    // 从 LOCATION 提取端口作为 HTTP 端口
                    if (ssdpPort == null) {
                        try {
                            int p = location != null ? new java.net.URL(location).getPort() : -1;
                            ssdpPort = p > 0 ? p : 80;
                        } catch (Exception ignored) {}
                    }

                    addDeviceWithPriority(deviceIp != null ? deviceIp : senderIp, name,
                        null, DeviceInfo.ICON_SSDP, PRIORITY_SSDP, upnpMac, ssdpPort);

                    // 序列号写入描述，方便查看详情
                    final String serialFinal = upnpSerial;
                    if (serialFinal != null) {
                        mainHandler.post(() -> {
                            for (DeviceInfo d : deviceList) {
                                if (d.getIp() != null && d.getIp().equals(displayIp)) {
                                    String old = d.getDescription();
                                    String serialLine = "序列号: " + serialFinal;
                                    if (old == null || old.isEmpty()) {
                                        d.setDescription(serialLine);
                                    } else if (!old.contains(serialFinal)) {
                                        d.setDescription(old + "\n" + serialLine);
                                    }
                                    break;
                                }
                            }
                        });
                    }
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
            
            socket.leaveGroup(group);
        } catch (Exception e) {
            DebugLogger.logDiscovery("SSDP", "搜索失败", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }
    
    /**
     * SSDP IPv6 多播发现
     * 发送 M-SEARCH 到 ff02::c:1900（IPv6 SSDP 链路本地多播）
     */
    private void searchSsdpDevicesV6() {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setTimeToLive(2);
            socket.setSoTimeout(1500);

            InetAddress group = InetAddress.getByName("ff02::c");
            socket.joinGroup(group);

            String discoverMessage = "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: [ff02::c]:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: ssdp:all\r\n" +
                    "\r\n";

            byte[] buffer = discoverMessage.getBytes(StandardCharsets.UTF_8);
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length, group, 1900);
            socket.send(packet);

            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String senderIp = response.getAddress().getHostAddress();
                    String responseStr = new String(response.getData(), 0, response.getLength());
                    String location = extractHeaderValue(responseStr, "LOCATION");
                    String deviceIp = location != null ? extractHostFromLocation(location) : null;
                    String displayIp = deviceIp != null ? deviceIp : senderIp;
                    DebugLogger.logDiscovery("SSDP_IPv6", "收到响应", displayIp + " | " + responseStr.substring(0, Math.min(300, responseStr.length())).replace("\r\n", " | "));
                    DebugLogger.logBroadcast("SSDP_IPv6", displayIp, responseStr);

                    String server = extractHeaderValue(responseStr, "Server");
                    String name = server != null ? server : "SSDP设备(IPv6)";

                    if (server != null && server.contains("Windows")) {
                        name = "Windows 设备 (IPv6)";
                    } else if (server != null && server.contains("DLNA")) {
                        name = "DLNA 设备 (IPv6)";
                    } else if (server != null) {
                        name = parseUpnpServerName(server);
                    }

                    addDeviceWithPriority(deviceIp != null ? deviceIp : senderIp, name, DeviceInfo.ICON_SSDP, PRIORITY_SSDP);
                } catch (SocketTimeoutException e) {
                    break;
                }
            }

            socket.leaveGroup(group);
        } catch (Exception e) {
            DebugLogger.logDiscovery("SSDP_IPv6", "搜索失败", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * mDNS IPv6 多播发现
     * 发送DNS-SD查询到 ff02::fb:5353，设备会响应自己的主机名
     */
    private void searchMdnsDevicesV6() {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setTimeToLive(2);
            socket.setSoTimeout(1500);
            InetAddress group = InetAddress.getByName("ff02::fb");
            socket.joinGroup(group);

            byte[] query = buildMdnsQuery("_services._dns-sd._udp.local", 12);
            DatagramPacket packet = new DatagramPacket(query, query.length, group, 5353);
            socket.send(packet);

            byte[] queryHttp = buildMdnsQuery("_http._tcp.local", 12);
            socket.send(new DatagramPacket(queryHttp, queryHttp.length, group, 5353));
            byte[] queryDevice = buildMdnsQuery("_device-info._tcp.local", 12);
            socket.send(new DatagramPacket(queryDevice, queryDevice.length, group, 5353));
            byte[] queryWorkstation = buildMdnsQuery("_workstation._tcp.local", 12);
            socket.send(new DatagramPacket(queryWorkstation, queryWorkstation.length, group, 5353));

            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String senderIp = response.getAddress().getHostAddress();
                    MdnsDevice mdns = parseMdns(receiveBuffer, response.getLength());
                    String hostname = mdns != null ? mdns.bestTitle() : null;
                    Integer mdnsPort = mdns != null ? mdns.port : null;
                    String mdnsMacV6 = mdns != null ? mdns.mac : null;
                    DebugLogger.logDiscovery("mDNS_IPv6", "收到响应", senderIp + " | 设备名="
                            + (hostname != null ? hostname : "null")
                            + (mdnsMacV6 != null ? " | MAC=" + mdnsMacV6 : "")
                            + (mdnsPort != null ? " | 端口=" + mdnsPort : ""));
                    DebugLogger.logBroadcast("mDNS_IPv6", senderIp,
                            "设备名=" + (hostname != null ? hostname : "(无)") + "\n原始报文(长度="
                                    + response.getLength() + "):\n"
                                    + RuntimeLogStore.bytesToDisplay(receiveBuffer, response.getLength()));
                    if (hostname != null) {
                        // 标题就是设备名本身，不加分类前缀（IPv6 由列表里的角标体现）
                        addDeviceWithPriority(senderIp, hostname, null,
                                DeviceInfo.ICON_COMPUTER, PRIORITY_MDNS, mdnsMacV6);
                    }
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
        } catch (Exception e) {
            DebugLogger.logDiscovery("mDNS_IPv6", "搜索失败", e.getMessage());
            android.util.Log.w(TAG, "mDNS IPv6搜索失败: " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.leaveGroup(InetAddress.getByName("ff02::fb")); } catch (Exception ignored) {}
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * mDNS 多播发现（Apple Bonjour / IoT设备）
     * 发送DNS-SD查询到224.0.0.251:5353，设备会响应自己的主机名
     */
    private void searchMdnsDevices() {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setTimeToLive(2);
            socket.setSoTimeout(1500);
            InetAddress group = InetAddress.getByName("224.0.0.251");

            // 构建DNS查询：_services._dns-sd._udp.local PTR
            byte[] query = buildMdnsQuery("_services._dns-sd._udp.local", 12); // PTR
            DatagramPacket packet = new DatagramPacket(query, query.length, group, 5353);
            socket.send(packet);

            // 额外查 _http._tcp.local 和 _device-info._tcp.local
            byte[] queryHttp = buildMdnsQuery("_http._tcp.local", 12);
            socket.send(new DatagramPacket(queryHttp, queryHttp.length, group, 5353));
            byte[] queryDevice = buildMdnsQuery("_device-info._tcp.local", 12);
            socket.send(new DatagramPacket(queryDevice, queryDevice.length, group, 5353));
            byte[] queryWorkstation = buildMdnsQuery("_workstation._tcp.local", 12);
            socket.send(new DatagramPacket(queryWorkstation, queryWorkstation.length, group, 5353));

            byte[] receiveBuffer = new byte[4096];
            long startTime = System.currentTimeMillis();
            while (System.currentTimeMillis() - startTime < 1200) {
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String senderIp = response.getAddress().getHostAddress();

                    MdnsDevice mdns = parseMdns(receiveBuffer, response.getLength());
                    String hostname = mdns != null ? mdns.bestTitle() : null;
                    Integer mdnsPort = mdns != null ? mdns.port : null;
                    String mdnsMac = mdns != null ? mdns.mac : null;
                    DebugLogger.logDiscovery("mDNS", "收到响应", senderIp + " | 设备名=" + (hostname != null ? hostname : "null")
                            + (mdns != null && mdns.hostname != null ? " | 主机名=" + mdns.hostname : "")
                            + (mdnsMac != null ? " | MAC=" + mdnsMac : "")
                            + (mdnsPort != null ? " | 端口=" + mdnsPort : ""));
                    // 记录原始 mDNS 报文（十六进制+ASCII），供运行日志核对解析结果
                    DebugLogger.logBroadcast("mDNS", senderIp,
                            "设备名=" + (hostname != null ? hostname : "(无)")
                                    + (mdnsMac != null ? " | MAC=" + mdnsMac : "")
                                    + (mdnsPort != null ? " | 服务端口=" + mdnsPort : "")
                                    + "\n原始报文(长度=" + response.getLength() + "):\n"
                                    + RuntimeLogStore.bytesToDisplay(receiveBuffer, response.getLength()));
                    if (hostname != null) {
                        // 标题就用设备自己的名字，不加任何分类前缀；
                        // MAC 从 TXT 里带出来，列表里才能显示 MAC 而不是只有 IP
                        addDeviceWithPriority(senderIp, hostname, null,
                            DeviceInfo.ICON_COMPUTER, PRIORITY_MDNS, mdnsMac, mdnsPort);
                    }
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
        } catch (Exception e) {
            DebugLogger.logDiscovery("mDNS", "搜索失败", e.getMessage());
            android.util.Log.w(TAG, "mDNS搜索失败: " + e.getMessage());
        } finally {
            if (socket != null) {
                try { socket.leaveGroup(InetAddress.getByName("224.0.0.251")); } catch (Exception e) {}
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /**
     * 构建mDNS DNS查询包
     */
    private byte[] buildMdnsQuery(String name, int qtype) {
        ByteArrayOutputStream os = new ByteArrayOutputStream();
        try {
            // DNS Header (12 bytes)
            os.write(new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
            // Encode QNAME
            for (String label : name.split("\\.")) {
                os.write((byte) label.length());
                os.write(label.getBytes(StandardCharsets.UTF_8));
            }
            os.write(0x00); // terminator
            // QTYPE (2 bytes), QCLASS (2 bytes) with unicast-response bit
            os.write(new byte[]{(byte)(qtype >> 8), (byte)(qtype & 0xFF), 0x00, 0x01});
        } catch (IOException e) {
            return new byte[0];
        }
        return os.toByteArray();
    }

    /** mDNS 解析出的设备信息 */
    private static final class MdnsDevice {
        /** 服务实例名，最像「设备名」，例如 HP OfficeJet Pro 7740 series [43A66F] */
        String instanceName;
        /** A/AAAA 记录的主机名，例如 HP7C4D8F43A66F */
        String hostname;
        /** SRV 记录里的服务端口 */
        Integer port;
        /** TXT 记录里的 mac=，统一成 38:AF:29:05:6E:F7 格式 */
        String mac;
        /** TXT 记录里的 host=，很多 IoT 设备只在这里给名字 */
        String txtHost;
        /** TXT 记录里的 model= / md= / ty= 等型号字段 */
        String model;

        String bestTitle() {
            if (instanceName != null) return instanceName;
            if (model != null) return model;
            if (txtHost != null && !txtHost.isEmpty()) return txtHost;
            return hostname;
        }
    }

    /** 域名读取结果：名字 + 下一个解析位置（压缩指针会跳着读） */
    private static final class NameResult {
        final String name;
        final int nextOffset;

        NameResult(String name, int nextOffset) {
            this.name = name;
            this.nextOffset = nextOffset;
        }
    }

    /**
     * 解析 mDNS 响应，取出「设备名 / 主机名 / 服务端口」。
     *
     * <p>只认这几种记录：PTR（服务实例名）、SRV（实例名 + 端口）、TXT（实例名）、
     * A/AAAA（主机名）。服务类型那一段（{@code _http._tcp.local}）只用来判断记录含义，
     * 绝不拼进标题——否则标题会变成 {@code http_tcplocal(HP OfficeJet...} 这种怪串。</p>
     */
    private MdnsDevice parseMdns(byte[] data, int length) {
        if (length < 12) return null;
        try {
            int questionCount = readU16(data, 4);
            int recordCount = readU16(data, 6) + readU16(data, 8) + readU16(data, 10);
            if (recordCount <= 0) return null;

            // 跳过 question section
            int offset = 12;
            for (int q = 0; q < questionCount; q++) {
                NameResult question = readMdnsName(data, length, offset);
                if (question == null) return null;
                offset = question.nextOffset + 4;
            }

            MdnsDevice device = new MdnsDevice();
            for (int i = 0; i < recordCount && offset + 10 <= length; i++) {
                NameResult owner = readMdnsName(data, length, offset);
                if (owner == null) break;
                offset = owner.nextOffset;
                if (offset + 10 > length) break;
                int type = readU16(data, offset);
                int rdLength = readU16(data, offset + 8);
                int rdataOffset = offset + 10;
                if (rdataOffset + rdLength > length) break;

                switch (type) {
                    case 12: { // PTR：owner 是服务类型，RDATA 指向服务实例名
                        if (isMdnsServiceType(owner.name)) {
                            NameResult target = readMdnsName(data, length, rdataOffset);
                            if (target != null && device.instanceName == null) {
                                device.instanceName = mdnsTitle(target.name);
                            }
                        }
                        break;
                    }
                    case 33: { // SRV：owner 就是服务实例名，RDATA 里有端口
                        if (device.instanceName == null) {
                            device.instanceName = mdnsTitle(owner.name);
                        }
                        if (rdLength >= 6) {
                            int port = readU16(data, rdataOffset + 4);
                            if (port > 0 && port <= 65535) device.port = port;
                        }
                        break;
                    }
                    case 16: { // TXT：owner 同样是服务实例名，RDATA 是若干 key=value
                        if (device.instanceName == null) {
                            device.instanceName = mdnsTitle(owner.name);
                        }
                        parseMdnsTxt(data, rdataOffset, rdLength, device);
                        break;
                    }
                    case 1:   // A
                    case 28: { // AAAA
                        if (device.hostname == null) {
                            device.hostname = mdnsTitle(owner.name);
                        }
                        break;
                    }
                    default:
                        break;
                }
                offset = rdataOffset + rdLength;
            }
            if (device.instanceName == null && device.hostname == null && device.port == null) {
                return null;
            }
            return device;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 解析 TXT 记录里的键值对。
     *
     * <p>小米/华为这类 IoT 设备的 {@code _http._tcp} 通告常把硬件信息塞进 TXT，
     * 例如 {@code host=4C058C5YAG4CC1A / mac=38:af:29:05:6e:f7 / ip=192.168.2.117}。
     * 以前整段内容被直接丢掉，设备列表里就只剩 IP，既没有 MAC 也没有名字。</p>
     */
    private static void parseMdnsTxt(byte[] data, int offset, int length, MdnsDevice device) {
        int start = offset;
        int end = Math.min(offset + length, data.length);
        int cursor = start;
        while (cursor < end) {
            int len = data[cursor] & 0xFF;
            cursor++;
            if (len == 0) continue;
            if (cursor + len > end) break;
            String entry = new String(data, cursor, len, java.nio.charset.StandardCharsets.UTF_8);
            cursor += len;
            int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            String key = entry.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT);
            String value = entry.substring(eq + 1).trim();
            if (value.isEmpty()) continue;
            switch (key) {
                case "mac": {
                    String mac = normalizeMac(value);
                    if (mac != null && device.mac == null) device.mac = mac;
                    break;
                }
                case "host":
                case "hostname":
                case "fn":
                    if (device.txtHost == null) device.txtHost = value;
                    break;
                case "model":
                case "md":
                case "product":
                case "ty":
                case "name": {
                    if (device.model == null) device.model = value;
                    break;
                }
                default:
                    break;
            }
        }
    }

    /** 把 38:af:29:05:6e:f7 / 38AF29056EF7 之类写法统一成大写冒号格式 */
    private static String normalizeMac(String raw) {
        if (raw == null) return null;
        String hex = raw.replaceAll("[^0-9a-fA-F]", "");
        if (hex.length() != 12) return null;
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(hex.substring(i, i + 2).toUpperCase(java.util.Locale.US));
        }
        return sb.toString();
    }

    private static int readU16(byte[] data, int offset) {
        if (offset + 1 >= data.length) return 0;
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    /**
     * 读取 mDNS 域名（支持压缩指针）。
     *
     * @return 名字与下一个解析位置；越界或格式异常时返回 null
     */
    private static NameResult readMdnsName(byte[] data, int length, int offset) {
        StringBuilder sb = new StringBuilder();
        int nextOffset = -1;
        int cursor = offset;
        int hops = 0;
        while (cursor >= 0 && cursor < length) {
            int labelLength = data[cursor] & 0xFF;
            if (labelLength == 0) {
                cursor++;
                break;
            }
            if ((labelLength & 0xC0) == 0xC0) {
                if (cursor + 1 >= length) return null;
                int pointer = ((labelLength & 0x3F) << 8) | (data[cursor + 1] & 0xFF);
                if (nextOffset < 0) nextOffset = cursor + 2;
                if (++hops > 8) return null;   // 防环
                cursor = pointer;
                continue;
            }
            if ((labelLength & 0xC0) != 0) return null;   // 不认识的标签类型
            cursor++;
            if (cursor + labelLength > length) return null;
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(data, cursor, labelLength, java.nio.charset.StandardCharsets.UTF_8));
            cursor += labelLength;
        }
        return new NameResult(sb.toString(), nextOffset >= 0 ? nextOffset : cursor);
    }

    /** 是否为形如 _http._tcp.local / _printer._udp.local 的服务类型名 */
    private static boolean isMdnsServiceType(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("_services._dns-sd")) return false;   // 服务类型清单，不是设备
        return lower.startsWith("_") || lower.contains("._tcp") || lower.contains("._udp");
    }

    /**
     * 把 mDNS 全名变成给人看的标题。
     *
     * <p>服务实例名的完整形式是 {@code HP OfficeJet Pro 7740 series [43A66F]._http._tcp.local}，
     * 这里在第一个以 {@code _} 开头的标签处截断，只留设备名；域名后缀（local/lan/home.arpa）一并丢掉。</p>
     */
    private static String mdnsTitle(String fullName) {
        if (fullName == null) return null;
        String[] labels = fullName.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (String label : labels) {
            String trimmed = label.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("_")) break;                       // 服务类型往后都不是设备名
            String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("local") || lower.equals("lan")
                    || lower.equals("home") || lower.equals("arpa")) break;
            if (sb.length() > 0) sb.append('.');
            sb.append(trimmed);
        }
        return cleanMdnsName(sb.toString());
    }

    /**
     * 清洗设备名字符：只保留字母（含中文）、数字、空格和少量常见符号，
     * 其余特殊符号（% $ ~ * ! 之类）一律剔除；剔完没剩几个有效字符就当无名。
     */
    private static String cleanMdnsName(String raw) {
        if (raw == null) return null;
        String name = raw.trim();
        while (name.endsWith(".")) name = name.substring(0, name.length() - 1).trim();
        if (name.isEmpty()) return null;

        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("_") || lower.contains("_tcp") || lower.contains("_udp")
                || lower.contains("_services") || lower.contains("_dns-sd")
                || lower.contains("_device-info") || lower.contains("_workstation")) {
            return null;
        }

        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean allowed = Character.isLetterOrDigit(c) || c == ' ' || c == '-'
                    || c == '_' || c == '.' || c == '(' || c == ')' || c == '['
                    || c == ']' || c == '+' || c == '&' || c == '/';
            if (allowed) sb.append(c);
        }
        String cleaned = sb.toString().replaceAll("\\s{2,}", " ").trim();
        if (cleaned.isEmpty()) return null;

        int meaningful = 0;
        for (int i = 0; i < cleaned.length(); i++) {
            if (Character.isLetterOrDigit(cleaned.charAt(i))) meaningful++;
        }
        if (meaningful < 2) return null;

        if (cleaned.length() > 60) cleaned = cleaned.substring(0, 60).trim();
        return cleaned;
    }

    /**
     * UDP 广播发现
     */
    private void searchUdpDevices() {
        int[] probePorts = {80, 8080};
        
        for (int port : probePorts) {
            if (!isScanning) break;
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket();
                socket.setBroadcast(true);
                socket.setSoTimeout(500);
                
                String message = "HELLO";
                byte[] buffer = message.getBytes(StandardCharsets.UTF_8);
                InetAddress broadcast = InetAddress.getByName("255.255.255.255");
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length, broadcast, port);
                socket.send(packet);
                
                byte[] receiveBuffer = new byte[2048];
                try {
                    DatagramPacket response = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                    socket.receive(response);
                    String senderIp = response.getAddress().getHostAddress();
                    DebugLogger.logDiscovery("UDP广播", "收到响应", senderIp + " | 端口=" + port);
                    DebugLogger.logBroadcast("UDP广播", senderIp, "端口=" + port);
                    
                    addDeviceWithPriority(senderIp, "网络设备", 
                        DeviceInfo.ICON_UNKNOWN, PRIORITY_UDP);
                } catch (SocketTimeoutException e) {
                    // 超时
                }
            } catch (Exception e) {
                // 忽略
            } finally {
                if (socket != null) {
                    try { socket.close(); } catch (Exception e) {}
                }
            }
        }
    }
    
    /**
     * 扫描路由器后台地址。
     *
     * <p>域名列表来自 {@code assets/routerList.json}。每个域名先做 DNS 解析，
     * 只保留内网地址（DNS 被污染 / 开了 Private DNS 时解析到的公网地址直接丢弃，
     * 不建立任何 TCP 连接）；拿到内网 IP 后才探测 80/443。</p>
     *
     * @param probeHttp true=主动模式，抓 HTTP 标题；false=安静模式，只做 DNS
     */
    private void scanRouterBackends(boolean probeHttp) {
        if (routerList.isEmpty() || !isScanning) return;

        int total = routerList.size();
        int concurrency = Math.min(10, total);
        final Semaphore semaphore = new Semaphore(concurrency);
        final AtomicInteger progress = new AtomicInteger(0);
        final CountDownLatch latch = new CountDownLatch(total);

        for (RouterInfo router : routerList) {
            if (!isScanning) {
                for (int i = 0; i < latch.getCount(); i++) latch.countDown();
                break;
            }
            try {
                semaphore.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            executorService.execute(() -> {
                try {
                    if (isScanning) tryRouterConnect(router, probeHttp);
                } catch (Exception e) {
                    android.util.Log.d(TAG, "路由器扫描失败: " + router.link);
                } finally {
                    semaphore.release();
                    int current = progress.incrementAndGet();
                    reportProgress("扫描路由器后台 " + current + "/" + total, current, total);
                    latch.countDown();
                }
            });
        }
        try {
            boolean finished = latch.await(30, TimeUnit.SECONDS);
            if (!finished) {
                android.util.Log.w(TAG, "路由器后台扫描超时，已完成 " + (total - latch.getCount()) + "/" + total);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // 最后单独扫网关，取 HTTP 标题匹配品牌（安静模式不发 HTTP）。
        // 注意：网关通常早已被 ARP/NetBIOS 发现，这里不能因为“已存在”就跳过，
        // 否则路由器品牌永远盖不过 NetBIOS 名称。
        if (probeHttp && isScanning && gateway != null) {
            httpExecutor.execute(() -> {
                if (!isScanning) return;

                String[] result = httpFetchTitle(gateway, 80);
                int matchedPort = 80;
                if (result == null && isScanning) {
                    result = httpFetchTitle(gateway, 443);
                    matchedPort = 443;
                }
                if (result != null && isScanning) {
                    String title = result[0];
                    if (title == null || title.isEmpty()) title = "HTTP服务 (网关)";
                    String matchedBrand = RouterBrandMatcher.match(title);
                    if (matchedBrand == null) {
                        for (RouterInfo router : routerList) {
                            if (title.toLowerCase().contains(router.brand.replace("路由", "").toLowerCase())) {
                                matchedBrand = router.brand;
                                break;
                            }
                        }
                    }
                    String url = (matchedPort == 443 ? "https://" : "http://") + gateway;
                    RuntimeLogStore.record(RuntimeLogStore.P_ROUTER, gateway, "网关标题",
                            "GET " + url + " → " + title
                                    + (matchedBrand == null ? "（未匹配到品牌）" : "（品牌：" + matchedBrand + "）"));
                    // 标题优先用页面自己的名字（如「中国电信智能网关」），品牌只用来
                    // 补设备分类和图标。以前直接把标题换成「{品牌} 路由器」，既丢掉了
                    // 页面真实名称，又会出现「电信路由 路由器」这种叠词
                    addDeviceWithPriority(gateway,
                            title,
                            url,
                            DeviceInfo.ICON_ROUTER,
                            PRIORITY_ROUTER);
                    // 品牌单独作为一个标签挂到设备上，列表里就能直接看出是哪家的路由器。
                    // 标题仍然保留页面真实名称（「中国电信智能网关」比「电信路由」信息量大），
                    // 品牌只补一个标签，不再出现「路由器」重复两遍的问题。
                    if (matchedBrand != null) {
                        exposeRouterBrand(gateway, matchedBrand);
                    }
                } else if (isScanning) {
                    RuntimeLogStore.record(RuntimeLogStore.P_ROUTER, gateway, "网关标题",
                            "80 / 443 均未取到 HTTP 标题");
                }
            });
        }
    }
    
    /**
     * 把识别出的品牌登记成设备上的一个标签。
     *
     * <p>只是把 {@link RouterBrandMatcher} 的匹配结果显示出来，不再重复做识别。
     * 同时写一条运行报文，详情页点这个标签时能直接看到匹配依据。</p>
     */
    private void exposeRouterBrand(final String gateway, final String brand) {
        if (gateway == null || brand == null || brand.isEmpty()) return;
        RuntimeLogStore.record(brand, gateway, "品牌识别",
                "路由器品牌识别 → " + brand);
        mainHandler.post(() -> {
            for (DeviceInfo device : deviceList) {
                if (gateway.equals(device.getIp())) {
                    // key 用品牌名，列表标签行会显示「ARP表 · 电信路由」这种形式
                    device.addProtocolName(brand, brand);
                    if (listener != null) listener.onDeviceUpdated(device);
                    cachedDevices = new ArrayList<>(deviceList);
                    notifySnapshotChanged(cachedDevices);
                    return;
                }
            }
        });
    }

    /**
     * 尝试通过主机名找到路由器，只接受内网解析结果。
     *
     * <p>先 {@link InetAddress#getAllByName(String)} 拿全部地址并过滤公网，
     * 再对私网 IP 探测端口；这样即使 DNS 被污染、域名解析到外部网站，
     * 也不会向公网发起 TCP/HTTP 连接。</p>
     *
     * @param probeHttp true=继续探测 80/443 并抓标题；false=只登记 DNS 命中的设备
     */
    private void tryRouterConnect(RouterInfo router, boolean probeHttp) {
        if (router == null || router.link == null || router.link.isEmpty()) return;
        List<String> privateIps = resolvePrivateIps(router.link);
        if (privateIps.isEmpty()) return;
        // 同一域名可能同时解析出多个 IPv4 / IPv6（含 fe80 链路本地）。
        // 以前只取一个，导致「tplogin.cn 解析到多个地址时只显示一台」；
        // 现在每个私网地址都登记一台设备，去重后逐个探测。
        java.util.LinkedHashSet<String> uniqueIps = new java.util.LinkedHashSet<>(privateIps);
        for (String ip : uniqueIps) {
            if (!isScanning) return;
            RuntimeLogStore.record(RuntimeLogStore.P_ROUTER, ip, "域名命中",
                    router.brand + " | " + router.link + " | 内网解析");
            addDeviceWithPriority(ip, router.brand, "http://" + router.link,
                    DeviceInfo.ICON_ROUTER, PRIORITY_ROUTER, null, null, router.link);
            // 域名命中本身就是一次品牌识别。即使后面网关 HTTP 标题把标题改成
            // 「TL-WDR5620」这类型号，也要把「TP-Link」保留成品牌标签，不能丢。
            exposeRouterBrand(ip, router.brand);
            // 安静模式只做 DNS 发现，不探测 HTTP；IPv6 地址暂不做 HTTP 标题，
            // 避免 URL 里的方括号/scope 处理出错（品牌已经由 DNS 命中登记）。
            if (!probeHttp || ip.indexOf(':') >= 0) continue;
            for (int port : new int[]{80, 443}) {
                if (!isScanning) return;
                if (!isPortOpen(ip, port, 500)) continue;
                final String finalIp = ip;
                final int finalPort = port;
                final String finalLink = router.link;
                httpExecutor.execute(() -> {
                    if (!isScanning) return;
                    String[] res = httpFetchTitle(finalIp, finalPort, finalLink);
                    if (res != null) {
                        String title = res[0];
                        if (title == null || title.isEmpty()) title = "HTTP服务";
                        RuntimeLogStore.record(RuntimeLogStore.P_ROUTER, finalIp,
                                "HTTP 标题", finalLink + " → " + title);
                        addDeviceWithPriority(finalIp, title, "http://" + finalLink,
                                DeviceInfo.ICON_HTTP, PRIORITY_HTTP, null, finalPort);
                    }
                });
                break;
            }
        }
    }

    /**
     * 解析域名并只返回内网地址。
     *
     * <p>DNS 被污染或开启 Private DNS 时，路由器域名可能解析到公网网站。
     * 这里在建立 Socket 前就把公网地址全部丢掉，保证扫描只发生在内网。</p>
     */
    private List<String> resolvePrivateIps(String host) {
        List<String> result = new ArrayList<>();
        for (InetAddress address : resolvePrivateAddresses(host)) {
            String ip = address.getHostAddress();
            if (ip == null || ip.isEmpty()) continue;
            // IPv4-mapped IPv6 与同一个 IPv4 是同一台设备，归一到 IPv4 再去重
            if (ip.startsWith("::ffff:")) {
                ip = ip.substring("::ffff:".length());
            }
            // IPv6 链路本地地址可能带 %wlan0 scope，设备列表里只保留地址本体
            int scope = ip.indexOf('%');
            if (scope > 0) ip = ip.substring(0, scope);
            result.add(ip);
        }
        return result;
    }

    /** 解析域名并只返回内网 {@link InetAddress}（公网地址直接丢弃）。 */
    private List<InetAddress> resolvePrivateAddresses(String host) {
        List<InetAddress> result = new ArrayList<>();
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null) return result;
            for (InetAddress address : addresses) {
                if (address == null) continue;
                String ip = address.getHostAddress();
                if (ip == null || ip.isEmpty()) continue;
                String normalized = ip;
                if (normalized.startsWith("::ffff:")) {
                    normalized = normalized.substring("::ffff:".length());
                }
                if (isPrivateIP(normalized)) {
                    result.add(address);
                }
            }
        } catch (Exception e) {
            android.util.Log.d(TAG, "路由器域名解析失败: " + host + " " + e.getMessage());
        }
        return result;
    }
    
    // ==================== 辅助方法 ====================
    
    /**
     * 添加设备（带优先级控制）
     */
    private void addDeviceWithPriority(String ip, String title, int iconType, int priority) {
        addDeviceWithPriority(ip, title, null, iconType, priority, null, null);
    }

    private void addDeviceWithPriority(String ip, String title, int iconType,
                                       int priority, String mac) {
        addDeviceWithPriority(ip, title, null, iconType, priority, mac, null);
    }

    private void addDeviceWithPriority(String ip, String title, String description, int iconType, int priority) {
        addDeviceWithPriority(ip, title, description, iconType, priority, null, null);
    }

    private void addDeviceWithPriority(String ip, String title, String description,
                                       int iconType, int priority, String mac) {
        addDeviceWithPriority(ip, title, description, iconType, priority, mac, null);
    }

    /**
     * 带端口的设备登记：记录标题、MAC、描述与发现的服务端口。
     *
     * @param port 发现的服务端口（如 HTTP 80、RTSP 554）；可为 null
     */
    private void addDeviceWithPriority(String ip, String title, String description,
                                       int iconType, int priority, String mac, Integer port) {
        addDeviceWithPriority(ip, title, description, iconType, priority, mac, port, null);
    }

    /**
     * 带端口和路由器域名的设备登记。
     *
     * @param webHost 路由器后台域名（如 tplogin.cn）；普通 HTTP/SSDP 设备传 null
     */
    private void addDeviceWithPriority(String ip, String title, String description,
                                       int iconType, int priority, String mac, Integer port,
                                       String webHost) {
        if (ip == null || ip.isEmpty()) return;
        
        final String finalIp = ip;
        final String finalTitle = title != null ? title : "未知设备";
        final String finalDesc = description;
        final int finalIconType = iconType;
        final String finalMac = mac;
        final Integer finalPort = port;
        final String finalWebHost = webHost;
        final String protocolLabel = PROTOCOL_LABELS.getOrDefault(priority, "未知协议");
        // 用用户配置的排序权重代替固定数字：越小越优先，决定最终显示哪个名称
        final int finalPriority = protocolRanks.getOrDefault(protocolLabel, priority + 100);
        
        mainHandler.post(() -> {
            // 检查是否已存在
            for (DeviceInfo device : deviceList) {
                if (device.getIp().equals(finalIp)) {
                    device.addProtocolName(protocolLabel, finalTitle);
                    device.setDiscoveryPriority(finalPriority);
                    if (finalMac != null && !finalMac.isEmpty()) {
                        device.setMacAddress(finalMac);
                    }
                    if (finalPort != null) {
                        device.addPort(finalPort);
                    }
                    if (finalWebHost != null && !finalWebHost.isEmpty()
                            && (device.getWebHost() == null || device.getWebHost().isEmpty())) {
                        device.setWebHost(finalWebHost);
                    }
                    Integer currentPriority = devicePriorities.get(finalIp);
                    // 设备页直接设置过标题时（例如路由器品牌），以 titleSource 的优先级为准
                    String currentSource = device.getTitleSource();
                    if (currentSource != null) {
                        Integer sourceRank = protocolRanks.get(currentSource);
                        if (sourceRank != null) {
                            currentPriority = sourceRank;
                        }
                    }
                    boolean betterName = currentPriority == null || finalPriority <= currentPriority
                            || (device.getIconType() == DeviceInfo.ICON_PING
                            && finalIconType != DeviceInfo.ICON_PING);
                    if (betterName) {
                        device.setTitle(finalTitle);
                        device.setTitleSource(protocolLabel);
                        device.setIconType(finalIconType);
                        if (finalDesc != null) device.setDescription(finalDesc);
                        devicePriorities.put(finalIp, finalPriority);
                        deviceNames.put(finalIp, finalTitle);
                    }
                    // 名称没被覆盖也要通知界面：端口、MAC、协议标签、描述都可能刚补充进来。
                    // 以前只在 betterName 时回调，导致「网关先由页面塞了占位名」这类情况下
                    // 界面永远收不到后续更新（名字被挡在占位名上改不掉）
                    if (listener != null) {
                        listener.onDeviceUpdated(device);
                    }
                    cachedDevices = new ArrayList<>(deviceList);
                    notifySnapshotChanged(cachedDevices);
                    return;
                }
            }
            
            // 添加新设备
            DeviceInfo device = new DeviceInfo();
            device.setIp(finalIp);
            device.setTitle(finalTitle);
            device.setTitleSource(protocolLabel);
            device.setIconType(finalIconType);
            device.setDiscoveryPriority(finalPriority);
            if (finalDesc != null) device.setDescription(finalDesc);
            if (finalWebHost != null && !finalWebHost.isEmpty()) {
                device.setWebHost(finalWebHost);
            }
            if (finalMac != null && !finalMac.isEmpty()) {
                device.setMacAddress(finalMac);
            }
            if (finalPort != null) {
                device.addPort(finalPort);
            }
            device.addProtocolName(protocolLabel, finalTitle);
            
            deviceList.add(device);
            devicePriorities.put(finalIp, finalPriority);
            deviceNames.put(finalIp, finalTitle);
            scannedIps.put(finalIp, true);
            
            cachedDevices = new ArrayList<>(deviceList);
            notifySnapshotChanged(cachedDevices);
            if (listener != null) {
                listener.onDeviceFound(device);
            }
        });
    }
    
    private boolean isPrivateIP(String ipStr) {
        if (ipStr == null || ipStr.isEmpty()) return false;
        String ip = ipStr;
        if (ip.startsWith("::ffff:")) ip = ip.substring("::ffff:".length());
        // IPv4 私有地址 / 链路本地
        if (ip.startsWith("10.") ||
            ip.startsWith("192.168.") ||
            ip.startsWith("169.254.") ||
            ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")) return true;
        // IPv6 唯一本地地址 fc00::/7、链路本地 fe80::/10（fe80~febf）
        String lower = ip.toLowerCase(java.util.Locale.US);
        return lower.startsWith("fc") || lower.startsWith("fd")
                || lower.startsWith("fe8") || lower.startsWith("fe9")
                || lower.startsWith("fea") || lower.startsWith("feb");
    }
    
    private String extractHeaderValue(String response, String headerName) {
        if (response == null || headerName == null) return null;
        String[] lines = response.split("\n");
        for (String line : lines) {
            if (line.toLowerCase().startsWith(headerName.toLowerCase() + ":")) {
                int colonIndex = line.indexOf(":");
                if (colonIndex != -1 && colonIndex + 1 < line.length()) {
                    return line.substring(colonIndex + 1).trim();
                }
            }
        }
        return null;
    }

    private String extractHostFromLocation(String location) {
        if (location == null) return null;
        try {
            return new java.net.URL(location).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从 LOCATION 指向的 UPnP 设备描述 XML 中提取友好名、型号、序列号、MAC 与端口。
     *
     * SSDP 的 M-SEARCH 响应本身只有 Server/ST 头，设备真名在描述文档里，
     * 因此需要再请求一次 LOCATION。解析失败时各字段为 null，不影响主流程。
     */
    private String[] fetchUpnpDescription(String location) {
        if (location == null || location.isEmpty()) return null;
        OkHttpClient client = null;
        try {
            client = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();
            Request request = new Request.Builder().url(location).build();
            try (Response response = client.newCall(request).execute()) {
                if (response.body() == null) return null;
                String xml = response.body().string();
                if (xml == null || xml.isEmpty()) return null;

                String friendly = extractXmlValueAnyCase(xml, "friendlyName");
                String model = extractXmlValueAnyCase(xml, "modelName");
                String manufacturer = extractXmlValueAnyCase(xml, "manufacturer");
                String serial = extractXmlValueAnyCase(xml, "serialNumber");

                // MAC 可能在 serialNumber / UDN / 专门的 MACAddress 元素里
                String mac = extractMacFromText(serial);
                if (mac == null) mac = extractMacFromText(extractXmlValueAnyCase(xml, "UDN"));
                if (mac == null) mac = extractMacFromText(extractXmlValueAnyCase(xml, "MACAddress"));
                if (mac == null) mac = extractMacFromText(serial);

                int port = 80;
                try {
                    int p = new java.net.URL(location).getPort();
                    if (p > 0) port = p;
                } catch (Exception ignored) {}

                return new String[]{friendly, model, manufacturer, serial, mac, String.valueOf(port)};
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (client != null) {
                client.dispatcher().executorService().shutdown();
                client.connectionPool().evictAll();
            }
        }
    }

    /** 大小写无关地提取 XML 标签内容 */
    private String extractXmlValueAnyCase(String content, String tag) {
        if (content == null || tag == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<\\s*" + java.util.regex.Pattern.quote(tag) + "[^>]*>(.*?)</\\s*"
                        + java.util.regex.Pattern.quote(tag) + "\\s*>",
                        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL)
                .matcher(content);
        if (m.find()) {
            String v = m.group(1).trim();
            return v.isEmpty() ? null : v;
        }
        return null;
    }

    /** 从任意文本中提取 MAC 地址（支持冒号/连字符/12位十六进制） */
    private String extractMacFromText(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)([0-9A-F]{2}(?:[:-][0-9A-F]{2}){5})")
                .matcher(text);
        if (m.find()) return m.group(1).toUpperCase(java.util.Locale.US);
        // 尝试 12 位连续十六进制（排除已是 UUID 的情况）
        m = java.util.regex.Pattern.compile("(?i)\\b([0-9A-F]{12})\\b").matcher(text);
        if (m.find()) {
            String h = m.group(1).toUpperCase(java.util.Locale.US);
            return h.replaceAll("(..)(?!$)", "$1:");
        }
        return null;
    }

    private String extractXmlValue(String content, String tagName) {
        if (content == null || tagName == null) return null;
        String startTag = "<" + tagName + ">";
        String endTag = "</" + tagName + ">";
        int startIndex = content.indexOf(startTag);
        if (startIndex == -1) return null;
        startIndex += startTag.length();
        int endIndex = content.indexOf(endTag, startIndex);
        if (endIndex == -1) return null;
        return content.substring(startIndex, endIndex).trim();
    }

    /**
     * WS-Discovery 应答的设备类型判别结果。
     *
     * <p>WS-Discovery（端口 3702 组播 239.255.255.250）不是 ONVIF 专用协议：Windows 的
     * 「网络发现」、打印机、扫描仪都会应答。以前这里只看 {@code XAddrs} 就当成 ONVIF 摄像头，
     * 结果同一台 Windows 电脑既被 mDNS/SMB 识别成电脑，又被这里覆盖成「【ONVIF】摄像头」。</p>
     */
    private static final class WsdDeviceKind {
        static final int ONVIF_CAMERA = 1;   // 摄像头 / 编码器 / NVR
        static final int COMPUTER = 2;       // Windows 电脑（pub:Computer）
        static final int PRINTER = 3;        // 打印机

        int kind;
        /** 明确的类型标签，如「摄像头」「硬盘录像机」；识别不出时为 null */
        String label;
    }

    /**
     * 从 WS-Discovery ProbeMatch 报文里判断设备到底是什么。
     *
     * <p>判据优先级：Types 里的设备类型 &gt; Scopes 里的 ONVIF 特征 &gt; XAddrs 路径特征。</p>
     *
     * @return 判别结果；完全不是局域网设备时返回 null
     */
    private WsdDeviceKind classifyWsdResponse(String responseStr) {
        if (responseStr == null || responseStr.isEmpty()) return null;

        WsdDeviceKind result = new WsdDeviceKind();

        // ① Types：最可靠的判据
        //    摄像头/编码器：dn:NetworkVideoTransmitter、tds:Device
        //    电脑：wsdp:Device pub:Computer
        String types = extractXmlText(responseStr, "Types");
        String typesLower = types == null ? "" : types.toLowerCase(java.util.Locale.ROOT);

        if (typesLower.contains("pub:computer") || typesLower.endsWith(":computer")) {
            result.kind = WsdDeviceKind.COMPUTER;
            result.label = "电脑";
            return result;
        }
        if (typesLower.contains("networkvideostorage")
                || typesLower.contains("networkvideorecording")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = "硬盘录像机";
            return result;
        }
        if (typesLower.contains("networkvideodisplay")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = "视频监视器";
            return result;
        }
        if (typesLower.contains("networkvideoencoder")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = "视频编码器";
            return result;
        }
        if (typesLower.contains("networkvideotransmitter")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = "摄像头";
            return result;
        }
        if (typesLower.contains("printer")) {
            result.kind = WsdDeviceKind.PRINTER;
            result.label = "打印机";
            return result;
        }

        // ② Scopes 里带 onvif:// 的，基本可以确定是 ONVIF 设备
        String scopes = extractXmlText(responseStr, "Scopes");
        if (scopes != null && scopes.toLowerCase(java.util.Locale.ROOT).contains("onvif.org")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = scopes.toLowerCase(java.util.Locale.ROOT).contains("networkvideostorage")
                    ? "硬盘录像机" : "摄像头";
            return result;
        }

        // ③ XAddrs 路径：Windows 电脑固定是 /<uuid>/，ONVIF 设备是 /onvif/device_service
        String xaddrs = extractXmlText(responseStr, "XAddrs");
        String xaddrsLower = xaddrs == null ? "" : xaddrs.toLowerCase(java.util.Locale.ROOT);
        if (xaddrsLower.contains("/onvif/")) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = "摄像头";
            return result;
        }
        if (typesLower.contains("device") && xaddrsLower.contains(":5357")) {
            // 5357 = Windows 的 Function Discovery Resource Publication 服务
            result.kind = WsdDeviceKind.COMPUTER;
            result.label = "电脑";
            return result;
        }

        // ④ 有 XAddrs 但判不出类型：当作普通 WS-Discovery 设备，不冒充摄像头
        if (xaddrs != null && !xaddrs.isEmpty()) {
            result.kind = WsdDeviceKind.ONVIF_CAMERA;
            result.label = null;
            return result;
        }
        return null;
    }

    /** 取第一个同名标签的文本内容（不区分命名空间前缀） */
    private String extractXmlText(String xml, String localName) {
        if (xml == null || localName == null) return null;
        // 匹配 <任意前缀:localName ...>内容</任意前缀:localName> 或自闭合
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "<(?:[\\w.-]+:)?" + localName + "\\b[^>]*>([^<]*)<",
                java.util.regex.Pattern.CASE_INSENSITIVE);
        java.util.regex.Matcher matcher = pattern.matcher(xml);
        if (!matcher.find()) return null;
        String text = matcher.group(1);
        return text == null || text.trim().isEmpty() ? null : text.trim();
    }

    /**
     * 从 ONVIF WS-Discovery 响应的 Scopes 中提取设备标题。
     *
     * Scopes 形如：
     *   onvif://www.onvif.org/name/ONVIF_IPNC
     *   onvif://www.onvif.org/Hardware/DM36X_IPNC
     *   onvif://www.onvif.org/name/HD%20IPC   （需 URL 解码）
     * 其中 name/hardware 的大小写在不同厂商间不统一，这里做大小写无关匹配。
     *
     * @return 形如 "ONVIF_IPNC (DM36X_IPNC)" 的标题；提取不到时返回 null
     */
    private String extractOnvifTitle(String responseStr) {
        if (responseStr == null) return null;
        // 定位 <...Scopes ...> 与对应的 </...Scopes>
        int openTag = responseStr.indexOf("Scopes");
        if (openTag == -1) return null;
        int tagEnd = responseStr.indexOf('>', openTag);
        if (tagEnd == -1) return null;
        int contentStart = tagEnd + 1;
        int closeTag = responseStr.indexOf("</", contentStart);
        if (closeTag == -1) return null;

        String scopes = responseStr.substring(contentStart, closeTag);
        String name = null;
        String hardware = null;
        for (String token : scopes.trim().split("\\s+")) {
            if (token.isEmpty()) continue;
            String lower = token.toLowerCase(java.util.Locale.US);
            int nameIdx = lower.indexOf("/name/");
            int hwIdx = lower.indexOf("/hardware/");
            if (nameIdx >= 0 && name == null) {
                name = token.substring(nameIdx + 6);
            } else if (hwIdx >= 0 && hardware == null) {
                hardware = token.substring(hwIdx + 10);
            }
        }
        name = decodeScopeValue(name);
        hardware = decodeScopeValue(hardware);

        if (name == null && hardware == null) return null;
        if (name == null) return hardware;
        if (hardware == null || hardware.equalsIgnoreCase(name)) return name;
        return name + " (" + hardware + ")";
    }

    /** URL 解码 scope 值（如 HD%20IPC → HD IPC） */
    private String decodeScopeValue(String v) {
        if (v == null || v.isEmpty()) return null;
        String decoded;
        try {
            decoded = java.net.URLDecoder.decode(v, "UTF-8");
        } catch (Exception e) {
            decoded = v;
        }
        decoded = decoded.trim();
        return decoded.isEmpty() ? null : decoded;
    }

    /**
     * 从 ONVIF 响应的 XAddrs 中提取服务端口。
     *
     * XAddrs 形如 http://192.168.1.10:80/onvif/device_service，
     * 端口缺省为 80。
     *
     * @return 服务端口；解析失败返回 null
     */
    private Integer extractOnvifPort(String responseStr) {
        if (responseStr == null) return null;
        int idx = responseStr.indexOf("XAddrs");
        if (idx == -1) return null;
        int tagEnd = responseStr.indexOf('>', idx);
        if (tagEnd == -1) return null;
        int contentEnd = responseStr.indexOf('<', tagEnd + 1);
        if (contentEnd == -1) return null;
        String xaddrs = responseStr.substring(tagEnd + 1, contentEnd).trim();
        if (xaddrs.isEmpty()) return null;
        // 可能有多个地址，取第一个
        String first = xaddrs.split("\\s+")[0];
        try {
            java.net.URI uri = new java.net.URI(first);
            int p = uri.getPort();
            return p > 0 ? p : 80;
        } catch (Exception e) {
            return 80;
        }
    }
    
    private void reportProgress(String status, int progress, int total) {
        if (listener != null) {
            mainHandler.post(() -> listener.onProgress(status, progress, total));
        }
    }
    
    private void reportError(String error) {
        if (listener != null) {
            mainHandler.post(() -> listener.onError(error));
        }
    }
    
    private void finishScan() {
        isScanning = false;
        
        // 扫描完成后按IP地址排序（IPv4在前，IPv6在后，各自排序）
        deviceList.sort((a, b) -> {
            int vA = a.getIpVersion();
            int vB = b.getIpVersion();
            if (vA != vB) return Integer.compare(vA, vB);
            return NetworkUtils.compareIp(a.getIp(), b.getIp());
        });
        
        cachedDevices = new ArrayList<>(deviceList);
        notifySnapshotChanged(cachedDevices);
        persistCachedDevices();
        if (listener != null) {
            mainHandler.post(() -> listener.onScanComplete(deviceList.size()));
        }
    }
    
    public List<DeviceInfo> getDeviceList() {
        return new ArrayList<>(deviceList);
    }
    
    public void stopScan() {
        isScanning = false;
        
        // 关闭所有线程池
        if (executorService != null && !executorService.isShutdown()) {
            executorService.shutdownNow();
        }
        if (pingExecutor != null && !pingExecutor.isShutdown()) {
            pingExecutor.shutdownNow();
        }
        if (httpExecutor != null && !httpExecutor.isShutdown()) {
            httpExecutor.shutdownNow();
        }
    }
}
