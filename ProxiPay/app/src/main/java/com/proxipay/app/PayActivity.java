package com.proxipay.app;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import retrofit2.Response;

/**
 * Tap &amp; Pay screen.
 *
 * <p>Flow after fingerprint confirmation:
 * <ol>
 *   <li>Creates a fresh short-lived tap token (also arms the optional HCE token
 *       vault for ISO-DEP readers).</li>
 *   <li>Watches the backend for the next terminal payment on this customer's
 *       wallet while the screen is in the foreground.</li>
 *   <li>When the ESP32 terminal posts a payment for the customer's registered
 *       card, the wallet cache is refreshed and the existing success screen is
 *       shown; it returns to Home automatically.</li>
 * </ol>
 *
 * <p>The ESP32 reads the card UID and calls {@code /api/terminal/payments}
 * without a serial token; the backend resolves the registered card owner.
 * The phone never calls terminal endpoints and never stores terminal keys.
 */
public class PayActivity extends AppCompatActivity {

    private static final String DEMO_MERCHANT = "Guntur Smart Store";
    private static final double MIN_AMOUNT = 1.00;
    private static final double MAX_AMOUNT = 10000.00;
    private static final double SETUP_TOKEN_MAX_AMOUNT = 10000.00;
    private static final int TOKEN_TTL_SECONDS = 120;
    private static final int REQ_BLE_PERMISSIONS = 71;
    /** Fast poll so the success screen opens almost as soon as the terminal pays. */
    private static final long POLL_INTERVAL_MS = 250L;
    private static final long TAP_WINDOW_MS = (TOKEN_TTL_SECONDS - 2L) * 1000L;

    /**
     * Dedicated executor for the finger-to-ready path. Using Sync's single IO
     * thread here would queue token creation behind unrelated wallet/history
     * refreshes and add hundreds of milliseconds to every tap.
     */
    private static final ExecutorService PAYMENT_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "proxipay-tap-arm");
        t.setDaemon(true);
        return t;
    });

    /**
     * Separate thread for preparing offline taps. Kept apart from PAYMENT_IO so
     * a slow prefetch request can never delay an actual payment arming.
     */
    private static final ExecutorService PREFETCH_IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "proxipay-tap-prefetch");
        t.setDaemon(true);
        return t;
    });

    private ValueAnimator pulse;
    private View[] rings;
    private EditText etAmount;
    private double payAmount = 0.0;
    private TextView tvLimit;
    private TextView tvTapTitle;
    private TextView tvHint;
    private MaterialButton btnSimulate;
    private TextView btnSetupCard;
    private boolean creating = false;
    private boolean setupBusy = false;
    private boolean hceAvailable = false;
    private volatile boolean resumed = false;
    private volatile boolean waitingForTap = false;
    private boolean launchingSuccess = false;
    private long armedAtMillis = 0L;
    private volatile Set<String> baselineTxnIds = new HashSet<>();
    private final AtomicBoolean pollStop = new AtomicBoolean(true);
    private ScheduledExecutorService poller;

    // BLE link to the terminal: token out, receipt/approval in. Optional,
    // polling is the fallback when Bluetooth is off or unsupported.
    private BleReceiptClient bleClient;
    private boolean blePermissionAsked;
    private String approvalRequestId;
    private String approvalUid;
    private double approvalAmount;
    private boolean approvalInProgress;
    private boolean approvalPromptActive;
    private volatile boolean prefetching;

    /**
     * Baseline captured while the fingerprint prompt is on screen, so the
     * network round trip overlaps with the user's biometric instead of
     * following it. Invalidated by {@link #cancelPrefetch()}.
     */
    private volatile Set<String> prefetchedBaseline;
    private final AtomicInteger baselineGeneration = new AtomicInteger();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pay);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        tvLimit = findViewById(R.id.tvLimit);
        tvTapTitle = findViewById(R.id.tvTapTitle);
        tvHint = findViewById(R.id.tvHint);
        etAmount = findViewById(R.id.etAmount);
        btnSimulate = findViewById(R.id.btnSimulate);
        btnSetupCard = findViewById(R.id.btnSetupCard);
        rings = new View[]{findViewById(R.id.ring1), findViewById(R.id.ring2), findViewById(R.id.ring3)};

        etAmount.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateAmountFromInput();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        updateAmountUi();

        btnSimulate.setOnClickListener(v -> {
            if (creating || waitingForTap || launchingSuccess) return;
            showPrompt();
        });
        btnSetupCard.setOnClickListener(v -> beginSetupToken());

        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(2400);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setInterpolator(new LinearInterpolator());
        pulse.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int i = 0; i < rings.length; i++) {
                float phase = (t + i / 3f) % 1f;
                rings[i].setScaleX(1f + phase * 1.3f);
                rings[i].setScaleY(1f + phase * 1.3f);
                rings[i].setAlpha(0.6f * (1f - phase));
            }
        });
        pulse.start();
    }

    private void updateAmountFromInput() {
        payAmount = parseAmount(etAmount == null ? null : etAmount.getText().toString());
        updateAmountUi();
    }

    private double parseAmount(String text) {
        if (text == null) return 0.0;
        String cleaned = text.trim().replace(",", "");
        if (cleaned.isEmpty()) return 0.0;
        try {
            double value = Double.parseDouble(cleaned);
            if (!Double.isFinite(value)) return 0.0;
            return value;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private boolean hasValidAmount() {
        if (payAmount < MIN_AMOUNT || payAmount > MAX_AMOUNT) return false;
        return Math.abs(payAmount * 100.0 - Math.round(payAmount * 100.0)) < 1e-6;
    }

    private void updateAmountUi() {
        if (btnSimulate == null) return;
        if (hasValidAmount()) {
            btnSimulate.setText("Confirm with fingerprint ("
                    + Store.rupeesWithPaise(payAmount) + ")");
        } else {
            btnSimulate.setText("Enter amount, then confirm");
        }
    }

    private void showPrompt() {
        if (!hasValidAmount()) {
            Toast.makeText(this, "Enter an amount between "
                    + Store.rupeesWithPaise(MIN_AMOUNT) + " and "
                    + Store.rupeesWithPaise(MAX_AMOUNT) + ".", Toast.LENGTH_LONG).show();
            if (etAmount != null) etAmount.requestFocus();
            return;
        }

        final int auth = BiometricManager.Authenticators.BIOMETRIC_WEAK
                | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        BiometricManager bm = BiometricManager.from(this);
        if (bm.canAuthenticate(auth) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "No fingerprint or screen lock set. Demo mode: skipping.", Toast.LENGTH_LONG).show();
            armTapPayment();
            return;
        }

        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        armTapPayment();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        // Cancelled: drop the prefetched baseline so a later
                        // confirmation cannot reuse a stale snapshot.
                        cancelPrefetch();
                    }
                });

        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Confirm tap payment")
                .setSubtitle("Allow up to " + Store.rupeesWithPaise(payAmount) + " for " + DEMO_MERCHANT)
                .setAllowedAuthenticators(auth)
                .build();
        // Warm the baseline while the fingerprint sheet is open.
        prefetchBaseline();
        prompt.authenticate(info);
    }

    /**
     * Fetches the recent transaction ids in the background so the arming path
     * only has to create the tap token. Results are accepted only while the
     * generation is still current, so cancelling or re-prompting cannot reuse
     * an old snapshot.
     */
    private void prefetchBaseline() {
        if (creating || waitingForTap || launchingSuccess) return;
        final int generation = baselineGeneration.incrementAndGet();
        prefetchedBaseline = null;
        PAYMENT_IO.execute(() -> {
            Set<String> ids = fetchBaselineIds();
            if (ids != null && baselineGeneration.get() == generation) {
                prefetchedBaseline = ids;
            }
        });
    }

    private void cancelPrefetch() {
        baselineGeneration.incrementAndGet();
        prefetchedBaseline = null;
    }

    /** Recent transaction ids, or null when the request failed. Runs on a background thread. */
    private Set<String> fetchBaselineIds() {
        try {
            Response<ApiModels.PageResponse<ApiModels.Transaction>> resp =
                    Api.service(this).transactions(5).execute();
            if (!resp.isSuccessful() || resp.body() == null) return null;
            Set<String> ids = new HashSet<>();
            List<ApiModels.Transaction> items = resp.body().items;
            if (items != null) {
                for (ApiModels.Transaction t : items) {
                    if (t != null && t.id != null) ids.add(t.id);
                }
            }
            return ids;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * One-time card setup helper: creates a fresh tap token and shows it with a
     * Copy button so the user can send {@code REGISTER <token>} to the terminal
     * and link a new card. Normal payments never need this.
     */
    private void beginSetupToken() {
        if (creating || waitingForTap || launchingSuccess || setupBusy) return;
        setupBusy = true;
        btnSetupCard.setEnabled(false);
        btnSetupCard.setText("Creating setup token...");

        Sync.io(() -> {
            try {
                ApiModels.CreateTapTokenRequest request = new ApiModels.CreateTapTokenRequest();
                // A setup token only proves customer intent; it is not charged.
                request.maxAmount = SETUP_TOKEN_MAX_AMOUNT;
                request.ttlSeconds = 300;
                Response<ApiModels.TapTokenResponse> response =
                        Api.service(this).createTapToken(request).execute();
                if (!response.isSuccessful() || response.body() == null
                        || response.body().token == null || response.body().token.isEmpty()) {
                    final String message = Sync.parseError(response);
                    Api.onMain(() -> setupFailed(message));
                    return;
                }
                final String token = response.body().token;
                Api.onMain(() -> showSetupDialog(token));
            } catch (Exception e) {
                final String message = Sync.friendly(e, this);
                Api.onMain(() -> setupFailed(message));
            }
        });
    }

    private void setupFailed(String message) {
        setupBusy = false;
        if (isFinishing() || isDestroyed()) return;
        restoreSetupButton();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showSetupDialog(String token) {
        setupBusy = false;
        if (isFinishing() || isDestroyed()) return;
        restoreSetupButton();

        TextView tvToken = new TextView(this);
        tvToken.setText(token);
        tvToken.setTextIsSelectable(true);
        tvToken.setTypeface(Typeface.MONOSPACE);
        tvToken.setTextSize(12f);
        int pad = Math.round(16f * getResources().getDisplayMetrics().density);
        tvToken.setPadding(pad, pad, pad, pad);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Set up a new card (one time)")
                .setMessage("1. Tap Copy token\n"
                        + "2. Serial Monitor: REGISTER <paste token>\n"
                        + "3. Tap the new card once on the terminal\n\n"
                        + "After that this card pays automatically with just fingerprint + tap.")
                .setView(tvToken)
                .setPositiveButton("Copy token", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ProxiPay setup token", token));
                    Toast.makeText(this, "Setup token copied", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void restoreSetupButton() {
        if (btnSetupCard == null) return;
        btnSetupCard.setEnabled(true);
        btnSetupCard.setText("First time? Set up a card");
    }

    /**
     * After fingerprint: creates a fresh tap token, or reuses a pre-authorized
     * one when the phone is offline, then arms HCE (if supported), starts the
     * BLE receipt link and watches for the terminal payment.
     */
    private void armTapPayment() {
        if (creating || waitingForTap || launchingSuccess) return;
        if (!hasValidAmount()) {
            resetIdle();
            return;
        }

        final boolean online = isOnline();
        final OfflineTokens.Entry cached = online ? null : OfflineTokens.take(payAmount);
        if (!online && cached == null) {
            Toast.makeText(this,
                    "No internet and no saved tap. Connect once so a tap can be prepared.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        creating = true;
        btnSimulate.setEnabled(false);
        btnSimulate.setText("Arming tap payment...");
        tvTapTitle.setText("Getting ready...");
        tvHint.setText(online
                ? "Checking your wallet and arming the tap. Keep this screen open."
                : "Offline: using a saved tap. Keep this screen open.");

        // Consume the baseline captured during the fingerprint prompt (if any).
        final Set<String> prefetched = prefetchedBaseline;
        prefetchedBaseline = null;
        baselineGeneration.incrementAndGet();

        PAYMENT_IO.execute(() -> {
            if (cached != null) {
                Api.onMain(() -> armReady(cached.token, cached.maxAmount,
                        cached.remainingSeconds(), new HashSet<>()));
                return;
            }
            try {
                ApiService api = Api.service(this);
                Set<String> resolvedBaseline = prefetched;
                if (resolvedBaseline == null) {
                    resolvedBaseline = new HashSet<>();
                    try {
                        Response<ApiModels.PageResponse<ApiModels.Transaction>> baselineResp =
                                api.transactions(5).execute();
                        if (baselineResp.isSuccessful() && baselineResp.body() != null
                                && baselineResp.body().items != null) {
                            for (ApiModels.Transaction t : baselineResp.body().items) {
                                if (t != null && t.id != null) resolvedBaseline.add(t.id);
                            }
                        }
                    } catch (Exception ignored) {
                        // Network vanished: the BLE receipt still confirms the payment.
                    }
                }
                final Set<String> baseline = resolvedBaseline;

                ApiModels.CreateTapTokenRequest request = new ApiModels.CreateTapTokenRequest();
                request.maxAmount = payAmount;
                request.ttlSeconds = TOKEN_TTL_SECONDS;
                Response<ApiModels.TapTokenResponse> response =
                        api.createTapToken(request).execute();
                if (!response.isSuccessful() || response.body() == null) {
                    fallbackOrFail(Sync.parseError(response), baseline);
                    return;
                }

                final ApiModels.TapTokenResponse token = response.body();
                Api.onMain(() -> armReady(token.token, token.maxAmount,
                        token.expiresInSeconds, baseline));
            } catch (Exception e) {
                fallbackOrFail(Sync.friendly(e, this), new HashSet<>());
            }
        });
    }

    /** Uses a saved offline tap if one matches, otherwise reports the failure. */
    private void fallbackOrFail(String message, Set<String> baseline) {
        OfflineTokens.Entry cached = OfflineTokens.take(payAmount);
        if (cached != null) {
            Api.onMain(() -> armReady(cached.token, cached.maxAmount,
                    cached.remainingSeconds(), baseline));
        } else {
            Api.onMain(() -> tokenFailed(message));
        }
    }

    private void armReady(String token, double maxAmount, long expiresInSeconds,
                          Set<String> baseline) {
        creating = false;
        if (isFinishing() || isDestroyed()) return;
        if (!resumed) {
            resetIdle();
            return;
        }
        if (token == null || token.isEmpty() || expiresInSeconds <= 0 || maxAmount < 1) {
            resetIdle();
            Toast.makeText(this, "Could not arm the tap. Try again.", Toast.LENGTH_LONG).show();
            return;
        }

        baselineTxnIds = baseline;
        armedAtMillis = SystemClock.elapsedRealtime();
        waitingForTap = true;
        launchingSuccess = false;

        hceAvailable = HceSupport.isHceAvailable(this);
        if (hceAvailable) {
            HceTokenVault.activate(token, maxAmount, expiresInSeconds);
        } else {
            HceTokenVault.clear();
        }
        sendBleToken(token, maxAmount, payAmount, null);

        btnSimulate.setEnabled(false);
        btnSimulate.setText("Waiting for terminal tap...");
        btnSetupCard.setVisibility(View.GONE);
        tvTapTitle.setText("Ready \u2014 tap your phone on the terminal");
        tvHint.setText("Fingerprint confirmed. Hold your phone on the terminal's NFC reader. "
                + "The success screen opens automatically after payment.");
        startPolling();
    }

    private void startPolling() {
        stopPolling();
        pollStop.set(false);
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "proxipay-tap-poll");
            t.setDaemon(true);
            return t;
        });
        poller.scheduleWithFixedDelay(this::pollOnce, 150L, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void stopPolling() {
        pollStop.set(true);
        ScheduledExecutorService p = poller;
        poller = null;
        if (p != null) p.shutdownNow();
    }

    /** Polls recent transactions for a new PAY entry created after arming. */
    private void pollOnce() {
        if (pollStop.get() || !waitingForTap || !resumed) return;
        if (SystemClock.elapsedRealtime() - armedAtMillis > TAP_WINDOW_MS) {
            if (pollStop.compareAndSet(false, true)) {
                Api.onMain(this::tapTimedOut);
            }
            return;
        }
        try {
            Response<ApiModels.PageResponse<ApiModels.Transaction>> resp =
                    Api.service(this).transactions(5).execute();
            if (!resp.isSuccessful() || resp.body() == null || resp.body().items == null) return;
            for (ApiModels.Transaction t : resp.body().items) {
                if (t == null || t.id == null) continue;
                if (!"PAY".equalsIgnoreCase(t.type)) continue;
                if (baselineTxnIds.contains(t.id)) continue;
                if (pollStop.compareAndSet(false, true)) {
                    Api.onMain(() -> onPaymentDetected(t));
                }
                return;
            }
        } catch (Exception ignored) {
            // Transient network error: keep polling until the tap window ends.
        }
    }

    private void onPaymentDetected(ApiModels.Transaction txn) {
        if (!waitingForTap || launchingSuccess || isFinishing() || isDestroyed()) return;
        waitingForTap = false;
        launchingSuccess = true;
        stopPolling();
        stopBleReceipt();
        HceTokenVault.clear();

        btnSimulate.setEnabled(false);
        btnSimulate.setText("Payment received");

        // The transaction list already carries the post-payment balance, so
        // open the success screen immediately and refresh history in the
        // background instead of waiting for three network calls.
        Double balanceAfter = txn.balanceAfter;
        if (balanceAfter != null) {
            Store.setWallet(this, Math.round(balanceAfter),
                    Store.isBlocked(this), Store.getDailyLimit(this));
        }
        launchSuccess(txn);
        Sync.refresh(this, null);
    }

    // ---------- offline tap preparation ----------

    private boolean isOnline() {
        ConnectivityManager cm =
                (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        Network network = cm.getActiveNetwork();
        if (network == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /**
     * Prepares a tap token while online so a later payment can still be armed
     * with the internet off. In-memory only, and bounded by the backend TTL.
     */
    private void prefetchOfflineToken() {
        if (prefetching || OfflineTokens.size() >= 2) return;
        if (Store.getToken(this).isEmpty() || !isOnline()) return;
        prefetching = true;
        PREFETCH_IO.execute(() -> {
            try {
                ApiModels.CreateTapTokenRequest request = new ApiModels.CreateTapTokenRequest();
                request.maxAmount = MAX_AMOUNT;
                request.ttlSeconds = 300;
                // Invisible to the terminal poll: only this phone knows it
                // until it is handed over over BLE after fingerprint.
                request.offline = true;
                Response<ApiModels.TapTokenResponse> response =
                        Api.service(this).createTapToken(request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    ApiModels.TapTokenResponse body = response.body();
                    OfflineTokens.add(body.token, body.maxAmount, body.expiresInSeconds);
                }
            } catch (Exception ignored) {
                // Offline or backend down: keep whatever is already cached.
            } finally {
                prefetching = false;
            }
        });
    }

    // ---------- BLE token / receipt channel ----------

    /** Connects (or keeps) the BLE link while the Pay screen is open. */
    private void ensureBleConnected() {
        if (bleClient != null) return;
        if (!BleReceiptClient.hasPermissions(this)) {
            if (!blePermissionAsked) {
                blePermissionAsked = true;
                ActivityCompat.requestPermissions(this,
                        BleReceiptClient.requiredPermissions(), REQ_BLE_PERMISSIONS);
            }
            return;
        }
        bleClient = new BleReceiptClient(this, new BleReceiptClient.Listener() {
            @Override
            public void onReceipt(BleReceiptClient.Receipt receipt) {
                onBleReceipt(receipt);
            }

            @Override
            public void onApprovalRequest(String requestId, String uid, double amount) {
                handleApprovalRequest(requestId, uid, amount);
            }

            @Override
            public void onState(String state) {
                if (tvHint != null) tvHint.setText("Bluetooth: " + state);
            }

            @Override
            public void onError(String message) {
                // Non-fatal: the HTTP poller below still detects the payment.
                if (tvHint != null) {
                    tvHint.setText("Bluetooth: " + message
                            + "\nCard approval needs the phone connected.");
                }
            }
        });
        bleClient.connect();
    }

    /** Sends a token to the terminal over BLE, if the link is up. */
    private void sendBleToken(String token, double maxAmount, double amount, String requestId) {
        BleReceiptClient client = bleClient;
        if (client != null) {
            client.sendToken(token, maxAmount, amount, requestId);
        }
    }

    private void stopBleReceipt() {
        BleReceiptClient client = bleClient;
        bleClient = null;
        if (client != null) client.stop();
        approvalInProgress = false;
        approvalPromptActive = false;
        approvalRequestId = null;
        approvalUid = null;
    }

    /**
     * The ESP32 tapped a hardware card and cannot ask for a fingerprint itself,
     * so it asks this phone over BLE before charging anything.
     */
    private void handleApprovalRequest(String requestId, String uid, double amount) {
        if (isFinishing() || isDestroyed() || approvalInProgress) return;
        approvalRequestId = requestId;
        approvalUid = uid;
        approvalAmount = amount;
        approvalInProgress = true;
        tvTapTitle.setText("Approve " + Store.rupeesWithPaise(amount));
        tvHint.setText("Card detected on the terminal. Confirm to pay.");
        if (Store.isSecurityEnabled(this)) {
            showApprovalPrompt();
        } else {
            // Security off: approve without a fingerprint.
            sendApprovalToken();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("trigger_fingerprint", false)) {
            if (Store.isSecurityEnabled(this)) {
                showApprovalPrompt();
            }
        }
    }

    private void showApprovalPrompt() {
        if (approvalPromptActive || isFinishing()) return;
        BiometricManager bm = BiometricManager.from(this);
        boolean canFingerprint = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK)
                == BiometricManager.BIOMETRIC_SUCCESS;
        boolean canCredential = bm.canAuthenticate(
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                == BiometricManager.BIOMETRIC_SUCCESS;
        if (!canFingerprint && !canCredential) {
            approvalInProgress = false;
            tvTapTitle.setText("Fingerprint unavailable");
            Toast.makeText(this, "Set up a fingerprint or screen lock to approve.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        approvalPromptActive = true;
        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(
                            @NonNull BiometricPrompt.AuthenticationResult result) {
                        approvalPromptActive = false;
                        sendApprovalToken();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        approvalPromptActive = false;
                        if (!approvalInProgress) return;
                        approvalInProgress = false;
                        Toast.makeText(PayActivity.this, "Approval cancelled",
                                Toast.LENGTH_SHORT).show();
                        tvTapTitle.setText("Approval cancelled");
                        tvHint.setText("Tap the card on the terminal again to retry.");
                    }
                });
        BiometricPrompt.PromptInfo.Builder info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Accept Card Payment")
                .setSubtitle("Touch the fingerprint sensor to accept the payment");
        if (canFingerprint) {
            info.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    .setNegativeButtonText("Cancel");
        } else {
            info.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        }
        prompt.authenticate(info.build());
    }

    /** Creates a token (online) or uses a prepared one (offline) and answers the terminal. */
    private void sendApprovalToken() {
        if (!approvalInProgress) return;
        final String requestId = approvalRequestId;
        final double amount = approvalAmount;
        if (requestId == null || bleClient == null) {
            Toast.makeText(this, "Terminal is not connected over Bluetooth.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        tvTapTitle.setText("Approving payment...");
        PAYMENT_IO.execute(() -> {
            String token = null;
            double maxAmount = amount;
            try {
                ApiModels.CreateTapTokenRequest request = new ApiModels.CreateTapTokenRequest();
                request.maxAmount = amount;
                request.ttlSeconds = TOKEN_TTL_SECONDS;
                Response<ApiModels.TapTokenResponse> response =
                        Api.service(this).createTapToken(request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    token = response.body().token;
                    maxAmount = response.body().maxAmount;
                }
            } catch (Exception ignored) {
                // Offline: fall through to a prepared tap.
            }
            if (token == null) {
                OfflineTokens.Entry cached = OfflineTokens.take(amount);
                if (cached != null) {
                    token = cached.token;
                    maxAmount = cached.maxAmount;
                }
            }
            final String finalToken = token;
            final double finalMax = maxAmount;
            Api.onMain(() -> {
                if (finalToken == null) {
                    approvalInProgress = false;
                    tvTapTitle.setText("Approval failed");
                    Toast.makeText(PayActivity.this,
                            "No internet and no saved tap to approve with.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                sendBleToken(finalToken, finalMax, amount, requestId);
                tvTapTitle.setText("Approved \u2014 finishing on terminal");
                tvHint.setText("Keep the phone near the terminal.");
            });
        });
    }

    /** Terminal confirmed the payment over BLE: show success without polling. */
    private void onBleReceipt(BleReceiptClient.Receipt receipt) {
        if (receipt == null) return;
        if (!receipt.isSuccess()) {
            if (receipt.message != null && !receipt.message.isEmpty()) {
                tvHint.setText(receipt.message);
            }
            return;
        }
        if ((!waitingForTap && !approvalInProgress)
                || launchingSuccess || isFinishing() || isDestroyed()) return;

        waitingForTap = false;
        approvalInProgress = false;
        launchingSuccess = true;
        stopPolling();
        stopBleReceipt();
        HceTokenVault.clear();

        double paid = receipt.amount > 0 ? receipt.amount : payAmount;
        if (receipt.hasBalance) {
            Store.setWallet(this, Math.round(receipt.balance),
                    Store.isBlocked(this), Store.getDailyLimit(this));
        }
        Store.setSpentToday(this, Store.spentToday(this) + Math.round(paid));
        Sync.refresh(this, null);

        Intent success = new Intent(this, SuccessActivity.class);
        success.putExtra("mode", "PAY");
        success.putExtra("amount", Math.round(paid));
        success.putExtra("detail",
                receipt.terminal == null || receipt.terminal.isEmpty()
                        ? DEMO_MERCHANT : receipt.terminal);
        startActivity(success);
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_BLE_PERMISSIONS) return;
        boolean granted = grantResults.length > 0;
        for (int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) granted = false;
        }
        if (granted) {
            ensureBleConnected();
        }
    }

    private void launchSuccess(ApiModels.Transaction txn) {
        if (isFinishing() || isDestroyed() || !launchingSuccess) return;
        Intent success = new Intent(this, SuccessActivity.class);
        success.putExtra("mode", "PAY");
        success.putExtra("amount", Math.round(txn.amount));
        String detail = txn.terminalName != null && !txn.terminalName.isEmpty()
                ? txn.terminalName
                : (txn.sub != null && !txn.sub.isEmpty() ? txn.sub : DEMO_MERCHANT);
        success.putExtra("detail", detail);
        startActivity(success);
        finish();
    }

    private void tapTimedOut() {
        if (!waitingForTap || launchingSuccess) return;
        stopPolling();
        HceTokenVault.clear();
        resetIdle();
        Toast.makeText(this, "No tap detected. Confirm with fingerprint to try again.", Toast.LENGTH_LONG).show();
    }

    private void tokenFailed(String message) {
        creating = false;
        if (isFinishing() || isDestroyed()) return;
        resetIdle();
        if (resumed) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    private void resetIdle() {
        stopPolling();
        cancelPrefetch();
        waitingForTap = false;
        creating = false;
        launchingSuccess = false;
        armedAtMillis = 0L;
        HceTokenVault.clear();
        if (isFinishing() || isDestroyed()) return;
        btnSimulate.setEnabled(true);
        updateAmountUi();
        btnSetupCard.setVisibility(View.VISIBLE);
        if (!setupBusy) restoreSetupButton();
        tvTapTitle.setText("Hold your phone on the terminal");
        refreshHceHint();
        refresh();
        prefetchOfflineToken();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (!waitingForTap && !launchingSuccess && !creating) {
            btnSimulate.setEnabled(true);
            updateAmountUi();
            btnSetupCard.setVisibility(View.VISIBLE);
            if (!setupBusy) restoreSetupButton();
            tvTapTitle.setText("Hold your phone on the terminal");
            refreshHceHint();
        }
        refresh();
        prefetchOfflineToken();
        ensureBleConnected();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
        // Keep the link alive while the biometric prompt is in front; some
        // devices pause the activity under the system dialog.
        if (!approvalInProgress) stopBleReceipt();
        if (launchingSuccess) {
            stopPolling();
            return;
        }
        if (waitingForTap || creating) {
            // Leaving the screen cancels the armed tap and HCE token.
            resetIdle();
        } else {
            HceTokenVault.clear();
        }
    }

    private void refreshHceHint() {
        hceAvailable = HceSupport.isHceAvailable(this);
        String base = "After fingerprint, tap your phone on the terminal. "
                + "The success screen opens automatically.";
        tvHint.setText(hceAvailable
                ? "NFC ready. " + base
                : base);
    }

    private void refresh() {
        String text = Store.isBlocked(this)
                ? "Your card is blocked. Unblock it from the home screen."
                : "Spent today " + Store.rupees(Store.spentToday(this)) + " of " + Store.rupees(Store.getDailyLimit(this));
        tvLimit.setText(text);
    }

    @Override
    protected void onDestroy() {
        HceTokenVault.clear();
        cancelPrefetch();
        stopBleReceipt();
        stopPolling();
        if (pulse != null) pulse.cancel();
        super.onDestroy();
    }
}
