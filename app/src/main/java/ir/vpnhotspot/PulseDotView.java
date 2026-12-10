package ir.vpnhotspot;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Glowing status dot with an expanding pulse ring while sharing is active. */
public final class PulseDotView extends View {

    private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator animator;
    private float pulse = 1f;
    private int color = 0xFF64748B;
    private boolean active;

    public PulseDotView(Context context) {
        this(context, null);
    }

    public PulseDotView(Context context, AttributeSet attrs) {
        super(context, attrs);
        ring.setStyle(Paint.Style.STROKE);
    }

    public void setState(int color, boolean active) {
        this.color = color;
        this.active = active;
        if (active && animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(1800);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                pulse = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else if (!active && animator != null) {
            animator.cancel();
            animator = null;
            pulse = 1f;
        }
        invalidate();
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
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float radius = Math.min(cx, cy);
        halo.setShader(new RadialGradient(cx, cy, radius,
                new int[]{withAlpha(color, 120), withAlpha(color, 0)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius, halo);
        if (active) {
            float ringRadius = radius * (0.35f + pulse * 0.6f);
            ring.setColor(withAlpha(color, (int) (180 * (1f - pulse))));
            ring.setStrokeWidth(radius * 0.08f);
            canvas.drawCircle(cx, cy, ringRadius, ring);
        }
        core.setColor(color);
        canvas.drawCircle(cx, cy, radius * 0.30f, core);
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}

/** Thin gradient divider with faded ends. */
final class GradientDivider extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    GradientDivider(Context context) {
        super(context);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        paint.setShader(new android.graphics.LinearGradient(0, 0, getWidth(), 0,
                new int[]{0x001E293B, 0x661E293B, 0x001E293B}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, getHeight() / 2f - 1f, getWidth(), getHeight() / 2f + 1f, paint);
    }
}
