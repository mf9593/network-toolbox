package com.networktool.app.adapter;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.networktool.app.R;
import com.networktool.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 超级管理员账号密码列表适配器：每张卡片一个运营商/品牌，卡片内「账号 / 密码」键值行，
 * 每行右侧复制按钮复制对应值。
 */
public class SuperAdminAdapter extends RecyclerView.Adapter<SuperAdminAdapter.ViewHolder> {

    /** 一组账号 + 可能多个常见密码 */
    public static class Credential {
        public final String account;
        public final List<String> passwords;

        public Credential(String account, String... passwords) {
            this.account = account;
            this.passwords = Arrays.asList(passwords);
        }
    }

    /** 一个运营商 / 品牌条目 */
    public static class Entry {
        public final String title;
        public final String tag;
        public final List<Credential> credentials;

        public Entry(String title, String tag, Credential... credentials) {
            this.title = title;
            this.tag = tag;
            this.credentials = Arrays.asList(credentials);
        }
    }

    private final List<Entry> entries;

    public SuperAdminAdapter(List<Entry> entries) {
        this.entries = entries != null ? entries : new ArrayList<>();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_super_admin_entry, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Entry entry = entries.get(position);
        Context context = holder.itemView.getContext();
        ThemeManager.setupResultCard(holder.cardView, context);

        int onSurface = ThemeManager.getOnSurfaceColor(context);
        int onSurfaceVariant = ThemeManager.getOnSurfaceVariantColor(context);
        int accent = ThemeManager.getAccessibleThemeColor(context);

        holder.entryTitle.setText(entry.title);
        holder.entryTitle.setTextColor(onSurface);
        holder.entryTag.setText(entry.tag);
        holder.entryTag.setTextColor(onSurfaceVariant);

        holder.rowsContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(context);
        int rowsAdded = 0;
        for (Credential credential : entry.credentials) {
            // 账号行：灰色标签、无图标；密码行：主题色标签 + 小锁图标，一眼区分
            rowsAdded = addRow(inflater, holder.rowsContainer, "账号", credential.account,
                    rowsAdded == 0 ? 0 : dp(context, 10), onSurfaceVariant, onSurface, accent, 0);
            for (String password : credential.passwords) {
                rowsAdded = addRow(inflater, holder.rowsContainer, "密码", password,
                        dp(context, 6), accent, onSurface, accent, R.drawable.ic_lock);
            }
        }
    }

    /**
     * 插入一行「label + value + 复制按钮」，返回当前行数（用于控制行间距）。
     *
     * @param labelIconRes 标签前的小图标（如 ic_lock）；传 0 表示不显示图标
     * @param labelColor   标签文字颜色；密码行用主题色，与账号行的灰色区分
     */
    private int addRow(LayoutInflater inflater, LinearLayout container, String label, String value,
                       int topMarginPx, int labelColor, int valueColor, int iconColor,
                       int labelIconRes) {
        View row = inflater.inflate(R.layout.item_super_admin_row, container, false);
        ViewGroup.LayoutParams lp = row.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).topMargin = topMarginPx;
            row.setLayoutParams(lp);
        }

        TextView labelView = row.findViewById(R.id.rowLabel);
        android.widget.ImageView labelIcon = row.findViewById(R.id.rowLabelIcon);
        TextView valueView = row.findViewById(R.id.rowValue);
        ImageButton copyBtn = row.findViewById(R.id.rowCopy);

        labelView.setText(label);
        labelView.setTextColor(labelColor);
        if (labelIcon != null) {
            if (labelIconRes != 0) {
                labelIcon.setVisibility(View.VISIBLE);
                labelIcon.setImageResource(labelIconRes);
                labelIcon.setImageTintList(android.content.res.ColorStateList.valueOf(labelColor));
            } else {
                labelIcon.setVisibility(View.GONE);
            }
        }
        valueView.setText(value);
        valueView.setTextColor(valueColor);
        copyBtn.setImageTintList(android.content.res.ColorStateList.valueOf(iconColor));
        copyBtn.setContentDescription("复制" + label + value);
        copyBtn.setOnClickListener(v -> {
            try {
                ClipboardManager clipboard = (ClipboardManager) v.getContext()
                        .getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
                    Toast.makeText(v.getContext(), "已复制" + label + "：" + value,
                            Toast.LENGTH_SHORT).show();
                }
            } catch (Exception ignored) {
            }
        });
        container.addView(row);
        return container.getChildCount();
    }

    private int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @Override
    public int getItemCount() {
        return entries.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView cardView;
        final TextView entryTitle;
        final TextView entryTag;
        final LinearLayout rowsContainer;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            cardView = (MaterialCardView) itemView;
            entryTitle = itemView.findViewById(R.id.entryTitle);
            entryTag = itemView.findViewById(R.id.entryTag);
            rowsContainer = itemView.findViewById(R.id.rowsContainer);
        }
    }
}
