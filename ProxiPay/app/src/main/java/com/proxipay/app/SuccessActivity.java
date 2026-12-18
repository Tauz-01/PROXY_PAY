package com.proxipay.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.animation.OvershootInterpolator;
import android.view.View;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

public class SuccessActivity extends AppCompatActivity {

    /** Tap payments return to Home automatically after showing the result. */
    private static final long PAY_AUTO_HOME_MS = 5000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean navigated = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_success);

        boolean pay = "PAY".equals(getIntent().getStringExtra("mode"));
        long amount = getIntent().getLongExtra("amount", 0L);
        String detail = getIntent().getStringExtra("detail");

        ((TextView) findViewById(R.id.tvTitle)).setText(pay ? "Payment Successful!" : "Money Added Successfully!");
        ((TextView) findViewById(R.id.tvAmount)).setText(Store.rupeesWithPaise(amount));
        ((TextView) findViewById(R.id.tvSub)).setText(pay
                ? "paid to " + (detail == null ? "merchant" : detail)
                : "has been added to your wallet");
        ((TextView) findViewById(R.id.tvBalLabel)).setText(pay ? "Remaining balance" : "Updated balance");
        ((TextView) findViewById(R.id.tvBalance)).setText(Store.rupeesWithPaise(Store.getBalance(this)));

        findViewById(R.id.btnHome).setOnClickListener(v -> goHome());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                goHome();
            }
        });

        View check = findViewById(R.id.checkCircle);
        check.setScaleX(0f);
        check.setScaleY(0f);
        check.animate().scaleX(1f).scaleY(1f).setDuration(600)
                .setInterpolator(new OvershootInterpolator(2f)).start();
        ((ConfettiView) findViewById(R.id.confetti)).start();
        buzz();

        if (pay) {
            handler.postDelayed(this::goHome, PAY_AUTO_HOME_MS);
        }
    }

    private void buzz() {
        try {
            Vibrator vb = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vb != null) vb.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {
        }
    }

    private void goHome() {
        if (navigated || isFinishing() || isDestroyed()) return;
        navigated = true;
        handler.removeCallbacksAndMessages(null);
        Intent home = new Intent(this, HomeActivity.class);
        home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(home);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
