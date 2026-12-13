package app.dering;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * The incoming-call control: a round handle that is swiped up to answer and down to decline, like a phone's own
 * call screen. A tap alone does nothing (no pocket answers). Screen readers get Answer / Decline actions instead.
 */
final class SwipeToAnswer extends View {
    interface Listener { void answer(); void decline(); }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable icon;
    private final float d;
    private final ValueAnimator pulse = ValueAnimator.ofFloat(0, 1);
    private float offset, downY, phase;  // offset < 0: dragged up
    private boolean dragging, done;
    Listener listener;

    SwipeToAnswer(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        icon = c.getDrawable(R.drawable.ic_call).mutate();
        icon.setTint(0xFFFFFFFF);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * d);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(14 * d);
        pulse.setDuration(1600);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> { phase = (float) a.getAnimatedValue(); invalidate(); });
        setContentDescription(Ui.t("Panggilan masuk. Geser ke atas untuk mengangkat, ke bawah untuk menolak.", "Incoming call. Swipe up to answer, down to decline."));
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pulse.start(); }
    @Override protected void onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow(); }

    private float radius() { return 36 * d; }

    private float travel() { return getHeight() / 2f - radius() - 28 * d; }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = radius(), t = Math.max(1, travel());
        float k = Math.max(-1, Math.min(1, offset / t));  // -1 = fully up (answer), 1 = fully down (decline)

        text.setColor(blend(Ui.MUTED, Ui.GREEN, Math.max(0, -k)));
        c.drawText(Ui.t("Angkat", "Answer"), cx, 18 * d, text);
        text.setColor(blend(Ui.MUTED, Ui.RED, Math.max(0, k)));
        c.drawText(Ui.t("Tolak", "Decline"), cx, getHeight() - 8 * d, text);

        // chevrons that drift upward: the hint to swipe up
        ring.setColor(Ui.MUTED);
        for (int i = 0; i < 3; i++) {
            float y = cy - r - 14 * d - i * 14 * d - phase * 10 * d;
            ring.setAlpha((int) (255 * (1 - i / 3f) * (1 - phase) * (1 - Math.abs(k))));
            c.drawLine(cx - 9 * d, y, cx, y - 7 * d, ring);
            c.drawLine(cx, y - 7 * d, cx + 9 * d, y, ring);
        }

        int color = k <= 0 ? Ui.GREEN : blend(Ui.GREEN, Ui.RED, Math.min(1, k * 2));
        float hy = cy + offset;
        if (!dragging) {  // the ring that pulses out of the handle while it rings
            ring.setColor(color);
            ring.setAlpha((int) (160 * (1 - phase)));
            c.drawCircle(cx, hy, r * (1 + 0.6f * phase), ring);
        }
        fill.setColor(color);
        c.drawCircle(cx, hy, r, fill);
        int s = (int) (r * 0.95f);
        c.save();
        c.rotate(k * 135, cx, hy);  // the handset tips over as it heads for "decline"
        icon.setBounds((int) cx - s / 2, (int) hy - s / 2, (int) cx + s / 2, (int) hy + s / 2);
        icon.draw(c);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (done) return false;
        float t = travel();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (Math.abs(e.getY() - getHeight() / 2f) > radius() * 1.6f) return false;  // must start on the handle
                dragging = true;
                downY = e.getY();
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                offset = Math.max(-t, Math.min(t, e.getY() - downY));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (offset < -0.6f * t) finish(true);
                else if (offset > 0.6f * t) finish(false);
                else settle();
                return true;
        }
        return false;
    }

    private void settle() {
        ValueAnimator back = ValueAnimator.ofFloat(offset, 0);
        back.setDuration(180);
        back.addUpdateListener(a -> { offset = (float) a.getAnimatedValue(); invalidate(); });
        back.start();
    }

    private void finish(boolean yes) {
        done = true;
        performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        if (listener != null) { if (yes) listener.answer(); else listener.decline(); }
    }

    // --- screen readers: two plain actions instead of a gesture ---

    private static final int ANSWER = R.id.answer_action, DECLINE = R.id.decline_action;

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(ANSWER, Ui.t("Angkat", "Answer")));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(DECLINE, Ui.t("Tolak", "Decline")));
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
        if (!done && (action == ANSWER || action == DECLINE)) { finish(action == ANSWER); return true; }
        return super.performAccessibilityAction(action, args);
    }

    static int blend(int a, int b, float t) {
        int r = (int) (((a >> 16) & 0xff) * (1 - t) + ((b >> 16) & 0xff) * t);
        int g = (int) (((a >> 8) & 0xff) * (1 - t) + ((b >> 8) & 0xff) * t);
        int bl = (int) ((a & 0xff) * (1 - t) + (b & 0xff) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
