package com.proxipay.app;

import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import retrofit2.Response;

public class AddMoneyActivity extends AppCompatActivity {

    private static final int UPI_REQUEST_CODE = 1001;

    private static final String[] NAMES = {"Pay with UPI", "PhonePe", "Google Pay", "BHIM UPI", "Paytm"};
    private static final String[] PROVIDERS = {"UPI", "PHONEPE", "GOOGLE_PAY", "BHIM_UPI", "PAYTM"};
    private static final String[] PACKAGES = {null, "com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "in.org.npci.upiapp", "net.one97.paytm"};
    private static final String[] SUBS = {"All UPI apps", "", "", "", ""};
    private static final String[] LETTERS = {"U", "Pe", "G", "B", "Pt"};
    private static final int[] COLORS = {0xFF2E7D32, 0xFF5F259F, 0xFF1A73E8, 0xFFF57C00, 0xFF0086B3};
    private static final String[] CHIP_VALUES = {"50", "100", "150", "200"};

    private TextInputLayout tilAmount;
    private TextInputEditText etAmount;
    private final MaterialButton[] chips = new MaterialButton[4];

    private String pendingTxnId = null;
    private long pendingAmount = 0;
    private String pendingAppName = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_money);

        tilAmount = findViewById(R.id.tilAmount);
        etAmount = findViewById(R.id.etAmount);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        int[] chipIds = {R.id.chip50, R.id.chip100, R.id.chip150, R.id.chip200};
        for (int i = 0; i < chipIds.length; i++) {
            final String value = CHIP_VALUES[i];
            chips[i] = findViewById(chipIds[i]);
            chips[i].setOnClickListener(v -> {
                etAmount.setText(value);
                etAmount.setSelection(value.length());
                tilAmount.setError(null);
            });
        }
        etAmount.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                highlight(s.toString().trim());
            }
        });

        LinearLayout list = findViewById(R.id.llMethods);
        for (int i = 0; i < NAMES.length; i++) {
            final int index = i;
            View row = getLayoutInflater().inflate(R.layout.item_pay_option, list, false);
            TextView logo = row.findViewById(R.id.tvLogo);
            logo.setText(LETTERS[i]);
            ((GradientDrawable) logo.getBackground().mutate()).setColor(COLORS[i]);
            ((TextView) row.findViewById(R.id.tvName)).setText(NAMES[i]);
            TextView sub = row.findViewById(R.id.tvSub);
            if (SUBS[i].isEmpty()) {
                sub.setVisibility(View.GONE);
            } else {
                sub.setText(SUBS[i]);
            }
            row.setOnClickListener(v -> proceed(index));
            list.addView(row);
        }
    }

    private void highlight(String value) {
        for (int i = 0; i < chips.length; i++) {
            boolean selected = CHIP_VALUES[i].equals(value);
            chips[i].setBackgroundColor(selected ? 0xFF7C4DFF : 0x00000000);
        }
    }

    private void proceed(int index) {
        tilAmount.setError(null);
        String s = etAmount.getText() == null ? "" : etAmount.getText().toString().trim();
        long amount = 0;
        try {
            amount = Long.parseLong(s);
        } catch (NumberFormatException ignored) {
        }
        if (amount <= 0) {
            tilAmount.setError("Enter an amount or pick one below");
            return;
        }
        if (amount > 10000) {
            tilAmount.setError("Maximum \u20B910,000 per top-up");
            return;
        }

        final long fAmount = amount;
        final String provider = PROVIDERS[index];
        final String targetPackage = PACKAGES[index];
        final String appName = NAMES[index];

        // Step 1: Create PENDING transaction on backend
        Sync.io(() -> {
            try {
                ApiModels.TopUpCreateRequest req = new ApiModels.TopUpCreateRequest();
                req.amount = fAmount;
                req.provider = provider;

                Response<ApiModels.TopUpCreateResponse> resp = Api.service(this).topUpCreate(req).execute();
                if (resp.isSuccessful() && resp.body() != null) {
                    ApiModels.TopUpCreateResponse body = resp.body();
                    pendingTxnId = body.txnId;
                    pendingAmount = fAmount;
                    pendingAppName = appName;

                    Api.onMain(() -> launchUpiIntent(body.upiUrl, targetPackage, fAmount, appName, provider, index));
                } else {
                    String err = Sync.parseError(resp);
                    Api.onMain(() -> Toast.makeText(this, "Failed to initiate: " + err, Toast.LENGTH_LONG).show());
                }
            } catch (Exception e) {
                String err = Sync.friendly(e, this);
                Api.onMain(() -> Toast.makeText(this, "Error: " + err, Toast.LENGTH_LONG).show());
            }
        });
    }

    private void launchUpiIntent(String upiUrl, String packageName, long amount, String appName, String provider, int colorIndex) {
        Intent upiIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(upiUrl));
        if (packageName != null && !packageName.isEmpty()) {
            upiIntent.setPackage(packageName);
        }

        Intent chooser = Intent.createChooser(upiIntent, "Pay with " + appName);
        if (upiIntent.resolveActivity(getPackageManager()) != null) {
            startActivityForResult(chooser, UPI_REQUEST_CODE);
        } else {
            // Fallback to simulated PIN/Fingerprint screen if real app not installed
            Intent fake = new Intent(this, FakeUpiActivity.class);
            fake.putExtra("method", appName);
            fake.putExtra("provider", provider);
            fake.putExtra("amount", amount);
            fake.putExtra("color", COLORS[colorIndex]);
            fake.putExtra("txnId", pendingTxnId);
            startActivity(fake);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == UPI_REQUEST_CODE) {
            String status = "FAILED";
            if (data != null) {
                String responseStr = data.getStringExtra("response");
                if (responseStr != null && (responseStr.toLowerCase().contains("status=success") || responseStr.toLowerCase().contains("success"))) {
                    status = "SUCCESS";
                }
            }
            if (resultCode == RESULT_OK) {
                status = "SUCCESS";
            }

            confirmTopUpWithBackend(status);
        }
    }

    private void confirmTopUpWithBackend(String status) {
        if (pendingTxnId == null) return;
        final String txnId = pendingTxnId;
        final String finalStatus = status;

        Sync.io(() -> {
            try {
                ApiModels.TopUpConfirmRequest req = new ApiModels.TopUpConfirmRequest();
                req.txnId = txnId;
                req.status = finalStatus;

                Response<ApiModels.TopUpConfirmResponse> resp = Api.service(this).topUpConfirm(req).execute();
                if (resp.isSuccessful() && resp.body() != null) {
                    ApiModels.TopUpConfirmResponse body = resp.body();
                    Store.setWallet(this, Math.round(body.balance),
                            Store.isBlocked(this), Store.getDailyLimit(this));
                    Sync.refresh(this, null);

                    Api.onMain(() -> {
                        if ("SUCCESS".equalsIgnoreCase(body.status)) {
                            Intent done = new Intent(this, SuccessActivity.class);
                            done.putExtra("mode", "ADD");
                            done.putExtra("amount", pendingAmount);
                            done.putExtra("detail", pendingAppName);
                            startActivity(done);
                            finish();
                        } else {
                            Toast.makeText(this, "Top-up failed or cancelled", Toast.LENGTH_LONG).show();
                        }
                    });
                } else {
                    String err = Sync.parseError(resp);
                    Api.onMain(() -> Toast.makeText(this, "Confirmation error: " + err, Toast.LENGTH_LONG).show());
                }
            } catch (Exception e) {
                String err = Sync.friendly(e, this);
                Api.onMain(() -> Toast.makeText(this, "Error: " + err, Toast.LENGTH_LONG).show());
            }
        });
    }
}
