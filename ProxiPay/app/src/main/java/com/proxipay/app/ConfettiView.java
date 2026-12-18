package com.proxipay.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.Random;

/** Small confetti burst that falls once when the view is shown. */
public class ConfettiView extends View {
    private static final int N = 46;
    private static final int[] COLORS = {0xFFFFC857, 0xFF7C4DFF, 0xFFFF4D8D, 0xFF3DDC97, 0xFF4DA3FF};

    private final float[] x = new float[N], y0 = new float[N], speed = new float[N],
            size = new float[N], rot = new float[N];
    private final int[] color = new int[N];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float t = 1f;

    public ConfettiView(Context c) {
        super(c);
    }

    public ConfettiView(Context c, AttributeSet a) {
        super(c, a);
    }

    public void start() {
        Random r = new Random();
        float d = getResources().getDisplayMetrics().density;
        for (int i = 0; i < N; i++) {
            x[i] = r.nextFloat();
            y0[i] = -r.nextFloat() * 0.35f;
            speed[i] = 0.7f + r.nextFloat() * 0.9f;
            size[i] = (4 + r.nextFloat() * 6) * d;
            rot[i] = r.nextFloat() * 360f;
            color[i] = COLORS[r.nextInt(COLORS.length)];
        }
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(3200);
        a.setInterpolator(new LinearInterpolator());
        a.addUpdateListener(v -> {
            t = (float) v.getAnimatedValue();
            invalidate();
        });
        a.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (t >= 1f) return;
        float w = getWidth(), h = getHeight();
        for (int i = 0; i < N; i++) {
            float py = (y0[i] + t * speed[i] * 1.2f) * h;
            if (py < 0) continue;
            paint.setColor(color[i]);
            paint.setAlpha((int) (255 * (1f - t * t)));
            canvas.save();
            canvas.rotate(rot[i] + t * 360f, x[i] * w, py);
            canvas.drawRect(x[i] * w - size[i], py - size[i] / 2, x[i] * w + size[i], py + size[i] / 2, paint);
            canvas.restore();
        }
    }
}
