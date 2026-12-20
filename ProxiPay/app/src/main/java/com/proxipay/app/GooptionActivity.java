package com.proxipay.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.Intent;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.Locale;

import retrofit2.Response;

/**
 * "Gooption Card &amp; Tag" payment screen.
 *
 * <p>On open the Gooption card flips. While the screen is in the foreground the
 * phone runs an NFC reader; placing a Gooption NFC card/tag behind the phone
 * reads its NDEF payload (merchant, amount, tag id), flips the card back and
 * auto-fills the payment fields. The customer then confirms with fingerprint
 * and the wallet is debited through {@code POST /api/payments/gooption}.</p>
 */
public class GooptionActivity extends AppCompatActivity {

    private static final String DEMO_MERCHANT = "Gooption Demo Store";
    private static final String DEMO_AMOUNT = "50.00";
    private static final String DEMO_TAG_ID = "DEMO-GOOPTION-01";
    private static final double MIN_AMOUNT = 1.00;
    private static final double MAX_AMOUNT = 10000.00;
    private static final long TAG_DEBOUNCE_MS = 2200L;

    private View cardFront, cardBack;
    private TextView tvStatus, tvTagId, tvWallet, tvNfcHint, btnWriteTag, btnLinkCard;
    private EditText etMerchant, etAmount;
    private MaterialButton btnPay;

    private NfcAdapter nfcAdapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean showingBack = false;
    private boolean flipping = false;
    private boolean paying = false;

    private String currentTagId = "";
    private String currentCardUid = "";
    private String currentClientRequestId = "";
    private String lastHandledUid = "";
    private long lastHandledAt = 0L;
    private boolean linkingCard = false;

    // Payment confirmation page opened after a successful card/tag read.
    private ActivityResultLauncher<Intent> nfcPaymentLauncher;
    private volatile boolean awaitingPaymentResult = false;

    // In-app NDEF writer: lets the phone program a blank/other Gooption tag.
    private volatile boolean writeArmed = false;
    private volatile String pendingWritePayload = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_gooption);

        nfcPaymentLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    awaitingPaymentResult = false;
                    // The same card may still be on the reader when we come back.
                    lastHandledUid = "";
                    lastHandledAt = 0L;
                });

        cardFront = findViewById(R.id.cardFront);
        cardBack = findViewById(R.id.cardBack);
        tvStatus = findViewById(R.id.tvStatus);
        tvTagId = findViewById(R.id.tvTagId);
        tvWallet = findViewById(R.id.tvWallet);
        tvNfcHint = findViewById(R.id.tvNfcHint);
        etMerchant = findViewById(R.id.etMerchant);
        etAmount = findViewById(R.id.etAmount);
        btnPay = findViewById(R.id.btnPay);
        btnWriteTag = findViewById(R.id.btnWriteTag);
        btnLinkCard = findViewById(R.id.btnLinkCard);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        cardFront.setOnClickListener(v -> flipCard(true));
        cardBack.setOnClickListener(v -> flipCard(false));
        btnPay.setOnClickListener(v -> confirmAndPay());
        btnWriteTag.setOnClickListener(v -> armTagWrite());
        btnLinkCard.setOnClickListener(v -> linkCardToMyCards());
        findViewById(R.id.tvDemoFill).setOnClickListener(v -> applyDemoTag());

        float scale = getResources().getDisplayMetrics().density;
        cardFront.setCameraDistance(8000f * scale);
        cardBack.setCameraDistance(8000f * scale);

        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                currentClientRequestId = "";
                updatePayButton();
            }
        };
        etMerchant.addTextChangedListener(watcher);
        etAmount.addTextChangedListener(watcher);

        nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        if (nfcAdapter == null) {
            tvNfcHint.setText("This phone has no NFC reader. Fill the details manually or tap demo fill.");
        } else if (!nfcAdapter.isEnabled()) {
            tvNfcHint.setText("NFC is off. Turn NFC on in phone settings, then hold your Gooption card/tag behind the phone.");
        } else {
            tvNfcHint.setText("NFC ready. Hold your Gooption card or tag behind the phone.\n"
                    + "Tag data: JSON, proxipay://pay?merchant=...&amount=... or merchant=...&amount=...");
        }

        updatePayButton();

        // Card flip animation on open.
        handler.postDelayed(() -> flipCard(true), 450L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        tvWallet.setText("Wallet balance: " + Store.rupeesWithStoredPaise(this));
        startReaderMode();
    }

    @Override
    protected void onPause() {
        stopReaderMode();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopReaderMode();
        super.onDestroy();
    }

    // ---------- NFC ----------

    private void startReaderMode() {
        if (nfcAdapter == null || !nfcAdapter.isEnabled()) return;
        try {
            int flags = NfcAdapter.FLAG_READER_NFC_A
                    | NfcAdapter.FLAG_READER_NFC_B
                    | NfcAdapter.FLAG_READER_NFC_F
                    | NfcAdapter.FLAG_READER_NFC_V
                    | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS;
            // Let the platform do the NDEF check: it populates the cached NDEF
            // message, so the parser can read details without a second
            // connect/read round trip. Skipping it made some tags unreadable.
            nfcAdapter.enableReaderMode(this, this::onTagDiscovered, flags, null);
        } catch (Exception ignored) {
        }
    }

    private void stopReaderMode() {
        if (nfcAdapter == null) return;
        try {
            nfcAdapter.disableReaderMode(this);
        } catch (Exception ignored) {
        }
    }

    /** Called on an NFC binder thread. */
    private void onTagDiscovered(Tag tag) {
        if (awaitingPaymentResult) return;
        String uid = tag == null ? "" : bytesToHex(tag.getId());
        if (writeArmed) {
            final String payload = pendingWritePayload;
            final String error = writeGooptionToTag(tag, payload);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                onTagWriteResult(error, uid);
            });
            return;
        }
        GooptionTagParser.Result parsed = GooptionTagParser.parse(tag, uid);
        Log.d("Gooption", "uid=" + uid + " techs=" + parsed.techs
                + " merchant=" + parsed.merchant + " amount=" + parsed.amount
                + " tagId=" + parsed.tagId + " raw=" + parsed.raw);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || paying) return;
            handleTagResult(parsed, true);
        });
    }

    /** Writes the Gooption NDEF Text (JSON) record to a tag. Returns null on success. */
    private String writeGooptionToTag(Tag tag, String payload) {
        if (tag == null || payload == null || payload.isEmpty()) {
            return "No card/tag detected";
        }
        NdefMessage message = new NdefMessage(new NdefRecord[]{
                NdefRecord.createTextRecord("en", payload)
        });
        Ndef ndef = Ndef.get(tag);
        if (ndef != null) {
            try {
                ndef.connect();
                if (!ndef.isWritable()) {
                    return "Card/tag is read-only";
                }
                ndef.writeNdefMessage(message);
                return null;
            } catch (Exception e) {
                String msg = e.getMessage();
                return msg == null || msg.isEmpty() ? "Could not write to card/tag" : msg;
            } finally {
                try {
                    ndef.close();
                } catch (Exception ignored) {
                }
            }
        }
        NdefFormatable formatable = NdefFormatable.get(tag);
        if (formatable != null) {
            try {
                formatable.connect();
                formatable.format(message);
                return null;
            } catch (Exception e) {
                String msg = e.getMessage();
                return msg == null || msg.isEmpty() ? "Could not format card/tag" : msg;
            } finally {
                try {
                    formatable.close();
                } catch (Exception ignored) {
                }
            }
        }
        return "This card/tag is not NDEF writable. Use an NTAG213/215/216 tag";
    }

    private void armTagWrite() {
        if (paying || writeArmed) return;
        String merchant = text(etMerchant);
        Double parsedAmount = GooptionTagParser.parseAmount(text(etAmount));
        if (merchant.isEmpty()) {
            Toast.makeText(this, "Enter the merchant name first.", Toast.LENGTH_SHORT).show();
            etMerchant.requestFocus();
            return;
        }
        if (parsedAmount == null || parsedAmount < MIN_AMOUNT || parsedAmount > MAX_AMOUNT) {
            Toast.makeText(this, "Enter an amount between "
                    + Store.rupeesWithPaise(MIN_AMOUNT) + " and "
                    + Store.rupeesWithPaise(MAX_AMOUNT) + ".", Toast.LENGTH_LONG).show();
            etAmount.requestFocus();
            return;
        }
        if (nfcAdapter == null || !nfcAdapter.isEnabled()) {
            Toast.makeText(this, "NFC is not available. Turn NFC on and hold a blank NTAG card/tag.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("merchant", merchant);
            obj.put("amount", Math.round(parsedAmount * 100.0) / 100.0);
            if (currentTagId != null && !currentTagId.isEmpty()
                    && !currentTagId.equals("DEMO-GOOPTION-01")) {
                obj.put("tagId", currentTagId);
            }
            pendingWritePayload = obj.toString();
        } catch (Exception e) {
            Toast.makeText(this, "Could not prepare tag data.", Toast.LENGTH_SHORT).show();
            return;
        }
        writeArmed = true;
        lastHandledUid = "";
        hideKeyboard();
        flipCard(true);
        tvStatus.setText("Hold your card / tag behind the phone to write: "
                + merchant + " \u2022 " + Store.rupeesWithPaise(parsedAmount));
        tvStatus.setTextColor(getColor(R.color.purple_light));
        updatePayButton();
        Toast.makeText(this, "Hold a blank NTAG card/tag behind the phone", Toast.LENGTH_LONG).show();
    }

    private void onTagWriteResult(String error, String uid) {
        writeArmed = false;
        pendingWritePayload = null;
        if (error == null) {
            vibrate();
            flipCard(false);
            if (!uid.isEmpty()) {
                currentTagId = uid;
                currentCardUid = uid;
                tvTagId.setText("Card / Tag: " + currentTagId);
            }
            currentClientRequestId = "";
            tvStatus.setText("Gooption details written to card/tag \u2014 tap it again to auto-fill & pay");
            tvStatus.setTextColor(getColor(R.color.green));
            Toast.makeText(this, "Card/tag written successfully", Toast.LENGTH_SHORT).show();
        } else {
            flipCard(true);
            tvStatus.setText("Card write failed: " + error);
            tvStatus.setTextColor(0xFFFFC857);
            Toast.makeText(this, "Write failed: " + error, Toast.LENGTH_LONG).show();
        }
        lastHandledUid = uid == null ? "" : uid;
        lastHandledAt = SystemClock.elapsedRealtime();
        updatePayButton();
    }

    private void handleTagResult(GooptionTagParser.Result data) {
        handleTagResult(data, false);
    }

    private void handleTagResult(GooptionTagParser.Result data, boolean openPaymentPage) {
        if (data == null) return;
        long now = SystemClock.elapsedRealtime();
        if (data.uid != null && !data.uid.isEmpty()
                && data.uid.equals(lastHandledUid)
                && now - lastHandledAt < TAG_DEBOUNCE_MS) {
            return;
        }
        lastHandledUid = data.uid == null ? "" : data.uid;
        lastHandledAt = now;

        boolean filledAny = false;
        if (data.hasMerchant()) {
            etMerchant.setText(data.merchant);
            etMerchant.setSelection(etMerchant.getText().length());
            filledAny = true;
        }
        boolean amountInRange = data.hasAmount()
                && data.amount >= MIN_AMOUNT && data.amount <= MAX_AMOUNT;
        if (amountInRange) {
            etAmount.setText(String.format(Locale.US, "%.2f", data.amount));
            etAmount.setSelection(etAmount.getText().length());
            filledAny = true;
        }

        currentTagId = data.tagId == null ? "" : data.tagId;
        currentCardUid = data.uid == null ? "" : data.uid;
        currentClientRequestId = "";
        tvTagId.setText(currentTagId.isEmpty()
                ? (currentCardUid.isEmpty() ? "Card / Tag: not scanned" : "UID: " + currentCardUid)
                : "Card / Tag: " + currentTagId + "  (UID " + currentCardUid + ")");

        if (data.hasDetails() && amountInRange) {
            vibrate();
            flipCard(false);
            tvStatus.setText(openPaymentPage
                    ? "Gooption card detected \u2014 confirm the payment"
                    : "Gooption card detected \u2014 details filled automatically");
            tvStatus.setTextColor(getColor(R.color.green));
            pulse(etMerchant);
            pulse(etAmount);
            hideKeyboard();
            if (openPaymentPage) launchNfcPayment(data);
        } else if (filledAny) {
            vibrate();
            flipCard(false);
            String missing = data.hasMerchant() ? "amount" : "merchant";
            tvStatus.setText("Card detected \u2014 enter the missing " + missing + " to pay");
            tvStatus.setTextColor(getColor(R.color.purple_light));
        } else {
            vibrate();
            flipCard(true);
            tvStatus.setText("Card detected, but it has no Gooption details. Enter merchant + amount above, then tap 'Write these details to card / tag'.");
            tvStatus.setTextColor(0xFFFFC857);
            String raw = data.raw == null ? "" : data.raw.trim();
            String tech = data.techs == null || data.techs.isEmpty()
                    ? "Tag type unknown" : "Tag: " + data.techs;
            if (!raw.isEmpty()) {
                if (raw.length() > 160) raw = raw.substring(0, 160) + "...";
                tvNfcHint.setText(tech + " | Data read (not Gooption format): " + raw);
            } else {
                tvNfcHint.setText(tech + " | No NDEF payment data. Enter details above and tap 'Write these details to card / tag' to program it.");
            }
        }
        updatePayButton();
    }

    /**
     * Opens the confirmation page for a card/tag that carried valid details.
     * Reader mode stops while that page is in front (onPause) and resumes when
     * the customer comes back.
     */
    private void launchNfcPayment(GooptionTagParser.Result data) {
        if (awaitingPaymentResult || isFinishing() || isDestroyed()) return;
        awaitingPaymentResult = true;
        Intent intent = new Intent(this, NfcPaymentActivity.class);
        intent.putExtra(NfcPaymentActivity.EXTRA_MERCHANT, data.merchant);
        intent.putExtra(NfcPaymentActivity.EXTRA_AMOUNT, data.amount == null ? 0.0 : data.amount);
        intent.putExtra(NfcPaymentActivity.EXTRA_TAG_ID, data.tagId);
        intent.putExtra(NfcPaymentActivity.EXTRA_CARD_UID, data.uid);
        intent.putExtra(NfcPaymentActivity.EXTRA_REQUIRE_AUTH,
                Store.isSecurityEnabled(this));
        nfcPaymentLauncher.launch(intent);
    }

    private void applyDemoTag() {
        if (paying) return;
        GooptionTagParser.Result demo = GooptionTagParser.parsePayload(
                "{\"merchant\":\"" + DEMO_MERCHANT + "\",\"amount\":" + Double.parseDouble(DEMO_AMOUNT)
                        + ",\"tagId\":\"" + DEMO_TAG_ID + "\"}",
                DEMO_TAG_ID
        );
        lastHandledUid = "";
        handleTagResult(demo);
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02X", b));
        }
        return sb.toString();
    }

    // ---------- card flip ----------

    private void flipCard(boolean toBack) {
        if (showingBack == toBack) return;
        if (flipping) {
            handler.postDelayed(() -> flipCard(toBack), 350L);
            return;
        }
        flipping = true;
        showingBack = toBack;

        final View out = toBack ? cardFront : cardBack;
        final View in = toBack ? cardBack : cardFront;
        in.setVisibility(View.VISIBLE);
        in.setRotationY(toBack ? -180f : 180f);
        out.setRotationY(0f);

        ObjectAnimator outAnim = ObjectAnimator.ofFloat(out, View.ROTATION_Y, 0f,
                toBack ? 180f : -180f);
        ObjectAnimator inAnim = ObjectAnimator.ofFloat(in, View.ROTATION_Y,
                toBack ? -180f : 180f, 0f);
        AnimatorSet set = new AnimatorSet();
        set.setDuration(650L);
        set.setInterpolator(new AccelerateDecelerateInterpolator());
        set.playTogether(outAnim, inAnim);
        set.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                out.setVisibility(View.GONE);
                out.setRotationY(0f);
                in.setRotationY(0f);
                flipping = false;
            }
        });
        set.start();
    }

    private void pulse(View view) {
        view.animate().cancel();
        view.setAlpha(0.25f);
        view.animate()
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(new OvershootInterpolator(1.4f))
                .start();
    }

    private void vibrate() {
        try {
            Vibrator vb = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vb != null) {
                vb.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- payment ----------

    private void updatePayButton() {
        if (btnPay == null) return;
        if (paying) return;
        String merchant = text(etMerchant);
        Double amount = GooptionTagParser.parseAmount(text(etAmount));
        boolean validAmount = amount != null && amount >= MIN_AMOUNT && amount <= MAX_AMOUNT;
        boolean ready = !merchant.isEmpty() && validAmount;
        btnPay.setEnabled(ready);
        btnPay.setText(ready
                ? "Pay " + Store.rupeesWithPaise(amount) + " from wallet"
                : "Scan a Gooption card or fill details");
        if (btnWriteTag != null) {
            if (writeArmed) {
                btnWriteTag.setEnabled(true);
                btnWriteTag.setAlpha(1f);
                btnWriteTag.setText("Hold your card / tag behind phone to write...");
            } else {
                btnWriteTag.setEnabled(ready);
                btnWriteTag.setAlpha(ready ? 1f : 0.45f);
                btnWriteTag.setText("Write these details to card / tag");
            }
        }
        if (btnLinkCard != null) {
            boolean hasRealUid = currentCardUid != null
                    && !currentCardUid.trim().isEmpty()
                    && !currentCardUid.trim().equals(DEMO_TAG_ID);
            boolean canLink = hasRealUid && !writeArmed && !paying && !linkingCard;
            btnLinkCard.setEnabled(canLink);
            btnLinkCard.setAlpha(canLink ? 1f : 0.45f);
            btnLinkCard.setText(linkingCard
                    ? "Saving card to My Cards..."
                    : "Save this card to My Cards");
        }
    }

    /**
     * Links the scanned physical card/tag UID to this account with the merchant
     * name as its label. The same name is then shown when the card is tapped
     * on the ESP32 terminal and in payment history.
     */
    private void linkCardToMyCards() {
        if (paying || linkingCard || writeArmed) return;
        if (currentCardUid == null || currentCardUid.trim().isEmpty()
                || currentCardUid.trim().equals(DEMO_TAG_ID)) {
            Toast.makeText(this, "Scan a physical card or tag first.", Toast.LENGTH_LONG).show();
            return;
        }
        String label = text(etMerchant);
        if (label.isEmpty()) {
            Toast.makeText(this, "Enter the card name / merchant first.", Toast.LENGTH_SHORT).show();
            etMerchant.requestFocus();
            return;
        }
        linkingCard = true;
        updatePayButton();
        final String uid = currentCardUid.trim();
        final Context app = getApplicationContext();
        Sync.io(() -> {
            try {
                ApiModels.LinkCardRequest request = new ApiModels.LinkCardRequest(uid, label);
                final Response<ApiModels.RegisteredCard> response =
                        Api.service(app).linkCard(request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    Api.onMain(() -> {
                        linkingCard = false;
                        if (isFinishing() || isDestroyed()) return;
                        updatePayButton();
                        tvStatus.setText("Saved to My Cards as \"" + label
                                + "\" \u2014 the terminal will detect this name.");
                        tvStatus.setTextColor(getColor(R.color.green));
                        Toast.makeText(this, "Card saved to My Cards", Toast.LENGTH_SHORT).show();
                        // Refresh cached card list / wallet amount for My Cards.
                        Sync.refresh(app, null);
                    });
                } else {
                    final int code = response.code();
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> onLinkFailed(code, message, uid, label));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> onLinkFailed(0, message, uid, label));
            }
        });
    }

    private void onLinkFailed(int code, String message, String uid, String label) {
        linkingCard = false;
        if (isFinishing() || isDestroyed()) return;
        updatePayButton();
        if (code == 409) {
            // The UID is already bound to another account. Offer an explicit move.
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Card linked to another account")
                    .setMessage("This card/tag is already registered to a different ProxiPay account.\n\n"
                            + "Move it to this account? The other account will stop being able to use it.")
                    .setPositiveButton("Move to this account", (d, w) -> claimCard(uid, label))
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        tvStatus.setText("Could not save card: " + message);
        tvStatus.setTextColor(0xFFFFC857);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    /** Moves the scanned card to this account after the user confirmed it. */
    private void claimCard(String uid, String label) {
        if (linkingCard) return;
        linkingCard = true;
        updatePayButton();
        final Context app = getApplicationContext();
        Sync.io(() -> {
            try {
                Response<ApiModels.RegisteredCard> response =
                        Api.service(app).claimCard(new ApiModels.LinkCardRequest(uid, label)).execute();
                if (response.isSuccessful() && response.body() != null) {
                    Api.onMain(() -> {
                        linkingCard = false;
                        if (isFinishing() || isDestroyed()) return;
                        updatePayButton();
                        tvStatus.setText("Card moved to this account \u2014 it now pays from this wallet.");
                        tvStatus.setTextColor(getColor(R.color.green));
                        Toast.makeText(this, "Card moved to this account", Toast.LENGTH_SHORT).show();
                        Sync.refresh(app, null);
                    });
                } else {
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> onLinkFailed(0, message, uid, label));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> onLinkFailed(0, message, uid, label));
            }
        });
    }

    private void confirmAndPay() {
        if (paying) return;
        final String merchant = text(etMerchant);
        final Double parsedAmount = GooptionTagParser.parseAmount(text(etAmount));
        if (merchant.isEmpty()) {
            Toast.makeText(this, "Merchant name is missing.", Toast.LENGTH_SHORT).show();
            etMerchant.requestFocus();
            return;
        }
        if (parsedAmount == null || parsedAmount < MIN_AMOUNT || parsedAmount > MAX_AMOUNT) {
            Toast.makeText(this, "Enter an amount between "
                    + Store.rupeesWithPaise(MIN_AMOUNT) + " and "
                    + Store.rupeesWithPaise(MAX_AMOUNT) + ".", Toast.LENGTH_LONG).show();
            etAmount.requestFocus();
            return;
        }
        if (Store.isBlocked(this)) {
            Toast.makeText(this, "Your card is blocked. Unblock it from the home screen.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final double amount = parsedAmount;
        hideKeyboard();

        // Security off (set in My Cards): no fingerprint, pay immediately.
        if (!Store.isSecurityEnabled(this)) {
            executePay(merchant, amount);
            return;
        }

        int auth = BiometricManager.Authenticators.BIOMETRIC_WEAK
                | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        BiometricManager bm = BiometricManager.from(this);
        if (bm.canAuthenticate(auth) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Fall back to the device PIN/pattern, but never skip the check
            // silently: Security is on, so the payment must be authenticated.
            if (bm.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    == BiometricManager.BIOMETRIC_SUCCESS) {
                auth = BiometricManager.Authenticators.DEVICE_CREDENTIAL;
            } else {
                Toast.makeText(this,
                        "Set up a fingerprint or screen lock to pay.",
                        Toast.LENGTH_LONG).show();
                return;
            }
        }

        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(
                            @NonNull BiometricPrompt.AuthenticationResult result) {
                        executePay(merchant, amount);
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        Toast.makeText(GooptionActivity.this, "Payment cancelled", Toast.LENGTH_SHORT).show();
                    }
                });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Confirm Gooption payment")
                .setSubtitle("Pay " + Store.rupeesWithPaise(amount) + " to " + merchant)
                .setAllowedAuthenticators(auth)
                .build();
        prompt.authenticate(info);
    }

    private void executePay(final String merchant, final double amount) {
        if (paying || isFinishing() || isDestroyed()) return;
        paying = true;
        btnPay.setEnabled(false);
        btnPay.setText("Processing payment...");
        tvStatus.setText("Paying " + Store.rupeesWithPaise(amount) + " to " + merchant + "...");
        tvStatus.setTextColor(getColor(R.color.purple_light));

        if (currentClientRequestId == null || currentClientRequestId.isEmpty()) {
            currentClientRequestId = "GOOP-" + System.currentTimeMillis();
        }
        final String clientRequestId = currentClientRequestId;
        final String tagId = currentTagId == null || currentTagId.isEmpty() ? null : currentTagId;
        final Context app = getApplicationContext();

        Sync.io(() -> {
            try {
                ApiModels.GooptionPayRequest request = new ApiModels.GooptionPayRequest();
                request.merchant = merchant;
                request.amount = amount;
                request.tagId = tagId;
                request.clientRequestId = clientRequestId;
                final Response<ApiModels.GooptionPayResponse> response =
                        Api.service(app).payWithGooption(request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    final ApiModels.GooptionPayResponse body = response.body();
                    Api.onMain(() -> onPaySuccess(body, amount, merchant));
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

    private void onPaySuccess(ApiModels.GooptionPayResponse body, double requestAmount,
                              String requestMerchant) {
        paying = false;
        double paidAmount = body.amount > 0 ? body.amount : requestAmount;
        String paidTo = body.merchant == null || body.merchant.isEmpty()
                ? requestMerchant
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
        updatePayButton();
        tvStatus.setText("Payment failed: " + message);
        tvStatus.setTextColor(0xFFFFC857);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String text(EditText field) {
        return field == null || field.getText() == null ? "" : field.getText().toString().trim();
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        focused.clearFocus();
    }
}
