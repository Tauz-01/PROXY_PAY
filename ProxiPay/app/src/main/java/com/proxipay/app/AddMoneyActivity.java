package com.proxipay.app;

import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

public class AddMoneyActivity extends AppCompatActivity {

    private static final String[] NAMES = {"Pay with UPI", "PhonePe", "Google Pay", "BHIM UPI", "Paytm"};
    private static final String[] PROVIDERS = {"UPI", "PHONEPE", "GOOGLE_PAY", "BHIM_UPI", "PAYTM"};
    private static final String[] SUBS = {"All UPI apps", "", "", "", ""};
    private static final String[] LETTERS = {"U", "Pe", "G", "B", "Pt"};
    private static final int[] COLORS = {0xFF2E7D32, 0xFF5F259F, 0xFF1A73E8, 0xFFF57C00, 0xFF0086B3};
    private static final String[] CHIP_VALUES = {"50", "100", "150", "200"};

    private TextInputLayout tilAmount;
    private TextInputEditText etAmount;
    private final MaterialButton[] chips = new MaterialButton[4];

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
        Intent i = new Intent(this, FakeUpiActivity.class);
        i.putExtra("method", NAMES[index]);
        i.putExtra("provider", PROVIDERS[index]);
        i.putExtra("amount", amount);
        i.putExtra("color", COLORS[index]);
        startActivity(i);
    }
}
