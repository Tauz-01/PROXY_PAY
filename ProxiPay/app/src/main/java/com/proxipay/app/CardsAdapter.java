package com.proxipay.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Renders the customer's registered NFC cards with enable/rename/delete actions. */
public class CardsAdapter extends RecyclerView.Adapter<CardsAdapter.VH> {

    public interface Listener {
        void onToggle(ApiModels.RegisteredCard card, boolean makeActive);

        void onRename(ApiModels.RegisteredCard card);

        void onDelete(ApiModels.RegisteredCard card);
    }

    private final List<ApiModels.RegisteredCard> items = new ArrayList<>();
    private final Listener listener;
    private boolean actionsEnabled = true;
    private double walletBalance = 0.0;

    public CardsAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setCards(List<ApiModels.RegisteredCard> cards) {
        items.clear();
        if (cards != null) items.addAll(cards);
        notifyDataSetChanged();
    }

    /** Wallet amount shared by all linked cards, displayed on each card row. */
    public void setBalance(double balance) {
        if (walletBalance == balance) return;
        walletBalance = balance;
        notifyItemRangeChanged(0, items.size());
    }

    /** Disables/enables every row action while a card request is in flight. */
    public void setActionsEnabled(boolean enabled) {
        if (actionsEnabled == enabled) return;
        actionsEnabled = enabled;
        notifyItemRangeChanged(0, items.size());
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_registered_card, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        ApiModels.RegisteredCard card = items.get(position);
        boolean active = Boolean.TRUE.equals(card.active);

        String label = card.label == null ? "" : card.label.trim();
        h.tvLabel.setText(label.isEmpty() ? "NFC Card" : label);

        String uid = card.uid == null || card.uid.isEmpty() ? "\u2014" : card.uid;
        h.tvUid.setText("UID " + uid);
        h.tvAmount.setText("Amount: " + Store.rupeesWithPaise(walletBalance));

        if (active) {
            h.tvStatus.setText("Active");
            h.tvStatus.setTextColor(0xFF3DDC97);
            h.tvStatus.setBackgroundResource(R.drawable.bg_chip_active);
        } else {
            h.tvStatus.setText("Disabled");
            h.tvStatus.setTextColor(0xFFFF6B6B);
            h.tvStatus.setBackgroundResource(R.drawable.bg_chip_disabled);
        }

        String added = formatIso(card.createdAt, "dd MMM yyyy");
        String lastUsed = formatIso(card.lastUsedAt, "dd MMM yyyy, hh:mm a");
        StringBuilder meta = new StringBuilder();
        if (added != null) meta.append("Added ").append(added);
        if (lastUsed != null) {
            if (meta.length() > 0) meta.append(" \u00B7 ");
            meta.append("Last used ").append(lastUsed);
        }
        h.tvMeta.setText(meta.length() == 0 ? "Registered card" : meta.toString());

        // Clear the listener before setting state, otherwise setChecked would
        // fire onToggle during rebinding.
        h.switchActive.setOnCheckedChangeListener(null);
        h.switchActive.setChecked(active);
        h.switchActive.setEnabled(actionsEnabled);
        h.btnRename.setEnabled(actionsEnabled);
        h.btnDelete.setEnabled(actionsEnabled);

        h.switchActive.setOnCheckedChangeListener((button, checked) -> {
            if (!actionsEnabled) {
                button.setChecked(active);
                return;
            }
            listener.onToggle(card, checked);
        });
        h.btnRename.setOnClickListener(v -> {
            if (!actionsEnabled) return;
            listener.onRename(card);
        });
        h.btnDelete.setOnClickListener(v -> {
            if (!actionsEnabled) return;
            listener.onDelete(card);
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static String formatIso(String iso, String pattern) {
        if (iso == null || iso.trim().isEmpty()) return null;
        try {
            Instant instant = Instant.parse(iso.trim());
            return DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
                    .withZone(ZoneId.systemDefault())
                    .format(instant);
        } catch (Exception e) {
            return null;
        }
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView tvLabel, tvUid, tvAmount, tvStatus, tvMeta;
        MaterialSwitch switchActive;
        MaterialButton btnRename, btnDelete;

        VH(@NonNull View v) {
            super(v);
            tvLabel = v.findViewById(R.id.tvLabel);
            tvUid = v.findViewById(R.id.tvUid);
            tvAmount = v.findViewById(R.id.tvAmount);
            tvStatus = v.findViewById(R.id.tvStatus);
            tvMeta = v.findViewById(R.id.tvMeta);
            switchActive = v.findViewById(R.id.switchActive);
            btnRename = v.findViewById(R.id.btnRename);
            btnDelete = v.findViewById(R.id.btnDelete);
        }
    }
}
