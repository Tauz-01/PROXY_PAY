package com.proxipay.app;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

public class SplashActivity extends AppCompatActivity {

    private IntroView introView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_splash);

        introView = findViewById(R.id.introView);
        introView.setListener(new IntroView.Listener() {
            @Override
            public void onBurst() {}

            @Override
            public void onFlipDone() {}

            @Override
            public void onDone() {
                goNext();
            }
        });

        introView.start();
    }

    private void goNext() {
        boolean hasSession = Store.isLoggedIn(this) && !Store.getToken(this).isEmpty();
        Class<?> next = hasSession ? HomeActivity.class : SignUpActivity.class;
        startActivity(new Intent(this, next));
        finish();
    }
}
