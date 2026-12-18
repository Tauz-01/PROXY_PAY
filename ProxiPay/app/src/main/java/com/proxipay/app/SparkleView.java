package com.proxipay.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Draws a glowing four-point "starlight" that strikes from the left edge to the right edge,
 * then back from the right edge to the left. Also draws a short ray burst for the pop moment.
 */
public class SparkleView extends View {

    public interface Listener {
        void onStrikesFinished();
    }

    private Listener listener;
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path starPath = new Path();

    private float progress = -1f; // 0..1 left to right, 1..2 right to left, -1 hidden
    private float burstT = -1f;
    private float burstX, burstY;

    public SparkleView(Context context) {
        super(context);
        init();
    }

    public SparkleView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        corePaint.setStyle(Paint.Style.FILL);
        corePaint.setColor(Color.WHITE);
        trailPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);
        rayPaint.setStyle(Paint.Style.STROKE);
        rayPaint.setStrokeCap(Paint.Cap.ROUND);
        rayPaint.setStrokeWidth(dp(3));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void startStrikes() {
        ValueAnimator a = ValueAnimator.ofFloat(0f, 2f);
        a.setDuration(2400);
        a.setInterpolator(new LinearInterpolator());
        a.addUpdateListener(v -> {
            progress = (float) v.getAnimatedValue();
            invalidate();
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                progress = -1f;
                invalidate();
                if (listener != null) listener.onStrikesFinished();
            }
        });
        a.start();
    }

    public void burst(float cx, float cy) {
        burstX = cx;
        burstY = cy;
        ValueAnimator b = ValueAnimator.ofFloat(0f, 1f);
        b.setDuration(900);
        b.addUpdateListener(v -> {
            burstT = (float) v.getAnimatedValue();
            invalidate();
        });
        b.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                burstT = -1f;
                invalidate();
            }
        });
        b.start();
    }

    private float[] pos(float p) {
        float w = getWidth();
        float h = getHeight();
        int pass = p < 1f ? 0 : 1;
        float t = Math.min(1f, p - pass);
        float e = (float) (0.5 - 0.5 * Math.cos(Math.PI * t)); // ease in and out
        float wave = (float) Math.sin(t * Math.PI * 2);
        float x, y;
        if (pass == 0) {
            x = -0.08f * w + e * 1.16f * w;
            y = h * 0.30f + wave * h * 0.07f - e * h * 0.04f;
        } else {
            x = 1.08f * w - e * 1.16f * w;
            y = h * 0.58f - wave * h * 0.07f + e * h * 0.04f;
        }
        return new float[]{x, y};
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        if (progress >= 0f) {
            for (int i = 22; i >= 1; i--) {
                float tp = progress - i * 0.014f;
                if (tp < 0f) continue;
                float[] q = pos(tp);
                float f = 1f - i / 23f;
                trailPaint.setColor(Color.argb((int) (150 * f), 179, 156, 255));
                canvas.drawCircle(q[0], q[1], dp(7) * f, trailPaint);
            }
            float[] hp = pos(progress);
            float glowR = dp(48);
            glowPaint.setShader(new RadialGradient(hp[0], hp[1], glowR,
                    new int[]{0xCC9B7BFF, 0x00000000}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(hp[0], hp[1], glowR, glowPaint);
            canvas.save();
            canvas.rotate(progress * 180f, hp[0], hp[1]);
            drawStar(canvas, hp[0], hp[1], dp(24), dp(5));
            canvas.restore();
        }

        if (burstT >= 0f) {
            int rays = 14;
            int alpha = (int) (255 * (1f - burstT));
            rayPaint.setColor(Color.argb(alpha, 255, 150, 200));
            for (int k = 0; k < rays; k++) {
                double ang = k * 2 * Math.PI / rays;
                float r1 = dp(40) + burstT * dp(120);
                float r2 = r1 + dp(28) * (1f - burstT);
                canvas.drawLine(
                        burstX + (float) Math.cos(ang) * r1, burstY + (float) Math.sin(ang) * r1,
                        burstX + (float) Math.cos(ang) * r2, burstY + (float) Math.sin(ang) * r2,
                        rayPaint);
            }
        }
    }

    private void drawStar(Canvas c, float cx, float cy, float r, float inner) {
        starPath.reset();
        starPath.moveTo(cx, cy - r);
        starPath.quadTo(cx + inner, cy - inner, cx + r, cy);
        starPath.quadTo(cx + inner, cy + inner, cx, cy + r);
        starPath.quadTo(cx - inner, cy + inner, cx - r, cy);
        starPath.quadTo(cx - inner, cy - inner, cx, cy - r);
        starPath.close();
        c.drawPath(starPath, corePaint);
    }
}
