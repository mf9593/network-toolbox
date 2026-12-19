package com.networktool.app.activity.tool;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.networktool.app.R;
import com.networktool.app.player.RtspPlayer;
import com.networktool.app.player.RtspPlayerView;
import com.networktool.app.adapter.SadpDeviceAdapter;
import com.networktool.app.model.SadpDevice;
import com.networktool.app.util.AppErrorLogger;
import com.networktool.app.util.DebugLogger;
import com.networktool.app.util.FullscreenHelper;
import com.networktool.app.util.LanNetworkHelper;
import com.networktool.app.util.NetworkUtils;
import com.networktool.app.util.OnvifUtil;
import com.networktool.app.util.ThemeManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.Credentials;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;


/**
 * SADP调试Activity
 * 
 * 海康威视设备搜索和管理工具
 * 使用SADP协议扫描局域网内的海康设备
 * 支持获取RTSP预览视频、修改视频配置、重启设备、同步时间等功能
 * 
 * 注意: RTSP预览功能已移至ONVIF调试页面
 */
public class SadpActivity extends AppCompatActivity {

    private static final String TAG = "SadpActivity";

    // Tab相关
    private TabLayout tabLayout;
    private LinearLayout deviceTabContent;
    private LinearLayout rtspPreviewTabContent;

    // UI组件
    private MaterialToolbar toolbar;
    private RecyclerView recyclerView;
    private View emptyView;
    private MaterialButton scanButton;
    private MaterialButton addManualButton;
    private MaterialButton clearButton;
    private MaterialButton subnetSearchButton;
    private EditText subnetInput;
    private ProgressBar scanProgressBar;
    private TextView scanStatusText;
    private TextView deviceCountText;

    // RTSP预览相关
    private TextInputEditText rtspUrlInput;
    private TextInputEditText deviceNameInput;
    private RadioGroup transportProtocolGroup;
    private MaterialButton rtspPlayButton;
    private MaterialButton rtspStopButton;
    private FrameLayout rtspPlayerContainer;
    private FrameLayout videoViewContainer;
    private ProgressBar rtspLoadingProgress;
    private TextView rtspStatusText;

    // 播放器
    private RtspPlayer nodePlayer;
    private RtspPlayerView videoView;
    private String currentTransportProtocol = "TCP";
    private boolean isPlaying = false;

    // RTSP 预览的真全屏（铺满整屏 + 沉浸）
    private ImageView rtspFullscreenBtn;
    private FullscreenHelper fullscreenHelper;
    private int videoWidth = 0;
    private int videoHeight = 0;

    // 适配器和数据
    private SadpDeviceAdapter adapter;
    private List<SadpDevice> deviceList = new ArrayList<>();

    // 线程管理
    private ExecutorService executorService;
    private Handler mainHandler;
    private boolean isScanning = false;
    /** 是否已把进程网络绑定到 WiFi/以太网 */
    private boolean lanNetworkAcquired = false;
    
    // HTTP客户端
    private OkHttpClient okHttpClient;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_device_debug);

        setupStatusBar();

        executorService = Executors.newCachedThreadPool();
        mainHandler = new Handler(Looper.getMainLooper());

        // SADP 搜索走内网广播，把进程网络绑到 WiFi/以太网，
        // 避免内网无外网时探测包从移动数据网卡发出
        lanNetworkAcquired = NetworkUtils.acquireLanNetwork(this);
        
        // 初始化OkHttpClient
        okHttpClient = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();

        initViews();
        setupToolbar();
        setupRecyclerView();
        setupTabLayout();
        initRtspPlayer();
    }

    private void setupStatusBar() {
        // setDecorFitsSystemWindows 需要 Android 11 (API 30) 以上
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(ThemeManager.getPageBackgroundColor(this));
        }
    }

    private void setupToolbar() {
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("SADP调试");
        }
        
        int themeColor = ThemeManager.getThemeColor();
        int contrastColor = ThemeManager.getContrastColor(themeColor);
        toolbar.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        toolbar.setTitleTextColor(ThemeManager.getOnSurfaceColor(this));
        toolbar.setNavigationIconTint(ThemeManager.getOnSurfaceColor(this));
    }

    private void initViews() {
        toolbar = findViewById(R.id.toolbar);
        tabLayout = findViewById(R.id.tabLayout);
        deviceTabContent = findViewById(R.id.deviceTabContent);
        rtspPreviewTabContent = findViewById(R.id.rtspTabContent);
        
        recyclerView = findViewById(R.id.recyclerView);
        emptyView = findViewById(R.id.emptyView);
        scanButton = findViewById(R.id.scanButton);
        scanProgressBar = findViewById(R.id.scanProgressBar);
        scanStatusText = findViewById(R.id.scanStatusText);
        deviceCountText = findViewById(R.id.deviceCountText);

        // RTSP相关
        rtspUrlInput = findViewById(R.id.rtspUrlInput);
        deviceNameInput = findViewById(R.id.deviceNameInput);
        transportProtocolGroup = findViewById(R.id.transportProtocolGroup);
        rtspPlayButton = findViewById(R.id.rtspPlayButton);
        rtspStopButton = findViewById(R.id.rtspStopButton);
        rtspPlayerContainer = findViewById(R.id.rtspPlayerContainer);
        videoViewContainer = findViewById(R.id.videoViewContainer);
        rtspLoadingProgress = findViewById(R.id.rtspLoadingProgress);
        rtspStatusText = findViewById(R.id.rtspStatusText);

        // 真全屏：播放器容器临时铺满整屏，标题栏 / 标签栏 / 另一页内容让位
        rtspFullscreenBtn = findViewById(R.id.rtspFullscreenBtn);
        fullscreenHelper = new FullscreenHelper(this, rtspPlayerContainer,
                findViewById(R.id.toolbar),
                findViewById(R.id.tabLayout),
                findViewById(R.id.deviceTabContent));
        if (rtspFullscreenBtn != null) {
            rtspFullscreenBtn.setOnClickListener(v -> toggleFullscreen());
        }

        ThemeManager.setupResultCard(findViewById(R.id.infoCard), this);
        // RTSP 预览页的两张卡片也要跟随主题色，否则会露出 Material3 默认灰紫底
        ThemeManager.setupResultCard(findViewById(R.id.rtspAddressCard), this);
        ThemeManager.setupResultCard(findViewById(R.id.rtspTransportCard), this);
        // 与 ONVIF 调试页同款：扫描 / 手动添加 / 网段搜索 用 tonal 按钮
        addManualButton = findViewById(R.id.addManualButton);
        clearButton = findViewById(R.id.clearButton);
        subnetSearchButton = findViewById(R.id.subnetSearchButton);
        for (int id : new int[]{R.id.scanButton, R.id.addManualButton,
                R.id.subnetSearchButton, R.id.rtspStopButton}) {
            View button = findViewById(id);
            if (!(button instanceof MaterialButton)) continue;
            ThemeManager.applyTonalButton((MaterialButton) button);
        }
        if (clearButton != null) {
            clearButton.setTextColor(ThemeManager.getAccessibleThemeColor(this));
        }
        ThemeManager.applyPrimaryButton(rtspPlayButton);
        scanStatusText.setTextColor(ThemeManager.getOnSurfaceVariantColor(this));

        // 网段搜索卡片（输入框 + 搜索按钮 + 说明）
        View subnetCard = findViewById(R.id.subnetSearchCard);
        if (subnetCard instanceof com.google.android.material.card.MaterialCardView) {
            ThemeManager.setupResultCard(
                    (com.google.android.material.card.MaterialCardView) subnetCard, this);
        }
        View subnetIcon = findViewById(R.id.subnetSearchIcon);
        if (subnetIcon instanceof ImageView) {
            ((ImageView) subnetIcon).setImageTintList(
                    android.content.res.ColorStateList.valueOf(
                            ThemeManager.getAccessibleThemeColor(this)));
        }
        View subnetInputLayout = findViewById(R.id.subnetInputLayout);
        if (subnetInputLayout instanceof com.google.android.material.textfield.TextInputLayout) {
            ThemeManager.applyInputTheme(
                    (com.google.android.material.textfield.TextInputLayout) subnetInputLayout, this);
        }
        View subnetHint = findViewById(R.id.subnetHint);
        if (subnetHint instanceof TextView) {
            ((TextView) subnetHint).setTextColor(
                    ThemeManager.getOnSurfaceVariantColor(this));
            ((TextView) subnetHint).setText(
                    "支持 192.168.2.0/24、192.168.2（默认 /24）、192.168.2.1-254 或单个 IP；"
                            + "按 SADP 单播与 HTTP ISAPI 探测海康设备，可搜索跨网段设备");
        }
        subnetInput = findViewById(R.id.subnetInput);
        if (subnetInput != null) {
            try {
                String local = NetworkUtils.getLanLocalIpv4Address(this);
                if (local != null && !local.isEmpty()) {
                    String prefix = NetworkUtils.subnetPrefix24(local);
                    if (prefix != null && !prefix.isEmpty()) {
                        subnetInput.setText(prefix + "0/24");
                    }
                }
            } catch (Exception ignored) {
            }
            subnetInput.setOnEditorActionListener((v, actionId, event) -> {
                startSubnetScanFromCard();
                return true;
            });
        }
        if (subnetSearchButton != null) {
            subnetSearchButton.setOnClickListener(v -> startSubnetScanFromCard());
        }

        // 预览页控件跟随运行时主题色：Material3 默认取主题里写死的 colorPrimary，
        // 换主题色后输入框描边、单选圆环、Tab 指示器还是旧颜色。
        ThemeManager.applyInputTheme(findViewById(R.id.rtspUrlLayout), this);
        ThemeManager.applyInputTheme(findViewById(R.id.deviceNameLayout), this);
        for (int id : new int[]{R.id.protocolTcp, R.id.protocolUdp,
                R.id.protocolUdpMulticast, R.id.protocolHttp}) {
            View option = findViewById(id);
            if (option instanceof RadioButton) {
                ThemeManager.applyChoiceTheme((RadioButton) option, this);
            }
        }
        ThemeManager.applyTabTheme(tabLayout, this);
        int onVideo = ThemeManager.getOnVideoThemeColor(this);
        if (rtspLoadingProgress != null) {
            rtspLoadingProgress.setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(onVideo));
        }
        if (rtspFullscreenBtn != null) {
            rtspFullscreenBtn.setImageTintList(
                    android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
        }

        scanButton.setOnClickListener(v -> startScan());
        if (addManualButton != null) {
            addManualButton.setOnClickListener(v -> showAddManualDialog());
        }
        if (clearButton != null) {
            clearButton.setOnClickListener(v -> clearDevices());
        }
        rtspPlayButton.setOnClickListener(v -> startRtspPlayback());
        rtspStopButton.setOnClickListener(v -> stopRtspPlayback());
        
        // 传输协议选择
        transportProtocolGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.protocolTcp) {
                currentTransportProtocol = "TCP";
            } else if (checkedId == R.id.protocolUdp) {
                currentTransportProtocol = "UDP";
            } else if (checkedId == R.id.protocolUdpMulticast) {
                currentTransportProtocol = "UDP_MULTICAST";
            } else if (checkedId == R.id.protocolHttp) {
                currentTransportProtocol = "HTTP";
            }
        });
    }

    private void setupTabLayout() {
        tabLayout.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                if (tab.getPosition() == 0) {
                    deviceTabContent.setVisibility(View.VISIBLE);
                    rtspPreviewTabContent.setVisibility(View.GONE);
                } else {
                    deviceTabContent.setVisibility(View.GONE);
                    rtspPreviewTabContent.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });
    }

    private void initRtspPlayer() {
        // 播放器初始化在开始播放时进行
    }

    private void setupRecyclerView() {
        adapter = new SadpDeviceAdapter(new SadpDeviceAdapter.OnDeviceClickListener() {
            @Override
            public void onDeviceClick(SadpDevice device) {
                showDeviceDetails(device);
            }

            @Override
            public void onDeviceMenu(SadpDevice device) {
                showDeviceMenuDialog(device);
            }
        });

        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
    }

    /** 解析一条 SADP 响应报文；非 SADP 响应或重复序列号返回 null */
    private SadpDevice parseSadpResponse(String responseStr, String senderIp,
                                         java.util.Set<String> seenSerialNumbers) {
        if (responseStr == null) return null;
        if (!responseStr.contains("DeviceSN") && !responseStr.contains("<ProbeMatch>")) {
            return null;
        }
        String serialNumber = extractXmlValue(responseStr, "DeviceSN");
        if (serialNumber == null || serialNumber.isEmpty()) {
            return null;
        }
        if (seenSerialNumbers != null && !seenSerialNumbers.add(serialNumber)) {
            return null;
        }
        SadpDevice device = new SadpDevice();
        device.setSerialNumber(serialNumber);
        device.setIpAddress(senderIp);
        String model = extractXmlValue(responseStr, "DeviceModel");
        if (model.isEmpty()) model = extractXmlValue(responseStr, "DeviceDescription");
        device.setModel(model);
        String mac = extractXmlValue(responseStr, "MAC");
        if (mac.isEmpty()) mac = extractXmlValue(responseStr, "MacAddress");
        device.setMacAddress(mac);
        device.setSubnetMask(extractXmlValue(responseStr, "IPv4SubnetMask"));
        device.setGateway(extractXmlValue(responseStr, "IPv4Gateway"));
        String firmware = extractXmlValue(responseStr, "DeviceFirmwareVersion");
        if (firmware.isEmpty()) firmware = extractXmlValue(responseStr, "SoftwareVersion");
        device.setFirmwareVersion(firmware);
        String portStr = extractXmlValue(responseStr, "HttpPort");
        if (portStr.isEmpty()) portStr = extractXmlValue(responseStr, "DevicePort");
        try {
            device.setPort(Integer.parseInt(portStr));
        } catch (NumberFormatException e) {
            device.setPort(80);
        }
        device.setOnline(true);
        return device;
    }

    /** 一次扫描期间禁用 / 恢复所有扫描相关按钮 */
    private void setScanButtonsEnabled(boolean enabled) {
        scanButton.setEnabled(enabled);
        if (addManualButton != null) addManualButton.setEnabled(enabled);
        if (subnetSearchButton != null) subnetSearchButton.setEnabled(enabled);
    }

    /** 清空设备列表并回到空态 */
    private void clearDevices() {
        if (isScanning) return;
        deviceList.clear();
        adapter.setDevices(deviceList);
        deviceCountText.setText("0 个设备");
        emptyView.setVisibility(View.VISIBLE);
        recyclerView.setVisibility(View.GONE);
        scanStatusText.setText("点击「扫描设备」搜索局域网内的海康设备");
    }

    /** 手动添加海康设备（IP + HTTP 端口 + 可选名称） */
    private void showAddManualDialog() {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_add_onvif_device, null);
        EditText ipEdit = dialogView.findViewById(R.id.ipEdit);
        EditText portEdit = dialogView.findViewById(R.id.portEdit);
        EditText nameEdit = dialogView.findViewById(R.id.nameEdit);
        portEdit.setText("80");

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("手动添加海康设备")
                .setView(dialogView)
                .setPositiveButton("添加", (dialog, which) -> {
                    String ip = ipEdit.getText().toString().trim();
                    String portStr = portEdit.getText().toString().trim();
                    String name = nameEdit.getText().toString().trim();
                    if (ip.isEmpty()) {
                        Toast.makeText(this, "请输入IP地址", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int port = 80;
                    try {
                        port = Integer.parseInt(portStr);
                    } catch (NumberFormatException ignored) {
                    }
                    if (port <= 0 || port > 65535) port = 80;
                    for (SadpDevice d : adapter.getDevices()) {
                        if (ip.equals(d.getIpAddress()) && d.getPort() == port) {
                            Toast.makeText(this, "该设备已在列表中", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    SadpDevice device = new SadpDevice();
                    device.setIpAddress(ip);
                    device.setPort(port);
                    if (!name.isEmpty()) device.setModel(name);
                    device.setOnline(true);
                    adapter.addDevice(device);
                    deviceCountText.setText(adapter.getItemCount() + " 个设备");
                    emptyView.setVisibility(View.GONE);
                    recyclerView.setVisibility(View.VISIBLE);
                    Toast.makeText(this, "设备已添加", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 网段搜索：读取卡片输入后开始按网段探测 */
    private void startSubnetScanFromCard() {
        if (subnetInput == null) return;
        if (isScanning) return;
        String text = subnetInput.getText() == null ? "" : subnetInput.getText().toString().trim();
        List<String> hosts = OnvifUtil.parseSubnetHosts(text);
        if (hosts.isEmpty()) {
            Toast.makeText(this, "网段格式不正确，例如 192.168.2.0/24 或 192.168.2",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && subnetInput.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(subnetInput.getWindowToken(), 0);
            }
            subnetInput.clearFocus();
        } catch (Exception ignored) {
        }
        startSubnetScan(text, hosts);
    }

    /** 网段搜索时 HTTP ISAPI 探测尝试的端口（默认 80，部分设备改到 8080/8000） */
    private static final int[] SADP_SUBNET_HTTP_PORTS = {80, 8080, 8000};

    /**
     * 按网段搜索海康设备：
     * 1) 给网段内每个地址单播发送 SADP Probe（UDP 37020），设备应答直接解析成完整信息；
     * 2) 对单播没命中的地址再做 HTTP ISAPI 探测（GET /ISAPI/System/deviceInfo），
     *    返回 200 或 401+WWW-Authenticate: Digest 都算海康/ISAPI 设备。
     */
    private void startSubnetScan(String subnetText, List<String> hosts) {
        if (isScanning) return;
        isScanning = true;
        setScanButtonsEnabled(false);
        scanProgressBar.setVisibility(View.VISIBLE);
        scanStatusText.setText("正在搜索网段 " + subnetText + "（" + hosts.size() + " 个地址）...");
        deviceList.clear();
        adapter.setDevices(deviceList);
        deviceCountText.setText("0 个设备");
        emptyView.setVisibility(View.GONE);
        recyclerView.setVisibility(View.VISIBLE);

        final long startTime = System.currentTimeMillis();
        executorService.execute(() -> {
            try {
                java.util.Set<String> seen = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                java.util.Set<String> seenIps = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                sendUnicastSadpProbes(hosts, seen, seenIps);
                probeSubnetIsapi(hosts, seen, seenIps);

                final long cost = System.currentTimeMillis() - startTime;
                mainHandler.post(() -> {
                    int count = adapter.getItemCount();
                    deviceCountText.setText(count + " 个设备");
                    if (count == 0) {
                        scanStatusText.setText("网段 " + subnetText + " 内未发现海康设备（"
                                + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.VISIBLE);
                        recyclerView.setVisibility(View.GONE);
                    } else {
                        scanStatusText.setText("网段 " + subnetText + " 发现 " + count
                                + " 个海康设备（" + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.GONE);
                        recyclerView.setVisibility(View.VISIBLE);
                        Toast.makeText(SadpActivity.this,
                                "发现 " + count + " 个设备", Toast.LENGTH_SHORT).show();
                    }
                    scanProgressBar.setVisibility(View.GONE);
                    setScanButtonsEnabled(true);
                    isScanning = false;
                });
            } catch (Exception e) {
                Log.e(TAG, "SADP网段搜索异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    scanStatusText.setText("网段搜索失败: " + e.getMessage());
                    scanProgressBar.setVisibility(View.GONE);
                    setScanButtonsEnabled(true);
                    isScanning = false;
                    Toast.makeText(SadpActivity.this, "网段搜索失败: " + e.getMessage(),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /** 给网段内每个地址单播发 SADP Probe（UDP 37020）并收集应答 */
    private void sendUnicastSadpProbes(List<String> hosts, java.util.Set<String> seen,
                                       java.util.Set<String> seenIps) {
        DatagramSocket socket = null;
        try {
            String xmlMessage = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
                    "<Probe>\r\n" +
                    "<Uuid>" + java.util.UUID.randomUUID().toString() + "</Uuid>\r\n" +
                    "<Types>inquiry</Types>\r\n" +
                    "</Probe>";
            final byte[] probeData = xmlMessage.getBytes(StandardCharsets.UTF_8);
            socket = new DatagramSocket();
            socket.setSoTimeout(300);
            for (String host : hosts) {
                try {
                    socket.send(new DatagramPacket(probeData, probeData.length,
                            InetAddress.getByName(host), 37020));
                } catch (Exception ignored) {
                }
            }
            byte[] buffer = new byte[8192];
            long deadline = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                if (!(packet.getAddress() instanceof java.net.Inet4Address)) continue;
                String senderIp = packet.getAddress().getHostAddress();
                String responseStr = new String(packet.getData(), 0, packet.getLength(),
                        StandardCharsets.UTF_8);
                SadpDevice device = parseSadpResponse(responseStr, senderIp, seen);
                if (device == null) continue;
                seenIps.add(senderIp);
                publishSubnetDevice(device);
            }
        } catch (Exception e) {
            Log.w(TAG, "SADP单播探测失败: " + e.getMessage());
        } finally {
            if (socket != null) socket.close();
        }
    }

    /** 对网段内地址做 HTTP ISAPI 探测（GET /ISAPI/System/deviceInfo） */
    private void probeSubnetIsapi(List<String> hosts, java.util.Set<String> seen,
                                  java.util.Set<String> seenIps) {
        int threads = Math.min(32, Math.max(4, hosts.size()));
        java.util.concurrent.ExecutorService pool = Executors.newFixedThreadPool(threads);
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(hosts.size());
        final OkHttpClient probeClient = new OkHttpClient.Builder()
                .connectTimeout(400, TimeUnit.MILLISECONDS)
                .readTimeout(900, TimeUnit.MILLISECONDS)
                .callTimeout(1600, TimeUnit.MILLISECONDS)
                .build();
        for (String host : hosts) {
            pool.execute(() -> {
                try {
                    if (seenIps.contains(host)) return;
                    for (int port : SADP_SUBNET_HTTP_PORTS) {
                        if (seenIps.contains(host)) return;
                        try {
                            String url = "http://" + host + (port == 80 ? "" : ":" + port)
                                    + "/ISAPI/System/deviceInfo";
                            Request request = new Request.Builder().url(url).get().build();
                            try (Response response = probeClient.newCall(request).execute()) {
                                int code = response.code();
                                String body = response.body() != null ? response.body().string() : "";
                                boolean isIsapi = code == 200 && body.contains("DeviceInfo");
                                boolean needAuth = false;
                                if (!isIsapi && code == 401) {
                                    for (String header : response.headers("WWW-Authenticate")) {
                                        if (header != null && header.contains("Digest")) {
                                            needAuth = true;
                                            break;
                                        }
                                    }
                                }
                                if (!isIsapi && !needAuth) continue;

                                SadpDevice device = new SadpDevice();
                                device.setIpAddress(host);
                                device.setPort(port);
                                device.setOnline(true);
                                if (isIsapi) {
                                    parseIsapiDeviceInfo(body, device);
                                } else {
                                    device.setModel("ISAPI 设备（需认证）");
                                }
                                String serial = device.getSerialNumber();
                                if (serial != null && !serial.isEmpty()) {
                                    if (!seen.add(serial)) return;
                                } else {
                                    if (!seen.add("isapi:" + host + ":" + port)) return;
                                }
                                if (!seenIps.add(host)) return;
                                publishSubnetDevice(device);
                                return;
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        pool.shutdown();
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdownNow();
    }

    /** 把网段搜索发现的设备实时加到列表（主线程） */
    private void publishSubnetDevice(SadpDevice device) {
        mainHandler.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            adapter.addDevice(device);
            deviceCountText.setText(adapter.getItemCount() + " 个设备");
        });
    }

    /** 解析 ISAPI /ISAPI/System/deviceInfo 响应，补全型号/序列号/MAC/固件 */
    private void parseIsapiDeviceInfo(String xml, SadpDevice device) {
        try {
            javax.xml.parsers.DocumentBuilderFactory factory =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            org.w3c.dom.Document doc = factory.newDocumentBuilder().parse(
                    new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            String model = firstXmlText(doc, "model");
            if (model.isEmpty()) model = firstXmlText(doc, "deviceName");
            if (!model.isEmpty()) device.setModel(model);
            String serial = firstXmlText(doc, "serialNumber");
            if (serial.isEmpty()) serial = firstXmlText(doc, "deviceID");
            if (!serial.isEmpty()) device.setSerialNumber(serial);
            String mac = firstXmlText(doc, "macAddress");
            if (!mac.isEmpty()) device.setMacAddress(mac);
            String firmware = firstXmlText(doc, "firmwareVersion");
            if (!firmware.isEmpty()) device.setFirmwareVersion(firmware);
            String mask = firstXmlText(doc, "subnetMask");
            if (!mask.isEmpty()) device.setSubnetMask(mask);
        } catch (Exception e) {
            Log.w(TAG, "解析ISAPI设备信息失败: " + e.getMessage());
        }
    }

    private String firstXmlText(org.w3c.dom.Document doc, String localName) {
        org.w3c.dom.NodeList list = doc.getElementsByTagNameNS("*", localName);
        if (list.getLength() == 0) return "";
        String text = list.item(0).getTextContent();
        return text == null ? "" : text.trim();
    }

    /**
     * 开始扫描SADP设备
     *
     * 使用海康威视SADP协议，通过UDP多播搜索设备。
     *
     * <p>插网线时普通 socket 只会走默认网络（WiFi / 移动数据），有线网段的
     * SADP 设备收不到探测。这里按每个有线 / WiFi 网络各起一个线程，
     * socket 先绑定到对应网络再发多播，并且额外补发一次定向广播。</p>
     */
    private void startScan() {
        if (isScanning) return;

        isScanning = true;
        setScanButtonsEnabled(false);
        scanProgressBar.setVisibility(View.VISIBLE);
        scanStatusText.setText("正在扫描局域网内的海康设备...");
        deviceList.clear();
        adapter.setDevices(deviceList);

        executorService.execute(() -> {
            try {
                String xmlMessage =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
                    "<Probe>\r\n" +
                    "<Uuid>" + java.util.UUID.randomUUID().toString() + "</Uuid>\r\n" +
                    "<Types>inquiry</Types>\r\n" +
                    "</Probe>";
                final byte[] probeData = xmlMessage.getBytes(StandardCharsets.UTF_8);
                final long deadline = System.currentTimeMillis() + 5000;
                final java.util.Set<String> seenSerialNumbers =
                        java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                final java.util.List<SadpDevice> foundDevices =
                        java.util.Collections.synchronizedList(new java.util.ArrayList<>());

                java.util.List<LanNetworkHelper.LanNetwork> lanNetworks =
                        LanNetworkHelper.getLanNetworks(SadpActivity.this);

                if (lanNetworks.isEmpty()) {
                    // 没枚举到有线 / WiFi 时沿用默认网络
                    scanSadpOnNetwork(null, probeData, deadline, seenSerialNumbers, foundDevices);
                } else {
                    java.util.List<Thread> workers = new java.util.ArrayList<>();
                    for (LanNetworkHelper.LanNetwork lan : lanNetworks) {
                        Thread worker = new Thread(
                                () -> scanSadpOnNetwork(lan, probeData, deadline,
                                        seenSerialNumbers, foundDevices),
                                "sadp-" + lan.getLabel());
                        worker.start();
                        workers.add(worker);
                    }
                    long joinUntil = deadline + 1000;
                    for (Thread worker : workers) {
                        long remaining = joinUntil - System.currentTimeMillis();
                        if (remaining <= 0) break;
                        try {
                            worker.join(remaining);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }

                final int finalCount = foundDevices.size();
                mainHandler.post(() -> {
                    deviceCountText.setText(adapter.getItemCount() + " 个设备");
                    if (finalCount == 0) {
                        scanStatusText.setText("未发现海康设备");
                        emptyView.setVisibility(View.VISIBLE);
                        recyclerView.setVisibility(View.GONE);
                    } else {
                        scanStatusText.setText("发现 " + finalCount + " 个海康设备");
                        emptyView.setVisibility(View.GONE);
                        recyclerView.setVisibility(View.VISIBLE);
                        Toast.makeText(SadpActivity.this,
                                "发现 " + finalCount + " 个设备", Toast.LENGTH_SHORT).show();
                    }
                    scanProgressBar.setVisibility(View.GONE);
                    setScanButtonsEnabled(true);
                    isScanning = false;
                });

            } catch (Exception e) {
                Log.e(TAG, "SADP扫描异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    scanStatusText.setText("扫描失败: " + e.getMessage());
                    scanProgressBar.setVisibility(View.GONE);
                    setScanButtonsEnabled(true);
                    isScanning = false;
                    Toast.makeText(SadpActivity.this, "扫描失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /** 在单个网络（或 null = 默认网络）上发送 SADP 探测并接收响应 */
    private void scanSadpOnNetwork(LanNetworkHelper.LanNetwork lan,
                                   byte[] probeData,
                                   long deadline,
                                   java.util.Set<String> seenSerialNumbers,
                                   java.util.List<SadpDevice> foundDevices) {
        java.net.MulticastSocket socket = null;
        try {
            socket = new java.net.MulticastSocket(null);
            socket.setReuseAddress(true);
            if (lan != null) {
                LanNetworkHelper.bindSocket(lan, socket);
                LanNetworkHelper.bindLocal(lan, socket, 0);
            } else {
                socket.bind(new java.net.InetSocketAddress(0));
            }
            socket.setTimeToLive(4);
            socket.setBroadcast(true);
            socket.setSoTimeout(500);
            if (lan != null) {
                LanNetworkHelper.setMulticastInterface(socket, lan);
            }

            InetAddress multicastGroup = InetAddress.getByName("239.255.255.250");
            DatagramPacket sendPacket = new DatagramPacket(
                    probeData, probeData.length, multicastGroup, 37020);

            // 有线网络里有些设备只回广播、不回多播，补发一次定向广播
            InetAddress broadcast = null;
            if (lan != null && lan.ipv4 != null) {
                broadcast = LanNetworkHelper.broadcastAddress(lan.ipv4, lan.prefixLength);
            }

            socket.send(sendPacket);
            sendBroadcastProbe(socket, probeData, broadcast);
            Log.d(TAG, "SADP探测已发送: " + (lan == null ? "默认网络" : lan.getLabel()));

            Thread.sleep(500);
            socket.send(sendPacket);
            sendBroadcastProbe(socket, probeData, broadcast);
            Log.d(TAG, "SADP探测已重发: " + (lan == null ? "默认网络" : lan.getLabel()));

            byte[] receiveBuffer = new byte[8192];
            while (System.currentTimeMillis() < deadline && foundDevices.size() < 100) {
                DatagramPacket receivePacket =
                        new DatagramPacket(receiveBuffer, receiveBuffer.length);
                try {
                    socket.receive(receivePacket);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }

                String responseStr = new String(receivePacket.getData(), 0,
                        receivePacket.getLength(), StandardCharsets.UTF_8);
                if (!(receivePacket.getAddress() instanceof java.net.Inet4Address)) {
                    continue;
                }
                String senderIp = receivePacket.getAddress().getHostAddress();

                SadpDevice device = parseSadpResponse(responseStr, senderIp, seenSerialNumbers);
                if (device == null) {
                    continue;
                }
                foundDevices.add(device);

                mainHandler.post(() -> {
                    adapter.addDevice(device);
                    deviceCountText.setText(adapter.getItemCount() + " 个设备");
                });

                Log.d(TAG, "发现设备: IP=" + senderIp + ", 序列号=" + device.getSerialNumber()
                        + ", 网络=" + (lan == null ? "默认" : lan.getLabel()));
            }
        } catch (Exception e) {
            Log.e(TAG, "SADP扫描失败(" + (lan == null ? "默认网络" : lan.getLabel()) + "): "
                    + e.getMessage(), e);
        } finally {
            if (socket != null) {
                socket.close();
            }
        }
    }

    private void sendBroadcastProbe(java.net.MulticastSocket socket, byte[] probeData,
                                    InetAddress broadcast) {
        if (broadcast == null) return;
        try {
            socket.send(new DatagramPacket(probeData, probeData.length, broadcast, 37020));
        } catch (Exception e) {
            Log.w(TAG, "发送SADP广播失败: " + e.getMessage());
        }
    }

    /**
     * 判断是否是私有IP
     */
    private boolean isPrivateIP(String ip) {
        if (ip == null || ip.isEmpty()) return false;
        return ip.startsWith("10.") ||
               ip.startsWith("192.168.") ||
               ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }

    /**
     * 从XML响应中提取值
     */
    private String extractXmlValue(String content, String tagName) {
        if (content == null || tagName == null) return "";
        
        String startTag = "<" + tagName + ">";
        String endTag = "</" + tagName + ">";
        
        int startIndex = content.indexOf(startTag);
        if (startIndex == -1) return "";
        
        startIndex += startTag.length();
        int endIndex = content.indexOf(endTag, startIndex);
        if (endIndex == -1) return "";
        
        return content.substring(startIndex, endIndex).trim();
    }

    private String escapeXml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    /**
     * 显示设备详情
     */
    private void showDeviceDetails(SadpDevice device) {
        StringBuilder info = new StringBuilder();
        info.append("设备型号: ").append(device.getModel() != null ? device.getModel() : "未知").append("\n");
        info.append("IP地址: ").append(device.getIpAddress()).append("\n");
        info.append("端口: ").append(device.getPort()).append("\n");
        info.append("序列号: ").append(device.getSerialNumber() != null ? device.getSerialNumber() : "未知").append("\n");
        info.append("MAC地址: ").append(device.getMacAddress() != null ? device.getMacAddress() : "未知").append("\n");
        info.append("固件版本: ").append(device.getFirmwareVersion() != null ? device.getFirmwareVersion() : "未知").append("\n");
        info.append("通道数: ").append(device.getChannelCount()).append("\n");
        info.append("认证状态: ").append(device.isAuthenticated() ? "已认证" : "未认证");

        if (device.getRtspUrl() != null) {
            info.append("\n\nRTSP地址:\n").append(device.getRtspUrl());
        }

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("设备详情")
                .setMessage(info.toString())
                .setPositiveButton("确定", null)
                .show();
    }

    /**
     * 显示设备功能菜单
     */
    private void showDeviceMenuDialog(SadpDevice device) {
        java.util.List<com.networktool.app.adapter.ScanOptionAdapter.Option> options =
                new java.util.ArrayList<>();
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("0",
                "获取设备信息", "读取设备名称、序列号等"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("1",
                "获取RTSP预览视频", "取流地址并跳转播放"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("2",
                "修改视频配置", "编码、分辨率与帧率"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("3",
                "重启设备", "远程重启设备"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("4",
                "同步时间", "按 PC 时间校准设备"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("5",
                "修改设备密码", "更改 admin 密码"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("6",
                "复制IP地址", "复制设备 IP 到剪贴板"));

        com.networktool.app.util.OptionSheets.show(this, "设备功能菜单", device.getDisplayName(),
                options, null, option -> {
                    switch (Integer.parseInt(option.key)) {
                        case 0:
                            getDeviceInfo(device);
                            break;
                        case 1:
                            getRtspUrl(device);
                            break;
                        case 2:
                            showVideoConfigDialog(device);
                            break;
                        case 3:
                            showRestartDialog(device);
                            break;
                        case 4:
                            showSyncTimeDialog(device);
                            break;
                        case 5:
                            showChangePasswordDialog(device);
                            break;
                        case 6:
                            copyToClipboard(device.getIpAddress(), "IP地址");
                            Toast.makeText(this, "已复制IP地址", Toast.LENGTH_SHORT).show();
                            break;
                    }
                });
    }

    /**
     * 获取设备信息
     */
    private void getDeviceInfo(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> getDeviceInfo(device));
            return;
        }

        scanStatusText.setText("正在获取设备信息...");
        
        executorService.execute(() -> {
            StringBuilder info = new StringBuilder();
            
            try {
                // 获取设备基本信息
                String deviceInfoUrl = "http://" + device.getIpAddress() + "/ISAPI/System/deviceInfo";
                String response = sendHttpGet(deviceInfoUrl, device.getUsername(), device.getPassword());
                
                if (response != null) {
                    info.append("=== 设备基本信息 ===\n");
                    info.append("设备型号: ").append(extractXmlValue(response, "model")).append("\n");
                    info.append("序列号: ").append(extractXmlValue(response, "serialNumber")).append("\n");
                    info.append("固件版本: ").append(extractXmlValue(response, "firmwareVersion")).append("\n");
                    info.append("MAC地址: ").append(extractXmlValue(response, "macAddress")).append("\n");
                }
                
                // 获取网络配置
                String networkUrl = "http://" + device.getIpAddress() + "/ISAPI/System/Network/interfaces/1";
                response = sendHttpGet(networkUrl, device.getUsername(), device.getPassword());
                
                if (response != null) {
                    String ipAddress = extractXmlValue(response, "ipAddress");
                    String subnetMask = extractXmlValue(response, "subnetMask");
                    String defaultGateway = extractXmlValue(response, "defaultGateway");
                    
                    info.append("\n=== 网络配置 ===\n");
                    info.append("IP地址: ").append(ipAddress).append("\n");
                    info.append("子网掩码: ").append(subnetMask).append("\n");
                    info.append("默认网关: ").append(defaultGateway).append("\n");
                    
                    // 更新设备对象的网络配置
                    if (ipAddress != null && !ipAddress.isEmpty()) {
                        device.setIpAddress(ipAddress);
                    }
                    if (subnetMask != null && !subnetMask.isEmpty()) {
                        device.setSubnetMask(subnetMask);
                    }
                    if (defaultGateway != null && !defaultGateway.isEmpty()) {
                        device.setGateway(defaultGateway);
                    }
                }
                
                // 获取视频通道
                String channelsUrl = "http://" + device.getIpAddress() + "/ISAPI/Streaming/channels";
                response = sendHttpGet(channelsUrl, device.getUsername(), device.getPassword());
                
                if (response != null) {
                    info.append("\n=== 视频通道 ===\n");
                    // 统计通道数量
                    int count = 0;
                    int pos = 0;
                    while ((pos = response.indexOf("<id>", pos)) != -1) {
                        count++;
                        pos += 4;
                    }
                    info.append("通道数量: ").append(count > 0 ? count : "未知").append("\n");
                }
                
                final String finalInfo = info.length() > 0 ? info.toString() : "获取设备信息失败";
                mainHandler.post(() -> {
                    scanStatusText.setText("设备信息获取成功");
                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                            .setTitle("设备详情 - " + device.getDisplayName())
                            .setMessage(finalInfo)
                            .setPositiveButton("确定", null)
                            .show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("获取失败: " + e.getMessage());
                    Toast.makeText(this, "获取失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示修改密码对话框
     */
    private void showChangePasswordDialog(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> showChangePasswordDialog(device));
            return;
        }

        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_change_password, null);
        
        EditText oldPasswordEdit = dialogView.findViewById(R.id.oldPasswordEdit);
        EditText newPasswordEdit = dialogView.findViewById(R.id.newPasswordEdit);
        EditText confirmPasswordEdit = dialogView.findViewById(R.id.confirmPasswordEdit);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("修改设备密码")
                .setView(dialogView)
                .setPositiveButton("确定", (dialog, which) -> {
                    String oldPassword = oldPasswordEdit.getText().toString().trim();
                    String newPassword = newPasswordEdit.getText().toString().trim();
                    String confirmPassword = confirmPasswordEdit.getText().toString().trim();
                    
                    if (oldPassword.isEmpty() || newPassword.isEmpty()) {
                        Toast.makeText(this, "请填写完整", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    if (!newPassword.equals(confirmPassword)) {
                        Toast.makeText(this, "两次输入的新密码不一致", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    changePassword(device, oldPassword, newPassword);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 修改设备密码
     */
    private void changePassword(SadpDevice device, String oldPassword, String newPassword) {
        scanStatusText.setText("正在修改密码...");
        
        executorService.execute(() -> {
            try {
                // 海康 ISAPI 修改密码：先 GET 当前用户配置，改 password 后整体 PUT 回去
                // （ISAPI 的 XML 命名空间是 ver20/XMLSchema，PUT 不认 <oldPassword> 元素，
                // 旧密码通过 HTTP 认证头携带）
                String url = "http://" + device.getIpAddress() + "/ISAPI/Security/users/1";
                String current = sendHttpGet(url, device.getUsername(), oldPassword);
                String xml = null;
                if (current != null && current.contains("<User")) {
                    if (current.contains("<password>")) {
                        xml = current.replaceAll("(?s)<password>.*?</password>",
                                "<password>" + escapeXml(newPassword) + "</password>");
                    } else {
                        int close = current.lastIndexOf("</User>");
                        if (close > 0) {
                            xml = current.substring(0, close)
                                    + "<password>" + escapeXml(newPassword) + "</password>"
                                    + current.substring(close);
                        }
                    }
                }
                if (xml == null) {
                    // 拿不到当前用户配置时退回最小 User 对象（不带非标准的 oldPassword 字段）
                    xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                            "<User xmlns=\"http://www.hikvision.com/ver20/XMLSchema\" version=\"2.0\">\n" +
                            "  <id>1</id>\n" +
                            "  <userName>" + escapeXml(device.getUsername()) + "</userName>\n" +
                            "  <password>" + escapeXml(newPassword) + "</password>\n" +
                            "</User>";
                }
                String response = sendHttpPut(url, device.getUsername(), oldPassword, xml);
                
                mainHandler.post(() -> {
                    if (response != null) {
                        device.setPassword(newPassword);
                        device.setAuthenticated(true);
                        scanStatusText.setText("密码修改成功");
                        Toast.makeText(this, "密码已修改", Toast.LENGTH_SHORT).show();
                    } else {
                        scanStatusText.setText("密码修改失败");
                        Toast.makeText(this, "密码修改失败，请检查旧密码", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     */
    private void getRtspUrl(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> getRtspUrl(device));
            return;
        }

        scanStatusText.setText("正在获取RTSP地址...");
        
        executorService.execute(() -> {
            try {
                // 使用海康ISAPI协议获取RTSP地址
                String url = "http://" + device.getIpAddress() + "/ISAPI/Streaming/Channels/101";
                String response = sendHttpGet(url, device.getUsername(), device.getPassword());
                
                if (response != null) {
                    // 解析RTSP地址
                    String rtspUrl = extractRtspUrl(response, device);
                    final String finalUrl = rtspUrl != null ? rtspUrl :
                            "rtsp://" + urlEncodeUserInfo(device.getUsername()) + ":"
                                    + urlEncodeUserInfo(device.getPassword()) + "@"
                                    + device.getIpAddress() + ":554/Streaming/Channels/101";
                    
                    mainHandler.post(() -> {
                        device.setRtspUrl(finalUrl);
                        scanStatusText.setText("RTSP地址获取成功");
                        showRtspUrlDialog(device, finalUrl);
                    });
                } else {
                    // 使用默认RTSP格式
                    final String defaultUrl = "rtsp://" + urlEncodeUserInfo(device.getUsername())
                            + ":" + urlEncodeUserInfo(device.getPassword()) + "@"
                            + device.getIpAddress() + ":554/Streaming/Channels/101";
                    
                    mainHandler.post(() -> {
                        device.setRtspUrl(defaultUrl);
                        scanStatusText.setText("使用默认RTSP格式");
                        showRtspUrlDialog(device, defaultUrl);
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("获取失败: " + e.getMessage());
                    Toast.makeText(this, "获取失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private String extractRtspUrl(String response, SadpDevice device) {
        // 从ISAPI响应中提取RTSP URL
        int start = response.indexOf("<TransportURL>");
        if (start == -1) return null;
        start += "<TransportURL>".length();
        int end = response.indexOf("</TransportURL>", start);
        if (end == -1) return null;
        
        String url = response.substring(start, end).trim().replace("&amp;", "&");
        // 替换为实际的用户名密码（特殊字符需 URL 编码）
        url = url.replace("${username}", urlEncodeUserInfo(device.getUsername()));
        url = url.replace("${password}", urlEncodeUserInfo(device.getPassword()));
        return url;
    }

    /** RTSP URL 用户信息编码：空格编码成 %20，避免密码里的 @ : / 等破坏 URL */
    private String urlEncodeUserInfo(String value) {
        if (value == null) return "";
        try {
            return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return value;
        }
    }

    private void showRtspUrlDialog(SadpDevice device, String rtspUrl) {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_rtsp_url, null);
        
        TextView urlText = dialogView.findViewById(R.id.urlText);
        urlText.setText(rtspUrl);
        urlText.setTextIsSelectable(true);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("RTSP流地址")
                .setView(dialogView)
                .setPositiveButton("预览", (dialog, which) -> {
                    // 直接进入 RTSP 播放器，并传入设备信息
                    try {
                        Intent intent = new Intent(this, RtspPlayerActivity.class);
                        intent.putExtra("main_stream_url", rtspUrl);
                        intent.putExtra("sub_stream_url", "");
                        intent.putExtra("device_name", device.getDisplayName());
                        intent.putExtra("channel_name", "通道1");
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(this, "打开预览失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("复制", (dialog, which) -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    ClipData clip = ClipData.newPlainText("RTSP URL", rtspUrl);
                    clipboard.setPrimaryClip(clip);
                    Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 显示认证对话框
     */
    private void showAuthDialog(SadpDevice device, Runnable onAuthSuccess) {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_onvif_auth, null);
        
        EditText usernameEdit = dialogView.findViewById(R.id.usernameEdit);
        EditText passwordEdit = dialogView.findViewById(R.id.passwordEdit);
        
        // 默认使用admin
        usernameEdit.setText("admin");

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("设备认证")
                .setMessage("请输入海康设备的用户名和密码")
                .setView(dialogView)
                .setPositiveButton("连接", (dialog, which) -> {
                    String username = usernameEdit.getText().toString().trim();
                    String password = passwordEdit.getText().toString();
                    
                    if (username.isEmpty() || password.isEmpty()) {
                        Toast.makeText(this, "请输入用户名和密码", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    device.setUsername(username);
                    device.setPassword(password);
                    validateCredentials(device, onAuthSuccess);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 先用 ISAPI deviceInfo 验证凭据，避免错误凭据被标记为已认证。
     */
    private void validateCredentials(SadpDevice device, Runnable onAuthSuccess) {
        scanStatusText.setText("正在验证设备凭据...");
        executorService.execute(() -> {
            String response = sendHttpGet(
                    "http://" + device.getIpAddress() + "/ISAPI/System/deviceInfo",
                    device.getUsername(), device.getPassword());
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (response != null) {
                    device.setAuthenticated(true);
                    scanStatusText.setText("设备认证成功");
                    Toast.makeText(this, "认证成功", Toast.LENGTH_SHORT).show();
                    if (onAuthSuccess != null) {
                        onAuthSuccess.run();
                    }
                } else {
                    device.setAuthenticated(false);
                    scanStatusText.setText("认证失败，请检查用户名和密码");
                    Toast.makeText(this, "认证失败，请检查用户名和密码", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    /**
     * 显示修改视频配置对话框
     */
    private void showVideoConfigDialog(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> showVideoConfigDialog(device));
            return;
        }

        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_video_config, null);
        
        Spinner streamSpinner = dialogView.findViewById(R.id.streamSpinner);
        RadioGroup encodingGroup = dialogView.findViewById(R.id.encodingGroup);
        Spinner resolutionSpinner = dialogView.findViewById(R.id.resolutionSpinner);
        
        // 填充码流选项
        String[] streamOptions = {"主码流", "子码流"};
        android.widget.ArrayAdapter<String> streamAdapter = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, streamOptions);
        streamSpinner.setAdapter(streamAdapter);
        
        // 填充分辨率选项
        String[] resolutions = {"1920x1080", "1280x720", "640x480", "320x240"};
        android.widget.ArrayAdapter<String> resAdapter = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, resolutions);
        resolutionSpinner.setAdapter(resAdapter);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("修改视频配置")
                .setView(dialogView)
                .setPositiveButton("应用", (dialog, which) -> {
                    String encoding = "H264";
                    int checkedId = encodingGroup.getCheckedRadioButtonId();
                    if (checkedId != -1) {
                        RadioButton rb = dialogView.findViewById(checkedId);
                        if (rb != null) {
                            encoding = rb.getText().toString();
                        }
                    }
                    
                    String resolution = (String) resolutionSpinner.getSelectedItem();
                    int streamIndex = streamSpinner.getSelectedItemPosition();
                    applyVideoConfig(device, encoding, resolution, streamIndex);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 应用视频配置（使用海康ISAPI标准格式）
     */
    private void applyVideoConfig(SadpDevice device, String encoding, String resolution, int streamIndex) {
        scanStatusText.setText("正在应用视频配置...");
        
        executorService.execute(() -> {
            try {
                String[] parts = resolution.split("x");
                int width = Integer.parseInt(parts[0]);
                int height = Integer.parseInt(parts[1]);
                String channelId = streamIndex == 1 ? "102" : "101";
                
                // 获取当前编码配置（ISAPI 的通道配置是完整 StreamingChannel XML，PUT 时需整份回写）
                String getUrl = "http://" + device.getIpAddress() + "/ISAPI/Streaming/Channels/" + channelId;
                String currentConfig = sendHttpGet(getUrl, device.getUsername(), device.getPassword());

                if (currentConfig == null || !currentConfig.toLowerCase()
                        .contains("<videocodectype>")) {
                    // 拿不到当前通道配置时不伪造 XML：字段不全的 PUT 会被设备拒绝或丢参数
                    mainHandler.post(() -> {
                        scanStatusText.setText("配置应用失败：读取通道配置失败");
                        Toast.makeText(this, "配置应用失败：未读取到当前通道配置",
                                Toast.LENGTH_LONG).show();
                    });
                    return;
                }
                String xml = updateVideoEncoderConfig(currentConfig, encoding, width, height);
                if (xml == null) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("配置应用失败：无法解析通道配置");
                        Toast.makeText(this, "配置应用失败：设备返回的通道配置格式无法识别",
                                Toast.LENGTH_LONG).show();
                    });
                    return;
                }

                String response = sendHttpPut(getUrl, device.getUsername(), device.getPassword(), xml);
                
                mainHandler.post(() -> {
                    if (response != null) {
                        scanStatusText.setText("配置应用成功");
                        Toast.makeText(this, "配置已应用: " + encoding + " " + resolution, Toast.LENGTH_SHORT).show();
                    } else {
                        scanStatusText.setText("配置应用失败");
                        Toast.makeText(this, "配置应用失败，请检查网络连接", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 更新视频编码器配置（保留其他设置）
     */
    private String updateVideoEncoderConfig(String originalXml, String encoding, int width, int height) {
        // ISAPI StreamingChannel 的字段是 camelCase：videoCodecType / videoResolutionWidth /
        // videoResolutionHeight（用 ($1)/($2) 保留设备原来的标签大小写）
        if (!originalXml.toLowerCase().contains("<videocodectype>")) return null;
        String codec = "H265".equalsIgnoreCase(encoding) ? "H.265" : "H.264";
        String updated = originalXml.replaceAll(
                "(?i)<(videoCodecType)>[^<]*</(videoCodecType)>",
                "<$1>" + codec + "</$2>");
        updated = updated.replaceAll(
                "(?i)<(videoResolutionWidth)>[^<]*</(videoResolutionWidth)>",
                "<$1>" + width + "</$2>");
        updated = updated.replaceAll(
                "(?i)<(videoResolutionHeight)>[^<]*</(videoResolutionHeight)>",
                "<$1>" + height + "</$2>");
        return updated;
    }

    /**
     * 显示重启设备对话框
     */
    private void showRestartDialog(SadpDevice device) {
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("重启设备")
                .setMessage("确定要重启此设备吗？\n\n设备将在重启过程中暂时断开连接。")
                .setPositiveButton("重启", (dialog, which) -> {
                    executeRestart(device);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 执行重启设备（使用海康ISAPI标准格式）
     */
    private void executeRestart(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> executeRestart(device));
            return;
        }

        scanStatusText.setText("正在重启设备...");
        
        executorService.execute(() -> {
            try {
                // 海康 ISAPI 标准重启：PUT /ISAPI/System/reboot，根元素 <Reboot>
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                        "<Reboot xmlns=\"http://www.hikvision.com/ver20/XMLSchema\" version=\"2.0\"/>";
                
                String url = "http://" + device.getIpAddress() + "/ISAPI/System/reboot";
                String response = sendHttpPut(url, device.getUsername(), device.getPassword(), xml);
                
                mainHandler.post(() -> {
                    if (response != null) {
                        scanStatusText.setText("设备重启命令已发送");
                        Toast.makeText(this, "设备正在重启，请稍候", Toast.LENGTH_LONG).show();
                    } else {
                        scanStatusText.setText("重启失败，请检查认证信息或设备支持");
                        Toast.makeText(this, "重启请求失败", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("重启失败: " + e.getMessage());
                    Toast.makeText(this, "重启失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示同步时间对话框
     */
    private void showSyncTimeDialog(SadpDevice device) {
        if (!device.isAuthenticated()) {
            showAuthDialog(device, () -> showSyncTimeDialog(device));
            return;
        }

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("同步时间")
                .setMessage("确定要将设备时间与当前系统时间同步吗？")
                .setPositiveButton("同步", (dialog, which) -> {
                    syncDeviceTime(device);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 同步设备时间（使用海康ISAPI标准格式）
     */
    private void syncDeviceTime(SadpDevice device) {
        scanStatusText.setText("正在同步时间...");
        
        executorService.execute(() -> {
            try {
                // 计算当前本地时间（带时区偏移，如 2026-12-19T13:30:00+08:00）
                java.util.TimeZone tz = java.util.TimeZone.getDefault();
                int offsetMinutes = tz.getOffset(System.currentTimeMillis()) / 60000;
                int offH = offsetMinutes / 60;
                int offM = Math.abs(offsetMinutes % 60);
                String offsetStr = String.format(java.util.Locale.US, "%+03d:%02d", offH, offM);
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
                sdf.setTimeZone(tz);
                String currentTime = sdf.format(new java.util.Date()) + offsetStr;

                // 海康 ISAPI 标准：PUT /ISAPI/System/time，根元素 <Time>，字段 timeMode / localTime / timeZone
                String url = "http://" + device.getIpAddress() + "/ISAPI/System/time";
                String timeZone = "CST-8:00:00";
                String existing = sendHttpGet(url, device.getUsername(), device.getPassword());
                if (existing != null) {
                    String tzVal = extractXmlValue(existing, "timeZone");
                    if (!tzVal.isEmpty()) timeZone = tzVal;
                }
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                        "<Time xmlns=\"http://www.hikvision.com/ver20/XMLSchema\" version=\"2.0\">\n" +
                        "  <timeMode>manual</timeMode>\n" +
                        "  <localTime>" + currentTime + "</localTime>\n" +
                        "  <timeZone>" + escapeXml(timeZone) + "</timeZone>\n" +
                        "</Time>";
                String response = sendHttpPut(url, device.getUsername(), device.getPassword(), xml);
                
                mainHandler.post(() -> {
                    if (response != null) {
                        scanStatusText.setText("时间同步成功");
                        Toast.makeText(this, "设备时间已同步", Toast.LENGTH_SHORT).show();
                    } else {
                        scanStatusText.setText("时间同步失败");
                        Toast.makeText(this, "时间同步失败，请检查认证信息或网络连接", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 发送HTTP GET请求
     */
    private String sendHttpGet(String url, String username, String password) {
        return sendHttpRequest("GET", url, username, password, null);
    }

    /**
     * 发送HTTP PUT请求
     */
    private String sendHttpPut(String url, String username, String password, String body) {
        return sendHttpRequest("PUT", url, username, password, body);
    }

    /**
     * 发送HTTP POST请求
     */
    private String sendHttpPost(String url, String username, String password, String body) {
        return sendHttpRequest("POST", url, username, password, body);
    }

    /**
     * 统一 HTTP 请求入口：先 Basic，401 时再按 Digest 挑战重试。
     */
    private String sendHttpRequest(String method, String url, String username,
                                   String password, String body) {
        try {
            Request first = buildHttpRequest(method, url, body,
                    Credentials.basic(username, password));
            try (Response response = okHttpClient.newCall(first).execute()) {
                if (response.isSuccessful()) {
                    return response.body() != null ? response.body().string() : "";
                }
                if (response.code() != 401) {
                    return null;
                }
                String challenge = null;
                for (String value : response.headers("WWW-Authenticate")) {
                    if (value != null && value.contains("Digest")) {
                        challenge = value;
                        break;
                    }
                }
                String digestAuth = buildDigestAuthorization(
                        challenge, method, url, username, password);
                if (digestAuth == null) {
                    return null;
                }
                Request retry = buildHttpRequest(method, url, body, digestAuth);
                try (Response digestResponse = okHttpClient.newCall(retry).execute()) {
                    if (digestResponse.isSuccessful()) {
                        return digestResponse.body() != null
                                ? digestResponse.body().string() : "";
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "HTTP请求失败: " + e.getMessage(), e);
        }
        return null;
    }

    private Request buildHttpRequest(String method, String url, String body, String authHeader) {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("Authorization", authHeader);
        if ("GET".equals(method)) {
            builder.get();
        } else {
            RequestBody requestBody = RequestBody.create(
                    body == null ? "" : body,
                    okhttp3.MediaType.parse("application/xml; charset=utf-8"));
            builder.method(method, requestBody);
        }
        return builder.build();
    }

    /**
     * 解析 Digest 挑战并生成 Authorization 头。
     */
    private String buildDigestAuthorization(String challenge, String method,
                                             String url, String username, String password) {
        try {
            if (challenge == null) return null;
            int digestIndex = challenge.indexOf("Digest");
            if (digestIndex < 0) return null;
            String digestChallenge = challenge.substring(digestIndex + "Digest".length()).trim();
            String realm = digestParam(digestChallenge, "realm");
            String nonce = digestParam(digestChallenge, "nonce");
            String opaque = digestParam(digestChallenge, "opaque");
            String qopValue = digestParam(digestChallenge, "qop");
            if (realm == null || nonce == null) {
                return null;
            }

            java.net.URI uri = java.net.URI.create(url);
            String digestUri = uri.getRawPath() == null || uri.getRawPath().isEmpty()
                    ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                digestUri += "?" + uri.getRawQuery();
            }

            String qop = null;
            if (qopValue != null) {
                for (String item : qopValue.split(",")) {
                    if ("auth".equalsIgnoreCase(item.trim())) {
                        qop = "auth";
                        break;
                    }
                }
            }

            String nc = "00000001";
            String cnonce = java.util.UUID.randomUUID().toString().replace("-", "");
            String ha1 = md5(username + ":" + realm + ":" + password);
            String ha2 = md5(method + ":" + digestUri);
            String response;
            if (qop != null) {
                response = md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);
            } else {
                response = md5(ha1 + ":" + nonce + ":" + ha2);
            }

            StringBuilder header = new StringBuilder("Digest ");
            header.append("username=\"").append(escapeQuoted(username)).append("\", ");
            header.append("realm=\"").append(escapeQuoted(realm)).append("\", ");
            header.append("nonce=\"").append(escapeQuoted(nonce)).append("\", ");
            header.append("uri=\"").append(escapeQuoted(digestUri)).append("\", ");
            header.append("response=\"").append(response).append("\", ");
            header.append("algorithm=MD5");
            if (qop != null) {
                header.append(", qop=").append(qop);
                header.append(", nc=").append(nc);
                header.append(", cnonce=\"").append(cnonce).append("\"");
            }
            if (opaque != null) {
                header.append(", opaque=\"").append(escapeQuoted(opaque)).append("\"");
            }
            return header.toString();
        } catch (Exception e) {
            Log.w(TAG, "生成Digest认证失败: " + e.getMessage());
            return null;
        }
    }

    private String digestParam(String header, String key) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?i)(?:^|,\\s*)" + java.util.regex.Pattern.quote(key)
                        + "\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))").matcher(header);
        if (matcher.find()) {
            return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        }
        return null;
    }

    private String md5(String input) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : bytes) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String escapeQuoted(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * 复制到剪贴板
     */
    private void copyToClipboard(String text, String label) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(label, text);
        clipboard.setPrimaryClip(clip);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // ExoPlayer 支持多实例，无需特殊处理
        // 避免与随后打开的 RtspPlayerActivity 争用同一个 native 实例。
        if (nodePlayer != null) {
            stopRtspPlayback();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopRtspPlayback();
        if (executorService != null) {
            executorService.shutdownNow();
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (lanNetworkAcquired) {
            NetworkUtils.releaseLanNetwork(this);
            lanNetworkAcquired = false;
        }
    }

    // ==================== RTSP播放相关 ====================

    /**
     * 开始RTSP播放
     */
    private void startRtspPlayback() {
        String rtspUrl = rtspUrlInput.getText() != null ? rtspUrlInput.getText().toString().trim() : "";
        if (rtspUrl.isEmpty()) {
            Toast.makeText(this, "请输入RTSP地址", Toast.LENGTH_SHORT).show();
            return;
        }

        Log.i(TAG, "开始播放: " + rtspUrl + ", 协议: " + currentTransportProtocol);

        // 显示播放器容器
        rtspPlayerContainer.setVisibility(View.VISIBLE);
        rtspLoadingProgress.setVisibility(View.VISIBLE);
        rtspStatusText.setText("正在连接...");

        // 如果已有播放器,先停止
        if (nodePlayer != null) {
            stopRtspPlayback();
        }

        try {
            // 创建RtspPlayerView
            videoView = new RtspPlayerView(this);
            videoView.setRenderType(RtspPlayerView.RenderType.SURFACEVIEW);
            // 默认按比例适应：完整画面不裁切（全屏时再切成裁剪铺满）
            videoView.setUIViewContentMode(RtspPlayerView.UIViewContentMode.ScaleAspectFit);

            // 清除旧视图并添加新视图
            videoViewContainer.removeAllViews();
            FrameLayout.LayoutParams layoutParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
            );
            videoViewContainer.addView(videoView, 0, layoutParams);

            // 创建RtspPlayer实例
            nodePlayer = new RtspPlayer(this);
            nodePlayer.setPlayerView(videoView);
            // 比例模式同步给解码器：只调视图大小不够，解码器默认会在画面四周留黑
            videoView.setOnContentModeChangeListener(mode ->
                    nodePlayer.setVideoScalingCrop(mode != RtspPlayerView.UIViewContentMode.ScaleAspectFit));

            // 设置传输协议
            setTransportProtocol(nodePlayer);

            nodePlayer.setInputUrl(rtspUrl);
            nodePlayer.setVideoEnable(true);
            nodePlayer.setBufferTime(500);
            nodePlayer.setMaxBufferTime(3000);
            nodePlayer.setVolume(100);

            // 设置事件回调
            nodePlayer.setDelegate(new RtspPlayer.Delegate() {
                @Override
                public void onEventCallback(RtspPlayer player, int event, String msg) {
                    runOnUiThread(() -> handleRtspPlayerEvent(event, msg));
                }
            });

            // 开始播放
            nodePlayer.start();
            isPlaying = true;
            Log.i(TAG, "播放器已启动 (" + currentTransportProtocol + ")");

        } catch (Exception e) {
            String errorMsg = "播放器初始化失败: " + e.getMessage();
            Log.e(TAG, errorMsg, e);
            rtspStatusText.setText(errorMsg);
            rtspLoadingProgress.setVisibility(View.GONE);
            Toast.makeText(this, errorMsg, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 设置传输协议
     */
    private void setTransportProtocol(RtspPlayer player) {
        switch (currentTransportProtocol) {
            case "TCP":
                player.setRtspTransport(RtspPlayer.RTSP_TRANSPORT_TCP);
                break;
            case "UDP":
                player.setRtspTransport(RtspPlayer.RTSP_TRANSPORT_UDP);
                break;
            case "UDP_MULTICAST":
                player.setRtspTransport(RtspPlayer.RTSP_TRANSPORT_UDP_MULTICAST);
                break;
            case "HTTP":
                player.setRtspTransport(RtspPlayer.RTSP_TRANSPORT_HTTP);
                break;
            default:
                player.setRtspTransport(RtspPlayer.RTSP_TRANSPORT_TCP);
                break;
        }
    }

    /**
     * 处理RTSP播放器事件
     */
    private void handleRtspPlayerEvent(int event, String msg) {
        syncVideoSize();
        switch (event) {
            case 1001: // 连接中
                rtspStatusText.setText("正在连接...");
                Log.i(TAG, "播放器: 连接中");
                break;
            case 1101: // 已连接
                rtspStatusText.setText("已连接到服务器");
                Log.i(TAG, "播放器: 已连接");
                break;
            case 1104: // 开始播放
                rtspStatusText.setText("正在播放");
                isPlaying = true;
                rtspLoadingProgress.setVisibility(View.GONE);
                Log.i(TAG, "播放器: 开始播放");
                break;
            case 1004: // 停止播放
                rtspStatusText.setText("已停止播放");
                isPlaying = false;
                Log.i(TAG, "播放器: 停止播放");
                break;
            case 1000: // 错误
                String errorMsg = "播放错误: " + msg;
                Log.e(TAG, errorMsg);
                rtspStatusText.setText(errorMsg);
                isPlaying = false;
                rtspLoadingProgress.setVisibility(View.GONE);
                Log.e(TAG, errorMsg);
                break;
            default:
                Log.d(TAG, "未知事件: " + event);
                break;
        }
    }

    /**
     * 停止RTSP播放
     */
    private void stopRtspPlayback() {
        Log.i(TAG, "停止播放");

        if (nodePlayer != null) {
            try {
                nodePlayer.stop();
                nodePlayer.release();
            } catch (Exception e) {
                Log.e(TAG, "停止播放失败: " + e.getMessage(), e);
            }
            nodePlayer = null;
        }

        isPlaying = false;
        // 停止时若还在全屏，先退出全屏再收起播放器
        if (fullscreenHelper != null && fullscreenHelper.isFullscreen()) {
            fullscreenHelper.exit();
        }
        setFullscreenIcon(false);
        if (videoView != null) {
            try {
                videoViewContainer.removeView(videoView);
            } catch (Exception ignored) {
            }
            videoView = null;
        }
        rtspPlayerContainer.setVisibility(View.GONE);
        rtspLoadingProgress.setVisibility(View.GONE);
        rtspStatusText.setText("准备播放");
    }

    /* ==================== 画面比例 / 真全屏 ==================== */

    /** 切换全屏：非全屏按比例适应（完整画面），全屏裁剪铺满（无黑边） */
    private void toggleFullscreen() {
        if (videoView == null || nodePlayer == null) {
            Toast.makeText(this, "先播放视频再全屏", Toast.LENGTH_SHORT).show();
            return;
        }
        if (fullscreenHelper == null) return;
        if (fullscreenHelper.isFullscreen()) {
            fullscreenHelper.exit();
            videoView.setUIViewContentMode(RtspPlayerView.UIViewContentMode.ScaleAspectFit);
            setFullscreenIcon(false);
        } else {
            if (fullscreenHelper.enter()) {
                videoView.setUIViewContentMode(RtspPlayerView.UIViewContentMode.ScaleAspectFill);
                setFullscreenIcon(true);
            }
        }
    }

    private void setFullscreenIcon(boolean fullscreen) {
        if (rtspFullscreenBtn != null) {
            rtspFullscreenBtn.setImageResource(fullscreen
                    ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        }
    }

    /** 同步视频原始尺寸，比例模式要靠它算显示区域 */
    private void syncVideoSize() {
        if (nodePlayer == null || videoView == null) return;
        try {
            int width = nodePlayer.getVideoWidth();
            int height = nodePlayer.getVideoHeight();
            if (width > 0 && height > 0 && (width != videoWidth || height != videoHeight)) {
                videoWidth = width;
                videoHeight = height;
                videoView.setVideoSize(width, height);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (fullscreenHelper != null && fullscreenHelper.isFullscreen()) {
            toggleFullscreen();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && fullscreenHelper != null) {
            fullscreenHelper.refreshImmersive();
        }
    }
}
