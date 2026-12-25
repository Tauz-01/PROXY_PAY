package com.proxipay.app;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import retrofit2.Response;

public class SignUpActivity extends AppCompatActivity {

    private TextInputLayout tilName, tilPhone, tilAge, tilPassword;
    private TextInputEditText etName, etPhone, etAge, etPassword;
    private MaterialButton btnContinue;
    private TextView tvServer;
    private boolean submitting = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_signup);

        tilName = findViewById(R.id.tilName);
        tilPhone = findViewById(R.id.tilPhone);
        tilAge = findViewById(R.id.tilAge);
        tilPassword = findViewById(R.id.tilPassword);
        etName = findViewById(R.id.etName);
        etPhone = findViewById(R.id.etPhone);
        etAge = findViewById(R.id.etAge);
        etPassword = findViewById(R.id.etPassword);
        btnContinue = findViewById(R.id.btnContinue);
        tvServer = findViewById(R.id.tvServer);
        btnContinue.setOnClickListener(v -> verifyAndContinue());
        tvServer.setOnClickListener(v -> editBackendUrl());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshServerLabel();
        // A recreated activity can restore a disabled "Verifying..." button state even
        // though no request is running in this instance; always put it back to idle
        // after the framework has finished restoring the view hierarchy.
        if (!submitting) btnContinue.post(this::resetButton);
    }

    private void refreshServerLabel() {
        tvServer.setText("Server: " + Store.getBackendUrl(this) + "  (tap to change)");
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
        wrap.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(this)
                .setTitle("Backend server URL")
                .setMessage("Emulator: " + Store.DEFAULT_BACKEND_URL + "\nPhone: http://<PC-LAN-IP>:8080/")
                .setView(wrap)
                .setPositiveButton("Save", (d, w) -> {
                    boolean switched = Store.setBackendUrl(this, input.getText().toString());
                    refreshServerLabel();
                    Toast.makeText(this, switched
                                    ? "Switched to " + Store.getBackendUrl(this) + ". Previous session cleared."
                                    : "Backend: " + Store.getBackendUrl(this),
                            Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void resetButton() {
        btnContinue.setEnabled(true);
        btnContinue.setText("Continue");
    }

    private void verifyAndContinue() {
        if (submitting) return;
        tilName.setError(null);
        tilPhone.setError(null);
        tilAge.setError(null);
        tilPassword.setError(null);

        String name = etName.getText() == null ? "" : etName.getText().toString().trim();
        String phone = etPhone.getText() == null ? "" : etPhone.getText().toString().trim().replaceAll("[^0-9]", "");
        String ageStr = etAge.getText() == null ? "" : etAge.getText().toString().trim();
        String password = etPassword.getText() == null ? "" : etPassword.getText().toString();

        boolean ok = true;
        if (name.length() < 3) {
            tilName.setError("Enter at least 3 characters");
            ok = false;
        }
        if (!phone.matches("[6-9][0-9]{9}")) {
            tilPhone.setError("Enter a valid 10-digit mobile number");
            ok = false;
        }
        int age = 0;
        try {
            age = Integer.parseInt(ageStr);
        } catch (NumberFormatException ignored) {
        }
        if (age < 10 || age > 100) {
            tilAge.setError("Enter a valid age");
            ok = false;
        }
        if (password.length() < 8 || password.length() > 72) {
            tilPassword.setError("Password must be 8-72 characters");
            ok = false;
        }
        if (!ok) return;

        submitting = true;
        btnContinue.setEnabled(false);
        btnContinue.setText("Verifying...");
        final String fName = name, fPhone = phone, fPassword = password;
        final int fAge = age;

        Sync.io(() -> {
            try {
                ApiService api = Api.service(this);

                ApiModels.RegisterRequest register = new ApiModels.RegisterRequest();
                register.name = fName;
                register.phone = fPhone;
                register.age = fAge;
                register.password = fPassword;
                Response<ApiModels.AuthResponse> response = api.register(register).execute();

                // Phone already registered on the backend: treat this as a login.
                if (response.code() == 409) {
                    ApiModels.LoginRequest login = new ApiModels.LoginRequest();
                    login.phone = fPhone;
                    login.password = fPassword;
                    response = api.login(login).execute();
                }

                if (response.isSuccessful() && response.body() != null) {
                    ApiModels.AuthResponse auth = response.body();
                    Sync.applyAuth(this, auth);
                    Api.onMain(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        startActivity(new Intent(this, HomeActivity.class));
                        finish();
                    });
                } else {
                    final String message = Sync.parseError(response);
                    Api.onMain(() -> onError(message));
                }
            } catch (Exception e) {
                final String message = Sync.friendly(e, this);
                Api.onMain(() -> onError(message));
            }
        });
    }

    private void onError(String message) {
        submitting = false;
        android.util.Log.e("ProxiPaySignUp", "SignUp failed: " + message);
        if (isFinishing() || isDestroyed()) return;
        resetButton();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
