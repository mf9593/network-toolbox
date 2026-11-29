package com.networktool.app.activity.tool;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.networktool.app.R;
import com.networktool.app.util.SimpleDnsClient;
import com.networktool.app.util.ThemeManager;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 域名解析（nslookup）：
 * 域名必填，DNS 可选；不填使用系统默认 DNS，填写则直接向指定 DNS 查询。
 */
public class DnsLookupActivity extends AppCompatActivity {

    private static final String TAG = "DnsLookupActivity";
    private static final int TIMEOUT_MS = 1500;

    private MaterialToolbar toolbar;
    private TextInputLayout domainLayout;
    private TextInputLayout dnsLayout;
    private TextInputEditText domainEditText;
    private TextInputEditText dnsEditText;
    private MaterialButton queryButton;
    private MaterialCardView hintCard;
    private MaterialCardView resultCard;
    private TextView resultText;
    private MaterialButton copyResultButton;
    private ProgressBar progressBar;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dns_lookup);
        setupStatusBar();
        initViews();
        setupToolbar();
        setupListeners();
        applyThemeColors();
    }

    private void setupStatusBar() {
        getWindow().setStatusBarColor(ThemeManager.getPageBackgroundColor(this));
    }

    private void initViews() {
        toolbar = findViewById(R.id.toolbar);
        domainLayout = findViewById(R.id.domainLayout);
        dnsLayout = findViewById(R.id.dnsLayout);
        domainEditText = findViewById(R.id.domainEditText);
        dnsEditText = findViewById(R.id.dnsEditText);
        queryButton = findViewById(R.id.queryButton);
        hintCard = findViewById(R.id.hintCard);
        resultCard = findViewById(R.id.resultCard);
        resultText = findViewById(R.id.resultText);
        copyResultButton = findViewById(R.id.copyResultButton);
        progressBar = findViewById(R.id.progressBar);
    }

    private void setupToolbar() {
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("域名解析");
        }
        toolbar.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        toolbar.setTitleTextColor(ThemeManager.getOnSurfaceColor(this));
        toolbar.setNavigationIconTint(ThemeManager.getOnSurfaceColor(this));
    }

    private void setupListeners() {
        queryButton.setOnClickListener(v -> startLookup());
        copyResultButton.setOnClickListener(v -> {
            String text = resultText.getText() == null ? "" : resultText.getText().toString();
            if (TextUtils.isEmpty(text)) return;
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("DNS 解析结果", text));
                Toast.makeText(this, "解析结果已复制", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void applyThemeColors() {
        ThemeManager.applyInputTheme(domainLayout, this);
        ThemeManager.applyInputTheme(dnsLayout, this);
        ThemeManager.setupResultCard(hintCard, this);
        ThemeManager.setupResultCard(resultCard, this);
        ThemeManager.applyPrimaryButton(queryButton);
        copyResultButton.setTextColor(ThemeManager.getAccessibleThemeColor(this));
        copyResultButton.setIconTint(
                android.content.res.ColorStateList.valueOf(
                        ThemeManager.getAccessibleThemeColor(this)));
    }

    private void startLookup() {
        String domain = normalizeDomain(textOf(domainEditText));
        String dnsInput = textOf(dnsEditText);

        domainLayout.setError(null);
        dnsLayout.setError(null);
        if (TextUtils.isEmpty(domain)) {
            domainLayout.setError("请输入网站域名");
            return;
        }
        if (domain.contains(" ") || !domain.contains(".")) {
            domainLayout.setError("域名格式不正确，例如 baidu.com");
            return;
        }
        if (!TextUtils.isEmpty(dnsInput) && !isLikelyDnsServer(dnsInput)) {
            dnsLayout.setError("DNS 服务器格式不正确，例如 223.5.5.5");
            return;
        }

        queryButton.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        resultCard.setVisibility(View.GONE);

        final String finalDomain = domain;
        final String finalDns = dnsInput;
        executor.execute(() -> {
            String output;
            try {
                output = doLookup(finalDomain, finalDns);
            } catch (Exception e) {
                output = "解析失败：" + e.getMessage();
            }
            final String text = output;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                queryButton.setEnabled(true);
                progressBar.setVisibility(View.GONE);
                resultCard.setVisibility(View.VISIBLE);
                resultText.setText(text);
            });
        });
    }

    private String doLookup(String domain, String dnsInput) {
        String server;
        boolean custom = !TextUtils.isEmpty(dnsInput);
        if (custom) {
            try {
                server = InetAddress.getByName(dnsInput).getHostAddress();
            } catch (Exception e) {
                return "DNS 服务器无法解析：" + dnsInput;
            }
        } else {
            List<String> systemDns = getSystemDnsServers();
            server = systemDns.isEmpty() ? null : systemDns.get(0);
        }

        StringBuilder out = new StringBuilder();
        out.append("域名：").append(domain).append('\n');
        if (server == null) {
            out.append("DNS：系统默认（未读取到 DNS 地址，改用系统解析）\n");
            return lookupWithSystem(domain, out);
        }
        out.append("DNS：").append(server)
                .append(custom ? "（指定）" : "（系统默认）").append('\n');

        long start = System.currentTimeMillis();
        int[] types = {
                SimpleDnsClient.TYPE_A,
                SimpleDnsClient.TYPE_AAAA,
                SimpleDnsClient.TYPE_CNAME,
                SimpleDnsClient.TYPE_MX,
                SimpleDnsClient.TYPE_NS,
                SimpleDnsClient.TYPE_TXT
        };
        Set<String> seen = new LinkedHashSet<>();
        java.util.Map<Integer, List<SimpleDnsClient.Record>> grouped =
                new java.util.LinkedHashMap<>();
        int rcode = 0;
        for (int type : types) {
            SimpleDnsClient.Result result;
            try {
                result = SimpleDnsClient.query(server, domain, type, TIMEOUT_MS);
            } catch (Exception e) {
                out.append("查询失败：").append(e.getMessage()).append('\n');
                break;
            }
            rcode = result.rcode;
            if (rcode == 3) {
                break;
            }
            for (SimpleDnsClient.Record record : result.records) {
                String key = record.type + "|" + record.name + "|" + record.value;
                if (!seen.add(key)) continue;
                List<SimpleDnsClient.Record> group = grouped.get(record.type);
                if (group == null) {
                    group = new ArrayList<>();
                    grouped.put(record.type, group);
                }
                group.add(record);
            }
        }
        for (java.util.Map.Entry<Integer, List<SimpleDnsClient.Record>> entry
                : grouped.entrySet()) {
            out.append('\n').append(SimpleDnsClient.typeName(entry.getKey())).append('\n');
            for (SimpleDnsClient.Record record : entry.getValue()) {
                out.append("  ").append(record.name)
                        .append("  TTL ").append(record.ttl)
                        .append("  ").append(SimpleDnsClient.typeName(record.type))
                        .append("  ").append(record.value).append('\n');
            }
        }
        long cost = System.currentTimeMillis() - start;
        out.append("\n状态：").append(SimpleDnsClient.rcodeName(rcode))
                .append(" · 耗时 ").append(cost).append(" ms");
        if (grouped.isEmpty()) {
            out.append("\n未查询到记录");
        }
        return out.toString();
    }

    private String lookupWithSystem(String domain, StringBuilder out) {
        long start = System.currentTimeMillis();
        try {
            InetAddress[] addresses = InetAddress.getAllByName(domain);
            if (addresses == null || addresses.length == 0) {
                out.append("未查询到记录");
            } else {
                out.append('\n');
                for (InetAddress address : addresses) {
                    String ip = address.getHostAddress();
                    String type = ip != null && ip.contains(":") ? "AAAA" : "A";
                    out.append(type).append('\n');
                    out.append("  ").append(domain).append("  ").append(type)
                            .append("  ").append(ip).append('\n');
                }
            }
        } catch (Exception e) {
            out.append("解析失败：").append(e.getMessage());
        }
        out.append("\n耗时 ").append(System.currentTimeMillis() - start).append(" ms");
        return out.toString();
    }

    private List<String> getSystemDnsServers() {
        List<String> result = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return result;
            Network network = cm.getActiveNetwork();
            if (network == null) return result;
            LinkProperties properties = cm.getLinkProperties(network);
            if (properties == null) return result;
            for (InetAddress address : properties.getDnsServers()) {
                if (address == null) continue;
                String ip = address.getHostAddress();
                if (!TextUtils.isEmpty(ip)) result.add(ip);
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static String textOf(TextInputEditText editText) {
        if (editText == null || editText.getText() == null) return "";
        return editText.getText().toString().trim();
    }

    /** 接受 baidu.com、https://baidu.com/path 等输入，统一提取 host */
    private static String normalizeDomain(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String value = raw.trim();
        try {
            Uri uri = Uri.parse(value.contains("://") ? value : "http://" + value);
            String host = uri.getHost();
            if (!TextUtils.isEmpty(host)) return host;
        } catch (Exception ignored) {
        }
        return value.replaceAll("^https?://", "").replaceAll("/.*$", "").trim();
    }

    private static boolean isLikelyDnsServer(String value) {
        String text = value.trim();
        if (text.isEmpty()) return false;
        // 允许 IPv4 / IPv6 / 主机名；只做轻量校验，最终由 InetAddress 解析
        if (text.contains(" ")) return false;
        return text.matches("^[0-9a-fA-F:.%]+$") || text.matches("^[A-Za-z0-9.-]+$");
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
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
