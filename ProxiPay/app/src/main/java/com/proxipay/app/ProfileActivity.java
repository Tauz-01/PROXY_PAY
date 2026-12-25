package com.proxipay.app;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

public class ProfileActivity extends AppCompatActivity {

    private TextView tvLimitValue, tvBackendUrl;
    private MaterialSwitch swBlock;
    private boolean bindingSwitch = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        ((TextView) findViewById(R.id.tvName)).setText(Store.getName(this));
        ((TextView) findViewById(R.id.tvPhone)).setText("+91 " + Store.getPhone(this));
        ((TextView) findViewById(R.id.tvAge)).setText(String.valueOf(Store.getAge(this)));
        tvLimitValue = findViewById(R.id.tvLimitValue);
        tvBackendUrl = findViewById(R.id.tvBackendUrl);
        swBlock = findViewById(R.id.swBlock);

        findViewById(R.id.rowLimit).setOnClickListener(v -> CardControls.showLimits(this, this::refresh));
        swBlock.setOnCheckedChangeListener((b, checked) -> {
            if (bindingSwitch) return;
            CardControls.setBlocked(this, checked, this::refresh);
        });
        findViewById(R.id.rowBackend).setOnClickListener(v -> editBackendUrl());
        findViewById(R.id.rowCards).setOnClickListener(v ->
                startActivity(new Intent(this, CardsActivity.class)));

        findViewById(R.id.btnLogout).setOnClickListener(v ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Log out?")
                        .setMessage("This clears the demo data on this phone.")
                        .setPositiveButton("Log out", (d, w) -> {
                            Store.logout(this);
                            Intent i = new Intent(this, SplashActivity.class);
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            startActivity(i);
                        })
                        .setNegativeButton("Cancel", null)
                        .show());
        refresh();
    }

    private void editBackendUrl() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setText(Store.getBackendUrl(this));
        input.setSelection(input.getText().length());

        FrameLayout wrap = new FrameLayout(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Backend server URL")
                .setMessage("Emulator: " + Store.DEFAULT_BACKEND_URL + "\nPhone: http://<PC-LAN-IP>:8080/")
                .setView(wrap)
                .setPositiveButton("Save", (d, w) -> {
                    boolean switched = Store.setBackendUrl(this, input.getText().toString());
                    if (switched) {
                        // New backend: the old JWT and cache were wiped, so sign in again.
                        Toast.makeText(this, "Switched to " + Store.getBackendUrl(this)
                                + ". Please sign in again.", Toast.LENGTH_LONG).show();
                        Intent i = new Intent(this, SignUpActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                        startActivity(i);
                        finish();
                        return;
                    }
                    Toast.makeText(this, "Backend: " + Store.getBackendUrl(this), Toast.LENGTH_LONG).show();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void refresh() {
        tvLimitValue.setText(Store.rupees(Store.getDailyLimit(this)) + " per day");
        tvBackendUrl.setText(Store.getBackendUrl(this));
        bindingSwitch = true;
        swBlock.setChecked(Store.isBlocked(this));
        bindingSwitch = false;
    }
}
