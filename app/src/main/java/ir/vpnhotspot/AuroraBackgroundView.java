package ir.vpnhotspot;

import android.animation.TimeAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import java.util.Random;

/**
 * Animated background: soft aurora blobs drifting over a dark gradient, plus
 * a few rising particles. It is a small ambient canvas, not a video, so it
 * costs nothing when the activity is in the background.
 */
public final class AuroraBackgroundView extends View {

    private static final int COLOR_TEAL = 0xFF2DD4BF;
    private static final int COLOR_BLUE = 0xFF3B82F6;
    private static final int COLOR_VIOLET = 0xFFA855F7;
    private static final int COLOR_DEEP = 0xFF0B1020;

    private final Paint blob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint particle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final Orb[] orbs = {
            new Orb(COLOR_TEAL, 0.30f, 0.16f, 0.34f, 0.42f, 0.00017f),
            new Orb(COLOR_BLUE, 0.78f, 0.30f, 0.40f, -0.36f, 0.00013f),
            new Orb(COLOR_VIOLET, 0.52f, 0.74f, 0.46f, 0.31f, 0.00011f)
    };
    private final float[] speeds = {0.012f, 0.02f, 0.008f, 0.016f};
    private final Random random = new Random(7);
    private final float[] particles = new float[32 * 3];
    private TimeAnimator animator;
    private long startedAt;
    private boolean reduced;

    public AuroraBackgroundView(Context context) {
        this(context, null);
    }

    public AuroraBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        reduced = context.getResources().getBoolean(R.bool.reduce_motion);
        for (int i = 0; i < particles.length; i += 3) {
            particles[i] = random.nextFloat();
            particles[i + 1] = random.nextFloat();
            particles[i + 2] = 0.2f + random.nextFloat() * 0.8f;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (reduced) {
            return;
        }
        startedAt = System.currentTimeMillis();
        animator = new TimeAnimator();
        animator.setTimeListener((animation, total, delta) -> invalidate());
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        base.setShader(new LinearGradient(0, 0, w * 0.4f, h,
                new int[]{COLOR_DEEP, 0xFF0E1630, 0xFF090D1A},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, base);

        float t = (System.currentTimeMillis() - startedAt) / 1000f;
        for (Orb orb : orbs) {
            drawOrb(canvas, orb, w, h, t);
        }
        drawParticles(canvas, w, h, t);
        drawWave(canvas, w, h, t);
    }

    private void drawOrb(Canvas canvas, Orb orb, float w, float h, float t) {
        float cx = (orb.x + (float) Math.sin(t * orb.speedX * 60f + orb.phase) * 0.12f) * w;
        float cy = (orb.y + (float) Math.cos(t * orb.speedX * 45f + orb.phase) * 0.10f) * h;
        float radius = orb.radius * Math.min(w, h * 0.8f);
        blob.setShader(new RadialGradient(cx, cy, radius,
                new int[]{withAlpha(orb.color, 90), withAlpha(orb.color, 26), Color.TRANSPARENT},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius, blob);
    }

    private void drawParticles(Canvas canvas, float w, float h, float t) {
        for (int i = 0; i < particles.length; i += 3) {
            float x = particles[i] * w;
            float y = h - ((particles[i + 1] * h + t * 18f * particles[i + 2]) % (h + 40f));
            float radius = 0.8f + particles[i + 2] * 1.6f;
            particle.setColor(withAlpha(0xFF7DD3FC, (int) (40 + particles[i + 2] * 90)));
            canvas.drawCircle(x, y, radius, particle);
        }
    }

    private void drawWave(Canvas canvas, float w, float h, float t) {
        wavePath.reset();
        float amplitude = reduced ? 0f : 14f;
        wavePath.moveTo(0, h * 0.82f);
        for (int x = 0; x <= w; x += (int) (w / 36f) + 1) {
            float offset = (float) Math.sin(x / w * 6.2f + t * 0.5f) * amplitude;
            wavePath.lineTo(x, h * 0.82f + offset);
        }
        wavePath.lineTo(w, h);
        wavePath.lineTo(0, h);
        wavePath.close();
        wave.setShader(new LinearGradient(0, h * 0.8f, 0, h,
                new int[]{0x000F766E, 0x3314B8A6, 0x5510B981}, null, Shader.TileMode.CLAMP));
        canvas.drawPath(wavePath, wave);
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static final class Orb {
        final int color;
        final float x;
        final float y;
        final float radius;
        final float phase;
        final float speedX;

        Orb(int color, float x, float y, float radius, float phase, float speedX) {
            this.color = color;
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.phase = phase;
            this.speedX = speedX;
        }
    }
}
