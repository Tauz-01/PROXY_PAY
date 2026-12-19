package com.proxipay.app;

import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;

/**
 * Launch screen: plays the intro video (res/raw/intro_page.mp4) full screen
 * and then opens Home / SignUp. No animation overlay is used.
 */
public class SplashActivity extends AppCompatActivity {

    private VideoView videoIntro;
    private boolean navigated = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_splash);

        videoIntro = findViewById(R.id.videoIntro);

        Uri videoUri = Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.intro_page);
        videoIntro.setVideoURI(videoUri);

        videoIntro.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                mp.setLooping(false);
                videoIntro.start();
            }
        });

        videoIntro.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                goNext();
            }
        });

        videoIntro.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                // Never leave the user stuck if the video cannot be decoded.
                goNext();
                return true;
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (videoIntro != null && !videoIntro.isPlaying() && !navigated) {
            videoIntro.start();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (videoIntro != null && videoIntro.isPlaying()) {
            videoIntro.pause();
        }
    }

    @Override
    protected void onDestroy() {
        if (videoIntro != null) {
            videoIntro.stopPlayback();
        }
        super.onDestroy();
    }

    private void goNext() {
        if (navigated) return;
        navigated = true;
        boolean hasSession = Store.isLoggedIn(this) && !Store.getToken(this).isEmpty();
        Class<?> next = hasSession ? HomeActivity.class : SignUpActivity.class;
        startActivity(new Intent(this, next));
        finish();
    }
}
