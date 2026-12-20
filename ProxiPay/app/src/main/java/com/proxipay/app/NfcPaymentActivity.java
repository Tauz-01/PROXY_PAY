package com.proxipay.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;

import java.util.UUID;

import retrofit2.Response;

/**
 * Confirmation page shown after a Gooption NFC card/tag is tapped.
 *
 * <p>The scanning screen reads merchant, amount and card id from the tag and
 * starts this activity. The customer reviews the details and confirms with a
 * fingerprint; the wallet is then debited through
 * {@code POST /api/payments/gooption}. A stable {@code clientRequestId} makes a
 * retry idempotent: the backend returns the original transaction instead of
 * charging twice.</p>
 */
public class NfcPaymentActivity extends AppCompatActivity {

    public static final String EXTRA_MERCHANT = "extra_merchant";
    public static final String EXTRA_AMOUNT = "extra_amount";
    public static final String EXTRA_TAG_ID = "extra_tag_id";
    public static final String EXTRA_CARD_UID = "extra_card_uid";
    /** Captured by the caller so the security state cannot change mid-flow. */
    public static final String EXTRA_REQUIRE_AUTH = "extra_require_auth";

    private static final double MIN_AMOUNT = 1.00;
    private static final double MAX_AMOUNT = 10000.00;

    private String merchant;
    private double amount;
    private String tagId;
    private String cardUid;
    private String clientRequestId;
    private boolean paying;
    private boolean promptActive;
    private boolean requireAuth;
    private boolean autoTriggered;
    /** Authoritative backend balance, fetched when the page opens. */
    private Double serverBalance;

    private MaterialButton btnPay;
    private TextView tvStatus;
    private TextView tvWallet;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_nfc_payment);

        merchant = getIntent().getStringExtra(EXTRA_MERCHANT);
        amount = getIntent().getDoubleExtra(EXTRA_AMOUNT, 0.0);
        tagId = getIntent().getStringExtra(EXTRA_TAG_ID);
        cardUid = getIntent().getStringExtra(EXTRA_CARD_UID);
        requireAuth = getIntent().hasExtra(EXTRA_REQUIRE_AUTH)
                ? getIntent().getBooleanExtra(EXTRA_REQUIRE_AUTH, true)
                : Store.isSecurityEnabled(this);

        if (merchant == null || merchant.trim().isEmpty()
                || amount < MIN_AMOUNT || amount > MAX_AMOUNT) {
            Toast.makeText(this, "This card has no valid payment details.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        // One idempotency key per payment page: retries after a network error
        // cannot charge the wallet twice.
        clientRequestId = "GOOP-" + UUID.randomUUID().toString().replace("-", "");

        btnPay = findViewById(R.id.btnPay);
        tvStatus = findViewById(R.id.tvStatus);
        tvWallet = findViewById(R.id.tvWallet);

        ((TextView) findViewById(R.id.tvMerchant)).setText(merchant);
        ((TextView) findViewById(R.id.tvAmount)).setText(Store.rupeesWithPaise(amount));
        ((TextView) findViewById(R.id.tvTagId)).setText(tagLabel());

        btnPay.setText(requireAuth ? "Pay with fingerprint" : "Pay now");
        tvStatus.setText(requireAuth
                ? "Fingerprint required \u2014 accept the payment to continue"
                : "Security is off \u2014 payment is charged immediately");

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnPay.setOnClickListener(v -> acceptPayment());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tvWallet != null) {
            tvWallet.setText("Wallet balance: " + Store.rupeesWithStoredPaise(this));
        }
        fetchWallet();

        // Trigger once, after the page is actually resumed: the biometric
        // dialog must not be started from onCreate.
        if (!autoTriggered) {
            autoTriggered = true;
            btnPay.postDelayed(this::acceptPayment, 250L);
        }
    }

    /**
     * Refreshes the balance from the backend instead of trusting the cache.
     * The cache stores whole rupees, so a rounded-up value could look like
     * enough money right before the server rejects the payment.
     */
    private void fetchWallet() {
        final Context app = getApplicationContext();
        Sync.io(() -> {
            try {
                Response<ApiModels.Wallet> response = Api.service(app).wallet().execute();
                if (!response.isSuccessful() || response.body() == null) return;
                final ApiModels.Wallet wallet = response.body();
                Api.onMain(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    serverBalance = wallet.balance;
                    if (tvWallet != null) {
                        tvWallet.setText("Wallet balance: "
                                + Store.rupeesWithPaise(wallet.balance));
                    }
                    Store.setWallet(NfcPaymentActivity.this, Math.round(wallet.balance),
                            wallet.blocked, Math.round(wallet.dailyLimit));
                });
            } catch (Exception ignored) {
                // Offline: keep the cached balance; the server still decides.
            }
        });
    }

    private String tagLabel() {
        if (tagId != null && !tagId.trim().isEmpty()) {
            return "Card / Tag: " + tagId + (cardUid == null || cardUid.isEmpty()
                    ? "" : "  (UID " + cardUid + ")");
        }
        return "Card / Tag: " + (cardUid == null || cardUid.isEmpty() ? "unknown" : cardUid);
    }

    /**
     * Asks the customer to accept the charge. With Security on this is a
     * fingerprint prompt; with Security off the payment is sent immediately.
     */
    private void acceptPayment() {
        if (paying || promptActive || isFinishing() || isDestroyed()) return;

        // Catch the common case before sending: the cached balance may be
        // rounded up, and the backend wallet is the real source of truth.
        if (serverBalance != null && amount > serverBalance + 1e-6) {
            tvStatus.setText("Insufficient balance \u2014 wallet has "
                    + Store.rupeesWithPaise(serverBalance));
            tvStatus.setTextColor(getColor(R.color.red));
            return;
        }

        // Security off (set in My Cards): no prompt, charge right away.
        // The backend still enforces session, block, limits and balance.
        if (!requireAuth) {
            executePay();
            return;
        }

        BiometricManager bm = BiometricManager.from(this);
        boolean canFingerprint = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK)
                == BiometricManager.BIOMETRIC_SUCCESS;
        boolean canCredential = bm.canAuthenticate(
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                == BiometricManager.BIOMETRIC_SUCCESS;
        if (!canFingerprint && !canCredential) {
            Toast.makeText(this, "Set up a fingerprint or screen lock to pay.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        promptActive = true;
        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(
                            @NonNull BiometricPrompt.AuthenticationResult result) {
                        promptActive = false;
                        executePay();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        promptActive = false;
                        if (isFinishing() || isDestroyed()) return;
                        btnPay.setEnabled(true);
                        btnPay.setText("Try fingerprint again");
                        tvStatus.setText("Payment cancelled \u2014 accept to pay "
                                + Store.rupeesWithPaise(amount));
                        tvStatus.setTextColor(getColor(R.color.text_secondary));
                    }
                });

        BiometricPrompt.PromptInfo.Builder info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Accept Card Payment")
                .setSubtitle("Touch the fingerprint sensor to accept the payment");
        if (canFingerprint) {
            info.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    .setNegativeButtonText("Cancel");
        } else {
            // No fingerprint enrolled: fall back to the device PIN/pattern.
            info.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        }
        prompt.authenticate(info.build());
    }

    private void executePay() {
        if (paying || isFinishing() || isDestroyed()) return;
        paying = true;
        btnPay.setEnabled(false);
        btnPay.setText("Processing payment...");
        tvStatus.setText("Paying " + Store.rupeesWithPaise(amount) + " to " + merchant + "...");
        tvStatus.setTextColor(getColor(R.color.purple_light));

        final Context app = getApplicationContext();
        Sync.io(() -> {
            try {
                ApiModels.GooptionPayRequest request = new ApiModels.GooptionPayRequest();
                request.merchant = merchant;
                request.amount = amount;
                request.tagId = tagId == null || tagId.trim().isEmpty() ? null : tagId;
                request.clientRequestId = clientRequestId;

                final Response<ApiModels.GooptionPayResponse> response =
                        Api.service(app).payWithGooption(request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    final ApiModels.GooptionPayResponse body = response.body();
                    Api.onMain(() -> onPaySuccess(body));
                } else {
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> onPayFailed(message));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> onPayFailed(message));
            }
        });
    }

    private void onPaySuccess(ApiModels.GooptionPayResponse body) {
        paying = false;
        double paidAmount = body.amount > 0 ? body.amount : amount;
        String paidTo = body.merchant == null || body.merchant.isEmpty()
                ? merchant
                : body.merchant;

        Store.setWallet(this, Math.round(body.balance), Store.isBlocked(this),
                Store.getDailyLimit(this));
        Store.setSpentToday(this, Store.spentToday(this) + Math.round(paidAmount));
        Sync.refresh(this, null);

        if (isFinishing() || isDestroyed()) return;
        Intent success = new Intent(this, SuccessActivity.class);
        success.putExtra("mode", "PAY");
        success.putExtra("amount", Math.round(paidAmount));
        success.putExtra("detail", paidTo);
        startActivity(success);
        finish();
    }

    private void onPayFailed(String message) {
        paying = false;
        if (isFinishing() || isDestroyed()) return;
        btnPay.setEnabled(true);
        btnPay.setText("Try payment again");
        tvStatus.setText("Payment failed: " + message);
        tvStatus.setTextColor(getColor(R.color.red));
    }
}
