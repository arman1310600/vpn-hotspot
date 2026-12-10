package ir.vpnhotspot;

import android.animation.TimeAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * The little hero picture: phone → tunnel → internet, with packets flowing
 * along the path while sharing is active. Purely decorative, but it makes the
 * state readable at a glance.
 */
public final class TunnelGraphView extends View {

    private static final int TEAL = 0xFF2DD4BF;
    private static final int BLUE = 0xFF38BDF8;
    private static final int VIOLET = 0xFFA855F7;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint node = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint packet = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private TimeAnimator animator;
    private long startedAt;
    private boolean active;
    private boolean reduced;

    public TunnelGraphView(Context context) {
        this(context, null);
    }

    public TunnelGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        reduced = context.getResources().getBoolean(R.bool.reduce_motion);
        line.setStrokeCap(Paint.Cap.ROUND);
        node.setStyle(Paint.Style.STROKE);
        label.setTextSize(sp(10f));
        label.setTextAlign(Paint.Align.CENTER);
    }

    public void setActive(boolean active) {
        this.active = active;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (reduced) {
            return;
        }
        startedAt = System.currentTimeMillis();
        animator = new TimeAnimator();
        animator.setTimeListener((animation, total, delta) -> {
            if (active) {
                invalidate();
            }
        });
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
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        label.setTextSize(Math.max(sp(9f), Math.min(sp(11f), w * 0.033f)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float pad = Math.max(sp(14f), w * 0.03f);
        float radius = Math.min(sp(15f), h * 0.17f);
        float y = h * 0.47f;
        float x1 = pad + radius;
        float x3 = w - pad - radius;
        float x2 = (x1 + x3) / 2f;

        int on = active ? 255 : 90;

        line.setStrokeWidth(sp(2.5f));
        line.setShader(new LinearGradient(x1, y, x2, y,
                new int[]{withAlpha(TEAL, on), withAlpha(BLUE, on)}, null, Shader.TileMode.CLAMP));
        canvas.drawLine(x1 + radius, y, x2 - radius, y, line);
        line.setShader(new LinearGradient(x2, y, x3, y,
                new int[]{withAlpha(BLUE, on), withAlpha(VIOLET, on)}, null, Shader.TileMode.CLAMP));
        canvas.drawLine(x2 + radius, y, x3 - radius, y, line);
        line.setShader(null);

        drawPackets(canvas, x1 + radius, x2 - radius, y, TEAL);
        drawPackets(canvas, x2 + radius, x3 - radius, y, VIOLET);

        drawNode(canvas, x1, y, radius, TEAL, on);
        drawTunnel(canvas, x2, y, radius, on);
        drawNode(canvas, x3, y, radius, VIOLET, on);

        label.setColor(withAlpha(0xFF94A3B8, active ? 255 : 150));
        canvas.drawText(getContext().getString(R.string.graph_guest), x1, y + radius + sp(20f), label);
        canvas.drawText(getContext().getString(R.string.graph_vpn), x2, y + radius + sp(20f), label);
        canvas.drawText(getContext().getString(R.string.graph_net), x3, y + radius + sp(20f), label);
    }

    private void drawNode(Canvas canvas, float cx, float cy, float radius, int color, int alpha) {
        glow.setShader(new RadialGradient(cx, cy, radius * 2.2f,
                new int[]{withAlpha(color, (int) (alpha * 0.35f)), withAlpha(color, 0)},
                null, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius * 2.2f, glow);
        glow.setShader(null);
        nodeFill.setColor(withAlpha(0xFF0B1220, 235));
        canvas.drawCircle(cx, cy, radius, nodeFill);
        node.setStyle(Paint.Style.STROKE);
        node.setStrokeWidth(sp(2f));
        node.setColor(withAlpha(color, alpha));
        canvas.drawCircle(cx, cy, radius, node);
        packet.setColor(withAlpha(color, alpha));
        canvas.drawCircle(cx, cy, radius * 0.34f, packet);
    }

    private void drawTunnel(Canvas canvas, float cx, float cy, float radius, int alpha) {
        glow.setShader(new RadialGradient(cx, cy, radius * 2.4f,
                new int[]{withAlpha(BLUE, (int) (alpha * 0.4f)), withAlpha(BLUE, 0)},
                null, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius * 2.4f, glow);
        glow.setShader(null);
        nodeFill.setColor(withAlpha(0xFF0B1220, 245));
        canvas.drawCircle(cx, cy, radius, nodeFill);
        node.setStyle(Paint.Style.STROKE);
        node.setStrokeWidth(sp(2.2f));
        node.setColor(withAlpha(BLUE, alpha));
        canvas.drawCircle(cx, cy, radius, node);
        node.setStrokeWidth(sp(1.2f));
        node.setColor(withAlpha(BLUE, (int) (alpha * 0.45f)));
        canvas.drawCircle(cx, cy, radius * 1.45f, node);
        packet.setColor(withAlpha(TEAL, alpha));
        android.graphics.Path lock = new android.graphics.Path();
        float s = radius * 0.5f;
        lock.moveTo(cx, cy - s);
        lock.lineTo(cx + s * 0.85f, cy - s * 0.55f);
        lock.lineTo(cx + s * 0.85f, cy + s * 0.2f);
        lock.lineTo(cx, cy + s);
        lock.lineTo(cx - s * 0.85f, cy + s * 0.2f);
        lock.lineTo(cx - s * 0.85f, cy - s * 0.55f);
        lock.close();
        node.setStyle(Paint.Style.FILL);
        node.setColor(withAlpha(0xFF14B8A6, alpha));
        canvas.drawPath(lock, node);
        node.setStyle(Paint.Style.STROKE);
    }

    private void drawPackets(Canvas canvas, float fromX, float toX, float y, int color) {
        float t = (System.currentTimeMillis() - startedAt) / 1000f;
        for (int i = 0; i < 3; i++) {
            float progress = (t * 0.55f + i / 3f) % 1f;
            float x = getContext().getResources().getConfiguration().getLayoutDirection()
                    == View.LAYOUT_DIRECTION_RTL
                    ? fromX + (toX - fromX) * progress
                    : toX - (toX - fromX) * progress;
            if (!active) {
                packet.setColor(withAlpha(color, 45));
                canvas.drawCircle(x, y, sp(2f), packet);
                continue;
            }
            packet.setColor(withAlpha(color, (int) (200 * (1f - Math.abs(progress - 0.5f)))));
            canvas.drawCircle(x, y, sp(2.6f), packet);
        }
    }

    private float sp(float value) {
        return value * getResources().getDisplayMetrics().scaledDensity;
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)), Color.red(color), Color.green(color), Color.blue(color));
    }
}
