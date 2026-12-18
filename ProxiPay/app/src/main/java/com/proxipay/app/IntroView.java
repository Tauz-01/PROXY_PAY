package com.proxipay.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.Random;

/**
 * Welcome animation (screen 1):
 * a glowing star streaks in from the LEFT, sweeps over the top to the RIGHT and curves DOWN
 * into the card position, bursts, a golden crescent glows on the right, the card pops out,
 * spins in 3D and settles tilted. Then "Tap & Pay" + tagline fade in.
 */
public class IntroView extends View {

    public interface Listener {
        void onBurst();
        void onFlipDone();
        void onDone();
    }

    // timeline (0..1 of total duration)
    private static final float T_FLIGHT_END = 0.30f;
    private static final float T_POP_END = 0.42f;
    private static final float T_FLIP_START = 0.38f;
    private static final float T_FLIP_END = 0.80f;
    private static final long DURATION = 6000;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path clip = new Path();
    private final Camera camera = new Camera();
    private final Matrix matrix = new Matrix();
    private final RectF rect = new RectF();
    private final Random rnd = new Random(11);

    private static final int[] PALETTE = {0xFFFFFFFF, 0xFFFFD54F, 0xFFFF4D9E, 0xFFB388FF, 0xFF7DF9FF};
    private static final int N = 36;
    private final float[] pAngle = new float[N];
    private final float[] pSpeed = new float[N];
    private final float[] pSize = new float[N];
    private final int[] pColor = new int[N];

    private static final int STARS = 50;
    private final float[] sx = new float[STARS], sy = new float[STARS], sp = new float[STARS], sr = new float[STARS];

    // sparkles that sit around the crescent (angle in degrees, radius multiplier)
    private static final float[] SP_ANG = {-66f, -44f, -20f, 6f, 30f, 54f, 74f};
    private static final float[] SP_OFF = {1.10f, 0.94f, 1.08f, 1.12f, 0.95f, 1.09f, 1.00f};

    private ValueAnimator anim;
    private Listener listener;
    private float t = 0f;
    private boolean burstFired, flipFired;
    private int w, h;
    private Shader bgShader;
    private float cardW, cardH, cx, cy;

    public IntroView(Context c) { super(c); init(); }
    public IntroView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        setLayerType(LAYER_TYPE_HARDWARE, null);
        for (int i = 0; i < N; i++) {
            pAngle[i] = (float) (i * 2 * Math.PI / N + rnd.nextFloat() * 0.18f);
            pSpeed[i] = 0.35f + rnd.nextFloat() * 0.75f;
            pSize[i] = 3f + rnd.nextFloat() * 6f;
            pColor[i] = PALETTE[rnd.nextInt(PALETTE.length)];
        }
        for (int i = 0; i < STARS; i++) {
            sx[i] = rnd.nextFloat();
            sy[i] = rnd.nextFloat();
            sp[i] = rnd.nextFloat() * 6.28f;
            sr[i] = 0.8f + rnd.nextFloat() * 1.8f;
        }
    }

    public void setListener(Listener l) { listener = l; }

    public void start() {
        if (anim != null) anim.cancel();
        burstFired = false;
        flipFired = false;
        t = 0f;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(DURATION);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            t = (float) a.getAnimatedValue();
            if (!burstFired && t >= T_FLIGHT_END) { burstFired = true; if (listener != null) listener.onBurst(); }
            if (!flipFired && t >= T_FLIP_END) { flipFired = true; if (listener != null) listener.onFlipDone(); }
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (t >= 0.999f && listener != null) listener.onDone();
            }
        });
        anim.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (anim != null) anim.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int nw, int nh, int ow, int oh) {
        w = nw;
        h = nh;
        bgShader = new LinearGradient(0, 0, 0, h,
                new int[]{0xFF070312, 0xFF1A0A3D, 0xFF0A0420},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        cardW = Math.min(w * 0.58f, h * 0.30f);
        cardH = cardW * 0.63f;
        cx = w / 2f;
        cy = h * 0.58f;
    }

    // ---------- helpers ----------
    private static float clamp(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
    private static float seg(float v, float a, float b) { return clamp((v - a) / (b - a)); }
    private static float easeOut(float x) { return 1f - (1f - x) * (1f - x) * (1f - x); }
    private static float easeInOut(float x) {
        return x < 0.5f ? 4 * x * x * x : 1f - (float) Math.pow(-2 * x + 2, 3) / 2f;
    }
    private static float easeOutBack(float x) {
        float c1 = 1.8f, c3 = c1 + 1f;
        return 1f + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);
    }

    private int alpha(int color, float a) {
        return ((int) (255 * clamp(a)) << 24) | (color & 0x00FFFFFF);
    }

    // ---------- main draw ----------
    @Override protected void onDraw(Canvas c) {
        if (w == 0) return;

        p.reset();
        p.setAntiAlias(true);
        p.setShader(bgShader);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        drawTwinkles(c);

        float flight = seg(t, 0f, T_FLIGHT_END);
        float burst = seg(t, T_FLIGHT_END, T_FLIGHT_END + 0.22f);
        float pop = seg(t, T_FLIGHT_END, T_POP_END);
        float flip = seg(t, T_FLIP_START, T_FLIP_END);

        // purple glow behind the card
        if (pop > 0) {
            float gr = cardW * (0.95f + 0.05f * (float) Math.sin(t * 16));
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, gr,
                    new int[]{alpha(0xFF8A4DFF, 0.50f * pop), alpha(0xFF4B1FA8, 0.18f * pop), 0x00000000},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, gr, p);
            p.setShader(null);
        }

        if (pop > 0) drawCrescent(c, seg(t, T_FLIGHT_END, T_FLIGHT_END + 0.12f));
        if (flight < 1f) drawStarFlight(c, flight);
        if (pop > 0) drawCard(c, pop, flip);
        if (burst > 0 && burst < 1f) drawBurst(c, burst);
        if (pop > 0) drawSparkles(c, seg(t, T_FLIGHT_END + 0.02f, T_FLIGHT_END + 0.14f));
        drawTexts(c);
    }

    private void drawTwinkles(Canvas c) {
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS; i++) {
            float a = 0.2f + 0.5f * (0.5f + 0.5f * (float) Math.sin(t * 14 + sp[i]));
            p.setColor(alpha(0xFFFFFFFF, a * 0.75f));
            c.drawCircle(sx[i] * w, sy[i] * h, sr[i], p);
        }
    }

    // ---------- star flight: LEFT -> over the top -> RIGHT -> down into the card ----------
    private float bez(float a, float b, float c2, float d, float u) {
        float m = 1f - u;
        return m * m * m * a + 3 * m * m * u * b + 3 * m * u * u * c2 + u * u * u * d;
    }
    private float bx(float u) { return bez(-0.10f * w, 0.30f * w, 1.05f * w, cx, u); }
    private float by(float u) { return bez(h * 0.34f, h * 0.06f, h * 0.30f, cy, u); }

    private void drawStarFlight(Canvas c, float f) {
        float u = (float) Math.pow(f, 1.2);
        float fade = 1f - seg(f, 0.94f, 1f);

        // comet trail
        p.setStyle(Paint.Style.FILL);
        for (int k = 40; k >= 1; k--) {
            float uk = Math.max(0f, u - k * 0.011f);
            float a = 1f - k / 41f;
            float r = Math.max(1.2f, cardW * 0.055f * a);
            p.setColor(alpha(k % 3 == 0 ? 0xFFFFD27D : (k % 3 == 1 ? 0xFFFFFFFF : 0xFFB388FF), a * 0.65f * fade));
            c.drawCircle(bx(uk), by(uk), r, p);
        }

        float x = bx(u), y = by(u), r = cardW * 0.10f;
        // glow
        p.setShader(new RadialGradient(x, y, r * 3.2f,
                new int[]{alpha(0xFFFFFFFF, 0.95f * fade), alpha(0xFFFFC66B, 0.40f * fade), 0x00000000},
                new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r * 3.2f, p);
        p.setShader(null);
        // 4-point sparkle head
        c.save();
        c.rotate(t * 500f, x, y);
        starPath(x, y, r * 1.5f, r * 0.28f);
        p.setColor(alpha(0xFFFFFFFF, fade));
        c.drawPath(path, p);
        c.restore();
    }

    // 8 vertices alternating outer/inner -> a 4-point star
    private void starPath(float x, float y, float outer, float inner) {
        path.reset();
        for (int i = 0; i < 8; i++) {
            float r = (i % 2 == 0) ? outer : inner;
            double ang = Math.PI / 4 * i - Math.PI / 2;
            float px = x + (float) Math.cos(ang) * r, py = y + (float) Math.sin(ang) * r;
            if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
        }
        path.close();
    }

    // ---------- glowing golden crescent on the right of the card ----------
    private void drawCrescent(Canvas c, float a) {
        if (a <= 0) return;
        float ccx = cx - cardW * 0.12f;
        float ccy = cy;
        float R = cardW * 0.66f;
        float sway = (float) Math.sin(t * 12) * 2f;
        float a0 = -70f + sway, sweep = 140f;
        int S = 34;
        float segA = sweep / S;
        rect.set(ccx - R, ccy - R, ccx + R, ccy + R);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);

        float[] widths = {cardW * 0.070f, cardW * 0.030f, cardW * 0.010f};
        float[] alphas = {0.16f, 0.35f, 1.00f};
        int[] colors = {0xFFFFB347, 0xFFFFE0A0, 0xFFFFFFFF};
        for (int pass = 0; pass < 3; pass++) {
            for (int i = 0; i < S; i++) {
                float k = (i + 0.5f) / S;
                float taper = (float) Math.pow(Math.sin(Math.PI * k), 0.9);
                p.setStrokeWidth(Math.max(0.8f, widths[pass] * taper));
                p.setColor(alpha(colors[pass], alphas[pass] * taper * a));
                c.drawArc(rect, a0 + i * segA, segA + 0.8f, false, p);
            }
        }
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawSparkles(Canvas c, float a) {
        if (a <= 0) return;
        float ccx = cx - cardW * 0.12f;
        float R = cardW * 0.66f;
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < SP_ANG.length; i++) {
            double ang = Math.toRadians(SP_ANG[i]);
            float x = ccx + (float) Math.cos(ang) * R * SP_OFF[i];
            float y = cy + (float) Math.sin(ang) * R * SP_OFF[i];
            float tw = 0.5f + 0.5f * (float) Math.sin(t * 30 + i * 1.7f);
            float s = cardW * (0.015f + 0.030f * tw);
            starPath(x, y, s * 1.6f, s * 0.30f);
            p.setColor(alpha(i % 2 == 0 ? 0xFFFFFFFF : 0xFFFFD27D, (0.4f + 0.6f * tw) * a));
            c.drawPath(path, p);
        }
    }

    // ---------- burst when the star hits ----------
    private void drawBurst(Canvas c, float b) {
        float e = easeOut(b);
        float fl = 1f - seg(b, 0f, 0.25f);
        if (fl > 0) {
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, cardW * 0.8f,
                    new int[]{alpha(0xFFFFFFFF, fl), 0x00000000}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, cardW * 0.8f, p);
            p.setShader(null);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6f * (1f - b) + 1f);
        p.setColor(alpha(0xFFD1B8FF, 1f - b));
        c.drawCircle(cx, cy, e * w * 0.55f, p);

        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < N; i++) {
            float d = e * pSpeed[i] * w * 0.5f;
            float px = cx + (float) Math.cos(pAngle[i]) * d;
            float py = cy + (float) Math.sin(pAngle[i]) * d + b * b * 40f;
            p.setColor(alpha(pColor[i], 1f - b));
            if (i % 3 == 0) {
                starPath(px, py, pSize[i] * 1.8f * (1f - b * 0.5f), pSize[i] * 0.5f);
                c.drawPath(path, p);
            } else {
                c.drawCircle(px, py, pSize[i] * (1f - b * 0.6f), p);
            }
        }
    }

    // ---------- 3D spinning card ----------
    private void drawCard(Canvas c, float pop, float flip) {
        float scale = easeOutBack(pop);
        float e = easeInOut(flip);
        // starts showing the back, spins 1.5 turns and lands on the front at -22 deg (tilted)
        float angle = 180f + 518f * e;
        float tiltX = 12f * e + 10f * (float) Math.sin(flip * Math.PI);
        float tiltZ = -7f * e;
        float bobAmp = seg(t, T_FLIP_END, T_FLIP_END + 0.06f);
        float bob = (float) Math.sin(t * 20) * cardH * 0.02f * bobAmp;

        c.save();
        c.translate(cx, cy + bob);
        c.scale(scale, scale);

        camera.save();
        camera.setLocation(0, 0, -(w * 1.8f / 72f));
        camera.rotateY(angle);
        camera.rotateX(tiltX);
        camera.rotateZ(tiltZ);
        camera.getMatrix(matrix);
        camera.restore();
        c.concat(matrix);

        boolean front = Math.cos(Math.toRadians(angle)) > 0;
        if (!front) c.scale(-1f, 1f);

        rect.set(-cardW / 2, -cardH / 2, cardW / 2, cardH / 2);
        float rad = cardH * 0.10f;

        p.setStyle(Paint.Style.FILL);
        if (front) {
            p.setShader(new LinearGradient(-cardW / 2, -cardH / 2, cardW / 2, cardH / 2,
                    0xFF7B47F0, 0xFF2A0F6B, Shader.TileMode.CLAMP));
        } else {
            p.setShader(new LinearGradient(-cardW / 2, -cardH / 2, cardW / 2, cardH / 2,
                    0xFF3A1D8F, 0xFF140A3A, Shader.TileMode.CLAMP));
        }
        c.drawRoundRect(rect, rad, rad, p);
        p.setShader(null);

        // glossy sheen, clipped to the card
        clip.reset();
        clip.addRoundRect(rect, rad, rad, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        p.setColor(0x22FFFFFF);
        c.drawCircle(cardW * 0.30f, -cardH * 0.40f, cardH * 0.62f, p);
        p.setColor(0x10FFFFFF);
        c.drawCircle(-cardW * 0.35f, cardH * 0.45f, cardH * 0.5f, p);
        c.restore();

        // thin edge highlight
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor(0x44FFFFFF);
        c.drawRoundRect(rect, rad, rad, p);

        if (front) drawFront(c); else drawBack(c);
        c.restore();
    }

    private void drawWaves(Canvas c, float x, float y, float r, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(r * 0.16f);
        p.setColor(color);
        for (int i = 1; i <= 3; i++) {
            rect.set(x - r * i * 0.5f - r * 0.5f, y - r * i * 0.5f, x + r * i * 0.5f - r * 0.5f, y + r * i * 0.5f);
            c.drawArc(rect, -45f, 90f, false, p);
        }
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawFront(Canvas c) {
        float l = -cardW / 2;
        p.setStyle(Paint.Style.FILL);

        // gold chip
        float chipW = cardW * 0.14f, chipH = chipW * 0.80f;
        float chipX = l + cardW * 0.09f, chipY = -cardH * 0.22f;
        rect.set(chipX, chipY, chipX + chipW, chipY + chipH);
        p.setColor(0xFFFFC857);
        c.drawRoundRect(rect, chipH * 0.2f, chipH * 0.2f, p);
        p.setColor(0x88B97800);
        c.drawRect(rect.left, rect.centerY() - 1f, rect.right, rect.centerY() + 1f, p);
        c.drawRect(rect.centerX() - 1f, rect.top, rect.centerX() + 1f, rect.bottom, p);

        // contactless waves (top right)
        drawWaves(c, cardW * 0.30f, -cardH * 0.12f, cardW * 0.055f, 0xEEFFFFFF);

        // faint digits + line
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(cardH * 0.085f);
        p.setColor(0x99FFFFFF);
        c.drawText("5001  0100  5000", l + cardW * 0.09f, cardH * 0.22f, p);
        p.setColor(0x33FFFFFF);
        c.drawRect(l + cardW * 0.09f, cardH * 0.33f, l + cardW * 0.40f, cardH * 0.345f, p);
    }

    private void drawBack(Canvas c) {
        float l = -cardW / 2;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF05030F);
        c.drawRect(l, -cardH * 0.34f, cardW / 2, -cardH * 0.12f, p);

        p.setColor(0x33FFFFFF);
        rect.set(l + cardW * 0.08f, cardH * 0.02f, l + cardW * 0.62f, cardH * 0.17f);
        c.drawRoundRect(rect, 6f, 6f, p);

        drawWaves(c, cardW * 0.26f, cardH * 0.32f, cardW * 0.06f, 0x88FFFFFF);

        p.setStyle(Paint.Style.FILL);
        p.setColor(0x99FFFFFF);
        p.setTextSize(cardH * 0.09f);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        c.drawText("ProxiPay", cardW / 2 - cardW * 0.07f, cardH * 0.40f, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    // ---------- texts + progress ----------
    private void drawTexts(Canvas c) {
        // "Tap & Pay" + subtitle
        float ta = seg(t, 0.70f, 0.86f);
        if (ta > 0) {
            float ty = h * 0.375f + (1f - easeOut(ta)) * 28f;
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);

            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(w * 0.088f);
            p.setLetterSpacing(0.02f);
            p.setShadowLayer(w * 0.03f, 0f, 0f, alpha(0xFFB388FF, 0.75f * ta));
            p.setColor(alpha(0xFFFFFFFF, ta));
            c.drawText("Tap & Pay", cx, ty, p);
            p.clearShadowLayer();

            p.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            p.setTextSize(w * 0.042f);
            p.setLetterSpacing(0.04f);
            p.setColor(alpha(0xFFE6DDFF, ta * 0.92f));
            c.drawText("The Future of Payments", cx, ty + w * 0.095f, p);
            p.setLetterSpacing(0f);
        }

        // bottom tagline + progress
        float fa = seg(t, 0.02f, 0.18f);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(w * 0.038f);
        p.setLetterSpacing(0.03f);
        p.setColor(alpha(0xFFFFFFFF, fa * 0.85f));
        c.drawText("Secured. Fast. Reliable.", cx, h * 0.872f, p);
        p.setLetterSpacing(0f);

        float bw = w * 0.68f, bh = 5f, by0 = h * 0.935f;
        rect.set(cx - bw / 2, by0, cx + bw / 2, by0 + bh);
        p.setColor(alpha(0xFFFFFFFF, 0.14f * fa));
        c.drawRoundRect(rect, bh, bh, p);
        float fill = Math.max(bh, bw * t);
        rect.set(cx - bw / 2, by0, cx - bw / 2 + fill, by0 + bh);
        p.setShader(new LinearGradient(cx - bw / 2, 0, cx + bw / 2, 0, 0xFF7C4DFF, 0xFFB388FF, Shader.TileMode.CLAMP));
        p.setAlpha((int) (255 * fa));
        c.drawRoundRect(rect, bh, bh, p);
        p.setShader(null);
        p.setAlpha(255);
        p.setTextAlign(Paint.Align.LEFT);
    }
}
