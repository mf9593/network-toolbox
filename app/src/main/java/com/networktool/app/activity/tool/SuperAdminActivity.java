package com.networktool.app.activity.tool;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.networktool.app.R;
import com.networktool.app.adapter.SuperAdminAdapter;
import com.networktool.app.adapter.SuperAdminAdapter.Credential;
import com.networktool.app.adapter.SuperAdminAdapter.Entry;
import com.networktool.app.util.AppErrorLogger;
import com.networktool.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 超级管理员：常见宽带光猫超级管理员账号密码列表。
 *
 * <p>三大运营商 + 常见品牌，每条账号/密码右侧可一键复制。</p>
 */
public class SuperAdminActivity extends AppCompatActivity {

    private static final String TAG = "SuperAdminActivity";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            setContentView(R.layout.activity_super_admin);
            setupStatusBar();
            initViews();
        } catch (Throwable t) {
            AppErrorLogger.catchThrowable(TAG, "打开超级管理员页面失败", t);
            finish();
        }
    }

    private void setupStatusBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(ThemeManager.getPageBackgroundColor(this));
        }
    }

    private void initViews() {
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setBackgroundColor(Color.TRANSPARENT);
        toolbar.setTitleTextColor(ThemeManager.getOnSurfaceColor(this));
        toolbar.setNavigationIconTint(ThemeManager.getOnSurfaceColor(this));

        TextView hint = findViewById(R.id.hintText);
        if (hint != null) hint.setTextColor(ThemeManager.getOnSurfaceVariantColor(this));

        RecyclerView recyclerView = findViewById(R.id.recyclerView);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(new SuperAdminAdapter(buildEntries()));
    }

    private List<Entry> buildEntries() {
        List<Entry> list = new ArrayList<>();
        // 三大运营商
        list.add(new Entry("中国电信", "运营商",
                new Credential("telecomadmin", "nE7jA%5m", "nE7jA%m", "admintelecom")));
        list.add(new Entry("中国移动", "运营商",
                new Credential("CMCCAdmin", "aDm8H%MdA", "aDmH%MdA"),
                new Credential("telecomadmin", "nE7jA%5m"),
                new Credential("admin", "Cmcc10086#")));
        list.add(new Entry("中国联通", "运营商",
                new Credential("CUAdmin", "CUAdmin")));
        // 常见品牌
        list.add(new Entry("华为光猫", "品牌",
                new Credential("telecomadmin", "admintelecom", "nE7jA%5m"),
                new Credential("root", "admin")));
        list.add(new Entry("友华光猫", "品牌",
                new Credential("CUAdmin", "cuadminc07c90", "cuadmin34e71c")));
        list.add(new Entry("贝尔光猫", "品牌",
                new Credential("CUAdmin", "cuadmin9c32a9")));
        list.add(new Entry("中兴光猫", "品牌",
                new Credential("CUAdmin", "cuadmin309935")));
        list.add(new Entry("创维光猫", "品牌",
                new Credential("CUAdmin", "cuadmin2c1875", "cuadmin309935")));
        list.add(new Entry("烽火光猫", "品牌",
                new Credential("CUAdmin", "cuadmin741e93")));
        // 补充（电信系常见）
        list.add(new Entry("天邑光猫", "补充",
                new Credential("telecomadmin", "nE7jA%5m")));
        list.add(new Entry("华勤光猫", "补充",
                new Credential("telecomadmin", "nE7jA%5m")));
        return list;
    }
}
