package io.github.bags156.rawdarkroom.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import io.github.bags156.rawdarkroom.ui.Ui;

/**
 * The shutter: a white ring around a disc that is Hasselblad orange while Natural Colour is on.
 * The disc dips when pressed, and a thin arc circles the ring while photos are being saved.
 */
public final class ShutterButton extends View {

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint busyArc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private boolean look = true;
    private boolean busy;
    private float press; // 0 = up, 1 = fully pressed
    private boolean down;

    public ShutterButton(Context context) {
        super(context);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(4));
        ring.setColor(Color.WHITE);
        busyArc.setStyle(Paint.Style.STROKE);
        busyArc.setStrokeWidth(dp(4));
        busyArc.setStrokeCap(Paint.Cap.ROUND);
        busyArc.setColor(Ui.ACCENT);
        setClickable(true);
        setFocusable(true);
        setContentDescription("Take photo");
        updateDisc();
    }

    /** The disc is orange with Natural Colour on, white with it off. */
    public void setLook(boolean look) {
        this.look = look;
        updateDisc();
        invalidate();
    }

    public void setBusy(boolean busy) {
        if (this.busy != busy) {
            this.busy = busy;
            invalidate();
        }
    }

    private void updateDisc() {
        disc.setColor(look ? Ui.ACCENT : Color.WHITE);
        busyArc.setColor(look ? Color.WHITE : Ui.ACCENT);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - dp(3);
        canvas.drawCircle(cx, cy, r, ring);
        float inner = (r - dp(7)) * (1f - 0.1f * press);
        canvas.drawCircle(cx, cy, inner, disc);
        if (busy) {
            arcBounds.set(cx - r, cy - r, cx + r, cy + r);
            float start = (System.currentTimeMillis() % 1200L) / 1200f * 360f;
            canvas.drawArc(arcBounds, start, 70f, false, busyArc);
            postInvalidateOnAnimation();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true;
                animatePress(1f);
                return true;
            case MotionEvent.ACTION_UP:
                if (down) {
                    down = false;
                    animatePress(0f);
                    if (e.getX() >= 0 && e.getX() <= getWidth() && e.getY() >= 0 && e.getY() <= getHeight()) {
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                        performClick();
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                down = false;
                animatePress(0f);
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void animatePress(final float target) {
        final float from = press;
        final long start = System.currentTimeMillis();
        postOnAnimation(new Runnable() {
            @Override
            public void run() {
                float t = Math.min(1f, (System.currentTimeMillis() - start) / 90f);
                press = from + (target - from) * t;
                invalidate();
                if (t < 1f) {
                    postOnAnimation(this);
                }
            }
        });
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
