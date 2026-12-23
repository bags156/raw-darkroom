package io.github.bags156.rawdarkroom.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Shows a photo with its edit. Holding a finger on it shows the original; two fingers or a double
 * tap look closer.
 */
public final class PhotoView extends View {

    /** Told when the original is shown and hidden again. */
    public interface Listener {
        void onHold(boolean holding);
    }

    private static final float CLOSEST = 6f;
    private static final long HOLD_MS = 140;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF place = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector touch;
    private final Runnable hold = () -> showOriginal(true);

    private Bitmap original;
    private Bitmap edited;
    private float mix = 1f;
    private boolean holding;
    private boolean pinched;
    private Listener listener;

    /** How much closer than the whole photo, and which way it was moved, in pixels. */
    private float zoom = 1f;
    private float panX;
    private float panY;

    public PhotoView(Context context) {
        super(context);
        setContentDescription("Your photo. Hold to see the original.");
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoomTo(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        touch = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoomTo(zoom > 1.05f ? 1f : 2.5f, e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent from, MotionEvent to, float dx, float dy) {
                if (holding || zoom <= 1f) {
                    return false;
                }
                removeCallbacks(hold);
                panX -= dx;
                panY -= dy;
                limit();
                invalidate();
                return true;
            }
        });
        touch.setIsLongpressEnabled(false);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** @param edited null to show the original alone */
    public void show(Bitmap original, Bitmap edited) {
        this.original = original;
        this.edited = edited;
        invalidate();
    }

    /** How much of the edit to show, 0..1. */
    public void setMix(float mix) {
        this.mix = Math.max(0f, Math.min(1f, mix));
        invalidate();
    }

    private void showOriginal(boolean on) {
        if (holding != on && (!on || edited != null)) {
            holding = on;
            if (listener != null) {
                listener.onHold(on);
            }
            invalidate();
        }
    }

    private void zoomTo(float to, float x, float y) {
        to = Math.max(1f, Math.min(CLOSEST, to));
        float cx = x - getWidth() / 2f;
        float cy = y - getHeight() / 2f;
        float k = to / zoom;
        panX = cx - (cx - panX) * k;
        panY = cy - (cy - panY) * k;
        zoom = to;
        limit();
        invalidate();
    }

    /** The photo cannot be moved away from the edges of the view. */
    private void limit() {
        if (original == null) {
            return;
        }
        float k = fit() * zoom;
        float x = Math.max(0f, (original.getWidth() * k - getWidth()) / 2f);
        float y = Math.max(0f, (original.getHeight() * k - getHeight()) / 2f);
        panX = Math.max(-x, Math.min(x, panX));
        panY = Math.max(-y, Math.min(y, panY));
    }

    private float fit() {
        return Math.min(getWidth() / (float) original.getWidth(),
                getHeight() / (float) original.getHeight());
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        limit();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        touch.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pinched = false;
                postDelayed(hold, HOLD_MS);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                pinched = true;
                removeCallbacks(hold);
                showOriginal(false);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !pinched && !holding) {
                    performClick();
                }
                removeCallbacks(hold);
                showOriginal(false);
                break;
            default:
                break;
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (original == null || original.isRecycled()) {
            return;
        }
        float k = fit() * zoom;
        float w = original.getWidth() * k;
        float h = original.getHeight() * k;
        float x = (getWidth() - w) / 2f + panX;
        float y = (getHeight() - h) / 2f + panY;
        place.set(x, y, x + w, y + h);
        boolean both = edited != null && !edited.isRecycled() && !holding && mix > 0f;
        paint.setAlpha(255);
        if (!both || mix < 1f) {
            canvas.drawBitmap(original, null, place, paint);
        }
        if (both) {
            paint.setAlpha(Math.round(255 * mix));
            canvas.drawBitmap(edited, null, place, paint);
        }
    }
}
