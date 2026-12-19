package com.proxipay.app;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

public class HomeActivity extends AppCompatActivity {

    private TextView tvBalance, tvCardNumber, tvCardName, tvBlocked, tvEmptyRecent, tvBlockLabel, tvLimitLabel;
    private View dotBell;
    private RecyclerView rvRecent;
    private float shownBalance = -1f;
    private boolean syncErrorShown = false;

    private Handler livePollHandler = new Handler(Looper.getMainLooper());
    private Runnable livePollRunnable = new Runnable() {
        @Override
        public void run() {
            Sync.refresh(HomeActivity.this, (online, error) -> {
                if (isFinishing() || isDestroyed()) return;
                if (online) {
                    refresh();
                }
            });
            livePollHandler.postDelayed(this, 1500); // Live poll every 1.5 seconds
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        tvBalance = findViewById(R.id.tvBalance);
        tvCardNumber = findViewById(R.id.tvCardNumber);
        tvCardName = findViewById(R.id.tvCardName);
        tvBlocked = findViewById(R.id.tvBlocked);
        tvEmptyRecent = findViewById(R.id.tvEmptyRecent);
        tvBlockLabel = findViewById(R.id.tvBlockLabel);
        tvLimitLabel = findViewById(R.id.tvLimitLabel);
        dotBell = findViewById(R.id.dotBell);
        rvRecent = findViewById(R.id.rvRecent);
        rvRecent.setLayoutManager(new LinearLayoutManager(this));
        rvRecent.setNestedScrollingEnabled(false);

        findViewById(R.id.btnMenu).setOnClickListener(v -> open(ProfileActivity.class));
        findViewById(R.id.tileProfile).setOnClickListener(v -> open(ProfileActivity.class));
        findViewById(R.id.tileAdd).setOnClickListener(v -> open(AddMoneyActivity.class));
        findViewById(R.id.tilePay).setOnClickListener(v -> open(PayActivity.class));
        findViewById(R.id.rowHowTo).setOnClickListener(v -> open(PayActivity.class));
        findViewById(R.id.rowCards).setOnClickListener(v -> open(CardsActivity.class));
        findViewById(R.id.rowGooption).setOnClickListener(v -> open(GooptionActivity.class));
        findViewById(R.id.tileHistory).setOnClickListener(v -> open(HistoryActivity.class));
        findViewById(R.id.tvSeeAll).setOnClickListener(v -> open(HistoryActivity.class));
        findViewById(R.id.btnBell).setOnClickListener(v -> showNotifications());
        findViewById(R.id.tileLimit).setOnClickListener(v -> CardControls.showLimits(this, this::refresh));
        findViewById(R.id.tileBlock).setOnClickListener(v -> CardControls.toggleBlock(this, this::refresh));
    }

    private void open(Class<?> c) {
        startActivity(new Intent(this, c));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        livePollHandler.post(livePollRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        livePollHandler.removeCallbacks(livePollRunnable);
    }

    private void refresh() {
        tvCardNumber.setText(Store.cardNumber(this));
        tvCardName.setText(Store.getName(this).toUpperCase());
        tvBlocked.setVisibility(Store.isBlocked(this) ? View.VISIBLE : View.GONE);
        tvBlockLabel.setText(Store.isBlocked(this) ? "Unblock card" : "Block card");
        tvLimitLabel.setText("Today " + Store.rupees(Store.spentToday(this)) + " of " + Store.rupees(Store.getDailyLimit(this)));

        final float target = Store.getBalance(this);
        if (shownBalance < 0f) {
            tvBalance.setText(Store.rupeesWithPaise(target));
        } else if (shownBalance != target) {
            ValueAnimator a = ValueAnimator.ofFloat(shownBalance, target);
            a.setDuration(1000);
            a.addUpdateListener(v -> tvBalance.setText(Store.rupeesWithPaise((float) v.getAnimatedValue())));
            a.start();
        }
        shownBalance = target;

        List<Store.Txn> all = Store.getTxns(this);
        List<Store.Txn> recent = all.size() > 3 ? all.subList(0, 3) : all;
        rvRecent.setAdapter(new HistoryAdapter(recent));
        tvEmptyRecent.setVisibility(recent.isEmpty() ? View.VISIBLE : View.GONE);
        dotBell.setVisibility(all.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showNotifications() {
        List<Store.Txn> all = Store.getTxns(this);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < all.size() && i < 3; i++) {
            Store.Txn t = all.get(i);
            sb.append("ADD".equals(t.type) ? "+ " : "- ").append(Store.rupees(t.amount))
                    .append("  ").append(t.title).append(" ").append(t.sub).append("\n");
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Notifications")
                .setMessage(all.isEmpty() ? "No new notifications." : sb.toString().trim())
                .setPositiveButton("OK", null)
                .show();
    }
}
