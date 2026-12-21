package io.github.bags156.rawdarkroom.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.Locale;

/**
 * Sits on top of the viewfinder: turns touches into focus taps, pinch zoom and hold-to-compare,
 * and draws the focus ring, the zoom level while pinching, the "Original" label while holding,
 * and the shutter blink.
 */
public final class ViewfinderOverlay extends View {

    public interface Listener {
        /** A tap, as 0..1 across and down the viewfinder. */
        void onTap(float x, float y);

        /** Pinch: multiply the zoom by {@code factor}. */
        void onPinch(float factor);

        void onHoldStart();

        void onHoldEnd();
    }

    private static final long RING_MS = 1400;
    private static final long ZOOM_LABEL_MS = 900;

    private final GestureDetector gestures;
    private final ScaleGestureDetector scale;
    private Listener listener;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blinkPaint = new Paint();
    private final RectF chip = new RectF();

    private float ringX = -1f;
    private float ringY;
    private long ringAt;
    private String zoomLabel;
    private long zoomAt;
    private boolean holding;
    private long blinkAt;
    private boolean scaling;

    public ViewfinderOverlay(Context context) {
        super(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(1.5f));
        ringPaint.setColor(Color.WHITE);
        labelBg.setColor(Color.argb(150, 0, 0, 0));
        labelText.setColor(Color.WHITE);
        labelText.setTextSize(sp(13));
        labelText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelText.setLetterSpacing(0.06f);
        blinkPaint.setColor(Color.BLACK);

        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (listener != null && !scaling && getWidth() > 0 && getHeight() > 0) {
                    ringX = e.getX();
                    ringY = e.getY();
                    ringAt = SystemClock.uptimeMillis();
                    invalidate();
                    listener.onTap(e.getX() / getWidth(), e.getY() / getHeight());
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (listener != null && !scaling) {
                    holding = true;
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    listener.onHoldStart();
                    invalidate();
                }
            }
        });
        scale = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                scaling = true;
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (listener != null) {
                    listener.onPinch(d.getScaleFactor());
                }
                return true;
            }
        });
        setContentDescription("Viewfinder. Tap to focus, pinch to zoom, touch and hold to see the "
                + "photo without Natural Colour.");
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Shows the zoom level briefly, e.g. while pinching. */
    public void showZoom(float factor) {
        zoomLabel = String.format(Locale.US, factor < 10 ? "%.1f×" : "%.0f×", factor);
        zoomAt = SystemClock.uptimeMillis();
        invalidate();
    }

    /** A quick dark blink, the visual shutter. */
    public void blink() {
        blinkAt = SystemClock.uptimeMillis();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scale.onTouchEvent(e);
        gestures.onTouchEvent(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (holding) {
                holding = false;
                if (listener != null) {
                    listener.onHoldEnd();
                }
                invalidate();
            }
            scaling = false;
            if (action == MotionEvent.ACTION_UP) {
                performClick();
            }
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        boolean animating = false;

        long sinceBlink = now - blinkAt;
        if (sinceBlink < 160) {
            float t = sinceBlink / 160f;
            blinkPaint.setAlpha(Math.round(200 * (1f - t)));
            canvas.drawRect(0, 0, getWidth(), getHeight(), blinkPaint);
            animating = true;
        }

        long sinceRing = now - ringAt;
        if (ringX >= 0 && sinceRing < RING_MS) {
            float t = sinceRing / (float) RING_MS;
            float grow = Math.min(1f, sinceRing / 180f);
            float radius = dp(40) * (1.25f - 0.25f * grow);
            float alpha = t < 0.7f ? 1f : 1f - (t - 0.7f) / 0.3f;
            ringPaint.setAlpha(Math.round(255 * alpha));
            canvas.drawCircle(ringX, ringY, radius, ringPaint);
            canvas.drawCircle(ringX, ringY, dp(2), ringPaint);
            animating = true;
        }

        if (holding) {
            drawChip(canvas, "ORIGINAL");
        } else if (zoomLabel != null && now - zoomAt < ZOOM_LABEL_MS) {
            drawChip(canvas, zoomLabel);
            animating = true;
        }
        if (animating) {
            postInvalidateOnAnimation();
        }
    }

    private void drawChip(Canvas canvas, String text) {
        float tw = labelText.measureText(text);
        float h = dp(28);
        float pad = dp(12);
        float l = (getWidth() - tw) / 2f - pad;
        float t = dp(16);
        chip.set(l, t, l + tw + 2 * pad, t + h);
        canvas.drawRoundRect(chip, h / 2, h / 2, labelBg);
        Paint.FontMetrics fm = labelText.getFontMetrics();
        canvas.drawText(text, l + pad, chip.centerY() - (fm.ascent + fm.descent) / 2, labelText);
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
}
