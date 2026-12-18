package com.proxipay.app;

import android.app.Activity;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Shared dialogs for the daily limit and the block/unblock card switch. */
public class CardControls {

    public static void showLimits(Activity a, Runnable onChange) {
        final String[] labels = {"\u20B9100 per day", "\u20B9500 per day", "\u20B91,000 per day", "\u20B92,000 per day"};
        final long[] values = {100, 500, 1000, 2000};
        long current = Store.getDailyLimit(a);
        int checked = 1;
        for (int i = 0; i < values.length; i++) if (values[i] == current) checked = i;
        new MaterialAlertDialogBuilder(a)
                .setTitle("Daily spending limit")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    long limit = values[which];
                    Store.setDailyLimit(a, limit);
                    Toast.makeText(a, "Limit set: " + labels[which], Toast.LENGTH_SHORT).show();
                    d.dismiss();
                    if (onChange != null) onChange.run();
                    Sync.pushControls(a, null, (double) limit, (online, error) -> {
                        if (online) {
                            if (onChange != null) onChange.run();
                        } else {
                            Toast.makeText(a, "Saved locally. Backend: " + error, Toast.LENGTH_LONG).show();
                        }
                    });
                })
                .setNegativeButton("Close", null)
                .show();
    }

    public static void toggleBlock(Activity a, Runnable onChange) {
        final boolean blocked = Store.isBlocked(a);
        new MaterialAlertDialogBuilder(a)
                .setTitle(blocked ? "Unblock card?" : "Block card?")
                .setMessage(blocked ? "Payments will work again."
                        : "Payments will be rejected until you unblock it.")
                .setPositiveButton(blocked ? "Unblock" : "Block", (d, w) ->
                        setBlocked(a, !blocked, onChange))
                .setNegativeButton("Cancel", null)
                .show();
    }

    public static void setBlocked(Activity a, boolean blocked, Runnable onChange) {
        Store.setBlocked(a, blocked);
        if (onChange != null) onChange.run();
        Sync.pushControls(a, blocked, null, (online, error) -> {
            if (online) {
                if (onChange != null) onChange.run();
            } else {
                Toast.makeText(a, "Saved locally. Backend: " + error, Toast.LENGTH_LONG).show();
            }
        });
    }
}
