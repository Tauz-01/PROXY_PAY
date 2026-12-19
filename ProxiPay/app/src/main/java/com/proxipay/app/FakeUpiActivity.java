package com.proxipay.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;

import retrofit2.Response;

/**
 * A simulated payment app screen (demo only). It shows a fake "processing" step,
 * asks for fingerprint, and only then credits the wallet through the backend.
 */
public class FakeUpiActivity extends AppCompatActivity {

    private final Handler handler = new Handler(Looper.getMainLooper());

    private String appName;
    private String provider;
    private long amount;
    private boolean finished = false;
    private boolean processing = false;

    private TextView tvStatus, tvCheck;
    private ProgressBar progress;
    private MaterialButton btnRetry;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_fake_upi);

        String method = getIntent().getStringExtra("method");
        provider = getIntent().getStringExtra("provider");
        if (provider == null) provider = "UPI";
        amount = getIntent().getLongExtra("amount", 0L);
        int color = getIntent().getIntExtra("color", 0xFF5F259F);
        appName = method == null ? "UPI" : method.replace("Pay with ", "");

        findViewById(R.id.fakeRoot).setBackgroundColor(color);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);

        ((TextView) findViewById(R.id.tvAppName)).setText(appName);
        ((TextView) findViewById(R.id.tvAmount)).setText(Store.rupees(amount));
        tvStatus = findViewById(R.id.tvStatus);
        tvCheck = findViewById(R.id.tvCheck);
        progress = findViewById(R.id.progress);
        btnRetry = findViewById(R.id.btnRetry);

        findViewById(R.id.btnCancel).setOnClickListener(v -> finish());
        btnRetry.setOnClickListener(v -> {
            btnRetry.setVisibility(View.GONE);
            progress.setVisibility(View.VISIBLE);
            tvStatus.setText("Confirm with fingerprint");
            showPrompt();
        });

        handler.postDelayed(() -> {
            tvStatus.setText("Confirm with fingerprint");
            showPrompt();
        }, 1600);
    }

    private void showPrompt() {
        final int auth = BiometricManager.Authenticators.BIOMETRIC_WEAK
                | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        BiometricManager bm = BiometricManager.from(this);
        if (bm.canAuthenticate(auth) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "No fingerprint or screen lock set. Demo mode: skipping.", Toast.LENGTH_LONG).show();
            onPaid();
            return;
        }

        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        onPaid();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        onFailed("Payment cancelled");
                    }
                });

        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Confirm payment")
                .setSubtitle(Store.rupees(amount) + " to ProxiPay Wallet via " + appName)
                .setAllowedAuthenticators(auth)
                .build();
        prompt.authenticate(info);
    }

    private void onFailed(String message) {
        if (finished) return;
        processing = false;
        progress.setVisibility(View.GONE);
        tvStatus.setText(message);
        btnRetry.setVisibility(View.VISIBLE);
    }

    private void onPaid() {
        if (finished || processing) return;
        processing = true;
        progress.setVisibility(View.VISIBLE);
        btnRetry.setVisibility(View.GONE);
        tvStatus.setText("Adding money...");

        final String txnId = getIntent().getStringExtra("txnId");
        if (txnId == null || txnId.isEmpty()) {
            onFailed("Missing top-up reference");
            return;
        }
        Sync.io(() -> {
            try {
                // Confirm the PENDING top-up created by AddMoneyActivity.
                // Calling /api/wallet/add-money with the same txnId would be
                // treated as a duplicate and would NOT credit the wallet.
                ApiModels.TopUpConfirmRequest request = new ApiModels.TopUpConfirmRequest();
                request.txnId = txnId;
                request.status = "SUCCESS";
                Response<ApiModels.TopUpConfirmResponse> response =
                        Api.service(this).topUpConfirm(request).execute();

                if (response.isSuccessful() && response.body() != null) {
                    ApiModels.TopUpConfirmResponse body = response.body();
                    Store.setWallet(this, Math.round(body.balance),
                            Store.isBlocked(this), Store.getDailyLimit(this));
                    // Refresh history/controls so Home shows the new entry.
                    Sync.refresh(this, null);
                    Api.onMain(this::onTopUpSuccess);
                } else {
                    final String message = Sync.parseError(response);
                    Api.onMain(() -> onFailed(message));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, this);
                Api.onMain(() -> onFailed(message));
            }
        });
    }

    private void onTopUpSuccess() {
        if (finished || isFinishing() || isDestroyed()) return;
        finished = true;
        progress.setVisibility(View.GONE);
        btnRetry.setVisibility(View.GONE);
        tvStatus.setText("Payment successful");

        tvCheck.setVisibility(View.VISIBLE);
        tvCheck.setScaleX(0f);
        tvCheck.setScaleY(0f);
        tvCheck.animate().scaleX(1f).scaleY(1f).setDuration(500)
                .setInterpolator(new OvershootInterpolator(2f)).start();

        handler.postDelayed(() -> {
            Intent done = new Intent(this, SuccessActivity.class);
            done.putExtra("mode", "ADD");
            done.putExtra("amount", amount);
            done.putExtra("detail", appName);
            startActivity(done);
            finish();
        }, 1500);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
