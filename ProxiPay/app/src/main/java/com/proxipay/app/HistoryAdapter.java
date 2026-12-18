package com.proxipay.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.VH> {

    private final List<Store.Txn> items;

    public HistoryAdapter(List<Store.Txn> items) {
        this.items = items;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_history, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Store.Txn t = items.get(position);
        boolean add = "ADD".equals(t.type);
        int color = add ? 0xFF3DDC97 : 0xFFFF6B6B;
        h.icon.setText(add ? "\u2193" : "\u2191");
        h.icon.setTextColor(color);
        h.title.setText(t.title);
        h.sub.setText(t.sub);
        h.sub.setVisibility(t.sub == null || t.sub.isEmpty() ? View.GONE : View.VISIBLE);
        h.time.setText(new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date(t.time)));
        h.amount.setText((add ? "+ " : "- ") + Store.rupees(t.amount));
        h.amount.setTextColor(color);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView icon, title, sub, time, amount;

        VH(@NonNull View v) {
            super(v);
            icon = v.findViewById(R.id.tvIcon);
            title = v.findViewById(R.id.tvTitle);
            sub = v.findViewById(R.id.tvSub);
            time = v.findViewById(R.id.tvTime);
            amount = v.findViewById(R.id.tvAmount);
        }
    }
}
