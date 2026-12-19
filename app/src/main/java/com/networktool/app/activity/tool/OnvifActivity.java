package com.networktool.app.activity.tool;

import android.content.Intent;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import android.util.Log;
import android.graphics.PorterDuff;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import android.widget.RadioGroup;
import android.widget.RadioButton;
import android.widget.SeekBar;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import com.networktool.app.R;
import com.networktool.app.player.RtspPlayer;
import com.networktool.app.player.RtspPlayerView;
import com.networktool.app.adapter.OnvifDeviceAdapter;
import com.networktool.app.model.OnvifDevice;
import com.networktool.app.util.AppErrorLogger;
import com.networktool.app.util.FullscreenHelper;
import com.networktool.app.util.NetworkUtils;
import com.networktool.app.util.OnvifUtil;
import com.networktool.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.MediaType;
import okhttp3.Credentials;

/**
 * Onvif调试Activity - 包含设备发现和RTSP预览
 * 
 * 提供Onvif摄像头设备发现和控制功能：
 * - WS-Discovery设备发现
 * - 设备信息获取
 * - RTSP流地址获取
 * - 设备认证
 * - 手动输入RTSP地址播放
 */
public class OnvifActivity extends AppCompatActivity {
    private static final String TAG = "OnvifActivity";

    /** 从设备页跳转过来时预填的设备信息（无需重新扫描） */
    public static final String EXTRA_PREFILL_IP = "prefill_ip";
    public static final String EXTRA_PREFILL_PORT = "prefill_port";
    public static final String EXTRA_PREFILL_NAME = "prefill_name";

    // Tab相关
    private TabLayout tabLayout;
    private LinearLayout onvifLayout;
    private LinearLayout rtspInputLayout;
    
    // RTSP播放器相关
    private TextInputEditText rtspUrlInput;
    private TextInputEditText deviceNameInput;
    private com.google.android.material.button.MaterialButton rtspPlayButton;
    private com.google.android.material.button.MaterialButton rtspStopButton;    private FrameLayout rtspPlayerContainer;
    private FrameLayout videoViewContainer;
    private View rtspTopBar;
    private View rtspBottomBar;
    private ImageView rtspBackButton;
    private ImageView rtspFullscreenBtn;
    private ImageView rtspPlayPauseBtn;
    private SeekBar rtspSeekBar;
    private TextView rtspStatusText;
    private TextView rtspResolutionText;
    private ProgressBar rtspLoadingProgress;
    private TextView rtspStatusOverlay;
    private RadioGroup transportProtocolGroup;
    
    // 当前选择的传输协议
    private String currentTransportProtocol = "TCP";
    
    // 播放控制状态
    private boolean isControlsVisible = false;
    private boolean isPlaying = false;
    private boolean isFullscreen = false;
    private android.os.Handler hideHandler = new android.os.Handler(Looper.getMainLooper());
    private Runnable hideRunnable = this::hideControls;
    private static final int HIDE_DELAY = 5000;
    
    // 视频尺寸
    private int videoWidth = 0;
    private int videoHeight = 0;

    // 真全屏（铺满整屏 + 沉浸式隐藏系统栏）
    private FullscreenHelper fullscreenHelper;
    
    // RtspPlayer
    private RtspPlayer nodePlayer;
    private RtspPlayerView videoView;
    
    // 保留 appendLog 方法用于调试，但不显示 UI
    
    // Onvif相关
    private MaterialToolbar toolbar;
    private RecyclerView recyclerView;
    private LinearLayout emptyView;
    private Button scanButton;
    private Button addManualButton;
    private Button subnetSearchButton;
    private Button clearButton;
    private EditText subnetInput;
    private ProgressBar scanProgressBar;
    private TextView scanStatusText;
    private TextView deviceCountText;

    private OnvifDeviceAdapter adapter;
    private ExecutorService executorService;
    private Handler mainHandler;
    private boolean isScanning = false;
    /** 是否已把进程网络绑定到 WiFi/以太网 */
    private boolean lanNetworkAcquired = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_device_debug);

        // 设置沉浸式状态栏
        setupStatusBar();

        // 初始化工具栏
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        setupToolbar();

        // ONVIF 调试全程访问内网设备：把进程网络绑到 WiFi/以太网，
        // 避免内网无外网、系统默认网络还是移动数据时探测包发错网卡
        lanNetworkAcquired = NetworkUtils.acquireLanNetwork(this);

        // 初始化线程池（每次创建时初始化）
        executorService = Executors.newCachedThreadPool();
        mainHandler = new Handler(Looper.getMainLooper());

        initTabs();
        initViews();
        setupRecyclerView();
        initRtspPlayer();
        handlePrefillDevice();
    }

    /**
     * 处理从设备扫描页跳转过来的预填设备。
     *
     * 直接把该设备加入列表并展示，无需重新扫描，
     * 用户可立即进行连接、取流等进一步操作。
     */
    private void handlePrefillDevice() {
        String ip = getIntent().getStringExtra(EXTRA_PREFILL_IP);
        if (ip == null || ip.trim().isEmpty()) return;
        int port = getIntent().getIntExtra(EXTRA_PREFILL_PORT, 80);
        String name = getIntent().getStringExtra(EXTRA_PREFILL_NAME);

        OnvifDevice device = new OnvifDevice();
        device.setIpAddress(ip.trim());
        device.setPort(port > 0 ? port : 80);
        device.setName(name == null || name.trim().isEmpty() ? ip.trim() : name.trim());
        device.setUuid("prefill-" + ip.trim());

        adapter.addDevice(device);
        updateDeviceCount();
        emptyView.setVisibility(View.GONE);
        recyclerView.setVisibility(View.VISIBLE);
        scanStatusText.setText("已加载设备 " + ip.trim() + "，可直接连接调试");
    }

    /**
     * 初始化Tab切换 - Onvif设备、RTSP预览
     */
    private void initTabs() {
        tabLayout = findViewById(R.id.tabLayout);
        onvifLayout = findViewById(R.id.deviceTabContent);
        rtspInputLayout = findViewById(R.id.rtspTabContent);

        // 默认显示Onvif设备页
        onvifLayout.setVisibility(View.VISIBLE);
        rtspInputLayout.setVisibility(View.GONE);

        tabLayout.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int position = tab.getPosition();
                switch (position) {
                    case 0: // Onvif设备
                        onvifLayout.setVisibility(View.VISIBLE);
                        rtspInputLayout.setVisibility(View.GONE);
                        Log.i(TAG, "切换到Onvif设备页面");
                        break;
                    case 1: // RTSP预览
                        onvifLayout.setVisibility(View.GONE);
                        rtspInputLayout.setVisibility(View.VISIBLE);
                        Log.i(TAG, "切换到RTSP预览页面");
                        break;
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });
    }

    /**
     * 设置沉浸式状态栏
     */
    private void setupStatusBar() {
        // setDecorFitsSystemWindows 需要 Android 11 (API 30) 以上
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(ThemeManager.getPageBackgroundColor(this));
        }
    }

    /**
     * 设置工具栏主题
     */
    private void setupToolbar() {
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("RTSP/Onvif调试");
        }
        
        // 应用主题色到工具栏
        int themeColor = ThemeManager.getThemeColor();
        int contrastColor = ThemeManager.getContrastColor(themeColor);
        toolbar.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        toolbar.setTitleTextColor(ThemeManager.getOnSurfaceColor(this));
        toolbar.setNavigationIconTint(ThemeManager.getOnSurfaceColor(this));
    }

    private void initViews() {
        // Onvif相关
        recyclerView = findViewById(R.id.recyclerView);
        emptyView = findViewById(R.id.emptyView);
        // 设备发现卡片沿用主页卡片底色，避免和其余页面有色差
        ThemeManager.setupResultCard(findViewById(R.id.infoCard), this);
        // 次要操作按钮（扫描 / 手动添加 / 停止）统一 tonal 样式：淡主题底 + 主题色文字，
        // 背景色跟 ThemeManager 动态主题色；播放是主操作用 primary 实心。
        // TonalButton 的 XML 默认背景取静态 colorSecondaryContainer，不跟动态主题色，需在此重刷。
        for (int id : new int[]{R.id.scanButton, R.id.subnetSearchButton,
                R.id.addManualButton, R.id.rtspStopButton}) {
            View button = findViewById(id);
            if (!(button instanceof com.google.android.material.button.MaterialButton)) continue;
            ThemeManager.applyTonalButton((com.google.android.material.button.MaterialButton) button);
        }
        View playButton = findViewById(R.id.rtspPlayButton);
        if (playButton instanceof com.google.android.material.button.MaterialButton) {
            ThemeManager.applyPrimaryButton((com.google.android.material.button.MaterialButton) playButton);
        }
        scanButton = findViewById(R.id.scanButton);
        addManualButton = findViewById(R.id.addManualButton);
        clearButton = findViewById(R.id.clearButton);
        // 网段搜索卡片：独立卡片（输入框 + 搜索按钮 + 说明）
        View subnetCard = findViewById(R.id.subnetSearchCard);
        if (subnetCard instanceof com.google.android.material.card.MaterialCardView) {
            ThemeManager.setupResultCard(
                    (com.google.android.material.card.MaterialCardView) subnetCard, this);
        }
        subnetInput = findViewById(R.id.subnetSearchCard) != null ? findViewById(R.id.subnetInput) : null;
        subnetSearchButton = findViewById(R.id.subnetSearchCard) != null ? findViewById(R.id.subnetSearchButton) : null;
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
        }
        if (subnetInput != null) {
            // 预填当前局域网 /24 网段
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
        // 清空是次要破坏性操作，用 TextButton（透明底 + 主题色文字）。
        // Material3 TextButton 的文字色取 XML 静态 colorPrimary，不跟 ThemeManager 动态主题色，
        // 所以这里在代码里显式按当前主题色重刷，换主题色才会跟着变。
        clearButton.setTextColor(ThemeManager.getAccessibleThemeColor(this));
        scanProgressBar = findViewById(R.id.scanProgressBar);
        scanStatusText = findViewById(R.id.scanStatusText);
        deviceCountText = findViewById(R.id.deviceCountText);

        scanButton.setOnClickListener(v -> startScan());
        addManualButton.setOnClickListener(v -> showAddManualDialog());
        clearButton.setOnClickListener(v -> clearDevices());
        
        // RTSP相关
        rtspUrlInput = findViewById(R.id.rtspUrlInput);
        deviceNameInput = findViewById(R.id.deviceNameInput);
        rtspPlayButton = findViewById(R.id.rtspPlayButton);
        rtspStopButton = findViewById(R.id.rtspStopButton);
        rtspPlayerContainer = findViewById(R.id.rtspPlayerContainer);
        videoViewContainer = findViewById(R.id.videoViewContainer);
        rtspTopBar = findViewById(R.id.rtspTopBar);
        rtspBottomBar = findViewById(R.id.rtspBottomBar);
        rtspBackButton = findViewById(R.id.rtspBackButton);
        rtspFullscreenBtn = findViewById(R.id.rtspFullscreenBtn);
        rtspPlayPauseBtn = findViewById(R.id.rtspPlayPauseBtn);
        rtspSeekBar = findViewById(R.id.rtspSeekBar);
        rtspStatusText = findViewById(R.id.rtspStatusText);
        rtspResolutionText = findViewById(R.id.rtspResolutionText);
        rtspLoadingProgress = findViewById(R.id.rtspLoadingProgress);
        rtspStatusOverlay = findViewById(R.id.rtspStatusOverlay);
        transportProtocolGroup = findViewById(R.id.transportProtocolGroup);

        // 预览页控件统一跟随运行时主题色：Material3 默认取主题里写死的 colorPrimary，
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
        applyRtspPlayerTheme();

        // RTSP 预览页的两张卡片跟随主题色（90% 底色 + 10% 主题色），避免出现默认灰紫底
        ThemeManager.setupResultCard(findViewById(R.id.rtspAddressCard), this);
        ThemeManager.setupResultCard(findViewById(R.id.rtspTransportCard), this);

        // 真全屏助手：把播放器容器铺满整屏，标题栏 / 标签栏 / 另一页内容临时让位
        fullscreenHelper = new FullscreenHelper(this, rtspPlayerContainer,
                findViewById(R.id.toolbar),
                findViewById(R.id.tabLayout),
                findViewById(R.id.deviceTabContent));

        rtspPlayButton.setOnClickListener(v -> startRtspPlayback());
        rtspStopButton.setOnClickListener(v -> stopRtspPlayback());
        
        // 播放器控制
        rtspPlayerContainer.setOnClickListener(v -> toggleControls());
        rtspBackButton.setOnClickListener(v -> stopRtspPlayback());
        rtspPlayPauseBtn.setOnClickListener(v -> togglePlayPause());
        rtspFullscreenBtn.setOnClickListener(v -> toggleFullscreen());
        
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
            appendLog("传输协议切换为: " + currentTransportProtocol, "INFO");
        });
    }

    /**
     * 黑色播放层上的控件：图标统一白色（ic_play 本身是黑色实心，黑底上等于隐形），
     * 进度条 / 滑块取提亮后的主题色，保证在黑底上也看得清。
     */
    private void applyRtspPlayerTheme() {
        int onVideo = ThemeManager.getOnVideoThemeColor(this);
        if (rtspSeekBar != null) {
            rtspSeekBar.setProgressTintList(android.content.res.ColorStateList.valueOf(onVideo));
            rtspSeekBar.setThumbTintList(android.content.res.ColorStateList.valueOf(onVideo));
        }
        if (rtspLoadingProgress != null) {
            rtspLoadingProgress.setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(onVideo));
        }
        int white = android.graphics.Color.WHITE;
        for (ImageView icon : new ImageView[]{rtspPlayPauseBtn, rtspBackButton, rtspFullscreenBtn}) {
            if (icon != null) {
                icon.setImageTintList(android.content.res.ColorStateList.valueOf(white));
            }
        }
        if (rtspResolutionText != null) {
            // 播放层固定黑底，这里不能用 ?attr 的文字色：浅色主题下会变成深灰、糊在黑底上
            rtspResolutionText.setTextColor(0xB3FFFFFF);
        }
    }

    private void setupRecyclerView() {
        adapter = new OnvifDeviceAdapter(new OnvifDeviceAdapter.OnDeviceClickListener() {
            @Override
            public void onDeviceClick(OnvifDevice device) {
                showDeviceDetails(device);
            }

            @Override
            public void onDeviceConnect(OnvifDevice device) {
                showAuthDialog(device);
            }

            @Override
            public void onDeviceStream(OnvifDevice device) {
                getStreamUri(device);
            }

            @Override
            public void onDeviceMenu(OnvifDevice device) {
                showDeviceMenuDialog(device);
            }

            @Override
            public void onDeviceLongClick(OnvifDevice device) {
                showDeviceDetails(device);
            }
        });

        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
    }

    /**
     * 比较两个IP地址（按数值大小）
     */
    private int compareIpAddresses(String ip1, String ip2) {
        if (ip1 == null && ip2 == null) return 0;
        if (ip1 == null) return -1;
        if (ip2 == null) return 1;

        try {
            String[] parts1 = ip1.split("\\.");
            String[] parts2 = ip2.split("\\.");

            for (int i = 0; i < 4; i++) {
                int num1 = Integer.parseInt(parts1[i]);
                int num2 = Integer.parseInt(parts2[i]);
                if (num1 != num2) {
                    return Integer.compare(num1, num2);
                }
            }
            return 0;
        } catch (Exception e) {
            // 如果解析失败，按字符串比较
            return ip1.compareTo(ip2);
        }
    }

    /**
     * 开始扫描Onvif设备
     *
     * 使用WS-Discovery协议发现局域网内的ONVIF摄像头设备。
     * 扫描过程在后台线程执行，不会阻塞UI。
     * 扫描完成后自动按IP地址排序并更新列表显示。
     *
     * 线程安全说明：
     * - 使用CachedThreadPool，可自动创建和回收线程
     * - 扫描任务在独立线程执行，不阻塞主线程
     * - Activity销毁时立即终止线程池，防止内存泄漏
     * - 所有UI更新都通过runOnUiThreadSafe检查Activity状态
     */
    /**
     * 组装失败提示：设备回的具体原因（SOAP Fault / 认证失败）优先，
     * 没有就退回一句通用猜测，避免只提示「可能不支持」却查不出原因。
     */
    private String reasonSuffix(String fallback) {
        String reason = OnvifUtil.getLastErrorMessage();
        return (reason == null || reason.isEmpty()) ? fallback : reason;
    }

    private void startScan() {
        // 防止重复扫描
        if (isScanning) return;

        // 确保executorService已初始化且未关闭
        if (executorService == null || executorService.isShutdown()) {
            executorService = Executors.newCachedThreadPool();
        }

        isScanning = true;
        scanButton.setEnabled(false);
        if (subnetSearchButton != null) subnetSearchButton.setEnabled(false);
        scanProgressBar.setVisibility(View.VISIBLE);
        scanStatusText.setText("正在扫描局域网内的 Onvif 设备（约 "
                + (OnvifUtil.DEFAULT_DISCOVERY_TIMEOUT_MS / 1000) + " 秒）...");

        // 先清空列表：扫描过程中发现的设备会实时加进来
        adapter.setDevices(new ArrayList<>());
        updateDeviceCount();
        emptyView.setVisibility(View.GONE);
        recyclerView.setVisibility(View.VISIBLE);

        final long startTime = System.currentTimeMillis();

        // 在后台线程执行扫描（多轮 Probe + 持续监听，不阻塞UI）
        executorService.execute(() -> {
            try {
                List<OnvifDevice> discoveredDevices = OnvifUtil.discoverDevices(
                        OnvifActivity.this,
                        OnvifUtil.DEFAULT_DISCOVERY_TIMEOUT_MS,
                        device -> runOnUiThreadSafe(() -> {
                            if (!isScanning) return;
                            adapter.upsertDevice(device);
                            updateDeviceCount();
                            scanStatusText.setText("正在扫描… 已发现 "
                                    + adapter.getItemCount() + " 个设备");
                        }));

                // 安全检查：确保设备列表不为null
                final List<OnvifDevice> devices = (discoveredDevices != null) ? discoveredDevices : new ArrayList<>();

                // 按IP地址排序（添加异常保护）
                try {
                    Collections.sort(devices, new Comparator<OnvifDevice>() {
                        @Override
                        public int compare(OnvifDevice d1, OnvifDevice d2) {
                            return compareIpAddresses(d1.getIpAddress(), d2.getIpAddress());
                        }
                    });
                } catch (Exception sortEx) {
                    // 排序失败不影响继续显示
                    AppErrorLogger.logError(TAG, "设备排序失败: " + sortEx.getMessage(), sortEx);
                }

                final long cost = System.currentTimeMillis() - startTime;

                // Activity状态检查后再更新UI
                runOnUiThreadSafe(() -> {
                    adapter.setDevices(devices);
                    updateDeviceCount();

                    if (devices.isEmpty()) {
                        scanStatusText.setText("未发现Onvif设备（已扫描 " + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.VISIBLE);
                        recyclerView.setVisibility(View.GONE);
                    } else {
                        scanStatusText.setText("发现 " + devices.size() + " 个Onvif设备（扫描 "
                                + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.GONE);
                        recyclerView.setVisibility(View.VISIBLE);
                        Toast.makeText(OnvifActivity.this, "发现 " + devices.size() + " 个设备", Toast.LENGTH_SHORT).show();
                    }

                    scanProgressBar.setVisibility(View.GONE);
                    scanButton.setEnabled(true);
                    if (subnetSearchButton != null) subnetSearchButton.setEnabled(true);
                    isScanning = false;
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "扫描异常: " + e.getMessage(), e);
                runOnUiThreadSafe(() -> {
                    scanStatusText.setText("扫描失败: " + e.getMessage());
                    scanProgressBar.setVisibility(View.GONE);
                    scanButton.setEnabled(true);
                    if (subnetSearchButton != null) subnetSearchButton.setEnabled(true);
                    isScanning = false;
                    Toast.makeText(OnvifActivity.this, "扫描失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 安全地在UI线程执行，检查Activity状态
     */
    private void runOnUiThreadSafe(Runnable action) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        mainHandler.post(action);
    }

    /** 从网段搜索卡片的输入框读取网段并开始搜索 */
    private void startSubnetScanFromCard() {
        if (subnetInput == null) return;
        String text = subnetInput.getText() == null ? "" : subnetInput.getText().toString().trim();
        List<String> hosts = OnvifUtil.parseSubnetHosts(text);
        if (hosts.isEmpty()) {
            Toast.makeText(this, "网段格式不正确，例如 192.168.2.0/24 或 192.168.2",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // 收起键盘，避免挡住扫描结果
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && subnetInput.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(subnetInput.getWindowToken(), 0);
            }
            subnetInput.clearFocus();
        } catch (Exception ignored) {
        }
        startSubnetScan(text, hosts.size());
    }

    /** 按指定网段搜索 ONVIF 设备（HTTP 探测，可跨网段） */
    private void startSubnetScan(String subnetText, int hostCount) {
        if (isScanning) return;
        if (executorService == null || executorService.isShutdown()) {
            executorService = Executors.newCachedThreadPool();
        }

        isScanning = true;
        scanButton.setEnabled(false);
        if (subnetSearchButton != null) subnetSearchButton.setEnabled(false);
        scanProgressBar.setVisibility(View.VISIBLE);
        scanStatusText.setText("正在搜索网段 " + subnetText + "（" + hostCount + " 个地址）...");

        // 清空列表：搜索过程中发现的设备会实时加进来
        adapter.setDevices(new ArrayList<>());
        updateDeviceCount();
        emptyView.setVisibility(View.GONE);
        recyclerView.setVisibility(View.VISIBLE);

        final long startTime = System.currentTimeMillis();

        executorService.execute(() -> {
            try {
                List<OnvifDevice> discovered = OnvifUtil.discoverDevicesBySubnet(
                        subnetText,
                        device -> runOnUiThreadSafe(() -> {
                            if (!isScanning) return;
                            adapter.upsertDevice(device);
                            updateDeviceCount();
                            scanStatusText.setText("正在搜索网段 " + subnetText + "… 已发现 "
                                    + adapter.getItemCount() + " 个设备");
                        }));

                final List<OnvifDevice> devices =
                        discovered != null ? discovered : new ArrayList<>();
                try {
                    Collections.sort(devices, new Comparator<OnvifDevice>() {
                        @Override
                        public int compare(OnvifDevice d1, OnvifDevice d2) {
                            return compareIpAddresses(d1.getIpAddress(), d2.getIpAddress());
                        }
                    });
                } catch (Exception sortEx) {
                    AppErrorLogger.logError(TAG, "网段搜索排序失败: " + sortEx.getMessage(), sortEx);
                }

                final long cost = System.currentTimeMillis() - startTime;

                runOnUiThreadSafe(() -> {
                    adapter.setDevices(devices);
                    updateDeviceCount();

                    if (devices.isEmpty()) {
                        scanStatusText.setText("网段 " + subnetText + " 内未发现 Onvif 设备（"
                                + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.VISIBLE);
                        recyclerView.setVisibility(View.GONE);
                    } else {
                        scanStatusText.setText("网段 " + subnetText + " 发现 " + devices.size()
                                + " 个Onvif设备（" + (cost / 1000) + " 秒）");
                        emptyView.setVisibility(View.GONE);
                        recyclerView.setVisibility(View.VISIBLE);
                        Toast.makeText(OnvifActivity.this,
                                "发现 " + devices.size() + " 个设备", Toast.LENGTH_SHORT).show();
                    }

                    scanProgressBar.setVisibility(View.GONE);
                    scanButton.setEnabled(true);
                    if (subnetSearchButton != null) subnetSearchButton.setEnabled(true);
                    isScanning = false;
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "网段搜索异常: " + e.getMessage(), e);
                runOnUiThreadSafe(() -> {
                    scanStatusText.setText("网段搜索失败: " + e.getMessage());
                    scanProgressBar.setVisibility(View.GONE);
                    scanButton.setEnabled(true);
                    if (subnetSearchButton != null) subnetSearchButton.setEnabled(true);
                    isScanning = false;
                    Toast.makeText(OnvifActivity.this, "网段搜索失败: " + e.getMessage(),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示手动添加设备对话框
     */
    private void showAddManualDialog() {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_add_onvif_device, null);

        EditText ipEdit = dialogView.findViewById(R.id.ipEdit);
        EditText portEdit = dialogView.findViewById(R.id.portEdit);
        EditText nameEdit = dialogView.findViewById(R.id.nameEdit);

        portEdit.setText("80");

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("手动添加设备")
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
                    } catch (NumberFormatException e) {
                        port = 80;
                    }

                    OnvifDevice device = new OnvifDevice();
                    device.setIpAddress(ip);
                    device.setPort(port);
                    device.setName(name.isEmpty() ? ip : name);
                    device.setUuid("manual-" + System.currentTimeMillis());

                    adapter.addDevice(device);
                    updateDeviceCount();
                    emptyView.setVisibility(View.GONE);
                    recyclerView.setVisibility(View.VISIBLE);

                    Toast.makeText(this, "设备已添加", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 清空设备列表
     */
    private void clearDevices() {
        adapter.clearDevices();
        updateDeviceCount();
        emptyView.setVisibility(View.VISIBLE);
        recyclerView.setVisibility(View.GONE);
        scanStatusText.setText("点击\"扫描设备\"开始搜索局域网内的Onvif摄像头");
    }

    /**
     * 更新设备计数
     */
    private void updateDeviceCount() {
        deviceCountText.setText(adapter.getItemCount() + " 个设备");
    }

    /**
     * 显示设备详情
     *
     * 显示设备的完整信息，包括：
     * - 基本网络信息（名称、IP、端口）
     * - 设备硬件信息（制造商、型号、固件版本）
     * - 认证状态
     * - RTSP流地址（如果已获取）
     *
     * @param device 设备对象
     */
    private void showDeviceDetails(OnvifDevice device) {
        StringBuilder info = new StringBuilder();
        info.append("名称: ").append(device.getDisplayName()).append("\n");
        info.append("IP地址: ").append(device.getIpAddress()).append("\n");
        info.append("端口: ").append(device.getPort()).append("\n\n");

        if (device.getManufacturer() != null) {
            info.append("制造商: ").append(device.getManufacturer()).append("\n");
        }
        if (device.getModel() != null) {
            info.append("型号: ").append(device.getModel()).append("\n");
        }
        if (device.getFirmwareVersion() != null) {
            info.append("固件版本: ").append(device.getFirmwareVersion()).append("\n");
        }
        if (device.getSerialNumber() != null) {
            info.append("序列号: ").append(device.getSerialNumber()).append("\n");
        }
        if (device.getHardware() != null) {
            info.append("硬件: ").append(device.getHardware()).append("\n");
        }
        if (device.getLocation() != null) {
            info.append("位置: ").append(device.getLocation()).append("\n");
        }
        if (device.getRtspUrl() != null) {
            info.append("\nRTSP地址:\n").append(device.getRtspUrl()).append("\n");
        }

        info.append("\n认证状态: ").append(device.isAuthenticated() ? "已认证" : "未认证");

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("设备详情")
                .setMessage(info.toString())
                .setPositiveButton("确定", null)
                .show();
    }

    /**
     * 显示认证对话框
     *
     * 弹出对话框让用户输入ONVIF设备的用户名和密码。
     * 提供"使用默认用户"复选框，勾选后自动填入admin/123456。
     * 认证成功后会更新设备状态并识别设备品牌。
     *
     * @param device 需要认证的设备对象
     */
    private void showAuthDialog(OnvifDevice device) {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_onvif_auth, null);

        EditText usernameEdit = dialogView.findViewById(R.id.usernameEdit);
        EditText passwordEdit = dialogView.findViewById(R.id.passwordEdit);
        androidx.appcompat.widget.AppCompatCheckBox defaultUserCheckBox = dialogView.findViewById(R.id.defaultUserCheckBox);

        // 如果设备已有凭据，预填
        if (device.getUsername() != null) {
            usernameEdit.setText(device.getUsername());
        }
        if (device.getPassword() != null) {
            passwordEdit.setText(device.getPassword());
        }

        // 监听复选框变化
        defaultUserCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked) {
                usernameEdit.setText("admin");
                passwordEdit.setText("123456");
                usernameEdit.setEnabled(false);
                passwordEdit.setEnabled(false);
            } else {
                usernameEdit.setText("");
                passwordEdit.setText("");
                usernameEdit.setEnabled(true);
                passwordEdit.setEnabled(true);
            }
        });

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("设备认证")
                .setMessage("请输入Onvif设备的用户名和密码")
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

                    authenticateDevice(device);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 认证设备并获取信息
     *
     * 通过ONVIF协议获取设备详细信息，识别设备品牌。
     * 认证过程在后台线程执行，避免阻塞UI。
     *
     * @param device 需要认证的设备对象
     */
    private void authenticateDevice(OnvifDevice device) {
        scanStatusText.setText("正在连接设备...");

        executorService.execute(() -> {
            try {
                // 获取设备信息
                String response = OnvifUtil.getDeviceInformation(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (response != null) {
                    // 解析设备信息并填充到设备对象
                    OnvifUtil.parseDeviceInformation(response, device);
                    device.setAuthenticated(true);

                    // 识别设备品牌
                    String brand = OnvifUtil.detectBrand(device.getManufacturer(), device.getModel());
                    device.setBrand(brand);

                    // Activity状态检查
                    if (isFinishing() || isDestroyed()) return;

                    mainHandler.post(() -> {
                        adapter.updateDevice(device);
                        scanStatusText.setText("设备认证成功 - " + brand);
                        Toast.makeText(OnvifActivity.this, "认证成功 - " + brand, Toast.LENGTH_SHORT).show();
                    });
                } else {
                    if (isFinishing() || isDestroyed()) return;

                    mainHandler.post(() -> {
                        scanStatusText.setText("认证失败，请检查用户名和密码");
                        Toast.makeText(OnvifActivity.this, "认证失败", Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "认证异常: " + e.getMessage(), e);
                if (isFinishing() || isDestroyed()) return;

                mainHandler.post(() -> {
                    scanStatusText.setText("连接失败: " + e.getMessage());
                    Toast.makeText(OnvifActivity.this, "连接失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示修改通道名称对话框
     *
     * 通过ONVIF标准协议修改摄像头的通道名称：
     * 1. 先调用GetVideoSourceConfigurations获取当前视频源配置
     * 2. 如果设备不支持视频源配置，则尝试GetUserFriendlyName获取设备友好名称
     * 3. 显示对话框让用户输入新名称
     * 4. 调用SetVideoSourceConfigurations写入，失败则回退到SetUserFriendlyName
     *
     * @param device 设备对象（必须已认证）
     */
    private void showChannelNameDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        scanStatusText.setText("正在获取通道配置...");

        executorService.execute(() -> {
            try {
                // 步骤1: 尝试获取VideoSourceConfigurations
                String response = OnvifUtil.getVideoSourceConfigurations(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                boolean useVideoSource = false;
                String configToken = null;
                String currentName = null;
                String sourceToken = null;
                String bounds = null;

                if (response != null) {
                    List<String[]> configs = OnvifUtil.parseVideoSourceConfigurations(response);
                    if (!configs.isEmpty()) {
                        String[] firstConfig = configs.get(0);
                        configToken = firstConfig[0];
                        currentName = firstConfig[1];
                        sourceToken = firstConfig[2];
                        bounds = firstConfig[3];
                        useVideoSource = true;
                    }
                }

                // 步骤2: 如果VideoSourceConfigurations不可用，尝试GetUserFriendlyName
                if (!useVideoSource) {
                    String friendlyResponse = OnvifUtil.getUserFriendlyName(
                            device.getServiceUrl(), device.getUsername(), device.getPassword());
                    if (friendlyResponse != null) {
                        String friendlyName = OnvifUtil.parseUserFriendlyName(friendlyResponse);
                        if (friendlyName != null && !friendlyName.isEmpty()) {
                            currentName = friendlyName;
                        }
                    }
                }

                if (currentName == null || currentName.isEmpty()) {
                    currentName = "通道1";
                }

                if (isFinishing() || isDestroyed()) return;

                final String finalCurrentName = currentName;
                final String finalConfigToken = configToken;
                final String finalSourceToken = sourceToken;
                final String finalBounds = bounds;
                final boolean finalUseVideoSource = useVideoSource;

                mainHandler.post(() -> {
                    scanStatusText.setText("");

                    // 创建输入布局
                    LinearLayout layout = new LinearLayout(OnvifActivity.this);
                    layout.setOrientation(LinearLayout.VERTICAL);
                    layout.setPadding(40, 20, 40, 10);

                    final EditText input = new EditText(OnvifActivity.this);
                    input.setHint("请输入新的通道名称");
                    input.setText(finalCurrentName);
                    input.setSelection(finalCurrentName.length());
                    input.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT));

                    int themeColor = ThemeManager.getThemeColor();
                    input.getBackground().mutate().setColorFilter(themeColor, PorterDuff.Mode.SRC_ATOP);

                    layout.addView(input);

                    new com.networktool.app.util.ThemedAlertDialogBuilder(OnvifActivity.this)
                            .setTitle("修改通道名")
                            .setView(layout)
                            .setPositiveButton("确定", (dialog, which) -> {
                                String newName = input.getText().toString().trim();
                                if (newName.isEmpty()) {
                                    Toast.makeText(OnvifActivity.this, "名称不能为空", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                // 通过ONVIF协议修改摄像头通道名称
                                applyChannelName(device, finalConfigToken, newName,
                                        finalSourceToken, finalBounds, finalUseVideoSource);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                });

            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取通道配置异常: " + e.getMessage(), e);
                if (isFinishing() || isDestroyed()) return;
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(OnvifActivity.this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 通过ONVIF协议将新通道名称写入摄像头
     *
     * 优先使用SetVideoSourceConfigurations（修改视频源名称），
     * 如果失败则回退到SetUserFriendlyName（修改设备友好名称）。
     */
    private void applyChannelName(OnvifDevice device, String configToken, String newName,
                                   String sourceToken, String bounds, boolean useVideoSource) {
        scanStatusText.setText("正在修改通道名称...");

        executorService.execute(() -> {
            try {
                String result = null;

                // 优先使用SetVideoSourceConfigurations
                if (useVideoSource && configToken != null) {
                    result = OnvifUtil.setVideoSourceConfigurations(
                            device.getServiceUrl(), device.getUsername(), device.getPassword(),
                            configToken, newName, sourceToken, bounds);
                }

                // 如果SetVideoSourceConfigurations失败，尝试SetUserFriendlyName
                if (result == null) {
                    result = OnvifUtil.setUserFriendlyName(
                            device.getServiceUrl(), device.getUsername(), device.getPassword(),
                            newName);
                }

                if (isFinishing() || isDestroyed()) return;

                final String finalResult = result;
                mainHandler.post(() -> {
                    if (finalResult != null) {
                        // 成功：更新本地设备名称并刷新
                        device.setName(newName);
                        adapter.notifyDataSetChanged();
                        scanStatusText.setText("通道名称已修改为: " + newName);
                        Toast.makeText(OnvifActivity.this, "通道名已修改为: " + newName, Toast.LENGTH_SHORT).show();
                    } else {
                        scanStatusText.setText("修改通道名称失败");
                        Toast.makeText(OnvifActivity.this, "修改通道名称失败，设备可能不支持此操作", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "修改通道名称异常: " + e.getMessage(), e);
                if (isFinishing() || isDestroyed()) return;
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(OnvifActivity.this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示OSD修改对话框
     * 支持修改OSD文字内容和显示位置
     */
    private void showOsdDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        // 显示加载提示
        androidx.appcompat.app.AlertDialog loadingDialog = new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("正在获取OSD配置...")
                .setView(new android.widget.ProgressBar(this))
                .setCancelable(false)
                .create();
        loadingDialog.show();

        executorService.execute(() -> {
            try {
                // 获取OSD配置
                String osdResponse = OnvifUtil.getOSDs(device.getServiceUrl(), device.getUsername(), device.getPassword());
                String videoSourceResponse = OnvifUtil.getVideoSourceConfigurations(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (osdResponse == null || videoSourceResponse == null) {
                    mainHandler.post(() -> {
                        loadingDialog.dismiss();
                        Toast.makeText(this, "获取 OSD 配置失败：" + reasonSuffix("该设备可能不支持 OSD"),
                                Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 解析VideoSourceConfiguration获取token
                java.util.List<String[]> videoSources = OnvifUtil.parseVideoSourceConfigurations(videoSourceResponse);
                String videoSourceToken = null;
                if (!videoSources.isEmpty()) {
                    videoSourceToken = videoSources.get(0)[0]; // token
                }

                // 解析OSD配置：标准响应元素是 <trt:OSDs token="...">（可多个），
                // 优先取 Plain 文字型 OSD（时间/日期型不能改成任意文字）
                String osdToken = null;
                String currentText = "";
                float currentX = -0.8f;
                float currentY = -0.8f;

                try {
                    javax.xml.parsers.DocumentBuilderFactory osdFactory =
                            javax.xml.parsers.DocumentBuilderFactory.newInstance();
                    // 必须开启命名空间感知，getElementsByTagNameNS 才能按本地名匹配带前缀的元素
                    osdFactory.setNamespaceAware(true);
                    org.w3c.dom.Document doc = osdFactory.newDocumentBuilder()
                            .parse(new org.xml.sax.InputSource(new java.io.StringReader(osdResponse)));
                    org.w3c.dom.NodeList osdNodes = doc.getElementsByTagNameNS("*", "OSDs");
                    if (osdNodes.getLength() == 0) {
                        osdNodes = doc.getElementsByTagNameNS("*", "OSD");
                    }
                    org.w3c.dom.Element chosen = null;
                    for (int i = 0; i < osdNodes.getLength(); i++) {
                        org.w3c.dom.Element candidate = (org.w3c.dom.Element) osdNodes.item(i);
                        org.w3c.dom.NodeList textNodes = candidate.getElementsByTagNameNS("*", "PlainText");
                        if (textNodes.getLength() > 0) {
                            chosen = candidate;
                            break;
                        }
                    }
                    if (chosen == null && osdNodes.getLength() > 0) {
                        chosen = (org.w3c.dom.Element) osdNodes.item(0);
                    }
                    if (chosen != null) {
                        osdToken = chosen.getAttribute("token");

                        // 获取文字内容
                        org.w3c.dom.NodeList textNodes = chosen.getElementsByTagNameNS("*", "PlainText");
                        if (textNodes.getLength() > 0) {
                            currentText = textNodes.item(0).getTextContent().trim();
                        }

                        // 获取位置（Position/Type=Custom 时带 Pos x,y；枚举位置没有 Pos 用默认值）
                        org.w3c.dom.NodeList posNodes = chosen.getElementsByTagNameNS("*", "Pos");
                        if (posNodes.getLength() > 0) {
                            org.w3c.dom.Element posElem = (org.w3c.dom.Element) posNodes.item(0);
                            String xStr = posElem.getAttribute("x");
                            String yStr = posElem.getAttribute("y");
                            try {
                                if (xStr != null && !xStr.isEmpty()) currentX = Float.parseFloat(xStr);
                            } catch (NumberFormatException ignored) {}
                            try {
                                if (yStr != null && !yStr.isEmpty()) currentY = Float.parseFloat(yStr);
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "解析OSD响应失败: " + e.getMessage());
                }

                final String finalOsdToken = osdToken;
                final String finalVideoSourceToken = videoSourceToken;
                final String finalCurrentText = currentText;
                final float finalCurrentX = currentX;
                final float finalCurrentY = currentY;

                mainHandler.post(() -> {
                    loadingDialog.dismiss();
                    buildOsdDialog(device, finalOsdToken, finalVideoSourceToken,
                            finalCurrentText, finalCurrentX, finalCurrentY);
                });

            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取OSD配置异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    loadingDialog.dismiss();
                    Toast.makeText(this, "获取OSD配置失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 构建OSD修改对话框UI
     */
    private void buildOsdDialog(OnvifDevice device, String osdToken, String videoSourceToken,
                                 String currentText, float currentX, float currentY) {
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setPadding(32, 24, 32, 24);
        int labelColor = com.networktool.app.util.ThemeManager.getOnSurfaceVariantColor(this);

        // 文字输入
        TextView textLabel = new TextView(this);
        textLabel.setText("OSD文字内容");
        textLabel.setTextSize(14);
        textLabel.setTextColor(labelColor);
        layout.addView(textLabel);

        android.widget.EditText textInput = new android.widget.EditText(this);
        textInput.setText(currentText);
        textInput.setHint("输入OSD显示文字");
        textInput.setSingleLine(true);
        textInput.setPadding(16, 12, 16, 12);
        layout.addView(textInput);

        // 位置X
        TextView xLabel = new TextView(this);
        xLabel.setText("水平位置 (-1.0左 ~ 1.0右)");
        xLabel.setTextSize(14);
        xLabel.setPadding(0, 16, 0, 0);
        xLabel.setTextColor(labelColor);
        layout.addView(xLabel);

        android.widget.EditText xInput = new android.widget.EditText(this);
        xInput.setText(String.format("%.1f", currentX));
        xInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        xInput.setSingleLine(true);
        xInput.setPadding(16, 12, 16, 12);
        layout.addView(xInput);

        // 位置Y
        TextView yLabel = new TextView(this);
        yLabel.setText("垂直位置 (-1.0下 ~ 1.0上)");
        yLabel.setTextSize(14);
        yLabel.setPadding(0, 16, 0, 0);
        yLabel.setTextColor(labelColor);
        layout.addView(yLabel);

        android.widget.EditText yInput = new android.widget.EditText(this);
        yInput.setText(String.format("%.1f", currentY));
        yInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        yInput.setSingleLine(true);
        yInput.setPadding(16, 12, 16, 12);
        layout.addView(yInput);

        // 提示信息
        TextView hintText = new TextView(this);
        hintText.setText("提示：若设备无OSD配置，将自动创建新的OSD");
        hintText.setTextSize(12);
        hintText.setPadding(0, 16, 0, 0);
        hintText.setTextColor(labelColor);
        layout.addView(hintText);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("修改OSD - " + device.getDisplayName())
                .setView(layout)
                .setPositiveButton("应用", (dialog, which) -> {
                    String newText = textInput.getText().toString().trim();
                    float newX, newY;
                    try {
                        newX = Float.parseFloat(xInput.getText().toString().trim());
                        newY = Float.parseFloat(yInput.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "请输入有效的位置数值", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    if (newText.isEmpty()) {
                        Toast.makeText(this, "请输入OSD文字内容", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    applyOsdConfig(device, osdToken, videoSourceToken, newText, newX, newY);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 应用OSD配置到设备
     */
    private void applyOsdConfig(OnvifDevice device, String osdToken, String videoSourceToken,
                                 String text, float x, float y) {
        if (videoSourceToken == null || videoSourceToken.isEmpty()) {
            Toast.makeText(this, "未获取到视频源 Token，无法设置 OSD", Toast.LENGTH_LONG).show();
            return;
        }
        executorService.execute(() -> {
            try {
                String result;
                if (osdToken != null && !osdToken.isEmpty()) {
                    // 已有OSD，更新配置
                    result = OnvifUtil.setOSD(device.getServiceUrl(), device.getUsername(), device.getPassword(),
                            osdToken, videoSourceToken, text, x, y, null, null);
                } else {
                    // 无OSD，创建新的
                    result = OnvifUtil.createOSD(device.getServiceUrl(), device.getUsername(), device.getPassword(),
                            videoSourceToken, text, x, y);
                }

                if (result != null && !result.contains("Fault")) {
                    mainHandler.post(() -> Toast.makeText(this, "OSD修改成功", Toast.LENGTH_SHORT).show());
                } else {
                    mainHandler.post(() -> Toast.makeText(this, "OSD修改失败，设备可能不支持此操作", Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "应用OSD配置失败: " + e.getMessage(), e);
                mainHandler.post(() -> Toast.makeText(this, "OSD修改失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    /**
     * 显示RTSP预览对话框（选择主码流或子码流）
     *
     * 在预览视频流前，让用户选择：
     * - 主码流：高清画质，带宽占用较大
     * - 子码流：流畅画质，带宽占用较小
     *
     * @param device 设备对象（必须已认证）
     */
    private void showRtspPreviewDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        java.util.List<com.networktool.app.adapter.ScanOptionAdapter.Option> options =
                new java.util.ArrayList<>();
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("main",
                "主码流 (高清)", "分辨率高、画质清晰，带宽占用较大"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("sub",
                "子码流 (流畅)", "分辨率低、更流畅，带宽占用较小"));
        com.networktool.app.util.OptionSheets.show(this, "选择视频流", device.getDisplayName(),
                options, null, option -> getStreamUriForPreview(device, "main".equals(option.key)));
    }

    /**
     * 获取RTSP流地址用于预览
     *
     * 获取设备的RTSP视频流地址，并跳转到RtspPlayerActivity播放。
     * 支持主码流和子码流切换。
     *
     * 实现流程：
     * 1. 调用GetProfiles获取所有Profile Token
     * 2. 主码流使用第一个 Token，子码流优先使用第二个 Token
     * 3. 处理RTSP URL（HTML解码、密码替换、添加默认凭据）
     * 4. 跳转到预览Activity
     *
     * @param device 设备对象
     * @param useMainStream true使用主码流，false使用子码流
     */
    private void getStreamUriForPreview(OnvifDevice device, boolean useMainStream) {
        scanStatusText.setText("正在获取" + (useMainStream ? "主码流" : "子码流") + "...");

        executorService.execute(() -> {
            try {
                // 步骤1: 获取Profiles
                String profilesResponse = OnvifUtil.getProfiles(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (profilesResponse == null) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取Profiles失败");
                        Toast.makeText(OnvifActivity.this, "获取Profiles失败", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 步骤2: 解析Profile Token
                List<String> profileTokens = OnvifUtil.parseProfileTokens(profilesResponse);
                String profileToken;

                if (profileTokens.isEmpty()) {
                    // 如果没有解析到token，使用默认值
                    profileToken = "Profile_1";
                    Log.w(TAG, "未解析到Profile Token，使用默认值: " + profileToken);
                } else if (useMainStream || profileTokens.size() == 1) {
                    // 主码流使用第一个 Token；设备只有一个码流时也使用它
                    profileToken = profileTokens.get(0);
                    Log.d(TAG, "使用主码流 Profile Token: " + profileToken);
                } else {
                    // 子码流通常对应第二个 Profile
                    profileToken = profileTokens.get(1);
                    Log.d(TAG, "使用子码流 Profile Token: " + profileToken);
                }

                // 步骤3: 获取流URI
                String streamResponse = OnvifUtil.getStreamUri(
                        device.getServiceUrl(), profileToken, device.getUsername(), device.getPassword());

                if (streamResponse == null) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取RTSP地址失败");
                        Toast.makeText(OnvifActivity.this, "获取RTSP地址失败", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 步骤4: 解析RTSP地址
                String rtspUrl = OnvifUtil.parseStreamUri(streamResponse);

                if (rtspUrl == null || rtspUrl.isEmpty()) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("无法解析RTSP地址");
                        Toast.makeText(OnvifActivity.this, "无法解析RTSP地址", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 步骤5: 处理RTSP URL
                final String processedUrl = OnvifUtil.processRtspUrl(
                        rtspUrl, device.getUsername(), device.getPassword());

                if (isFinishing() || isDestroyed()) return;

                // 步骤6: 跳转到预览Activity
                mainHandler.post(() -> {
                    scanStatusText.setText("视频流获取成功");
                    try {
                        Intent intent = new Intent(OnvifActivity.this, RtspPlayerActivity.class);
                        // 传递处理后的RTSP地址
                        // 注意：当前只获取了一个流地址，传递到main_stream_url
                        // 如果需要主/子码流切换，需要分别获取两个Profile
                        intent.putExtra("main_stream_url", processedUrl);
                        // sub_stream_url 暂时为空，可以在后续实现中获取
                        intent.putExtra("sub_stream_url", "");
                        intent.putExtra("device_name", device.getDisplayName());
                        // 使用设备名称作为通道名，如果未设置则默认"通道1"
                        String chName = device.getName();
                        if (chName == null || chName.isEmpty()) {
                            chName = "通道1";
                        }
                        intent.putExtra("channel_name", chName);
                        startActivity(intent);
                    } catch (Exception e) {
                        Log.e(TAG, "打开预览Activity失败: " + e.getMessage(), e);
                        Toast.makeText(OnvifActivity.this, "打开预览失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取RTSP流异常: " + e.getMessage(), e);
                if (isFinishing() || isDestroyed()) return;

                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(OnvifActivity.this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示设备功能菜单对话框
     *
     * 显示设备的可用功能列表，包括：
     * - 访问后台、修改OSD、预览视频流
     * - 获取/修改视频配置、修改网络配置
     * - 重启摄像头、免登录尝试重启、同步时间
     *
     * 如果设备已识别品牌，会在菜单顶部显示品牌信息。
     *
     * @param device 设备对象
     */
    private void showDeviceMenuDialog(OnvifDevice device) {
        // 构建菜单项
        java.util.ArrayList<String> menuItems = new java.util.ArrayList<>();
        
        // 检查是否有品牌信息
        boolean hasBrand = device.getBrand() != null && !device.getBrand().equals("未知品牌");
        
        // 添加品牌信息（如果已识别）
        if (hasBrand) {
            menuItems.add("品牌: " + device.getBrand());
        }
        
        menuItems.add("访问后台");
        menuItems.add("修改OSD");
        menuItems.add("预览视频流 (主/子码流)");
        menuItems.add("获取视频配置");
        menuItems.add("修改视频配置");
        menuItems.add("修改网络配置");
        menuItems.add("重启摄像头（需登录）");
        menuItems.add("免登录尝试重启");
        menuItems.add("同步时间");

        java.util.List<com.networktool.app.adapter.ScanOptionAdapter.Option> options =
                new java.util.ArrayList<>();
        if (hasBrand) {
            options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("brand",
                    "品牌: " + device.getBrand(), "已识别的设备品牌"));
        }
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("0",
                "访问后台", "打开设备 Web 管理页面"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("1",
                "修改OSD", "设置画面叠加文字"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("2",
                "预览视频流 (主/子码流)", "选择码流后实时播放"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("3",
                "获取视频配置", "读取当前编码参数"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("4",
                "修改视频配置", "编码、分辨率与帧率"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("5",
                "修改网络配置", "IP、DNS 等网络参数"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("6",
                "重启摄像头（需登录）", "需要设备账号密码"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("7",
                "免登录尝试重启", "尝试无需登录直接重启"));
        options.add(new com.networktool.app.adapter.ScanOptionAdapter.Option("8",
                "同步时间", "按设备时区校准时间"));

        com.networktool.app.util.OptionSheets.show(this, "设备功能菜单", device.getDisplayName(),
                options, null, option -> {
                    String key = option.key;
                    if ("brand".equals(key)) {
                        Toast.makeText(this, "设备品牌: " + device.getBrand(), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    switch (Integer.parseInt(key)) {
                        case 0:
                            openDeviceWebBackend(device);
                            break;
                        case 1:
                            showOsdDialog(device);
                            break;
                        case 2:
                            showRtspPreviewDialog(device);
                            break;
                        case 3:
                            showGetVideoConfigDialogNew(device);
                            break;
                        case 4:
                            showVideoConfigDialog(device);
                            break;
                        case 5:
                            showNetworkConfigDialog(device);
                            break;
                        case 6:
                            showRestartDialog(device);
                            break;
                        case 7:
                            showAnonymousRestartDialog(device);
                            break;
                        case 8:
                            showSyncTimeDialog(device);
                            break;
                        default:
                            break;
                    }
                });
    }

    /**
     * 打开设备 Web 后台管理页面
     * 使用内置浏览器（desktopbrowser）访问设备的 HTTP 界面
     *
     * @param device 设备对象
     */
    private void openDeviceWebBackend(OnvifDevice device) {
        String url = "http://" + device.getIpAddress() + ":" + device.getPort();
        String title = device.getDisplayName() + " - 后台管理";

        com.networktool.app.util.UrlOpenHelper.openInternal(this, url, title);
    }

    /**
     * 构建SOAP Envelope（不含WS-Security头）
     * 认证通过HTTP Basic/Digest头处理
     */
    private String buildSoapEnvelope(String soapBody, String username, String password) {
        StringBuilder envelope = new StringBuilder();
        envelope.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        envelope.append("<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\"\n");
        envelope.append("    xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\"\n");
        envelope.append("    xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"\n");
        envelope.append("    xmlns:tt=\"http://www.onvif.org/ver10/schema\">\n");
        // 注意: soapBody已包含<soap:Body>标签，直接追加
        envelope.append(soapBody).append("\n");
        envelope.append("</soap:Envelope>");

        return envelope.toString();
    }
    
    /**
     * 发送SOAP请求
     */
    private String sendSoapRequest(String serviceUrl, String envelope, String username, String password) {
        try {
            // 创建OkHttpClient实例（可以复用）
            OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(10, TimeUnit.SECONDS)
                    .hostnameVerifier((hostname, session) -> true) // 忽略证书验证
                    .build();

            // 构造请求体
            RequestBody body = RequestBody.create(envelope, MediaType.parse("application/soap+xml; charset=utf-8"));

            // 构造请求
            Request request = new Request.Builder()
                    .url(serviceUrl)
                    .post(body)
                    .addHeader("Content-Type", "application/soap+xml; charset=utf-8")
                    .build();

            // 添加认证头（如果提供了用户名和密码）
            if (username != null && password != null) {
                // 尝试Basic认证
                String credential = Credentials.basic(username, password);
                request = request.newBuilder()
                        .addHeader("Authorization", credential)
                        .build();
            }

            // 发送请求
            Response response = client.newCall(request).execute();
            if (response.isSuccessful()) {
                return response.body().string();
            } else {
                Log.e(TAG, "SOAP请求失败，状态码: " + response.code());
                return null;
            }
        } catch (Exception e) {
            Log.e(TAG, "发送SOAP请求失败: " + e.getMessage(), e);
            return null;
        }
    }

    /**
     * XML转义
     */
    private String escapeXml(String input) {
        if (input == null) return "";
        return input.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;")
                   .replace("'", "&apos;");
    }

    // ========== 视频配置：获取 / 修改 ==========

    /** Profile 及其视频编码配置的关键字段 */
    private static class ProfileInfo {
        String token = "";
        String name = "";
        String encoding = "";
        String resolution = "";
        String videoEncoderToken = "";
        int width, height;
        int quality, frameRate, encodingInterval, bitrate;
        int govLength;
        String h264Profile = "";
        String multicastAddress = "";
        int multicastPort, multicastTtl;
        boolean multicastAutoStart;
        String sessionTimeout = "";

        /** 名称/Token 里带 sub/ext 的当作子码流 */
        boolean isSubStream() {
            String n = name == null ? "" : name.toLowerCase();
            String t = token == null ? "" : token.toLowerCase();
            return n.contains("sub") || t.contains("sub") || n.contains("ext") || t.contains("ext");
        }

        String encoderToken() {
            return videoEncoderToken != null && !videoEncoderToken.isEmpty()
                    ? videoEncoderToken : token;
        }
    }

    /** 设备声明的编码能力范围（来自 GetVideoEncoderConfigurationOptions） */
    private static class EncoderOptions {
        final java.util.LinkedHashMap<String, java.util.List<String>> resolutions =
                new java.util.LinkedHashMap<>();
        boolean supportsH264;
        boolean supportsH265;
        int fpsMin = -1, fpsMax = -1;
        int qualityMin = -1, qualityMax = -1;
        int bitrateMin = -1, bitrateMax = -1;

        java.util.List<String> resolutionsFor(String encoding) {
            java.util.List<String> list = resolutions.get(encoding == null ? "" : encoding.toUpperCase());
            return list != null ? list : new java.util.ArrayList<>();
        }

        boolean supports(String encoding) {
            if ("H265".equalsIgnoreCase(encoding)) return supportsH265;
            if ("H264".equalsIgnoreCase(encoding)) return supportsH264;
            return false;
        }
    }

    /**
     * 获取视频配置：显示每个码流的完整编码参数，以及设备实际支持的分辨率。
     */
    private void showGetVideoConfigDialogNew(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        scanStatusText.setText("正在获取视频配置...");

        executorService.execute(() -> {
            try {
                String profilesResponse = OnvifUtil.getProfiles(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (profilesResponse == null || profilesResponse.isEmpty()) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取视频配置失败");
                        Toast.makeText(this, "获取视频配置失败：" + reasonSuffix("该设备可能不支持该操作"),
                                Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                java.util.List<ProfileInfo> profiles = parseProfiles(profilesResponse);
                if (profiles.isEmpty()) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("未找到视频配置");
                        Toast.makeText(this, "未找到视频配置", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // GetVideoEncoderConfigurations 比 GetProfiles 更权威，用它校正一遍
                java.util.Map<String, OnvifUtil.VideoEncoderConfig> configs = new java.util.HashMap<>();
                try {
                    String cfgResponse = OnvifUtil.getVideoEncoderConfiguration(
                            device.getServiceUrl(), device.getUsername(), device.getPassword());
                    for (OnvifUtil.VideoEncoderConfig cfg
                            : OnvifUtil.parseVideoEncoderConfigurations(cfgResponse)) {
                        configs.put(cfg.token, cfg);
                    }
                } catch (Exception ignored) {
                }

                StringBuilder info = new StringBuilder();
                for (ProfileInfo profile : profiles) {
                    OnvifUtil.VideoEncoderConfig cfg = configs.get(profile.encoderToken());
                    String encoding = cfg != null && !cfg.encoding.isEmpty() ? cfg.encoding : profile.encoding;
                    int width = cfg != null && cfg.width > 0 ? cfg.width : profile.width;
                    int height = cfg != null && cfg.height > 0 ? cfg.height : profile.height;
                    int fps = cfg != null && cfg.frameRateLimit > 0 ? cfg.frameRateLimit : profile.frameRate;
                    int bitrate = cfg != null && cfg.bitrateLimit > 0 ? cfg.bitrateLimit : profile.bitrate;
                    int quality = cfg != null && cfg.quality > 0 ? cfg.quality : profile.quality;
                    int govLength = cfg != null && cfg.govLength > 0 ? cfg.govLength : profile.govLength;

                    info.append(profile.isSubStream() ? "【子码流】" : "【主码流】").append('\n');
                    info.append("  名称: ").append(profile.name.isEmpty() ? "N/A" : profile.name).append('\n');
                    info.append("  Token: ").append(profile.encoderToken()).append('\n');
                    info.append("  编码: ").append(encoding.isEmpty() ? "N/A" : encoding).append('\n');
                    info.append("  分辨率: ")
                            .append(width > 0 && height > 0 ? width + "x" + height : "N/A").append('\n');
                    info.append("  帧率: ").append(fps > 0 ? fps + " fps" : "N/A").append('\n');
                    info.append("  码率: ").append(bitrate > 0 ? bitrate + " kbps" : "N/A").append('\n');
                    info.append("  画质: ").append(quality > 0 ? String.valueOf(quality) : "N/A").append('\n');
                    if (govLength > 0) {
                        info.append("  关键帧间隔: ").append(govLength).append('\n');
                    }
                    if (!profile.h264Profile.isEmpty()) {
                        info.append("  H264 Profile: ").append(profile.h264Profile).append('\n');
                    }
                    info.append('\n');
                }

                // 设备上报的支持分辨率：用于核对“修改视频配置”里的选项
                java.util.Set<String> queried = new java.util.HashSet<>();
                for (ProfileInfo profile : profiles) {
                    if (profile.encoderToken().isEmpty() || !queried.add(profile.encoderToken())) continue;
                    EncoderOptions options = fetchEncoderOptions(device, profile.encoderToken());
                    java.util.List<String> list = options.resolutionsFor(profile.encoding);
                    if (list.isEmpty()) list = options.resolutionsFor("H264");
                    info.append(profile.isSubStream() ? "子码流支持: " : "主码流支持: ");
                    if (list.isEmpty()) {
                        info.append("设备未上报\n");
                    } else {
                        for (int i = 0; i < list.size(); i++) {
                            if (i > 0) info.append(" / ");
                            info.append(list.get(i));
                        }
                        info.append('\n');
                    }
                }

                final String displayInfo = info.toString();
                mainHandler.post(() -> {
                    scanStatusText.setText("视频配置获取成功");
                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                            .setTitle("视频配置 - " + device.getDisplayName())
                            .setMessage(displayInfo)
                            .setPositiveButton("确定", null)
                            .show();
                });

            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取视频配置异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "获取视频配置失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示修改视频配置对话框
     */
    private void showVideoConfigDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            android.widget.ScrollView scrollView = new android.widget.ScrollView(this);
            android.widget.LinearLayout mainLayout = new android.widget.LinearLayout(this);
            mainLayout.setOrientation(android.widget.LinearLayout.VERTICAL);
            mainLayout.setPadding(32, 24, 32, 24);
            scrollView.addView(mainLayout);

            TextView loadingText = new TextView(this);
            loadingText.setText("正在获取配置信息...");
            loadingText.setTextSize(14);
            loadingText.setTextColor(getColor(android.R.color.darker_gray));
            mainLayout.addView(loadingText);

            androidx.appcompat.app.AlertDialog[] alertDialog = new androidx.appcompat.app.AlertDialog[1];

            MaterialAlertDialogBuilder dialogBuilder = new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                    .setTitle("修改视频配置")
                    .setView(scrollView)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("应用配置", (dialog, which) -> {
                        // 实际点击事件在 buildVideoConfigDialog 里覆盖
                    });

            alertDialog[0] = dialogBuilder.create();
            alertDialog[0].show();

            fetchVideoConfigOptions(device, loadingText, mainLayout, alertDialog);
        } catch (Exception e) {
            AppErrorLogger.logError(TAG, "打开视频配置对话框失败: " + e.getMessage(), e);
            Toast.makeText(this, "打开视频配置失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 获取视频配置选项（Profiles、编码能力、分辨率）
     */
    private void fetchVideoConfigOptions(OnvifDevice device, TextView loadingText,
                                         android.widget.LinearLayout mainLayout,
                                         androidx.appcompat.app.AlertDialog[] alertDialogRef) {
        executorService.execute(() -> {
            try {
                String profilesResponse = OnvifUtil.getProfiles(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (profilesResponse == null || profilesResponse.isEmpty()) {
                    mainHandler.post(() -> {
                        loadingText.setText("获取Profiles失败：" + reasonSuffix("响应为空"));
                        loadingText.setTextColor(getColor(android.R.color.holo_red_dark));
                    });
                    return;
                }

                java.util.List<ProfileInfo> profiles = parseProfiles(profilesResponse);
                if (profiles.isEmpty()) {
                    mainHandler.post(() -> {
                        loadingText.setText("未找到Profile，请确认设备支持ONVIF Media服务");
                        loadingText.setTextColor(getColor(android.R.color.holo_red_dark));
                    });
                    return;
                }

                // 分离主/子码流
                java.util.List<ProfileInfo> mainProfiles = new java.util.ArrayList<>();
                java.util.List<ProfileInfo> subProfiles = new java.util.ArrayList<>();
                for (ProfileInfo profile : profiles) {
                    if (profile.isSubStream()) {
                        subProfiles.add(profile);
                    } else {
                        mainProfiles.add(profile);
                    }
                }
                if (mainProfiles.isEmpty()) {
                    mainProfiles.add(subProfiles.get(0));
                }

                // 按编码配置 Token 查询设备支持的分辨率/编码，界面只展示设备真实支持的项
                java.util.Map<String, EncoderOptions> optionsMap = new java.util.HashMap<>();
                for (ProfileInfo profile : profiles) {
                    String token = profile.encoderToken();
                    if (token.isEmpty() || optionsMap.containsKey(token)) continue;
                    optionsMap.put(token, fetchEncoderOptions(device, token));
                }

                final java.util.List<ProfileInfo> finalMainProfiles = mainProfiles;
                final java.util.List<ProfileInfo> finalSubProfiles = subProfiles;
                final java.util.Map<String, EncoderOptions> finalOptions = optionsMap;

                mainHandler.post(() -> {
                    loadingText.setVisibility(View.GONE);
                    buildVideoConfigDialog(device, mainLayout, alertDialogRef,
                            finalMainProfiles, finalSubProfiles, finalOptions);
                });

            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取视频配置选项失败: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    loadingText.setText("获取配置失败: " + e.getMessage());
                    loadingText.setTextColor(getColor(android.R.color.holo_red_dark));
                });
            }
        });
    }

    /** 查询某编码配置支持的分辨率/编码/范围 */
    private EncoderOptions fetchEncoderOptions(OnvifDevice device, String encoderToken) {
        EncoderOptions options = new EncoderOptions();
        if (encoderToken == null || encoderToken.isEmpty()) {
            options.supportsH264 = true;
            return options;
        }
        try {
            String response = OnvifUtil.getVideoEncoderConfigurationOptionsByToken(
                    device.getServiceUrl(), encoderToken, device.getUsername(), device.getPassword());
            return parseEncoderOptions(response);
        } catch (Exception e) {
            AppErrorLogger.logWarning(TAG, "获取编码选项失败: " + e.getMessage());
            options.supportsH264 = true;
            return options;
        }
    }

    private EncoderOptions parseEncoderOptions(String response) {
        EncoderOptions options = new EncoderOptions();
        if (response == null || response.isEmpty()) {
            options.supportsH264 = true;
            return options;
        }
        try {
            javax.xml.parsers.DocumentBuilderFactory factory =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
            org.w3c.dom.Document doc = builder.parse(new org.xml.sax.InputSource(new java.io.StringReader(response)));
            org.w3c.dom.Element root = doc.getDocumentElement();

            org.w3c.dom.Element qualityRange = findElement(root, "QualityRange");
            if (qualityRange != null) {
                options.qualityMin = xmlInt(qualityRange, "Min", -1);
                options.qualityMax = xmlInt(qualityRange, "Max", -1);
            }
            org.w3c.dom.Element fpsRange = findElement(root, "FrameRateRange");
            if (fpsRange != null) {
                options.fpsMin = xmlInt(fpsRange, "Min", -1);
                options.fpsMax = xmlInt(fpsRange, "Max", -1);
            }
            org.w3c.dom.Element bitrateRange = findElement(root, "BitrateRange");
            if (bitrateRange != null) {
                options.bitrateMin = xmlInt(bitrateRange, "Min", -1);
                options.bitrateMax = xmlInt(bitrateRange, "Max", -1);
            }

            boolean hasH264 = findElement(root, "H264") != null;
            boolean hasH265 = findElement(root, "H265") != null;
            options.supportsH264 = hasH264;
            options.supportsH265 = hasH265;
            if (!hasH264 && !hasH265) {
                options.supportsH264 = true;
            }
            if (hasH264) {
                options.resolutions.put("H264", collectResolutions(root, "H264"));
            }
            if (hasH265) {
                options.resolutions.put("H265", collectResolutions(root, "H265"));
            }
        } catch (Exception e) {
            AppErrorLogger.logWarning(TAG, "解析编码选项失败: " + e.getMessage());
            options.supportsH264 = true;
        }
        return options;
    }

    private java.util.List<String> collectResolutions(org.w3c.dom.Element root, String encodingTag) {
        java.util.List<String> result = new java.util.ArrayList<>();
        org.w3c.dom.NodeList encoders = root.getElementsByTagNameNS("*", encodingTag);
        for (int i = 0; i < encoders.getLength(); i++) {
            org.w3c.dom.Element encoder = (org.w3c.dom.Element) encoders.item(i);
            org.w3c.dom.NodeList list = encoder.getElementsByTagNameNS("*", "ResolutionsAvailable");
            for (int j = 0; j < list.getLength(); j++) {
                org.w3c.dom.Element res = (org.w3c.dom.Element) list.item(j);
                int width = xmlInt(res, "Width", 0);
                int height = xmlInt(res, "Height", 0);
                if (width <= 0 || height <= 0) continue;
                String key = width + "x" + height;
                if (!result.contains(key)) result.add(key);
            }
        }
        result.sort((a, b) -> {
            String[] pa = a.split("x");
            String[] pb = b.split("x");
            int wa = parseIntSafe(pa[0]);
            int wb = parseIntSafe(pb[0]);
            if (wa != wb) return Integer.compare(wb, wa);
            return Integer.compare(parseIntSafe(pb.length > 1 ? pb[1] : "0"),
                    parseIntSafe(pa.length > 1 ? pa[1] : "0"));
        });
        return result;
    }

    private int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 构建视频配置对话框内容
     */
    private void buildVideoConfigDialog(OnvifDevice device, android.widget.LinearLayout mainLayout,
                                        androidx.appcompat.app.AlertDialog[] alertDialogRef,
                                        java.util.List<ProfileInfo> mainProfiles,
                                        java.util.List<ProfileInfo> subProfiles,
                                        java.util.Map<String, EncoderOptions> optionsMap) {
        mainLayout.removeAllViews();
        mainLayout.setOrientation(android.widget.LinearLayout.VERTICAL);

        final boolean hasMain = !mainProfiles.isEmpty();
        final boolean hasSub = !subProfiles.isEmpty();

        // 码流选择
        TextView streamLabel = new TextView(this);
        streamLabel.setText("码流类型:");
        streamLabel.setTextSize(14);
        streamLabel.setTextColor(getColor(android.R.color.darker_gray));
        mainLayout.addView(streamLabel);

        Spinner streamSpinner = new Spinner(this);
        String[] streamOptions = (hasMain && hasSub)
                ? new String[]{"主码流", "子码流"}
                : new String[]{hasMain ? "主码流" : "子码流"};
        android.widget.ArrayAdapter<String> streamAdapter = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, streamOptions);
        streamAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        streamSpinner.setAdapter(streamAdapter);
        mainLayout.addView(streamSpinner);

        // 编码格式
        TextView encodingLabel = new TextView(this);
        encodingLabel.setText("编码格式:");
        encodingLabel.setTextSize(14);
        encodingLabel.setPadding(0, 16, 0, 8);
        mainLayout.addView(encodingLabel);

        RadioGroup encodingGroup = new RadioGroup(this);
        encodingGroup.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        int h264Id = View.generateViewId();
        int h265Id = View.generateViewId();

        RadioButton h264Btn = new RadioButton(this);
        h264Btn.setText("H264");
        h264Btn.setId(h264Id);
        h264Btn.setChecked(true);

        RadioButton h265Btn = new RadioButton(this);
        h265Btn.setText("H265");
        h265Btn.setId(h265Id);

        encodingGroup.addView(h264Btn);
        encodingGroup.addView(h265Btn);
        mainLayout.addView(encodingGroup);

        // 分辨率
        TextView resolutionLabel = new TextView(this);
        resolutionLabel.setText("分辨率:");
        resolutionLabel.setTextSize(14);
        resolutionLabel.setPadding(0, 16, 0, 8);
        mainLayout.addView(resolutionLabel);

        Spinner resolutionSpinner = new Spinner(this);
        mainLayout.addView(resolutionSpinner);

        // 当前配置
        TextView currentConfigText = new TextView(this);
        currentConfigText.setTextSize(12);
        currentConfigText.setTextColor(getColor(android.R.color.darker_gray));
        currentConfigText.setPadding(0, 16, 0, 0);
        mainLayout.addView(currentConfigText);

        final String[] lastKey = {""};
        final boolean[] syncingEncoding = {true};

        final Runnable refresh = () -> {
            try {
                boolean sub = hasSub && (!hasMain || streamSpinner.getSelectedItemPosition() == 1);
                java.util.List<ProfileInfo> group = sub ? subProfiles : mainProfiles;
                if (group.isEmpty()) return;
                ProfileInfo profile = group.get(0);

                EncoderOptions options = optionsMap.get(profile.encoderToken());
                if (options == null) {
                    options = new EncoderOptions();
                    options.supportsH264 = true;
                }

                boolean h264Ok = options.supportsH264 || !options.supportsH265;
                boolean h265Ok = options.supportsH265;
                h264Btn.setEnabled(h264Ok);
                h265Btn.setEnabled(h265Ok);

                // 切换码流时，把编码选到该码流当前使用的编码
                if (syncingEncoding[0]) {
                    syncingEncoding[0] = false;
                    String want = "H265".equalsIgnoreCase(profile.encoding) && h265Ok ? "H265" : "H264";
                    if (!h264Ok && h265Ok) want = "H265";
                    if ("H264".equals(want) != h264Btn.isChecked()) {
                        if ("H264".equals(want)) h264Btn.setChecked(true);
                        else h265Btn.setChecked(true);
                        return;
                    }
                }

                String encoding = h265Btn.isChecked() ? "H265" : "H264";
                String key = (sub ? "sub" : "main") + "|" + encoding;
                if (!key.equals(lastKey[0])) {
                    lastKey[0] = key;
                    java.util.List<String> list = options.resolutionsFor(encoding);
                    if (list.isEmpty()) {
                        list = new java.util.ArrayList<>();
                        if (profile.width > 0 && profile.height > 0) {
                            list.add(profile.width + "x" + profile.height);
                        }
                        for (String common : new String[]{"1920x1080", "1280x720", "640x480", "640x360"}) {
                            if (!list.contains(common)) list.add(common);
                        }
                    }
                    android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(
                            OnvifActivity.this, android.R.layout.simple_spinner_item, list);
                    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                    resolutionSpinner.setAdapter(adapter);

                    String currentRes = profile.width > 0 && profile.height > 0
                            ? profile.width + "x" + profile.height : "";
                    int index = list.indexOf(currentRes);
                    if (index >= 0) resolutionSpinner.setSelection(index);
                }

                String currentRes = profile.width > 0 && profile.height > 0
                        ? profile.width + "x" + profile.height : "分辨率未知";
                currentConfigText.setText("当前: " + (profile.encoding.isEmpty() ? "编码未知" : profile.encoding)
                        + " " + currentRes
                        + (profile.frameRate > 0 ? " · " + profile.frameRate + "fps" : "")
                        + (profile.bitrate > 0 ? " · " + profile.bitrate + "kbps" : "")
                        + (profile.quality > 0 ? " · 画质" + profile.quality : "")
                        + (profile.quality > 0 && options.qualityMax > 0
                        ? "（范围 " + options.qualityMin + "-" + options.qualityMax + "）" : ""));
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "刷新视频配置选项失败: " + e.getMessage(), e);
            }
        };

        streamSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                syncingEncoding[0] = true;
                refresh.run();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        encodingGroup.setOnCheckedChangeListener((group, checkedId) -> refresh.run());
        refresh.run();

        // 应用配置按钮。
        // 注意：对话框在 fetchVideoConfigOptions 之前就已经 show()，此时 setOnShowListener 不会再回调，
        // 必须直接给已显示的按钮挂点击事件（否则按钮是空实现，点了没反应）。
        if (alertDialogRef[0] != null) {
            final androidx.appcompat.app.AlertDialog alertDialog = alertDialogRef[0];
            View.OnClickListener applyListener = v -> {
                try {
                    boolean sub = hasSub && (!hasMain
                            || streamSpinner.getSelectedItemPosition() == 1);
                    java.util.List<ProfileInfo> group = sub ? subProfiles : mainProfiles;
                    if (group.isEmpty()) {
                        Toast.makeText(this, "未找到对应的码流", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ProfileInfo profile = group.get(0);
                    String encoding = h265Btn.isChecked() ? "H265" : "H264";
                    String resolution = profile.width > 0 && profile.height > 0
                            ? profile.width + "x" + profile.height : "";
                    if (resolutionSpinner.getSelectedItemPosition() >= 0
                            && resolutionSpinner.getSelectedItem() != null) {
                        resolution = (String) resolutionSpinner.getSelectedItem();
                    }
                    alertDialog.dismiss();
                    applyVideoConfig(device, profile, encoding, resolution);
                } catch (Exception e) {
                    AppErrorLogger.logError(TAG, "应用视频配置时发生错误: " + e.getMessage(), e);
                    Toast.makeText(this, "应用配置失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            };

            android.widget.Button positiveButton =
                    alertDialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
            if (positiveButton != null) {
                positiveButton.setOnClickListener(applyListener);
            } else {
                alertDialog.setOnShowListener(d -> {
                    android.widget.Button button =
                            alertDialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
                    if (button != null) button.setOnClickListener(applyListener);
                });
            }
        }
    }

    /**
     * 应用视频配置：提交完整配置，并在设备返回成功后回读核对是否真的生效。
     */
    private void applyVideoConfig(OnvifDevice device, ProfileInfo profile,
                                  String encoding, String resolution) {
        final String encoderToken = profile.encoderToken();
        if (encoderToken.isEmpty()) {
            Toast.makeText(this, "缺少视频编码配置 Token，无法修改", Toast.LENGTH_SHORT).show();
            return;
        }

        int width = profile.width, height = profile.height;
        if (resolution != null && resolution.contains("x")) {
            String[] parts = resolution.split("x");
            try {
                width = Integer.parseInt(parts[0].trim());
                height = Integer.parseInt(parts[1].trim());
            } catch (Exception ignored) {
            }
        }
        final int finalWidth = width;
        final int finalHeight = height;

        AppErrorLogger.logDebug(TAG, "应用视频配置 - Token: " + encoderToken
                + ", 编码: " + encoding + ", 分辨率: " + finalWidth + "x" + finalHeight);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("应用配置")
                .setMessage("确定要修改视频编码配置吗？\n\n" +
                        "配置Token: " + encoderToken + "\n" +
                        "编码: " + encoding + "\n" +
                        "分辨率: " + finalWidth + "x" + finalHeight + "\n" +
                        "帧率/码率/画质: 保持设备当前值\n\n" +
                        "修改后画面会短暂中断。")
                .setPositiveButton("确定", (dialog, which) -> {
                    scanStatusText.setText("正在应用视频配置...");

                    executorService.execute(() -> {
                        try {
                            // 以设备上的最新完整配置为基础，只改编码和分辨率
                            OnvifUtil.VideoEncoderConfig cfg = null;
                            try {
                                String all = OnvifUtil.getVideoEncoderConfiguration(
                                        device.getServiceUrl(), device.getUsername(), device.getPassword());
                                for (OnvifUtil.VideoEncoderConfig c
                                        : OnvifUtil.parseVideoEncoderConfigurations(all)) {
                                    if (encoderToken.equals(c.token)) {
                                        cfg = c;
                                        break;
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                            if (cfg == null) {
                                cfg = new OnvifUtil.VideoEncoderConfig();
                                cfg.token = encoderToken;
                                cfg.name = profile.name;
                                cfg.encoding = profile.encoding;
                                cfg.width = profile.width;
                                cfg.height = profile.height;
                                cfg.quality = profile.quality > 0 ? profile.quality : 50;
                                cfg.frameRateLimit = profile.frameRate > 0 ? profile.frameRate : 25;
                                cfg.encodingInterval = profile.encodingInterval > 0 ? profile.encodingInterval : 1;
                                cfg.bitrateLimit = profile.bitrate > 0 ? profile.bitrate : 2000;
                                cfg.govLength = profile.govLength > 0 ? profile.govLength : 40;
                                cfg.h264Profile = profile.h264Profile;
                                cfg.multicastAddress = profile.multicastAddress;
                                cfg.multicastPort = profile.multicastPort;
                                cfg.multicastTtl = profile.multicastTtl;
                                cfg.multicastAutoStart = profile.multicastAutoStart;
                                cfg.sessionTimeout = profile.sessionTimeout;
                            }

                            final String beforeEncoding = cfg.encoding;
                            final int beforeWidth = cfg.width;
                            final int beforeHeight = cfg.height;

                            cfg.encoding = encoding;
                            cfg.width = finalWidth;
                            cfg.height = finalHeight;

                            String response = OnvifUtil.setVideoEncoderConfiguration(
                                    device.getMediaServiceUrl(),
                                    device.getUsername(), device.getPassword(), cfg);

                            if (response == null || response.isEmpty()) {
                                final String reason = reasonSuffix("设备未返回结果，可能不支持修改");
                                mainHandler.post(() -> {
                                    scanStatusText.setText("应用视频配置失败");
                                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                            .setTitle("配置失败")
                                            .setMessage("设备没有接受这次修改：\n\n" + reason)
                                            .setPositiveButton("确定", null)
                                            .show();
                                });
                                return;
                            }

                            String fault = OnvifUtil.parseSoapFault(response);
                            if (fault != null && !fault.isEmpty()) {
                                mainHandler.post(() -> {
                                    scanStatusText.setText("应用视频配置失败");
                                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                            .setTitle("配置失败")
                                            .setMessage("设备返回错误:\n\n" + fault
                                                    + "\n\n可能原因:\n1. 设备不支持该分辨率/编码\n"
                                                    + "2. 用户名密码权限不足\n3. 配置Token不正确")
                                            .setPositiveButton("确定", null)
                                            .show();
                                });
                                return;
                            }

                            // 回读核对：设备返回成功不代表真的生效
                            boolean changed = !encoding.equalsIgnoreCase(beforeEncoding)
                                    || finalWidth != beforeWidth || finalHeight != beforeHeight;
                            boolean applied = false;
                            boolean verified = false;
                            try {
                                String verifyResponse = OnvifUtil.getVideoEncoderConfiguration(
                                        device.getServiceUrl(), device.getUsername(), device.getPassword());
                                for (OnvifUtil.VideoEncoderConfig c
                                        : OnvifUtil.parseVideoEncoderConfigurations(verifyResponse)) {
                                    if (!encoderToken.equals(c.token)) continue;
                                    verified = true;
                                    applied = c.width == finalWidth && c.height == finalHeight
                                            && encoding.equalsIgnoreCase(c.encoding);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }

                            final boolean finalApplied = applied;
                            final boolean finalVerified = verified;
                            final boolean finalChanged = changed;
                            mainHandler.post(() -> {
                                if (finalChanged && finalVerified && !finalApplied) {
                                    scanStatusText.setText("配置未生效");
                                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                            .setTitle("配置未生效")
                                            .setMessage("设备返回了成功响应，但回读配置仍是原来的值。\n\n"
                                                    + "说明这台设备不支持通过 ONVIF 修改视频编码参数"
                                                    + "（常见于部分老固件），需要到摄像头自己的后台修改。")
                                            .setPositiveButton("确定", null)
                                            .show();
                                } else {
                                    scanStatusText.setText("视频配置应用成功");
                                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                            .setTitle("配置结果")
                                            .setMessage("编码: " + encoding + "\n分辨率: "
                                                    + finalWidth + "x" + finalHeight
                                                    + "\n配置Token: " + encoderToken
                                                    + "\n\n配置已生效，可能需要几秒刷新画面。")
                                            .setPositiveButton("确定", null)
                                            .show();
                                }
                            });

                        } catch (Exception e) {
                            AppErrorLogger.logError(TAG, "应用视频配置异常: " + e.getMessage(), e);
                            mainHandler.post(() -> {
                                scanStatusText.setText("错误: " + e.getMessage());
                                Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            });
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 解析 Profiles 响应 */
    private java.util.List<ProfileInfo> parseProfiles(String response) {
        java.util.List<ProfileInfo> profiles = new java.util.ArrayList<>();
        try {
            javax.xml.parsers.DocumentBuilderFactory factory =
                    javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(false);
            javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
            org.w3c.dom.Document doc = builder.parse(
                    new org.xml.sax.InputSource(new java.io.StringReader(response)));

            org.w3c.dom.NodeList profileNodes = doc.getElementsByTagNameNS("*", "Profiles");
            if (profileNodes.getLength() == 0) {
                profileNodes = doc.getElementsByTagName("trt:Profiles");
            }
            if (profileNodes.getLength() == 0) {
                profileNodes = doc.getElementsByTagName("tt:Profiles");
            }
            if (profileNodes.getLength() == 0) {
                profileNodes = doc.getElementsByTagName("Profiles");
            }

            for (int i = 0; i < profileNodes.getLength(); i++) {
                try {
                    org.w3c.dom.Element profile = (org.w3c.dom.Element) profileNodes.item(i);
                    ProfileInfo info = new ProfileInfo();
                    info.token = profile.getAttribute("token");
                    info.name = profile.getAttribute("Name");
                    if (info.name.isEmpty()) info.name = xmlText(profile, "Name");

                    org.w3c.dom.NodeList vecList =
                            profile.getElementsByTagNameNS("*", "VideoEncoderConfiguration");
                    if (vecList.getLength() == 0) {
                        vecList = profile.getElementsByTagName("tt:VideoEncoderConfiguration");
                    }
                    if (vecList.getLength() == 0) {
                        vecList = profile.getElementsByTagName("VideoEncoderConfiguration");
                    }

                    if (vecList.getLength() > 0) {
                        org.w3c.dom.Element vec = (org.w3c.dom.Element) vecList.item(0);
                        info.videoEncoderToken = vec.getAttribute("token");
                        info.encoding = xmlText(vec, "Encoding");

                        // 非标准编码字段（部分厂商使用自定义标签）
                        if (info.encoding.isEmpty() || info.encoding.equalsIgnoreCase("H264")) {
                            String codecType = xmlText(vec, "VideoCodecType");
                            if (codecType.contains("265") || codecType.contains("HEVC")) {
                                info.encoding = codecType.contains("+") ? "H265+" : "H265";
                            } else if (codecType.contains("264")) {
                                info.encoding = "H264";
                            }
                        }
                        if (info.encoding.equalsIgnoreCase("HEVC")) info.encoding = "H265";
                        if (info.encoding.isEmpty() || info.encoding.equalsIgnoreCase("H264")) {
                            String n = info.name.toLowerCase();
                            String t = info.token.toLowerCase();
                            if (n.contains("h265") || t.contains("h265")) info.encoding = "H265";
                        }

                        info.width = xmlInt(vec, "Width", 0);
                        info.height = xmlInt(vec, "Height", 0);
                        if (info.width > 0 && info.height > 0) {
                            info.resolution = info.width + "x" + info.height;
                        }
                        info.quality = xmlInt(vec, "Quality", 0);
                        info.frameRate = xmlInt(vec, "FrameRateLimit", 0);
                        info.encodingInterval = xmlInt(vec, "EncodingInterval", 1);
                        info.bitrate = xmlInt(vec, "BitrateLimit", 0);
                        // 优先从 H264/H265 段取 GovLength（部分设备带 MPEG4 占位段 GovLength=0 在前）
                        int nestedGov = codecGovLength(vec);
                        info.govLength = nestedGov > 0 ? nestedGov : xmlInt(vec, "GovLength", 0);
                        info.h264Profile = xmlText(vec, "H264Profile");
                        info.sessionTimeout = xmlText(vec, "SessionTimeout");
                        info.multicastAddress = xmlText(vec, "IPv4Address");
                        info.multicastPort = xmlInt(vec, "Port", 0);
                        info.multicastTtl = xmlInt(vec, "TTL", 0);
                        info.multicastAutoStart = "true".equalsIgnoreCase(xmlText(vec, "AutoStart"));
                    }

                    AppErrorLogger.logDebug(TAG, "解析到Profile: token=" + info.token
                            + ", name=" + info.name + ", encoder=" + info.videoEncoderToken
                            + ", encoding=" + info.encoding + ", resolution=" + info.resolution);
                    profiles.add(info);
                } catch (Exception e) {
                    AppErrorLogger.logWarning(TAG, "解析单个Profile节点失败: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            AppErrorLogger.logError(TAG, "解析Profiles失败: " + e.getMessage(), e);
        }
        return profiles;
    }

    /** 取第一个指定本地名的子元素文本（忽略命名空间前缀） */
    private String xmlText(org.w3c.dom.Node parent, String localName) {
        if (!(parent instanceof org.w3c.dom.Element)) return "";
        org.w3c.dom.NodeList list = ((org.w3c.dom.Element) parent).getElementsByTagNameNS("*", localName);
        if (list.getLength() == 0) return "";
        String text = list.item(0).getTextContent();
        return text == null ? "" : text.trim();
    }

    private int xmlInt(org.w3c.dom.Node parent, String localName, int def) {
        String text = xmlText(parent, localName);
        if (text.isEmpty()) return def;
        try {
            return (int) Double.parseDouble(text);
        } catch (Exception e) {
            return def;
        }
    }

    /** 从 H264 / H265 子元素里取 GovLength，避开 MPEG4 占位段里的同名元素 */
    private int codecGovLength(org.w3c.dom.Node parent) {
        if (!(parent instanceof org.w3c.dom.Element)) return 0;
        for (String codec : new String[]{"H264", "H265"}) {
            org.w3c.dom.NodeList nodes =
                    ((org.w3c.dom.Element) parent).getElementsByTagNameNS("*", codec);
            if (nodes.getLength() > 0) {
                int gov = xmlInt(nodes.item(0), "GovLength", 0);
                if (gov > 0) return gov;
            }
        }
        return 0;
    }

    private org.w3c.dom.Element findElement(org.w3c.dom.Node parent, String localName) {
        if (!(parent instanceof org.w3c.dom.Element)) return null;
        org.w3c.dom.NodeList list = ((org.w3c.dom.Element) parent).getElementsByTagNameNS("*", localName);
        return list.getLength() == 0 ? null : (org.w3c.dom.Element) list.item(0);
    }

    /**
     * 显示重启摄像头对话框
     *
     * 弹出确认对话框，警告用户设备将暂时断开连接。
     *
     * @param device 设备对象
     */
    private void showRestartDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备；如摄像头允许匿名访问，可使用“免登录尝试重启”",
                    Toast.LENGTH_LONG).show();
            return;
        }
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("重启摄像头")
                .setMessage("确定要重启此设备吗？\n\n设备将在重启过程中暂时断开连接。")
                .setPositiveButton("重启", (dialog, which) -> {
                    executeRestart(device);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 免登录重启：仅发送不带凭据的 ONVIF SystemReboot 请求。
     * 标准 ONVIF 默认要求认证，只有显式允许匿名访问的摄像头才可能接受。
     */
    private void showAnonymousRestartDialog(OnvifDevice device) {
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("免登录尝试重启")
                .setMessage("将不携带用户名和密码，直接向设备发送 ONVIF 重启请求。\n\n"
                        + "注意：大多数摄像头会拒绝匿名请求（401/NotAuthorized），"
                        + "只有主动关闭 ONVIF 认证的设备才可能成功。\n\n确定继续吗？")
                .setPositiveButton("发送", (dialog, which) -> executeAnonymousRestart(device))
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 显示同步时间对话框
     *
     * 先获取设备当前时间显示给用户，确认后执行时间同步。
     *
     * @param device 设备对象
     */
    private void showSyncTimeDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        // 先获取设备当前时间
        scanStatusText.setText("正在获取设备时间...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.getSystemDateAndTime(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (response == null) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取设备时间失败");
                        Toast.makeText(this, "获取设备时间失败", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                final String currentTimeInfo = OnvifUtil.parseSystemDateAndTime(response);

                if (isFinishing() || isDestroyed()) return;

                mainHandler.post(() -> {
                    scanStatusText.setText("设备时间获取成功");
                    // 显示当前设备时间，并询问是否同步
                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                            .setTitle("同步时间")
                            .setMessage("设备当前时间:\n" + currentTimeInfo +
                                    "\n\n确定要将设备时间与当前系统时间同步吗？")
                            .setPositiveButton("同步", (dialog, which) -> {
                                executeSyncTime(device);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "获取设备时间异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 执行时间同步 - 将设备时间设置为当前系统时间
     *
     * @param device 设备对象
     */
    private void executeSyncTime(OnvifDevice device) {
        scanStatusText.setText("正在同步时间...");

        executorService.execute(() -> {
            try {
                // 获取当前系统UTC时间
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
                sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                String utcTime = sdf.format(new java.util.Date());

                String response = OnvifUtil.setSystemDateAndTime(
                        device.getServiceUrl(), device.getUsername(), device.getPassword(), utcTime);

                if (response != null) {
                    String error = OnvifUtil.parseSoapFault(response);
                    if (error != null) {
                        final String errorMsg = error;
                        mainHandler.post(() -> {
                            scanStatusText.setText("时间同步失败");
                            new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                    .setTitle("同步失败")
                                    .setMessage("时间同步失败:\n\n" + errorMsg)
                                    .setPositiveButton("确定", null)
                                    .show();
                        });
                    } else {
                        mainHandler.post(() -> {
                            scanStatusText.setText("时间同步成功");
                            new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                    .setTitle("同步成功")
                                    .setMessage("设备时间已同步为:\n" + utcTime)
                                    .setPositiveButton("确定", null)
                                    .show();
                        });
                    }
                } else {
                    mainHandler.post(() -> {
                        scanStatusText.setText("时间同步失败（响应为空）");
                        Toast.makeText(this, "时间同步失败，设备可能不支持此操作", Toast.LENGTH_LONG).show();
                    });
                }
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "时间同步异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示修改网络配置对话框
     *
     * @param device 设备对象
     */
    private void showNetworkConfigDialog(OnvifDevice device) {
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            return;
        }

        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_onvif_network_config, null);

        EditText ipEdit = dialogView.findViewById(R.id.ipEdit);
        EditText subnetMaskEdit = dialogView.findViewById(R.id.subnetMaskEdit);
        EditText gatewayEdit = dialogView.findViewById(R.id.gatewayEdit);
        EditText dnsEdit = dialogView.findViewById(R.id.dnsEdit);
        androidx.appcompat.widget.AppCompatCheckBox dhcpCheckBox = dialogView.findViewById(R.id.dhcpCheckBox);

        // 预填当前设备IP
        ipEdit.setText(device.getIpAddress());

        // DHCP开关监听
        dhcpCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            ipEdit.setEnabled(!isChecked);
            subnetMaskEdit.setEnabled(!isChecked);
            gatewayEdit.setEnabled(!isChecked);
            dnsEdit.setEnabled(!isChecked);
        });

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("修改网络配置")
                .setView(dialogView)
                .setPositiveButton("应用配置", (dialog, which) -> {
                    boolean useDhcp = dhcpCheckBox.isChecked();
                    String ip = ipEdit.getText().toString().trim();
                    String subnetMask = subnetMaskEdit.getText().toString().trim();
                    String gateway = gatewayEdit.getText().toString().trim();
                    String dns = dnsEdit.getText().toString().trim();

                    if (!useDhcp && (ip.isEmpty() || subnetMask.isEmpty() || gateway.isEmpty())) {
                        Toast.makeText(this, "请填写完整的静态IP信息", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    applyNetworkConfig(device, useDhcp, ip, subnetMask, gateway, dns);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 应用网络配置
     */
    private void applyNetworkConfig(OnvifDevice device, boolean useDhcp, String ip, String subnetMask, String gateway, String dns) {
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("应用网络配置")
                .setMessage("确定要应用以下网络配置吗？\n\n" +
                        "DHCP: " + (useDhcp ? "开启" : "关闭") + "\n" +
                        (useDhcp ? "" : "IP地址: " + ip + "\n" +
                        "子网掩码: " + subnetMask + "\n" +
                        "网关: " + gateway + "\n" +
                        "DNS: " + (dns.isEmpty() ? "自动" : dns)) +
                        "\n\n注意：应用配置后设备将重启，IP地址可能会变化，需要重新扫描设备。")
                .setPositiveButton("确定", (dialog, which) -> {
                    scanStatusText.setText("正在应用网络配置...");

                    executorService.execute(() -> {
                        try {
                            // 调用OnvifUtil设置网络配置
                            String response = OnvifUtil.setNetworkConfiguration(
                                    device.getServiceUrl(),
                                    device.getUsername(),
                                    device.getPassword(),
                                    useDhcp,
                                    ip,
                                    subnetMask,
                                    gateway,
                                    dns);

                            // 界面收集的 DNS 单独通过标准 SetDNS 下发（DHCP 模式下输入框禁用，不会到这里）
                            if (response != null && !useDhcp && !dns.isEmpty()) {
                                try {
                                    OnvifUtil.setDNS(device.getServiceUrl(),
                                            device.getUsername(), device.getPassword(), dns);
                                } catch (Exception dnsEx) {
                                    AppErrorLogger.logError(TAG, "设置DNS失败: " + dnsEx.getMessage(), dnsEx);
                                }
                            }

                            if (response != null && !response.isEmpty()) {
                                // 检查是否包含错误
                                String error = OnvifUtil.parseSoapFault(response);
                                if (error != null && !error.isEmpty()) {
                                    mainHandler.post(() -> {
                                        scanStatusText.setText("应用网络配置失败: " + error);
                                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                                .setTitle("配置失败")
                                                .setMessage("设备返回错误:\n\n" + error + "\n\n可能原因:\n1. 设备不支持网络配置修改\n2. 用户名密码权限不足\n3. InterfaceToken 不匹配")
                                                .setPositiveButton("确定", null)
                                                .show();
                                    });
                                } else {
                                    mainHandler.post(() -> {
                                        scanStatusText.setText("网络配置应用成功，设备正在重启");
                                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                                .setTitle("配置成功")
                                                .setMessage("网络配置已成功应用，设备正在重启。\n\n请等待设备重启完成后重新扫描。")
                                                .setPositiveButton("确定", null)
                                                .show();
                                    });
                                }
                            } else {
                                mainHandler.post(() -> {
                                    // 网络配置变更时，设备可能重启网络接口导致响应丢失，但不代表配置失败
                                    scanStatusText.setText("配置已发送，设备正在重启应用...");
                                    new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                            .setTitle("配置已发送")
                                            .setMessage("网络配置已发送至设备，设备可能正在重启应用配置。\n\n请等待30-60秒后重新扫描设备。\n\n注意：如果IP地址已更改，请使用新IP重新扫描。")
                                            .setPositiveButton("确定", null)
                                            .show();
                                });
                            }
                        } catch (Exception e) {
                            AppErrorLogger.logError(TAG, "应用网络配置异常: " + e.getMessage(), e);
                            mainHandler.post(() -> {
                                // 网络配置变更时连接断开是预期行为
                                scanStatusText.setText("配置已发送，设备正在重启应用...");
                                new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                        .setTitle("配置已发送")
                                        .setMessage("网络配置已发送至设备。\n\n由于修改网络配置会导致设备重启，连接已断开。\n请等待30-60秒后重新扫描设备。\n\n注意：如果IP地址已更改，请使用新IP重新扫描。")
                                        .setPositiveButton("确定", null)
                                        .show();
                            });
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 获取视频编码器配置
     *
     * 获取指定Profile Token的视频编码配置，包括编码格式、
     * 分辨率、帧率、码率等参数。
     *
     * @param device 设备对象
     * @param profileToken Profile Token
     */
    private void getVideoEncoderConfiguration(OnvifDevice device, String profileToken) {
        scanStatusText.setText("正在获取视频配置...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.getVideoEncoderConfiguration(
                        device.getServiceUrl(), profileToken, device.getUsername(), device.getPassword());

                if (response != null) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("视频配置获取成功");
                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                .setTitle("视频编码器配置")
                                .setMessage(response)
                                .setPositiveButton("确定", null)
                                .show();
                    });
                } else {
                    mainHandler.post(() -> {
                        scanStatusText.setText("视频配置获取失败");
                        Toast.makeText(this, "视频配置获取失败", Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 获取图像设置
     *
     * 获取设备的图像参数设置，包括亮度、饱和度、对比度、
     * 锐度和白平衡模式等。
     *
     * @param device 设备对象
     */
    private void getImagingSettings(OnvifDevice device) {
        scanStatusText.setText("正在获取图像设置...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.getImagingSettings(
                        device.getServiceUrl(), "VideoSourceToken", device.getUsername(), device.getPassword());

                if (response != null) {
                    String parsedResult = OnvifUtil.parseImagingSettings(response);
                    
                    mainHandler.post(() -> {
                        scanStatusText.setText("图像设置获取成功");
                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                .setTitle("图像设置")
                                .setMessage(parsedResult)
                                .setPositiveButton("确定", null)
                                .show();
                    });
                } else {
                    mainHandler.post(() -> {
                        scanStatusText.setText("图像设置获取失败");
                        Toast.makeText(this, "图像设置获取失败", Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 获取视频源
     *
     * 获取设备的视频源信息，包括帧率和分辨率等。
     *
     * @param device 设备对象
     */
    private void getVideoSources(OnvifDevice device) {
        scanStatusText.setText("正在获取视频源...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.getVideoSources(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (response != null) {
                    mainHandler.post(() -> {
                        scanStatusText.setText("视频源获取成功");
                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                .setTitle("视频源")
                                .setMessage(response)
                                .setPositiveButton("确定", null)
                                .show();
                    });
                } else {
                    mainHandler.post(() -> {
                        scanStatusText.setText("视频源获取失败");
                        Toast.makeText(this, "视频源获取失败", Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 获取灯光状态
     *
     * 获取设备灯光的状态，包括是否启用、模式和强度。
     *
     * @param device 设备对象
     */
    private void getLighting(OnvifDevice device) {
        scanStatusText.setText("正在获取灯光状态...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.getLighting(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (response != null) {
                    String parsedResult = OnvifUtil.parseLighting(response);
                    
                    mainHandler.post(() -> {
                        scanStatusText.setText("灯光状态获取成功");
                        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                                .setTitle("灯光状态")
                                .setMessage(parsedResult)
                                .setPositiveButton("确定", null)
                                .show();
                    });
                } else {
                    mainHandler.post(() -> {
                        scanStatusText.setText("灯光状态获取失败");
                        Toast.makeText(this, "灯光状态获取失败", Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 执行重启设备命令
     *
     * 通过ONVIF SystemReboot命令重启设备。
     * 设备在重启过程中会暂时断开连接。
     *
     * @param device 设备对象
     */
    private void executeRestart(OnvifDevice device) {
        scanStatusText.setText("正在重启设备...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.setRestart(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());
                boolean success = OnvifUtil.isSystemRebootSuccess(response);
                String fault = null;
                if (response != null && !response.trim().isEmpty()) {
                    fault = OnvifUtil.parseSoapFault(response);
                }
                final boolean finalSuccess = success;
                final String finalFault = fault;

                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (finalSuccess) {
                        scanStatusText.setText("设备重启命令已发送");
                        Toast.makeText(this, "设备正在重启，请稍后重新扫描", Toast.LENGTH_LONG).show();
                    } else {
                        String message = finalFault != null ? finalFault
                                : "设备未响应或认证失败";
                        scanStatusText.setText("重启失败: " + message);
                        Toast.makeText(this, "重启失败: " + message, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "重启设备异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    scanStatusText.setText("重启失败: " + e.getMessage());
                    Toast.makeText(this, "重启失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 发送不带认证信息的重启请求。
     */
    private void executeAnonymousRestart(OnvifDevice device) {
        scanStatusText.setText("正在发送免登录重启请求...");

        executorService.execute(() -> {
            try {
                String response = OnvifUtil.systemRebootAnonymous(device.getServiceUrl());
                boolean success = OnvifUtil.isSystemRebootSuccess(response);
                String fault = null;
                if (response != null && !response.trim().isEmpty()) {
                    fault = OnvifUtil.parseSoapFault(response);
                }
                final boolean finalSuccess = success;
                final String finalFault = fault;

                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (finalSuccess) {
                        scanStatusText.setText("免登录重启请求已发送");
                        Toast.makeText(this, "设备正在重启，请稍后重新扫描", Toast.LENGTH_LONG).show();
                    } else {
                        String message = finalFault != null ? finalFault
                                : "设备拒绝匿名访问或未响应";
                        scanStatusText.setText("免登录重启失败: " + message);
                        Toast.makeText(this,
                                "免登录重启失败，设备要求登录认证", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "免登录重启异常: " + e.getMessage(), e);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    scanStatusText.setText("免登录重启失败: " + e.getMessage());
                    Toast.makeText(this, "免登录重启失败: " + e.getMessage(),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 获取RTSP流地址
     *
     * 获取设备的RTSP视频流地址并显示在对话框中。
     * 用户可以预览、复制或分享RTSP地址。
     *
     * 实现流程：
     * 1. 检查设备认证状态
     * 2. 调用GetProfiles获取Profile Token
     * 3. 调用GetStreamUri获取RTSP地址
     * 4. 处理RTSP URL
     * 5. 显示对话框
     *
     * @param device 设备对象
     */
    private void getStreamUri(OnvifDevice device) {
        // 如果设备未认证，先弹出认证对话框
        if (!device.isAuthenticated()) {
            Toast.makeText(this, "请先认证设备", Toast.LENGTH_SHORT).show();
            showAuthDialog(device);
            return;
        }

        scanStatusText.setText("正在获取视频流地址...");

        executorService.execute(() -> {
            try {
                // 步骤1: 获取Profiles
                String profilesResponse = OnvifUtil.getProfiles(
                        device.getServiceUrl(), device.getUsername(), device.getPassword());

                if (profilesResponse == null) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取Profiles失败");
                        Toast.makeText(OnvifActivity.this, "获取Profiles失败", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 步骤2: 解析Profile Token
                List<String> profileTokens = OnvifUtil.parseProfileTokens(profilesResponse);
                String profileToken;

                if (profileTokens.isEmpty()) {
                    profileToken = "Profile_1";
                    Log.w(TAG, "未解析到Profile Token，使用默认值: " + profileToken);
                } else {
                    profileToken = profileTokens.get(0);
                    Log.d(TAG, "使用Profile Token: " + profileToken);
                }

                // 步骤3: 获取流URI
                String streamResponse = OnvifUtil.getStreamUri(
                        device.getServiceUrl(), profileToken, device.getUsername(), device.getPassword());

                if (streamResponse == null) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("获取RTSP地址失败");
                        Toast.makeText(OnvifActivity.this, "获取RTSP地址失败", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 步骤4: 解析并处理RTSP地址
                String parsedRtspUrl = OnvifUtil.parseStreamUri(streamResponse);

                if (parsedRtspUrl == null || parsedRtspUrl.isEmpty()) {
                    if (isFinishing() || isDestroyed()) return;
                    mainHandler.post(() -> {
                        scanStatusText.setText("无法解析RTSP地址");
                        Toast.makeText(OnvifActivity.this, "无法解析RTSP地址", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 处理RTSP URL
                final String rtspUrl = OnvifUtil.processRtspUrl(
                        parsedRtspUrl, device.getUsername(), device.getPassword());
                device.setRtspUrl(rtspUrl);

                // 步骤5: 显示对话框
                if (isFinishing() || isDestroyed()) return;

                mainHandler.post(() -> {
                    adapter.updateDevice(device);
                    scanStatusText.setText("RTSP地址获取成功");
                    showRtspUrlDialog(device, rtspUrl);
                });
            } catch (Exception e) {
                android.util.Log.e(TAG, "获取RTSP流异常: " + e.getMessage(), e);
                if (isFinishing() || isDestroyed()) return;

                mainHandler.post(() -> {
                    scanStatusText.setText("错误: " + e.getMessage());
                    Toast.makeText(OnvifActivity.this, "错误: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 显示RTSP地址对话框
     *
     * 显示获取到的RTSP流地址，提供三个操作：
     * - 预览：跳转到RtspPlayerActivity播放视频
     * - 复制：复制RTSP地址到剪贴板
     * - 关闭：关闭对话框
     *
     * @param device 设备对象
     * @param rtspUrl RTSP流地址
     */
    private void showRtspUrlDialog(OnvifDevice device, String rtspUrl) {
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_rtsp_url, null);

        TextView urlText = dialogView.findViewById(R.id.urlText);
        urlText.setText(rtspUrl);
        urlText.setTextIsSelectable(true);

        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("RTSP流地址")
                .setView(dialogView)
                .setPositiveButton("预览", (dialog, which) -> {
                    // 跳转到RtspPlayerActivity使用RtspPlayer播放RTSP流
                    try {
                        Intent intent = new Intent(this, RtspPlayerActivity.class);
                        intent.putExtra("main_stream_url", rtspUrl);
                        intent.putExtra("device_name", device.getDisplayName());
                        // 传递通道名称
                        String chName = device.getName();
                        if (chName == null || chName.isEmpty()) {
                            chName = "通道1";
                        }
                        intent.putExtra("channel_name", chName);
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(this, "打开预览失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("复制", (dialog, which) -> {
                    android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    android.content.ClipData clip = android.content.ClipData.newPlainText(
                            "RTSP URL", rtspUrl);
                    clipboard.setPrimaryClip(clip);
                    Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 初始化RTSP播放器
     */
    private void initRtspPlayer() {
        // 播放器初始化在开始播放时进行
    }

    /**
     * 开始RTSP播放
     */
    private void startRtspPlayback() {
        String rtspUrl = rtspUrlInput.getText().toString().trim();
        if (rtspUrl.isEmpty()) {
            Toast.makeText(this, "请输入RTSP地址", Toast.LENGTH_SHORT).show();
            appendLog("播放失败: RTSP地址为空", "ERROR");
            return;
        }
        
        appendLog("开始播放: " + rtspUrl, "INFO");
        appendLog("使用传输协议: " + currentTransportProtocol, "INFO");
        
        // 显示播放器容器
        rtspPlayerContainer.setVisibility(View.VISIBLE);
        rtspLoadingProgress.setVisibility(View.VISIBLE);
        rtspStatusText.setText("正在连接...");
        
        // 显示控制栏
        showControls();
        
        // 如果已有播放器，先停止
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
            appendLog("播放器已启动 (" + currentTransportProtocol + ")", "INFO");
            
        } catch (Exception e) {
            String errorMsg = "播放器初始化失败: " + e.getMessage();
            Log.e(TAG, errorMsg, e);
            rtspStatusText.setText(errorMsg);
            rtspLoadingProgress.setVisibility(View.GONE);
            appendLog(errorMsg, "ERROR");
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
                showStatusOverlay("连接中...");
                appendLog("播放器: 连接中", "INFO");
                break;
            case 1101: // 已连接
                rtspStatusText.setText("已连接到服务器");
                appendLog("播放器: 已连接", "INFO");
                break;
            case 1104: // 开始播放
                rtspStatusText.setText("正在播放");
                isPlaying = true;
                updatePlayPauseIcon();
                rtspLoadingProgress.setVisibility(View.GONE);
                hideStatusOverlay();
                appendLog("播放器: 开始播放", "INFO");
                // 更新分辨率显示
                if (videoWidth > 0 && videoHeight > 0) {
                    rtspResolutionText.setText(videoWidth + "x" + videoHeight);
                }
                break;
            case 1004: // 停止播放
                rtspStatusText.setText("已停止播放");
                isPlaying = false;
                updatePlayPauseIcon();
                appendLog("播放器: 停止播放", "INFO");
                break;
            case 1000: // 错误
                String errorMsg = "播放错误: " + msg;
                Log.e(TAG, errorMsg);
                rtspStatusText.setText(errorMsg);
                isPlaying = false;
                updatePlayPauseIcon();
                rtspLoadingProgress.setVisibility(View.GONE);
                appendLog(errorMsg, "ERROR");
                break;
            default:
                Log.d(TAG, "未知事件: " + event);
                break;
        }
    }

    /**
     * 同步视频原始尺寸：比例模式（适应 / 裁剪）要靠它算显示区域
     */
    private void syncVideoSize() {
        if (nodePlayer == null || videoView == null) return;
        try {
            int width = nodePlayer.getVideoWidth();
            int height = nodePlayer.getVideoHeight();
            if (width > 0 && height > 0 && (width != videoWidth || height != videoHeight)) {
                videoWidth = width;
                videoHeight = height;
                videoView.setVideoSize(width, height);
                if (rtspResolutionText != null) {
                    rtspResolutionText.setText(width + "x" + height);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 切换播放/暂停
     */
    private void togglePlayPause() {
        if (nodePlayer == null) return;
        
        try {
            if (isPlaying) {
                nodePlayer.pause();
                isPlaying = false;
                showStatusOverlay("已暂停");
                appendLog("播放器: 暂停", "INFO");
            } else {
                nodePlayer.start();
                isPlaying = true;
                showStatusOverlay("继续播放");
                appendLog("播放器: 继续播放", "INFO");
            }
            updatePlayPauseIcon();
            resetHideTimer();
        } catch (Exception e) {
            Log.e(TAG, "切换播放状态失败: " + e.getMessage(), e);
        }
    }

    /**
     * 更新播放/暂停图标
     */
    private void updatePlayPauseIcon() {
        if (rtspPlayPauseBtn != null) {
            if (isPlaying) {
                rtspPlayPauseBtn.setImageResource(R.drawable.ic_pause);
            } else {
                rtspPlayPauseBtn.setImageResource(R.drawable.ic_play);
            }
        }
    }

    /**
     * 切换全屏：真·沉浸全屏（播放器铺满整屏，标题栏/标签栏让位）
     *
     * <p>非全屏时按比例适应显示（完整画面）；全屏时改为裁剪铺满，避免出现黑边。</p>
     */
    private void toggleFullscreen() {
        if (videoView == null || nodePlayer == null) {
            Toast.makeText(this, "先播放视频再全屏", Toast.LENGTH_SHORT).show();
            return;
        }
        if (fullscreenHelper == null) {
            return;
        }
        if (fullscreenHelper.isFullscreen()) {
            fullscreenHelper.exit();
            isFullscreen = false;
            // 退回按比例适应：完整画面，宁可留一点边也不裁掉内容
            videoView.setUIViewContentMode(RtspPlayerView.UIViewContentMode.ScaleAspectFit);
            setFullscreenIcon(false);
            showControls();
        } else {
            if (fullscreenHelper.enter()) {
                isFullscreen = true;
                // 全屏时铺满裁边，画面顶到屏幕四边，不留黑边
                videoView.setUIViewContentMode(RtspPlayerView.UIViewContentMode.ScaleAspectFill);
                setFullscreenIcon(true);
                showControls();
            }
        }
    }

    /** 全屏按钮图标跟着状态变 */
    private void setFullscreenIcon(boolean fullscreen) {
        if (rtspFullscreenBtn != null) {
            rtspFullscreenBtn.setImageResource(fullscreen
                    ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        }
    }

    /**
     * 显示/隐藏控制栏
     */
    private void toggleControls() {
        if (isControlsVisible) {
            hideControls();
        } else {
            showControls();
        }
    }

    /**
     * 显示控制栏
     */
    private void showControls() {
        isControlsVisible = true;
        if (rtspTopBar != null) {
            rtspTopBar.setVisibility(View.VISIBLE);
        }
        if (rtspBottomBar != null) {
            rtspBottomBar.setVisibility(View.VISIBLE);
        }
        resetHideTimer();
    }

    /**
     * 隐藏控制栏
     */
    private void hideControls() {
        isControlsVisible = false;
        if (rtspTopBar != null) {
            rtspTopBar.setVisibility(View.GONE);
        }
        if (rtspBottomBar != null) {
            rtspBottomBar.setVisibility(View.GONE);
        }
        hideHandler.removeCallbacks(hideRunnable);
    }

    /**
     * 重置隐藏定时器
     */
    private void resetHideTimer() {
        hideHandler.removeCallbacks(hideRunnable);
        hideHandler.postDelayed(hideRunnable, HIDE_DELAY);
    }

    /**
     * 显示状态覆盖层
     */
    private void showStatusOverlay(String message) {
        if (rtspStatusOverlay != null) {
            rtspStatusOverlay.setText(message);
            rtspStatusOverlay.setVisibility(View.VISIBLE);
        }
    }

    /**
     * 隐藏状态覆盖层
     */
    private void hideStatusOverlay() {
        if (rtspStatusOverlay != null) {
            rtspStatusOverlay.setVisibility(View.GONE);
        }
    }

    /**
     * 停止RTSP播放
     */
    private void stopRtspPlayback() {
        // 写入logcat，不依赖UI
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
        
        if (videoView != null && videoViewContainer != null) {
            try {
                videoViewContainer.removeView(videoView);
            } catch (Exception e) {
                // 视图可能已经detach
            }
            videoView = null;
        }
        
        isPlaying = false;
        isControlsVisible = false;
        // 停止播放时若还在全屏，先退出全屏再收起播放器
        if (fullscreenHelper != null && fullscreenHelper.isFullscreen()) {
            fullscreenHelper.exit();
        }
        isFullscreen = false;
        setFullscreenIcon(false);
        hideHandler.removeCallbacksAndMessages(null);
        
        // 安全隐藏视图（在onDestroy中可能为null）
        try {
            if (rtspPlayerContainer != null) rtspPlayerContainer.setVisibility(View.GONE);
            if (rtspLoadingProgress != null) rtspLoadingProgress.setVisibility(View.GONE);
            if (rtspTopBar != null) rtspTopBar.setVisibility(View.GONE);
            if (rtspBottomBar != null) rtspBottomBar.setVisibility(View.GONE);
            if (rtspStatusText != null) rtspStatusText.setText("准备播放");
        } catch (Exception e) {
            Log.w(TAG, "隐藏视图异常: " + e.getMessage());
        }
    }

    /**
     * 仅写入 logcat，不落盘、不展示 UI 日志
     */
    private void appendLog(String message, String level) {
        // 写入logcat
        switch (level) {
            case "ERROR":
                Log.e(TAG, message);
                break;
            case "WARN":
                Log.w(TAG, message);
                break;
            default:
                Log.i(TAG, message);
                break;
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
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
    public void onBackPressed() {
        // 全屏时返回键先退出全屏，不要直接离开页面
        if (fullscreenHelper != null && fullscreenHelper.isFullscreen()) {
            toggleFullscreen();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 系统栏被系统重新贴回来时，再贴一次沉浸标记
        if (hasFocus && fullscreenHelper != null) {
            fullscreenHelper.refreshImmersive();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 停止RTSP播放
        stopRtspPlayback();
        hideHandler.removeCallbacksAndMessages(null);
        // 立即关闭线程池，取消所有后台任务
        if (executorService != null) {
            executorService.shutdownNow();
            executorService = null;
        }
        if (lanNetworkAcquired) {
            NetworkUtils.releaseLanNetwork(this);
            lanNetworkAcquired = false;
        }
    }

}
