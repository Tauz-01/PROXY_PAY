package com.proxipay.app;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;

import retrofit2.Response;

/**
 * "My Cards": shows the customer's NFC cards registered by ProxiPay terminals
 * (GET /api/cards) and lets the customer enable/disable, rename or delete them.
 *
 * <p>The customer app never registers cards itself and never stores terminal
 * keys. Registration happens at the terminal: the customer creates a single-use
 * tap token on the Pay screen and taps the card on the terminal.
 */
public class CardsActivity extends AppCompatActivity implements CardsAdapter.Listener {

    private static final String EMPTY_MESSAGE =
            "No registered cards yet. Tap your card at a ProxiPay terminal to register it.";

    private RecyclerView rvCards;
    private CardsAdapter adapter;
    private View stateBox;
    private ProgressBar progress;
    private TextView tvState, tvBanner, tvBalance;
    private MaterialButton btnRetry, btnRefresh;

    private List<ApiModels.RegisteredCard> cards = new ArrayList<>();
    private double walletBalance = 0.0;
    private int loadGeneration = 0;
    private boolean loading = false;
    private boolean actionInFlight = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_cards);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        stateBox = findViewById(R.id.stateBox);
        progress = findViewById(R.id.progress);
        tvState = findViewById(R.id.tvState);
        tvBanner = findViewById(R.id.tvBanner);
        tvBalance = findViewById(R.id.tvBalance);
        btnRetry = findViewById(R.id.btnRetry);
        btnRefresh = findViewById(R.id.btnRefresh);
        rvCards = findViewById(R.id.rvCards);

        walletBalance = Store.getBalance(this);
        renderBalance();

        rvCards.setLayoutManager(new LinearLayoutManager(this));
        adapter = new CardsAdapter(this);
        adapter.setBalance(walletBalance);
        rvCards.setAdapter(adapter);

        btnRetry.setOnClickListener(v -> loadCards());
        btnRefresh.setOnClickListener(v -> {
            if (!loading && !actionInFlight) loadCards();
        });

        setupSecurityToggle();

        // Show the last cached list immediately; onResume() refreshes from backend.
        cards = Store.getCards(this);
        if (!cards.isEmpty()) {
            renderCards();
        } else {
            showLoadingState();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A card is registered externally at a terminal, so always refresh when
        // returning to this screen.
        if (!actionInFlight) loadCards();
    }

    // ---------- security toggle ----------

    private void setupSecurityToggle() {
        final MaterialSwitch switchSecurity = findViewById(R.id.switchSecurity);
        final TextView tvSecurityState = findViewById(R.id.tvSecurityState);
        final View rowSecurity = findViewById(R.id.rowSecurity);
        if (switchSecurity == null || tvSecurityState == null) return;

        boolean enabled = Store.isSecurityEnabled(this);
        switchSecurity.setChecked(enabled);
        renderSecurityState(tvSecurityState, enabled);
        switchSecurity.setOnCheckedChangeListener((button, checked) -> {
            Store.setSecurityEnabled(this, checked);
            renderSecurityState(tvSecurityState, checked);
            Toast.makeText(this,
                    checked
                            ? "Security on: fingerprint required"
                            : "Security off: NFC payments are charged immediately",
                    Toast.LENGTH_SHORT).show();
        });
        if (rowSecurity != null) {
            rowSecurity.setOnClickListener(v -> switchSecurity.toggle());
        }
    }

    private void renderSecurityState(TextView view, boolean enabled) {
        if (view == null) return;
        view.setText(enabled
                ? "Fingerprint required before paying"
                : "Off \u2014 NFC payments are charged immediately");
        view.setTextColor(getColor(enabled ? R.color.text_secondary : R.color.red));
    }

    // ---------- loading ----------

    private void showLoadingState() {
        rvCards.setVisibility(View.GONE);
        stateBox.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        tvState.setText("Loading cards...");
        btnRetry.setVisibility(View.GONE);
    }

    private void loadCards() {
        final int generation = ++loadGeneration;
        loading = true;
        tvBanner.setVisibility(View.GONE);
        updateActionState();

        if (cards == null) cards = new ArrayList<>();
        if (cards.isEmpty()) showLoadingState();

        final Context app = getApplicationContext();
        Sync.io(() -> {
            // Fetch the shared wallet amount shown on this screen and each card.
            Double fetchedBalance = null;
            try {
                Response<ApiModels.Wallet> walletResponse =
                        Api.service(app).wallet().execute();
                if (walletResponse.isSuccessful() && walletResponse.body() != null) {
                    ApiModels.Wallet wallet = walletResponse.body();
                    fetchedBalance = wallet.balance;
                    Store.setWallet(app, Math.round(wallet.balance),
                            wallet.blocked, Math.round(wallet.dailyLimit));
                }
            } catch (Exception ignored) {
                // Keep the cached balance if the wallet request fails.
            }
            final Double freshBalance = fetchedBalance;
            try {
                Response<List<ApiModels.RegisteredCard>> response =
                        Api.service(app).cards().execute();
                if (response.isSuccessful() && response.body() != null) {
                    final List<ApiModels.RegisteredCard> fresh = response.body();
                    Store.saveCards(app, fresh);
                    Api.onMain(() -> {
                        if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                        loading = false;
                        applyFetchedBalance(freshBalance);
                        cards = new ArrayList<>(fresh);
                        tvBanner.setVisibility(View.GONE);
                        renderCards();
                    });
                } else {
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> {
                        if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                        loading = false;
                        applyFetchedBalance(freshBalance);
                        onLoadFailed(message);
                    });
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> {
                    if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                    loading = false;
                    applyFetchedBalance(freshBalance);
                    onLoadFailed(message);
                });
            }
        });
    }

    private void applyFetchedBalance(Double freshBalance) {
        if (freshBalance == null) return;
        walletBalance = freshBalance;
        if (adapter != null) adapter.setBalance(walletBalance);
        renderBalance();
    }

    private void renderBalance() {
        if (tvBalance != null) {
            tvBalance.setText(Store.rupeesWithPaise(walletBalance));
        }
    }

    private void onLoadFailed(String message) {
        if (cards != null && !cards.isEmpty()) {
            // Offline/error: keep showing cached cards with a clear banner.
            renderCards();
            tvBanner.setText("Couldn't refresh: " + message + " Showing saved cards.");
            tvBanner.setVisibility(View.VISIBLE);
            updateActionState();
        } else {
            adapter.setCards(new ArrayList<>());
            rvCards.setVisibility(View.GONE);
            stateBox.setVisibility(View.VISIBLE);
            progress.setVisibility(View.GONE);
            tvState.setText("Couldn't load cards.\n" + message);
            btnRetry.setVisibility(View.VISIBLE);
            updateActionState();
        }
    }

    private void renderCards() {
        if (cards == null) cards = new ArrayList<>();
        if (cards.isEmpty()) {
            adapter.setCards(cards);
            rvCards.setVisibility(View.GONE);
            stateBox.setVisibility(View.VISIBLE);
            progress.setVisibility(View.GONE);
            tvState.setText(EMPTY_MESSAGE);
            btnRetry.setVisibility(View.GONE);
        } else {
            stateBox.setVisibility(View.GONE);
            rvCards.setVisibility(View.VISIBLE);
            adapter.setCards(cards);
        }
        updateActionState();
    }

    private void updateActionState() {
        boolean enabled = !loading && !actionInFlight;
        if (adapter != null) adapter.setActionsEnabled(enabled);
        if (btnRefresh != null) btnRefresh.setEnabled(enabled);
    }

    private void setActionInFlight(boolean busy) {
        actionInFlight = busy;
        updateActionState();
    }

    // ---------- card actions ----------

    @Override
    public void onToggle(ApiModels.RegisteredCard card, boolean makeActive) {
        if (actionInFlight || loading || card == null || card.id == null) return;
        setActionInFlight(true);
        final Context app = getApplicationContext();
        final String cardId = card.id;

        Sync.io(() -> {
            try {
                ApiModels.UpdateCardRequest request = new ApiModels.UpdateCardRequest();
                request.active = makeActive;
                Response<ApiModels.RegisteredCard> response =
                        Api.service(app).updateCard(cardId, request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    final ApiModels.RegisteredCard updated = response.body();
                    final boolean nowActive = Boolean.TRUE.equals(updated.active);
                    Api.onMain(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        applyUpdatedCard(updated);
                        setActionInFlight(false);
                        Toast.makeText(this, nowActive ? "Card enabled" : "Card disabled",
                                Toast.LENGTH_SHORT).show();
                    });
                } else {
                    final int code = response.code();
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> handleActionFailure(code, message, "Couldn't update card"));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> handleActionFailure(0, message, "Couldn't update card"));
            }
        });
    }

    @Override
    public void onRename(ApiModels.RegisteredCard card) {
        if (actionInFlight || loading || card == null || card.id == null) return;
        showRenameDialog(card);
    }

    @Override
    public void onDelete(ApiModels.RegisteredCard card) {
        if (actionInFlight || loading || card == null || card.id == null) return;
        String label = card.label == null ? "" : card.label.trim();
        if (label.isEmpty()) label = "NFC Card";
        String uid = card.uid == null || card.uid.isEmpty() ? "" : " (" + card.uid + ")";

        new MaterialAlertDialogBuilder(this)
                .setTitle("Delete card?")
                .setMessage("Remove \"" + label + "\"" + uid + " from your account? "
                        + "You can register it again by tapping it at a ProxiPay terminal.")
                .setPositiveButton("Delete", (d, w) -> deleteCard(card))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showRenameDialog(final ApiModels.RegisteredCard card) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setHint("Card label");
        input.setText(card.label == null ? "" : card.label);
        input.setSelection(input.getText().length());

        FrameLayout wrap = new FrameLayout(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Edit card details")
                .setView(wrap)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();

        dialog.setOnShowListener(d -> {
            final Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            String initial = input.getText() == null ? "" : input.getText().toString().trim();
            save.setEnabled(!initial.isEmpty() && initial.length() <= 80);

            input.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    String trimmed = s == null ? "" : s.toString().trim();
                    if (trimmed.length() > 80) {
                        input.setError("Label must be 80 characters or fewer");
                        save.setEnabled(false);
                    } else {
                        input.setError(null);
                        save.setEnabled(!trimmed.isEmpty());
                    }
                }
            });

            save.setOnClickListener(v -> {
                String label = input.getText() == null ? "" : input.getText().toString().trim();
                if (label.isEmpty() || label.length() > 80) return;
                dialog.dismiss();
                renameCard(card, label);
            });
        });
        dialog.show();
    }

    private void renameCard(final ApiModels.RegisteredCard card, String label) {
        if (actionInFlight || card == null || card.id == null) return;
        setActionInFlight(true);
        final Context app = getApplicationContext();
        final String cardId = card.id;

        Sync.io(() -> {
            try {
                ApiModels.UpdateCardRequest request = new ApiModels.UpdateCardRequest(null, label);
                Response<ApiModels.RegisteredCard> response =
                        Api.service(app).updateCard(cardId, request).execute();
                if (response.isSuccessful() && response.body() != null) {
                    final ApiModels.RegisteredCard updated = response.body();
                    Api.onMain(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        applyUpdatedCard(updated);
                        setActionInFlight(false);
                        Toast.makeText(this, "Card renamed", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    final int code = response.code();
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> handleActionFailure(code, message, "Couldn't rename card"));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> handleActionFailure(0, message, "Couldn't rename card"));
            }
        });
    }

    private void deleteCard(final ApiModels.RegisteredCard card) {
        if (actionInFlight || card == null || card.id == null) return;
        setActionInFlight(true);
        final Context app = getApplicationContext();
        final String cardId = card.id;

        Sync.io(() -> {
            try {
                Response<Void> response = Api.service(app).deleteCard(cardId).execute();
                if (response.isSuccessful()) {
                    // 204 No Content: nothing to parse; drop the row locally.
                    Api.onMain(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        removeCardLocally(cardId);
                        setActionInFlight(false);
                        Toast.makeText(this, "Card deleted", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    final int code = response.code();
                    final String message = Sync.httpError(response);
                    Api.onMain(() -> handleActionFailure(code, message, "Couldn't delete card"));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, app);
                Api.onMain(() -> handleActionFailure(0, message, "Couldn't delete card"));
            }
        });
    }

    private void handleActionFailure(int code, String message, String prefix) {
        if (isFinishing() || isDestroyed()) return;
        setActionInFlight(false);
        if (code == 404) {
            Toast.makeText(this, "Card not found", Toast.LENGTH_LONG).show();
            loadCards();
        } else {
            // Re-render so a flipped switch goes back to the saved state.
            if (cards != null && !cards.isEmpty()) renderCards();
            Toast.makeText(this, prefix + ": " + message, Toast.LENGTH_LONG).show();
        }
    }

    private void applyUpdatedCard(ApiModels.RegisteredCard updated) {
        if (cards == null) cards = new ArrayList<>();
        boolean replaced = false;
        if (updated.id != null) {
            for (int i = 0; i < cards.size(); i++) {
                if (updated.id.equals(cards.get(i).id)) {
                    cards.set(i, updated);
                    replaced = true;
                    break;
                }
            }
        }
        if (!replaced) cards.add(0, updated);
        Store.saveCards(this, cards);
        renderCards();
    }

    private void removeCardLocally(String cardId) {
        if (cards == null) cards = new ArrayList<>();
        for (int i = cards.size() - 1; i >= 0; i--) {
            ApiModels.RegisteredCard c = cards.get(i);
            if (c != null && cardId.equals(c.id)) cards.remove(i);
        }
        Store.saveCards(this, cards);
        renderCards();
    }
}
