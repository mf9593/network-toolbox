package com.networktool.app.util;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.networktool.app.R;
import com.networktool.app.adapter.ScanOptionAdapter;

import java.util.List;

/**
 * 通用「底部选项列表」弹窗：标题 + 说明 + 一行一个选项（当前项高亮 + 勾）。
 *
 * <p>用来替换各种居中的 AlertDialog 单选 / 列表弹窗，交互统一：
 * 点某行立即回调并关闭弹窗。选项行复用 {@link ScanOptionAdapter}（item_scan_option），
 * 背景与颜色跟随当前主题（{@link ThemedBottomSheetDialog}）。</p>
 */
public final class OptionSheets {

    private OptionSheets() {
    }

    /**
     * @param subtitle    说明文字；null 或空串则不显示说明行
     * @param selectedKey 当前选中项的 key；没有选中项传 null
     */
    public static void show(Context context, String title, String subtitle,
                            List<ScanOptionAdapter.Option> options, String selectedKey,
                            ScanOptionAdapter.OnOptionPicked listener) {
        if (context == null || options == null || options.isEmpty()) return;

        BottomSheetDialog dialog = new ThemedBottomSheetDialog(context);
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_scan_filter, null);
        dialog.setContentView(view);

        TextView titleView = view.findViewById(R.id.filterSheetTitle);
        TextView subtitleView = view.findViewById(R.id.filterSheetSubtitle);
        if (titleView != null) titleView.setText(title == null ? "" : title);
        if (subtitleView != null) {
            if (subtitle == null || subtitle.isEmpty()) {
                subtitleView.setVisibility(View.GONE);
            } else {
                subtitleView.setText(subtitle);
                subtitleView.setVisibility(View.VISIBLE);
            }
        }

        RecyclerView list = view.findViewById(R.id.filterOptionList);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(new ScanOptionAdapter(options, selectedKey, option -> {
            dialog.dismiss();
            if (listener != null) listener.onOptionPicked(option);
        }));

        BottomSheetHelper.capHeight(dialog, 0.7f);
        dialog.show();
    }
}
