package com.networktool.app.adapter;

import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.networktool.app.R;
import com.networktool.app.util.RouterDomainStore;
import com.networktool.app.util.ThemeManager;

import java.util.List;

/** 路由器域名列表：品牌 + 域名 + 编辑/删除。 */
public class RouterDomainAdapter extends RecyclerView.Adapter<RouterDomainAdapter.ViewHolder> {

    public interface Listener {
        void onEdit(int position);

        void onDelete(int position);
    }

    private final List<RouterDomainStore.Entry> items;
    private final Listener listener;

    public RouterDomainAdapter(List<RouterDomainStore.Entry> items, Listener listener) {
        this.items = items;
        this.listener = listener;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_router_domain, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        RouterDomainStore.Entry entry = items.get(position);
        holder.brand.setText(entry.brand);
        holder.link.setText(entry.link);

        android.content.Context context = holder.itemView.getContext();
        ThemeManager.setupResultCard(holder.card, context);
        holder.card.setStrokeColor(ThemeManager.getOutlineVariantColor(context));

        ThemeManager.applyTonalButton(holder.edit);
        holder.delete.setTextColor(ThemeManager.getOnSurfaceVariantColor(context));
        holder.delete.setStrokeColor(ColorStateList.valueOf(
                ThemeManager.getOutlineVariantColor(context)));
        holder.delete.setIconTint(ColorStateList.valueOf(
                ThemeManager.getOnSurfaceVariantColor(context)));

        holder.edit.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) {
                listener.onEdit(pos);
            }
        });
        holder.delete.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) {
                listener.onDelete(pos);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final TextView brand;
        final TextView link;
        final MaterialButton edit;
        final MaterialButton delete;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.routerDomainCard);
            brand = itemView.findViewById(R.id.routerDomainBrand);
            link = itemView.findViewById(R.id.routerDomainLink);
            edit = itemView.findViewById(R.id.routerDomainEdit);
            delete = itemView.findViewById(R.id.routerDomainDelete);
        }
    }
}
