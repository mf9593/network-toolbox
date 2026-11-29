package com.networktool.app.activity.tool;

import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.networktool.app.R;
import com.networktool.app.activity.settings.ClearBrowserCacheActivity;
import com.networktool.app.adapter.TabAdapter;
import com.networktool.app.model.TabItem;
import com.networktool.app.util.AppErrorLogger;
import com.networktool.app.util.BrowserBookmarkStore;
import com.networktool.app.util.BrowserHistoryStore;
import com.networktool.app.util.TabManager;
import com.networktool.app.util.ThemeManager;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置浏览器Activity - VIA风格设计
 *
 * 特点：
 * - 标题栏可输入网址，回车跳转
 * - 默认首页是搜索框
 * - 网页标题显示在标题栏
 */
public class WebViewActivity extends AppCompatActivity {

    private static final String TAG = "WebViewActivity";

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_ENABLE_DEBUG = "enable_debug";

    /** 浏览器 UA 偏好：记录用户选的是电脑版还是手机版 */
    private static final String PREFS_BROWSER = "browser_prefs";
    private static final String PREF_DESKTOP_UA = "desktop_ua";
    private static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android " + Build.VERSION.RELEASE + "; Mobile) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Safari/537.36";

    private LinearLayout urlBar;
    private View browserRoot;
    private View homePage;
    private LinearLayout bottomBar;
    private FrameLayout titleContainer;
    private FrameLayout webViewContainer;
    private View urlInputRow;
    private GridLayout bookmarksGrid;
    private EditText urlEditText;
    private EditText homeSearchEditText;
    private TextView pageTitle;
    private ImageView siteIcon;
    private ImageButton navButton;
    private ImageButton refreshButton;
    private ImageButton copyButton;
    private ImageButton backButton;
    private ImageButton forwardButton;
    private ImageButton homeButton;
    private ImageButton tabButton;
    private TextView tabCountBadge;
    private ImageButton bottomMenuButton;
    private ImageButton homeSearchButton;
    private ProgressBar progressBar;
    private ProgressBar loadingProgress;

    // 页内查找
    private LinearLayout findBar;
    private EditText findEditText;
    private TextView findCountText;
    private ImageButton findPrevButton;
    private ImageButton findNextButton;
    private ImageButton findCloseButton;

    // 加载失败页
    private View browserErrorView;
    private boolean browserErrorVisible;
    private TextView browserErrorTitle;
    private TextView browserErrorMessage;
    private MaterialButton browserErrorRetry;

    private WebView webView;

    // 标签页相关
    private TabManager tabManager;
    private Map<String, WebView> webViewMap = new HashMap<>();
    private String currentTabId = "";

    private String currentUrl = "";
    private String currentTitle = "";
    private boolean isLoading = false;
    private boolean isHomePage = true;
    private boolean enableDebug = false;
    /** 当前是否用桌面版 User-Agent 请求网页 */
    private boolean desktopUserAgent = false;
    /** 网页文件选择回调（input type=file） */
    private ValueCallback<Uri[]> fileChooserCallback;
    private ActivityResultLauncher<Intent> fileChooserLauncher;
    /** 页内查找输入防抖 */
    private Runnable findRunnable;

    /** HTTP 认证（Basic / Digest）对话框是否已弹出，避免子资源并发请求时叠出多个窗口 */
    private boolean httpAuthDialogShowing = false;

    // 用于接收清理缓存页面的返回结果
    private ActivityResultLauncher<Intent> clearCacheLauncher;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_webview);
        getWindow().setStatusBarColor(ThemeManager.getBrowserBackgroundColor(this));
        getWindow().setNavigationBarColor(ThemeManager.getBrowserBackgroundColor(this));

        desktopUserAgent = getSharedPreferences(PREFS_BROWSER, MODE_PRIVATE)
                .getBoolean(PREF_DESKTOP_UA, false);

        // 注册清理缓存页面的返回结果
        clearCacheLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    // 返回后刷新 WebView
                    if (result.getResultCode() == RESULT_OK) {
                        webView.reload();
                    }
                }
        );

        // 网页 input type=file 的文件选择
        fileChooserLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    Uri[] uris = null;
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Intent data = result.getData();
                        ClipData clip = data.getClipData();
                        if (clip != null) {
                            uris = new Uri[clip.getItemCount()];
                            for (int i = 0; i < clip.getItemCount(); i++) {
                                uris[i] = clip.getItemAt(i).getUri();
                            }
                        } else if (data.getData() != null) {
                            uris = new Uri[]{data.getData()};
                        }
                    }
                    if (fileChooserCallback != null) {
                        fileChooserCallback.onReceiveValue(uris);
                        fileChooserCallback = null;
                    }
                }
        );

        // 初始化标签页管理器
        tabManager = new TabManager();
        tabManager.setOnTabChangeListener(new TabManager.OnTabChangeListener() {
            @Override
            public void onTabListChanged() {
                updateTabButton();
            }

            @Override
            public void onCurrentTabChanged(int tabIndex) {
                if (tabIndex >= 0) {
                    TabItem tab = tabManager.getTab(tabIndex);
                    if (tab != null) {
                        switchToTab(tab.getTabId());
                    }
                }
            }
        });

        initViews();
        setupListeners();

        // 应用主题颜色
        applyThemeColors();
        applyBrowserColors();
        renderBookmarks();

        // 检查是否有传入URL
        String url = getIntent().getStringExtra(EXTRA_URL);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        enableDebug = getIntent().getBooleanExtra(EXTRA_ENABLE_DEBUG, false);

        if (enableDebug) {
            // 网页调试模式，直接打开百度
            TabItem tab = tabManager.createTab("https://www.baidu.com", "百度");
            currentTabId = tab.getTabId();
            showWebView();
            loadUrl("https://www.baidu.com");
        } else if (!TextUtils.isEmpty(url)) {
            TabItem tab = tabManager.createTab(url, title != null ? title : "");
            currentTabId = tab.getTabId();
            showWebView();
            loadUrl(url);
            if (!TextUtils.isEmpty(title)) {
                urlEditText.setText(title);
            }
        } else {
            // 创建一个默认标签页
            tabManager.createTab(null, "新标签页");
            showHomePage();
        }
        
    }

    private void initViews() {
        urlBar = findViewById(R.id.urlBar);
        browserRoot = findViewById(R.id.browserRoot);
        homePage = findViewById(R.id.homePage);
        bottomBar = findViewById(R.id.bottomBar);
        titleContainer = findViewById(R.id.titleContainer);
        webViewContainer = findViewById(R.id.webViewContainer);
        urlInputRow = findViewById(R.id.urlInputRow);
        bookmarksGrid = findViewById(R.id.bookmarksGrid);
        urlEditText = findViewById(R.id.urlEditText);
        homeSearchEditText = findViewById(R.id.homeSearchEditText);
        pageTitle = findViewById(R.id.pageTitle);
        siteIcon = findViewById(R.id.siteIcon);
        navButton = findViewById(R.id.navButton);
        refreshButton = findViewById(R.id.refreshButton);
        copyButton = findViewById(R.id.copyButton);
        backButton = findViewById(R.id.backButton);
        forwardButton = findViewById(R.id.forwardButton);
        homeButton = findViewById(R.id.homeButton);
        tabButton = findViewById(R.id.tabButton);
        tabCountBadge = findViewById(R.id.tabCountBadge);
        bottomMenuButton = findViewById(R.id.bottomMenuButton);
        homeSearchButton = findViewById(R.id.homeSearchButton);
        progressBar = findViewById(R.id.progressBar);
        loadingProgress = findViewById(R.id.loadingProgress);

        findBar = findViewById(R.id.findBar);
        findEditText = findViewById(R.id.findEditText);
        findCountText = findViewById(R.id.findCountText);
        findPrevButton = findViewById(R.id.findPrevButton);
        findNextButton = findViewById(R.id.findNextButton);
        findCloseButton = findViewById(R.id.findCloseButton);

        browserErrorView = findViewById(R.id.browserErrorView);
        browserErrorTitle = findViewById(R.id.browserErrorTitle);
        browserErrorMessage = findViewById(R.id.browserErrorMessage);
        browserErrorRetry = findViewById(R.id.browserErrorRetry);

        webView = findViewById(R.id.webView);
    }

    /**
     * 应用主题颜色
     */
    private void applyThemeColors() {
        int themeColor = ThemeManager.getThemeColor();
        int accentColor = ThemeManager.getAccessibleThemeColor(this);
        homeSearchButton.setImageTintList(android.content.res.ColorStateList.valueOf(accentColor));
        progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(themeColor));

        // 首页书签图标统一跟随主题色
        if (bookmarksGrid != null) {
            for (int i = 0; i < bookmarksGrid.getChildCount(); i++) {
                View item = bookmarksGrid.getChildAt(i);
                if (!(item instanceof ViewGroup)) continue;
                ViewGroup group = (ViewGroup) item;
                for (int j = 0; j < group.getChildCount(); j++) {
                    View child = group.getChildAt(j);
                    if (child instanceof android.widget.ImageView) {
                        ((android.widget.ImageView) child).setImageTintList(
                                android.content.res.ColorStateList.valueOf(accentColor));
                    }
                }
            }
        }
        if (tabCountBadge != null) {
            android.graphics.drawable.GradientDrawable badge =
                    new android.graphics.drawable.GradientDrawable();
            badge.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            badge.setCornerRadius(dp(8));
            badge.setColor(themeColor);
            tabCountBadge.setBackground(badge);
            tabCountBadge.setTextColor(ThemeManager.getContrastColor(themeColor));
        }
        if (browserErrorRetry != null) {
            ThemeManager.applyTonalButton(browserErrorRetry);
        }
        updateSiteIcon(currentUrl);
    }

    /**
     * 内置浏览器统一纯白/纯黑：
     * 状态栏、标题栏、底部导航栏、内容区和 WebView 默认背景都使用同一个颜色。
     * 浅色模式 #FFFFFF，深色模式 #000000；不跟主题色做调和。
     */
    private void applyBrowserColors() {
        int bg = ThemeManager.getBrowserBackgroundColor(this);
        if (getWindow() != null) {
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(bg);
            if (getWindow().getDecorView() != null) {
                getWindow().getDecorView().setBackgroundColor(bg);
            }
        }
        if (browserRoot != null) browserRoot.setBackgroundColor(bg);
        if (urlBar != null) urlBar.setBackgroundColor(bg);
        if (bottomBar != null) bottomBar.setBackgroundColor(bg);
        if (homePage != null) homePage.setBackgroundColor(bg);
        if (webViewContainer != null) webViewContainer.setBackgroundColor(bg);
        if (findBar != null) findBar.setBackgroundColor(bg);
        if (browserErrorView != null) browserErrorView.setBackgroundColor(bg);
        if (webView != null) webView.setBackgroundColor(bg);
        for (WebView wv : webViewMap.values()) {
            if (wv != null) wv.setBackgroundColor(bg);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 深色/浅色模式切换后重新刷一遍，避免停留旧背景
        applyBrowserColors();
    }

    private void setupListeners() {
        // 导航按钮（返回/关闭）
        navButton.setOnClickListener(v -> {
            if (webView.canGoBack()) {
                webView.goBack();
            } else if (!isHomePage) {
                showHomePage();
            } else {
                finish();
            }
        });

        // 刷新按钮
        refreshButton.setOnClickListener(v -> {
            if (isHomePage) return;
            if (isLoading) {
                webView.stopLoading();
            } else {
                webView.reload();
            }
        });

        // 更多菜单
        
        // 底部菜单按钮
        bottomMenuButton.setOnClickListener(v -> showMoreOptions());

        // 地址栏回车键
        urlEditText.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String url = urlEditText.getText().toString().trim();
                if (!TextUtils.isEmpty(url)) {
                    loadUrl(url);
                }
                return true;
            }
            return false;
        });

        // 首页搜索框回车键
        homeSearchEditText.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String query = homeSearchEditText.getText().toString().trim();
                if (!TextUtils.isEmpty(query)) {
                    showWebView();
                    loadUrl(query);
                }
                return true;
            }
            return false;
        });

        // 首页搜索按钮
        homeSearchButton.setOnClickListener(v -> {
            String query = homeSearchEditText.getText().toString().trim();
            if (!TextUtils.isEmpty(query)) {
                showWebView();
                loadUrl(query);
            }
        });

        // 标题栏点击展开网址输入
        titleContainer.setOnClickListener(v -> expandUrlInput());

        // 复制按钮：始终显示在地址栏内，优先复制正在编辑的地址，否则复制当前网页地址
        copyButton.setOnClickListener(v -> {
            String text = currentUrl;
            if (urlEditText.hasFocus()) {
                text = urlEditText.getText() == null ? "" : urlEditText.getText().toString().trim();
            }
            if (TextUtils.isEmpty(text) || isHomePage) {
                Toast.makeText(this, "当前没有可复制的链接", Toast.LENGTH_SHORT).show();
                return;
            }
            copyToClipboard(text);
            Toast.makeText(this, "链接已复制", Toast.LENGTH_SHORT).show();
        });

        // 网址输入框焦点变化：获得焦点时显示真实网址（而不是网页标题），失焦时折叠
        urlEditText.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                showUrlInInput();
            } else {
                collapseUrlInput();
            }
        });
        urlEditText.setOnClickListener(v -> showUrlInInput());

        // 底部工具栏
        backButton.setOnClickListener(v -> {
            if (webView.canGoBack()) {
                webView.goBack();
            }
        });

        forwardButton.setOnClickListener(v -> {
            if (webView.canGoForward()) {
                webView.goForward();
            }
        });

        homeButton.setOnClickListener(v -> showHomePage());
        
        tabButton.setOnClickListener(v -> showTabList());

        // 网站信息：点锁/地球图标看当前地址与协议
        if (siteIcon != null) {
            siteIcon.setOnClickListener(v -> showSiteInfo());
        }

        setupFindBar();
        if (browserErrorRetry != null) {
            browserErrorRetry.setOnClickListener(v -> {
                hideBrowserError();
                if (!isHomePage && webView != null) {
                    webView.reload();
                }
            });
        }
    }

    /** 页内查找栏：输入防抖、上一个/下一个、关闭 */
    private void setupFindBar() {
        if (findBar == null) return;
        findEditText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String query = s == null ? "" : s.toString().trim();
                if (findRunnable != null) findEditText.removeCallbacks(findRunnable);
                findRunnable = () -> doFindInPage(query);
                findEditText.postDelayed(findRunnable, 220);
            }
        });
        findEditText.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                doFindInPage(findEditText.getText().toString().trim());
                return true;
            }
            return false;
        });
        findPrevButton.setOnClickListener(v -> {
            if (webView != null) webView.findNext(false);
        });
        findNextButton.setOnClickListener(v -> {
            if (webView != null) webView.findNext(true);
        });
        findCloseButton.setOnClickListener(v -> hideFindBar());
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        // WebView 将在需要时动态创建
    }

    /**
     * 为指定标签页创建或获取 WebView
     */
    @SuppressLint("SetJavaScriptEnabled")
    private WebView getOrCreateWebView(String tabId) {
        if (webViewMap.containsKey(tabId)) {
            return webViewMap.get(tabId);
        }

        WebView newWebView = new WebView(this);
        webViewMap.put(tabId, newWebView);

        WebSettings settings = newWebView.getSettings();

        // 基本设置
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        // 缩放设置
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        // 用户代理：默认手机版，可在「更多」菜单里切换电脑版/手机版
        settings.setUserAgentString(currentUserAgent());

        // 其他设置
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setGeolocationEnabled(true);

        // 网页宿主保持纯白/纯黑（和浏览器标题栏、状态栏一致）
        newWebView.setBackgroundColor(ThemeManager.getBrowserBackgroundColor(this));

        // 混合内容模式
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        newWebView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                downloadFile(url, userAgent, contentDisposition, mimeType));
        newWebView.setFindListener((activeMatchOrdinal, totalMatches, isFinal) -> {
            if (newWebView != webView || findCountText == null) return;
            findCountText.setText(totalMatches <= 0
                    ? "0/0" : (activeMatchOrdinal + 1) + "/" + totalMatches);
        });

        newWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();

                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false;
                } else {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        startActivity(intent);
                    } catch (Exception e) {
                        AppErrorLogger.logError(TAG, "无法打开链接: " + url, e);
                        String host = Uri.parse(url).getHost();
                        String msg = host != null ? "未安装「" + host + "」应用，无法打开此链接" : "未安装对应应用，无法打开此链接";
                        new com.networktool.app.util.ThemedAlertDialogBuilder(WebViewActivity.this)
                                .setTitle("无法打开链接")
                                .setMessage(msg + "\n" + url)
                                .setPositiveButton("确定", null)
                                .show();
                    }
                    return true;
                }
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                
                // 更新当前标签页状态
                int tabIndex = getTabIndexById(tabId);
                if (tabIndex >= 0) {
                    tabManager.updateTabLoadingState(tabIndex, true, 0);
                }
                
                isLoading = true;
                currentUrl = url;
                urlEditText.setText(url);
                progressBar.setProgress(0);
                progressBar.setVisibility(View.VISIBLE);
                loadingProgress.setVisibility(View.VISIBLE);
                hideBrowserError();
                updateSiteIcon(url);
                if (findBar != null && findBar.getVisibility() == View.VISIBLE) {
                    hideFindBar();
                }
                updateRefreshButton();
                updateNavigationButtons();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                isLoading = false;
                progressBar.setVisibility(View.GONE);
                loadingProgress.setVisibility(View.GONE);
                currentTitle = view.getTitle();
                
                // 显示网页标题
                if (!TextUtils.isEmpty(currentTitle)) {
                    pageTitle.setText(currentTitle);
                    if (!urlEditText.hasFocus()) {
                        urlEditText.setText(currentTitle);
                    }
                    
                    // 更新标签页标题
                    int tabIndex = getTabIndexById(tabId);
                    if (tabIndex >= 0) {
                        tabManager.updateTab(tabIndex, url, currentTitle);
                    }
                }
                updateRefreshButton();
                updateNavigationButtons();
                if (!browserErrorVisible) {
                    hideBrowserError();
                    updateSiteIcon(url);
                    if (!TextUtils.isEmpty(url)) {
                        BrowserHistoryStore.record(WebViewActivity.this,
                                TextUtils.isEmpty(currentTitle) ? url : currentTitle, url);
                    }
                }

                // 如果是调试模式，注入eruda
                if (enableDebug) {
                    injectEruda(view);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    isLoading = false;
                    progressBar.setVisibility(View.GONE);
                    loadingProgress.setVisibility(View.GONE);
                    String message = error == null || error.getDescription() == null
                            ? "页面加载失败" : error.getDescription().toString();
                    showBrowserError("网页无法打开", message);
                }
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler,
                                                  String host, String realm) {
                showHttpAuthDialog(handler, host, realm);
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, android.net.http.SslError error) {
                String message = "SSL证书错误: " + (error != null ? error.toString() : "未知错误");
                new com.networktool.app.util.ThemedAlertDialogBuilder(WebViewActivity.this)
                        .setTitle("安全警告")
                        .setMessage(message + "\n\n是否继续加载？")
                        .setPositiveButton("继续", (dialog, which) -> handler.proceed())
                        .setNegativeButton("取消", (dialog, which) -> handler.cancel())
                        .setCancelable(false)
                        .show();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                super.onReceivedHttpError(view, request, errorResponse);
                if (errorResponse.getStatusCode() == 404 && request.isForMainFrame()) {
                    Toast.makeText(WebViewActivity.this, "页面不存在 (404)", Toast.LENGTH_SHORT).show();
                }
            }
        });

        newWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                if (newProgress == 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                }
                
                // 更新标签页进度
                int tabIndex = getTabIndexById(tabId);
                if (tabIndex >= 0) {
                    tabManager.updateTabLoadingState(tabIndex, newProgress < 100, newProgress);
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                currentTitle = title;
                if (!TextUtils.isEmpty(title) && !isHomePage) {
                    if (!urlEditText.hasFocus()) {
                        urlEditText.setText(title);
                    }
                    
                    // 更新标签页标题
                    int tabIndex = getTabIndexById(tabId);
                    if (tabIndex >= 0) {
                        tabManager.updateTab(tabIndex, null, title);
                    }
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView,
                                             ValueCallback<Uri[]> newCallback,
                                             WebChromeClient.FileChooserParams fileChooserParams) {
                if (fileChooserCallback != null) {
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = newCallback;
                try {
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    if (fileChooserParams != null
                            && fileChooserParams.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    fileChooserLauncher.launch(Intent.createChooser(intent, "选择文件"));
                } catch (Exception e) {
                    AppErrorLogger.logError(TAG, "打开文件选择器失败", e);
                    if (fileChooserCallback != null) {
                        fileChooserCallback.onReceiveValue(null);
                        fileChooserCallback = null;
                    }
                }
                return true;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                if (isFinishing() || isDestroyed()) {
                    result.cancel();
                    return true;
                }
                new com.networktool.app.util.ThemedAlertDialogBuilder(WebViewActivity.this)
                        .setTitle(hostOf(url))
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .setCancelable(false)
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                if (isFinishing() || isDestroyed()) {
                    result.cancel();
                    return true;
                }
                new com.networktool.app.util.ThemedAlertDialogBuilder(WebViewActivity.this)
                        .setTitle(hostOf(url))
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .setCancelable(false)
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message,
                                      String defaultValue, JsPromptResult result) {
                if (isFinishing() || isDestroyed()) {
                    result.cancel();
                    return true;
                }
                EditText input = new EditText(WebViewActivity.this);
                input.setSingleLine(true);
                input.setText(defaultValue == null ? "" : defaultValue);
                input.setSelection(input.length());
                int pad = dp(20);
                input.setPadding(pad, dp(8), pad, dp(8));
                new com.networktool.app.util.ThemedAlertDialogBuilder(WebViewActivity.this)
                        .setTitle(hostOf(url))
                        .setMessage(message)
                        .setView(input)
                        .setPositiveButton("确定", (d, w) ->
                                result.confirm(input.getText() == null ? "" : input.getText().toString()))
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .setCancelable(false)
                        .show();
                return true;
            }
        });

        return newWebView;
    }

    /**
     * HTTP 认证（Basic / Digest）账号密码弹窗。
     *
     * <p>WebView 默认不弹框：不实现 {@code onReceivedHttpAuthRequest} 时请求会被静默取消，
     * 页面表现就是一直打不开。这里补上和系统 / Chrome 一致的账号密码输入框。</p>
     */
    private void showHttpAuthDialog(HttpAuthHandler handler, String host, String realm) {
        if (handler == null) return;
        if (isFinishing() || isDestroyed() || httpAuthDialogShowing) {
            try {
                handler.cancel();
            } catch (Exception ignored) {
            }
            return;
        }
        httpAuthDialogShowing = true;

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_http_auth, null);
        TextView targetText = dialogView.findViewById(R.id.authTargetText);
        EditText usernameEdit = dialogView.findViewById(R.id.authUsernameEdit);
        EditText passwordEdit = dialogView.findViewById(R.id.authPasswordEdit);
        android.widget.CheckBox rememberCheck = dialogView.findViewById(R.id.authRememberCheck);

        String safeHost = TextUtils.isEmpty(host) ? "该网站" : host;
        String target = TextUtils.isEmpty(realm)
                ? safeHost + " 需要身份验证"
                : safeHost + " 需要身份验证\n" + realm;
        if (targetText != null) targetText.setText(target);

        // 以前记住过的凭据自动回填，省去重复输入
        try {
            String[] saved = WebViewDatabase.getInstance(this)
                    .getHttpAuthUsernamePassword(host, realm);
            if (saved != null && saved.length >= 2) {
                if (usernameEdit != null && !TextUtils.isEmpty(saved[0])) {
                    usernameEdit.setText(saved[0]);
                }
                if (passwordEdit != null && !TextUtils.isEmpty(saved[1])) {
                    passwordEdit.setText(saved[1]);
                }
            }
        } catch (Exception e) {
            AppErrorLogger.logError(TAG, "读取站点账号密码失败", e);
        }

        AlertDialog dialog = new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("需要登录")
                .setView(dialogView)
                .setPositiveButton("登录", null)
                .setNegativeButton("取消", (d, which) -> {
                    try {
                        handler.cancel();
                    } catch (Exception ignored) {
                    }
                })
                .setOnCancelListener(d -> {
                    try {
                        handler.cancel();
                    } catch (Exception ignored) {
                    }
                })
                .create();

        // 点「登录」时先校验，不直接关窗；空用户名留在弹窗里提示
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String username = usernameEdit == null || usernameEdit.getText() == null
                            ? "" : usernameEdit.getText().toString().trim();
                    String password = passwordEdit == null || passwordEdit.getText() == null
                            ? "" : passwordEdit.getText().toString();
                    if (TextUtils.isEmpty(username)) {
                        Toast.makeText(this, "请输入用户名", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (rememberCheck == null || rememberCheck.isChecked()) {
                        try {
                            WebViewDatabase.getInstance(this)
                                    .setHttpAuthUsernamePassword(host, realm, username, password);
                        } catch (Exception e) {
                            AppErrorLogger.logError(TAG, "保存站点账号密码失败", e);
                        }
                    }
                    try {
                        handler.proceed(username, password);
                    } catch (Exception e) {
                        AppErrorLogger.logError(TAG, "提交站点账号密码失败", e);
                    }
                    dialog.dismiss();
                }));
        dialog.setOnDismissListener(d -> httpAuthDialogShowing = false);
        dialog.show();
    }

    /**
     * 展开网址输入
     */
    private void expandUrlInput() {
        if (!isHomePage) {
            urlEditText.setText(currentUrl);
        }
        pageTitle.setVisibility(View.GONE);
        urlInputRow.setVisibility(View.VISIBLE);
        urlEditText.requestFocus();
        urlEditText.setSelection(urlEditText.getText() != null ? urlEditText.getText().length() : 0);
    }

    /**
     * 折叠网址输入，显示标题
     */
    private void collapseUrlInput() {
        pageTitle.setVisibility(View.VISIBLE);
        urlInputRow.setVisibility(View.GONE);
    }

    /**
     * 显示首页
     */
    private void showHomePage() {
        isHomePage = true;
        homePage.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        if (webView != null) webView.setVisibility(View.GONE);
        pageTitle.setText("主页");
        collapseUrlInput();
        hideFindBar();
        hideBrowserError();
        updateSiteIcon(null);
        if (refreshButton != null) refreshButton.setAlpha(0.35f);
        homeSearchEditText.setText("");
        homeSearchEditText.requestFocus();
    }

    /**
     * 显示WebView
     */
    private void showWebView() {
        isHomePage = false;
        homePage.setVisibility(View.GONE);
        bottomBar.setVisibility(View.VISIBLE);
        if (webView != null) webView.setVisibility(View.VISIBLE);
        pageTitle.setVisibility(View.VISIBLE);
        urlInputRow.setVisibility(View.GONE);
        hideBrowserError();
        updateSiteIcon(currentUrl);
        if (refreshButton != null) refreshButton.setAlpha(1f);
    }

    /**
     * 切换到指定标签页
     */
    private void switchToTab(String tabId) {
        if (tabId.equals(currentTabId)) {
            return;
        }
        hideFindBar();
        hideBrowserError();
        
        // 保存当前 WebView 状态
        if (!currentTabId.isEmpty() && webViewMap.containsKey(currentTabId)) {
            // 从布局中移除当前 WebView
            FrameLayout container = findViewById(R.id.webViewContainer);
            WebView oldWebView = webViewMap.get(currentTabId);
            if (oldWebView != null && oldWebView.getParent() != null) {
                container.removeView(oldWebView);
            }
        }
        
        currentTabId = tabId;
        
        // 获取或创建新标签页的 WebView
        WebView newWebView = getOrCreateWebView(tabId);
        
        // 将新 WebView 添加到布局中
        FrameLayout container = findViewById(R.id.webViewContainer);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        );
        newWebView.setLayoutParams(params);
        
        if (newWebView.getParent() != null) {
            ((ViewGroup) newWebView.getParent()).removeView(newWebView);
        }
        container.addView(newWebView);
        
        // 替换引用
        webView = newWebView;
        
        // 更新 UI
        TabItem tab = tabManager.getCurrentTab();
        if (tab != null) {
            if (tab.getUrl() != null && !tab.getUrl().isEmpty()) {
                showWebView();
                urlEditText.setText(tab.getTitle() != null ? tab.getTitle() : tab.getUrl());
                pageTitle.setText(tab.getTitle() != null ? tab.getTitle() : "网页");
            } else {
                showHomePage();
            }
        }
        
        updateTabButton();
    }

    /**
     * 显示标签页列表
     */
    private void showTabList() {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_tab_list, null);
        androidx.recyclerview.widget.RecyclerView recyclerView = dialogView.findViewById(R.id.tabRecyclerView);
        com.google.android.material.button.MaterialButton newTabButton = dialogView.findViewById(R.id.newTabButton);
        com.google.android.material.button.MaterialButton closeAllButton = dialogView.findViewById(R.id.closeAllButton);
        
        // 标签页列表也改成底部弹出，和「更多」菜单保持一致
        final com.google.android.material.bottomsheet.BottomSheetDialog dialog =
                new com.networktool.app.util.ThemedBottomSheetDialog(this);
        dialogView.setBackground(browserSheetBackground());
        dialog.setContentView(dialogView);
        
        // 使用数组包装 adapter 以解决 lambda 中的初始化问题
        final TabAdapter[] adapterRef = new TabAdapter[1];
        
        adapterRef[0] = new TabAdapter(new TabAdapter.OnTabClickListener() {
            @Override
            public void onTabClick(int position) {
                TabItem tab = tabManager.getTab(position);
                if (tab != null) {
                    tabManager.switchToTab(position);
                }
                dialog.dismiss();
            }

            @Override
            public void onTabClose(int position) {
                TabItem closedTab = tabManager.getTab(position);
                if (closedTab != null) {
                    String tabId = closedTab.getTabId();
                    WebView removedWv = webViewMap.remove(tabId);
                    if (removedWv != null) {
                        FrameLayout container = findViewById(R.id.webViewContainer);
                        if (removedWv.getParent() != null) {
                            container.removeView(removedWv);
                        }
                        removedWv.destroy();
                    }
                }
                int newIndex = tabManager.closeTab(position);
                if (tabManager.getTabCount() == 0) {
                    tabManager.createTab(null, "新标签页");
                    showHomePage();
                } else if (newIndex >= 0) {
                    TabItem tab = tabManager.getTab(newIndex);
                    if (tab != null) {
                        switchToTab(tab.getTabId());
                    }
                }
                adapterRef[0].updateTabs(tabManager.getAllTabs(), tabManager.getCurrentTabIndex());
            }
        });
        
        adapterRef[0].updateTabs(tabManager.getAllTabs(), tabManager.getCurrentTabIndex());
        
        androidx.recyclerview.widget.LinearLayoutManager layoutManager = new androidx.recyclerview.widget.LinearLayoutManager(this);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.setAdapter(adapterRef[0]);
        
        // 新建标签页按钮
        newTabButton.setOnClickListener(v -> {
            tabManager.createTab(null, "新标签页");
            adapterRef[0].updateTabs(tabManager.getAllTabs(), tabManager.getCurrentTabIndex());
            dialog.dismiss();
        });
        
        // 关闭全部按钮
        closeAllButton.setOnClickListener(v -> {
            for (WebView wv : webViewMap.values()) {
                if (wv != null) {
                    FrameLayout container = findViewById(R.id.webViewContainer);
                    if (wv.getParent() != null) {
                        container.removeView(wv);
                    }
                    wv.destroy();
                }
            }
            webViewMap.clear();
            tabManager.clearAllTabs();
            tabManager.createTab(null, "新标签页");
            adapterRef[0].updateTabs(tabManager.getAllTabs(), tabManager.getCurrentTabIndex());
            showHomePage();
            dialog.dismiss();
        });
        
        dialog.show();
        applyBrowserSheetSurface(dialog, dialogView);
    }

    /**
     * 更新标签页按钮显示
     */
    private void updateTabButton() {
        int count = tabManager.getTabCount();
        tabButton.setContentDescription("标签页 (" + count + "个)");
        if (tabCountBadge != null) {
            if (count > 1) {
                tabCountBadge.setVisibility(View.VISIBLE);
                tabCountBadge.setText(count > 9 ? "9+" : String.valueOf(count));
            } else {
                tabCountBadge.setVisibility(View.GONE);
            }
        }
    }

    /**
     * 根据标签页ID获取索引
     */
    private int getTabIndexById(String tabId) {
        List<TabItem> tabs = tabManager.getAllTabs();
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).getTabId().equals(tabId)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 加载URL
     */
    private void loadUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return;
        }

        // 处理URL
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            // 检查是否是搜索关键词
            if (!url.contains(".") || url.contains(" ")) {
                // 使用百度搜索
                try {
                    url = "https://www.baidu.com/s?wd=" + URLEncoder.encode(url, "UTF-8");
                } catch (Exception e) {
                    url = "https://www.baidu.com/s?wd=" + url;
                }
            } else {
                url = "https://" + url;
            }
        }

        currentUrl = url;
        webView.loadUrl(url);
        
        // 更新当前标签页URL
        int tabIndex = tabManager.getCurrentTabIndex();
        if (tabIndex >= 0) {
            tabManager.updateTab(tabIndex, url, null);
        }
    }

    /**
     * 注入eruda调试工具
     */
    private void injectEruda(WebView webView) {
        String erudaScript = "(function() {" +
                "if (typeof eruda !== 'undefined') { eruda.show(); return; }" +
                "var script = document.createElement('script');" +
                "script.src = 'https://cdn.jsdelivr.net/npm/eruda@3.0.1/eruda.min.js';" +
                "script.onload = function() { eruda.init({ defaults: { displaySize: 50 } }); eruda.show(); };" +
                "script.onerror = function() { console.error('eruda加载失败'); };" +
                "document.head.appendChild(script);" +
                "})();";
        webView.evaluateJavascript(erudaScript, null);
    }

    /**
     * 更新刷新按钮状态
     */
    private void updateRefreshButton() {
        if (isLoading) {
            refreshButton.setImageResource(R.drawable.ic_close);
        } else {
            refreshButton.setImageResource(R.drawable.ic_refresh);
        }
    }

    /**
     * 更新导航按钮状态
     */
    private void updateNavigationButtons() {
        if (webView == null) return;
        backButton.setAlpha(webView.canGoBack() ? 1.0f : 0.3f);
        forwardButton.setAlpha(webView.canGoForward() ? 1.0f : 0.3f);
    }

    /**
     * 分享当前链接
     */
    private void shareCurrentUrl() {
        if (TextUtils.isEmpty(currentUrl)) {
            Toast.makeText(this, "没有可分享的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setType("text/plain");
        shareIntent.putExtra(Intent.EXTRA_TEXT, currentUrl);
        shareIntent.putExtra(Intent.EXTRA_SUBJECT, currentTitle);
        startActivity(Intent.createChooser(shareIntent, "分享链接"));
    }

    // ==================== 书签 / 历史 / 下载 / 查找 / 错误页 ====================

    /** 首页书签：从 BrowserBookmarkStore 动态渲染，长按删除 */
    private void renderBookmarks() {
        if (bookmarksGrid == null) return;
        bookmarksGrid.removeAllViews();
        List<BrowserBookmarkStore.Item> items = BrowserBookmarkStore.load(this);
        int rows = Math.max(1, (items.size() + 3) / 4);
        bookmarksGrid.setRowCount(rows);
        bookmarksGrid.setColumnCount(4);
        int themeColor = ThemeManager.getThemeColor();
        int contrast = ThemeManager.getContrastColor(themeColor);
        final int columns = 4;
        for (int i = 0; i < items.size(); i++) {
            final BrowserBookmarkStore.Item item = items.get(i);
            View cell = LayoutInflater.from(this)
                    .inflate(R.layout.item_browser_bookmark, bookmarksGrid, false);
            FrameLayout icon = cell.findViewById(R.id.bookmarkIconContainer);
            TextView initial = cell.findViewById(R.id.bookmarkInitial);
            TextView title = cell.findViewById(R.id.bookmarkTitle);

            String name = TextUtils.isEmpty(item.title) ? hostOf(item.url) : item.title;
            name = name == null ? "" : name.trim();
            if (TextUtils.isEmpty(name)) name = "网页";
            android.graphics.drawable.GradientDrawable circle =
                    new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(themeColor);
            icon.setBackground(circle);
            initial.setTextColor(contrast);
            initial.setText(name.substring(0, 1));
            title.setText(name);

            cell.setOnClickListener(v -> {
                showWebView();
                loadUrl(item.url);
            });
            cell.setOnLongClickListener(v -> {
                confirmDeleteBookmark(item);
                return true;
            });

            GridLayout.LayoutParams params = new GridLayout.LayoutParams();
            params.width = 0;
            params.height = GridLayout.LayoutParams.WRAP_CONTENT;
            params.columnSpec = GridLayout.spec(i % columns, 1, 1f);
            params.rowSpec = GridLayout.spec(i / columns);
            params.setMargins(dp(2), dp(2), dp(2), dp(2));
            cell.setLayoutParams(params);
            bookmarksGrid.addView(cell);
        }
    }

    private void confirmDeleteBookmark(BrowserBookmarkStore.Item item) {
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("删除书签")
                .setMessage("确定删除「" + (TextUtils.isEmpty(item.title) ? item.url : item.title) + "」吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> {
                    BrowserBookmarkStore.remove(this, item.url);
                    renderBookmarks();
                    Toast.makeText(this, "已删除书签", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    /** 收藏当前网页 */
    private void addBookmark() {
        if (isHomePage || TextUtils.isEmpty(currentUrl)
                || (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://"))) {
            Toast.makeText(this, "请先打开一个网页", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = TextUtils.isEmpty(currentTitle) ? hostOf(currentUrl) : currentTitle;
        boolean added = BrowserBookmarkStore.add(this, name, currentUrl);
        renderBookmarks();
        Toast.makeText(this, added ? "已添加到书签" : "该网页已在书签中",
                Toast.LENGTH_SHORT).show();
    }

    /** 历史记录：复用标签页弹窗的列表样式 */
    private void showHistory() {
        List<BrowserHistoryStore.Item> history = BrowserHistoryStore.load(this);
        if (history.isEmpty()) {
            Toast.makeText(this, "暂无历史记录", Toast.LENGTH_SHORT).show();
            return;
        }
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_tab_list, null);
        dialogView.setBackground(browserSheetBackground());
        final com.google.android.material.bottomsheet.BottomSheetDialog dialog =
                new com.networktool.app.util.ThemedBottomSheetDialog(this);
        dialog.setContentView(dialogView);

        TextView title = dialogView.findViewById(R.id.tabSheetTitle);
        if (title != null) title.setText("历史记录");
        com.google.android.material.button.MaterialButton newTabButton =
                dialogView.findViewById(R.id.newTabButton);
        com.google.android.material.button.MaterialButton closeAllButton =
                dialogView.findViewById(R.id.closeAllButton);
        if (newTabButton != null) {
            newTabButton.setText("清空");
            newTabButton.setIconResource(R.drawable.ic_delete);
            newTabButton.setOnClickListener(v -> {
                BrowserHistoryStore.clear(this);
                dialog.dismiss();
                Toast.makeText(this, "历史记录已清空", Toast.LENGTH_SHORT).show();
            });
        }
        if (closeAllButton != null) {
            closeAllButton.setText("关闭");
            closeAllButton.setOnClickListener(v -> dialog.dismiss());
        }

        androidx.recyclerview.widget.RecyclerView list =
                dialogView.findViewById(R.id.tabRecyclerView);
        list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this));
        List<TabItem> items = new ArrayList<>();
        for (BrowserHistoryStore.Item item : history) {
            items.add(new TabItem(item.url, item.title));
        }
        final TabAdapter[] adapterRef = new TabAdapter[1];
        adapterRef[0] = new TabAdapter(new TabAdapter.OnTabClickListener() {
            @Override
            public void onTabClick(int position) {
                if (position < 0 || position >= items.size()) return;
                String url = items.get(position).getUrl();
                dialog.dismiss();
                showWebView();
                loadUrl(url);
            }

            @Override
            public void onTabClose(int position) {
                if (position < 0 || position >= items.size()) return;
                String url = items.remove(position).getUrl();
                BrowserHistoryStore.remove(WebViewActivity.this, url);
                adapterRef[0].updateTabs(items, -1);
                if (items.isEmpty()) dialog.dismiss();
            }
        });
        adapterRef[0].updateTabs(items, -1);
        list.setAdapter(adapterRef[0]);
        com.networktool.app.util.BottomSheetHelper.capHeight(dialog, 0.8f);
        dialog.show();
        applyBrowserSheetSurface(dialog, dialogView);
    }

    /** 下载网页链接 */
    private void downloadFile(String url, String userAgent,
                              String contentDisposition, String mimeType) {
        if (TextUtils.isEmpty(url)) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, "暂不支持该类型下载", Toast.LENGTH_SHORT).show();
            return;
        }
        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
        if (TextUtils.isEmpty(fileName)) fileName = "download";
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            if (!TextUtils.isEmpty(mimeType)) {
                request.setMimeType(mimeType);
            }
            if (!TextUtils.isEmpty(userAgent)) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (!TextUtils.isEmpty(cookie)) {
                request.addRequestHeader("Cookie", cookie);
            }
            request.setTitle(fileName);
            request.setDescription("正在下载");
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS + "/网络工具箱", fileName);
            } else {
                request.setDestinationInExternalFilesDir(
                        this, Environment.DIRECTORY_DOWNLOADS, fileName);
            }
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (manager == null) throw new IllegalStateException("DownloadManager 不可用");
            manager.enqueue(request);
            Toast.makeText(this, "已开始下载：" + fileName, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            AppErrorLogger.logError(TAG, "下载失败: " + url, e);
            Toast.makeText(this, "下载失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void showDownloads() {
        try {
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (Exception e) {
            Toast.makeText(this, "无法打开下载列表", Toast.LENGTH_SHORT).show();
        }
    }

    /** 打开页内查找栏 */
    private void showFindBar() {
        if (isHomePage || webView == null || findBar == null) {
            Toast.makeText(this, "请先打开一个网页", Toast.LENGTH_SHORT).show();
            return;
        }
        findBar.setVisibility(View.VISIBLE);
        findEditText.requestFocus();
        findEditText.setSelection(findEditText.length());
        String query = findEditText.getText().toString().trim();
        if (!query.isEmpty()) doFindInPage(query);
        findEditText.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(findEditText, InputMethodManager.SHOW_IMPLICIT);
        }, 120);
    }

    private void hideFindBar() {
        if (findBar == null) return;
        if (webView != null) webView.clearMatches();
        findBar.setVisibility(View.GONE);
        findEditText.setText("");
        findCountText.setText("0/0");
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(findEditText.getWindowToken(), 0);
    }

    private void doFindInPage(String query) {
        if (webView == null || findCountText == null) return;
        if (TextUtils.isEmpty(query)) {
            webView.clearMatches();
            findCountText.setText("0/0");
            return;
        }
        webView.findAllAsync(query);
    }

    /** 网页主文档加载失败时显示内嵌错误页 */
    private void showBrowserError(String title, String message) {
        if (browserErrorView == null) return;
        hideFindBar();
        browserErrorTitle.setText(TextUtils.isEmpty(title) ? "网页无法打开" : title);
        browserErrorMessage.setText(TextUtils.isEmpty(message)
                ? "请检查网络连接后重试" : message);
        browserErrorVisible = true;
        browserErrorView.setVisibility(View.VISIBLE);
        if (webView != null) webView.setVisibility(View.GONE);
    }

    private void hideBrowserError() {
        if (browserErrorView == null) return;
        browserErrorVisible = false;
        browserErrorView.setVisibility(View.GONE);
        if (webView != null && !isHomePage) webView.setVisibility(View.VISIBLE);
    }

    /** 顶部锁/地球图标：https 显示锁，http 显示普通网页图标 */
    private void updateSiteIcon(String url) {
        if (siteIcon == null) return;
        if (url != null && url.startsWith("https://")) {
            siteIcon.setImageResource(R.drawable.ic_lock);
            siteIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    ThemeManager.getSuccessColor(this)));
            siteIcon.setContentDescription("HTTPS 安全连接");
        } else {
            siteIcon.setImageResource(R.drawable.ic_net_protocol);
            siteIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    ThemeManager.getOnSurfaceVariantColor(this)));
            siteIcon.setContentDescription("网页信息");
        }
    }

    private void showSiteInfo() {
        if (isHomePage || TextUtils.isEmpty(currentUrl)) {
            Toast.makeText(this, "当前没有打开的网页", Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = Uri.parse(currentUrl);
        String scheme = uri.getScheme() == null ? "未知" : uri.getScheme();
        String host = uri.getHost() == null ? "未知" : uri.getHost();
        String security = "https".equalsIgnoreCase(scheme)
                ? "加密连接（HTTPS）" : "未加密连接（HTTP）";
        String message = "地址：" + currentUrl + "\n\n网站：" + host
                + "\n协议：" + scheme + "\n安全状态：" + security;
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("网站信息")
                .setMessage(message)
                .setPositiveButton("复制链接", (d, w) -> {
                    copyToClipboard(currentUrl);
                    Toast.makeText(this, "链接已复制", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private String hostOf(String url) {
        if (TextUtils.isEmpty(url)) return "";
        String host = Uri.parse(url).getHost();
        return host == null ? "" : host;
    }

    /** 底部菜单里的一项 */
    private static final class SheetAction {
        final int iconRes;
        final String label;
        final Runnable action;

        SheetAction(int iconRes, String label, Runnable action) {
            this.iconRes = iconRes;
            this.label = label;
            this.action = action;
        }
    }

    /** 当前 UA：电脑版桌面 Chrome / 手机版 Android Chrome */
    private String currentUserAgent() {
        return desktopUserAgent ? UA_DESKTOP : UA_MOBILE;
    }

    /**
     * 切换电脑版 / 手机版网页。
     *
     * <p>所有已打开标签页同步改 UA 并刷新当前页；新标签页创建时也会读取这个状态。
     * 选择写入 SharedPreferences，下次打开浏览器继续生效。</p>
     */
    private void toggleUserAgent() {
        desktopUserAgent = !desktopUserAgent;
        getSharedPreferences(PREFS_BROWSER, MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_DESKTOP_UA, desktopUserAgent)
                .apply();

        String ua = currentUserAgent();
        for (WebView wv : webViewMap.values()) {
            if (wv == null) continue;
            try {
                wv.getSettings().setUserAgentString(ua);
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "切换网页 UA 失败", e);
            }
        }
        if (!isHomePage && webView != null) {
            webView.reload();
        }
        Toast.makeText(this,
                desktopUserAgent ? "已切换为电脑版网页" : "已切换为手机版网页",
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 显示更多选项：底部弹出 + 网格布局。
     *
     * 底部工具条的「菜单」按钮和内容区都走这里，统一从底部升起，
     * 图标加文字的网格比长列表更好点，也不会挡住页面。
     */
    private void showMoreOptions() {
        java.util.List<SheetAction> actions = new java.util.ArrayList<>();
        // 电脑版 / 手机版 UA 切换放在最上面，首页和网页里都能用
        actions.add(new SheetAction(
                desktopUserAgent ? R.drawable.ic_phone : R.drawable.ic_computer,
                desktopUserAgent ? "手机版" : "电脑版",
                this::toggleUserAgent));
        actions.add(new SheetAction(R.drawable.ic_history, "历史", this::showHistory));
        actions.add(new SheetAction(R.drawable.ic_download, "下载", this::showDownloads));
        if (isHomePage) {
            actions.add(new SheetAction(R.drawable.ic_import_export, "外部打开",
                    () -> openInExternalBrowser("https://www.baidu.com")));
            actions.add(new SheetAction(R.drawable.ic_delete, "清除缓存", this::clearCache));
            actions.add(new SheetAction(R.drawable.ic_info, "关于", this::showAbout));
            actions.add(new SheetAction(R.drawable.ic_close, "退出", this::finish));
        } else {
            actions.add(new SheetAction(R.drawable.ic_search, "页内查找", this::showFindBar));
            actions.add(new SheetAction(R.drawable.ic_bookmark, "添加书签", this::addBookmark));
            actions.add(new SheetAction(R.drawable.ic_refresh, "刷新",
                    () -> webView.reload()));
            actions.add(new SheetAction(R.drawable.ic_import_export, "外部打开",
                    () -> openInExternalBrowser(currentUrl)));
            actions.add(new SheetAction(R.drawable.ic_copy, "复制链接", () -> {
                copyToClipboard(currentUrl);
                Toast.makeText(this, "链接已复制", Toast.LENGTH_SHORT).show();
            }));
            actions.add(new SheetAction(R.drawable.ic_delete, "清除缓存", this::clearCache));
            actions.add(new SheetAction(R.drawable.ic_share, "分享", this::shareCurrentUrl));
            actions.add(new SheetAction(R.drawable.ic_info, "关于", this::showAbout));
            actions.add(new SheetAction(R.drawable.ic_close, "退出", this::finish));
        }

        com.google.android.material.bottomsheet.BottomSheetDialog sheet =
                new com.networktool.app.util.ThemedBottomSheetDialog(this);
        View content = buildMoreSheetView(actions, sheet);
        sheet.setContentView(content);
        sheet.show();
        applyBrowserSheetSurface(sheet, content);
    }

    /**
     * 浏览器自己的底部弹窗（更多菜单 / 标签页 / 历史）不跟随主题色：
     * 和浏览器 UI 一样，浅色纯白、深色纯黑，顶部保留圆角。
     */
    private android.graphics.drawable.GradientDrawable browserSheetBackground() {
        int bg = ThemeManager.getBrowserBackgroundColor(this);
        float radius = dp(20);
        android.graphics.drawable.GradientDrawable drawable =
                new android.graphics.drawable.GradientDrawable();
        drawable.setColor(bg);
        drawable.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        return drawable;
    }

    private void applyBrowserSheetSurface(
            com.google.android.material.bottomsheet.BottomSheetDialog dialog, View content) {
        if (dialog == null) return;
        final View sheet = dialog.findViewById(
                com.google.android.material.R.id.design_bottom_sheet);
        final View anchor = sheet != null ? sheet : content;
        if (anchor == null) return;
        anchor.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        android.view.ViewTreeObserver observer = anchor.getViewTreeObserver();
                        if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
                        if (sheet != null) {
                            sheet.setBackground(browserSheetBackground());
                            sheet.setClipToOutline(true);
                        }
                        if (content != null) {
                            content.setBackground(browserSheetBackground());
                        }
                    }
                });
    }

    /** 组装底部网格菜单：4 列等宽 GridLayout，点击水波纹用网格自带的矩形波纹 */
    private View buildMoreSheetView(java.util.List<SheetAction> actions,
                                    com.google.android.material.bottomsheet.BottomSheetDialog sheet) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(14);
        root.setPadding(padH, dp(14), padH, dp(6));
        root.setBackground(browserSheetBackground());

        TextView title = new TextView(this);
        title.setText("更多");
        title.setTextSize(14f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(ThemeManager.getOnSurfaceColor(this));
        title.setPadding(dp(6), 0, 0, dp(8));
        root.addView(title);

        final int columns = 4;
        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(columns);
        grid.setRowCount((actions.size() + columns - 1) / columns);
        grid.setAlignmentMode(android.widget.GridLayout.ALIGN_BOUNDS);
        grid.setUseDefaultMargins(false);
        LinearLayout.LayoutParams gridParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        root.addView(grid, gridParams);

        for (int i = 0; i < actions.size(); i++) {
            android.widget.GridLayout.LayoutParams cellParams =
                    new android.widget.GridLayout.LayoutParams();
            // 宽度 0 + 列权重 1 → 四列严格等宽，左右自然对齐
            cellParams.width = 0;
            cellParams.height = dp(72);
            cellParams.columnSpec = android.widget.GridLayout.spec(i % columns, 1, 1f);
            cellParams.rowSpec = android.widget.GridLayout.spec(i / columns);
            cellParams.setMargins(dp(2), dp(2), dp(2), dp(2));
            grid.addView(buildSheetCell(actions.get(i), sheet), cellParams);
        }
        return root;
    }

    private View buildSheetCell(SheetAction item,
                                com.google.android.material.bottomsheet.BottomSheetDialog sheet) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(android.view.Gravity.CENTER);
        // 用系统自带 selectableItemBackground（有边界、跟随格子形状的波纹），
        // 不要 Borderless 那种一大圈圆形波纹
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        cell.setBackgroundResource(ripple.resourceId);
        cell.setClickable(true);
        cell.setFocusable(true);

        ImageView icon = new ImageView(this);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(24), dp(24));
        icon.setLayoutParams(iconParams);
        icon.setImageResource(item.iconRes);
        icon.setColorFilter(ThemeManager.getOnSurfaceColor(this),
                android.graphics.PorterDuff.Mode.SRC_IN);
        cell.addView(icon);

        TextView label = new TextView(this);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        labelParams.topMargin = dp(6);
        label.setLayoutParams(labelParams);
        label.setText(item.label);
        label.setTextSize(11f);
        label.setGravity(android.view.Gravity.CENTER);
        label.setMaxLines(1);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setTextColor(ThemeManager.getOnSurfaceVariantColor(this));
        cell.addView(label);

        cell.setOnClickListener(v -> {
            sheet.dismiss();
            try {
                item.action.run();
            } catch (Exception e) {
                AppErrorLogger.logError(TAG, "菜单操作失败: " + item.label, e);
            }
        });
        return cell;
    }

    /** 把输入框内容换成当前真实网址，并把光标放到末尾 */
    private void showUrlInInput() {
        if (isHomePage) return;
        String url = currentUrl;
        if (TextUtils.isEmpty(url)) return;
        String shown = urlEditText.getText() == null ? "" : urlEditText.getText().toString();
        if (!url.equals(shown)) {
            urlEditText.setText(url);
        }
        urlEditText.setSelection(urlEditText.getText().length());
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void openInExternalBrowser(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            AppErrorLogger.logError(TAG, "无法打开外部浏览器: " + e.getMessage(), e);
            Toast.makeText(this, "无法打开外部浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearCache() {
        Intent intent = new Intent(this, ClearBrowserCacheActivity.class);
        clearCacheLauncher.launch(intent);
    }

    private void showAbout() {
        new com.networktool.app.util.ThemedAlertDialogBuilder(this)
                .setTitle("关于内置浏览器")
                .setMessage("内置浏览器\n简洁、快速、安全\n\n支持多标签、书签、历史记录、下载\n支持页内查找、电脑版/手机版切换\n支持HTTP/HTTPS网页浏览、搜索、分享等功能")
                .setPositiveButton("确定", null)
                .show();
    }

    private void copyToClipboard(String text) {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        android.content.ClipData clip = android.content.ClipData.newPlainText("URL", text);
        clipboard.setPrimaryClip(clip);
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
    public void onBackPressed() {
        // 展开URL输入时先折叠
        if (urlInputRow.getVisibility() == View.VISIBLE) {
            collapseUrlInput();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else if (!isHomePage) {
            showHomePage();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (findRunnable != null && findEditText != null) {
            findEditText.removeCallbacks(findRunnable);
        }
        if (fileChooserCallback != null) {
            try {
                fileChooserCallback.onReceiveValue(null);
            } catch (Exception ignored) {
            }
            fileChooserCallback = null;
        }
        // 清理所有 WebView
        for (WebView wv : webViewMap.values()) {
            if (wv != null) {
                wv.destroy();
            }
        }
        webViewMap.clear();
    }
}
