package io.github.bags156.rawdarkroom.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;

/**
 * Shows the original and the improved version of a photo, split by a divider that follows
 * the finger: the original to its left, the converted copy to its right.
 */
public final class CompareView extends View {

    private Bitmap before;
    private Bitmap after;
    private float split = 0.5f;
    private boolean crop;
    private boolean autoHeight;
    private float cornerRadius;
    private String beforeLabel = "Original";
    private String afterLabel = "Improved";
    /** How much of the change to show, 0..256. */
    private int part = 256;

    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptyPaint = new Paint();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final RectF chip = new RectF();
    private final Path arrows = new Path();

    public CompareView(Context context) {
        super(context);
        linePaint.setColor(Color.argb(235, 255, 255, 255));
        linePaint.setStrokeWidth(dp(2));
        handlePaint.setColor(Color.WHITE);
        handlePaint.setShadowLayer(dp(6), 0, dp(1), Color.argb(90, 0, 0, 0));
        arrowPaint.setColor(Color.rgb(20, 20, 20));
        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeWidth(dp(2));
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        chipPaint.setColor(Color.argb(150, 0, 0, 0));
        chipTextPaint.setColor(Color.WHITE);
        chipTextPaint.setTextSize(sp(12));
        chipTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        chipTextPaint.setLetterSpacing(0.04f);
        emptyPaint.setColor(Color.rgb(24, 24, 24));
        setContentDescription("Before and after comparison. Drag sideways to move the divider.");
    }

    /**
     * Fills the view, cropping the photo (for cards), instead of fitting it whole (full screen).
     * Rounds the top corners by {@code radiusDp}, to sit at the top of a card.
     */
    public void setCropToFill(boolean crop, float radiusDp) {
        this.crop = crop;
        this.cornerRadius = dp(radiusDp);
        if (cornerRadius > 0) {
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // Extending below the view leaves the bottom corners square.
                    outline.setRoundRect(0, 0, view.getWidth(),
                            view.getHeight() + Math.round(cornerRadius), cornerRadius);
                }
            });
            setClipToOutline(true);
        }
        invalidate();
    }

    /** Takes its height from the photo's shape (within portrait and landscape limits). */
    public void setAutoHeight(boolean autoHeight) {
        this.autoHeight = autoHeight;
        requestLayout();
    }

    public void setLabels(String beforeLabel, String afterLabel) {
        this.beforeLabel = beforeLabel;
        this.afterLabel = afterLabel;
        invalidate();
    }

    /** {@code before} may be null to show only the converted photo. */
    public void setImages(Bitmap before, Bitmap after) {
        boolean reshape = aspect(this.after) != aspect(after);
        this.before = before;
        this.after = after;
        if (reshape && autoHeight) {
            requestLayout();
        }
        invalidate();
    }

    /** Shows {@code mix} of the change, 0..1. */
    public void setMix(float mix) {
        part = Math.round(256 * Math.max(0f, Math.min(1f, mix)));
        invalidate();
    }

    private static float aspect(Bitmap b) {
        return b == null ? 0f : b.getHeight() / (float) b.getWidth();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        if (!autoHeight) {
            super.onMeasure(widthSpec, heightSpec);
            return;
        }
        int w = MeasureSpec.getSize(widthSpec);
        float a = after != null ? aspect(after) : 1.25f;
        a = Math.max(0.62f, Math.min(1.25f, a));
        setMeasuredDimension(w, Math.round(w * a));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int vw = getWidth();
        int vh = getHeight();
        if (after == null || after.isRecycled()) {
            canvas.drawRect(0, 0, vw, vh, emptyPaint);
            return;
        }
        place(after, vw, vh);
        if (before == null || before.isRecycled()) {
            canvas.drawBitmap(after, src, dst, bitmapPaint);
            drawChip(canvas, afterLabel, false);
            return;
        }
        float x = dst.left + split * dst.width();

        canvas.save();
        canvas.clipRect(dst.left, dst.top, x, dst.bottom);
        canvas.drawBitmap(before, src, dst, bitmapPaint);
        canvas.restore();

        canvas.save();
        canvas.clipRect(x, dst.top, dst.right, dst.bottom);
        if (part < 256) {
            canvas.drawBitmap(before, src, dst, bitmapPaint);
            bitmapPaint.setAlpha(Math.min(255, part));
        }
        canvas.drawBitmap(after, src, dst, bitmapPaint);
        bitmapPaint.setAlpha(255);
        canvas.restore();

        if (x - dst.left > dp(96)) {
            drawChip(canvas, beforeLabel, true);
        }
        if (dst.right - x > dp(96)) {
            drawChip(canvas, afterLabel, false);
        }

        canvas.drawLine(x, dst.top, x, dst.bottom, linePaint);
        float cy = dst.centerY();
        float r = dp(17);
        canvas.drawCircle(x, cy, r, handlePaint);
        float a = dp(4);
        float gap = dp(4);
        arrows.reset();
        arrows.moveTo(x - gap, cy - a);
        arrows.lineTo(x - gap - a, cy);
        arrows.lineTo(x - gap, cy + a);
        arrows.moveTo(x + gap, cy - a);
        arrows.lineTo(x + gap + a, cy);
        arrows.lineTo(x + gap, cy + a);
        canvas.drawPath(arrows, arrowPaint);
    }

    private void drawChip(Canvas canvas, String text, boolean left) {
        float pad = dp(10);
        float margin = dp(12);
        float tw = chipTextPaint.measureText(text);
        float h = dp(26);
        float l = left ? dst.left + margin : dst.right - margin - tw - 2 * pad;
        float t = dst.bottom - margin - h;
        chip.set(l, t, l + tw + 2 * pad, t + h);
        canvas.drawRoundRect(chip, h / 2, h / 2, chipPaint);
        Paint.FontMetrics fm = chipTextPaint.getFontMetrics();
        canvas.drawText(text, l + pad, chip.centerY() - (fm.ascent + fm.descent) / 2, chipTextPaint);
    }

    /** Works out which part of the bitmap goes where. */
    private void place(Bitmap b, int vw, int vh) {
        int bw = b.getWidth();
        int bh = b.getHeight();
        if (crop) {
            float scale = Math.max(vw / (float) bw, vh / (float) bh);
            int sw = Math.round(vw / scale);
            int sh = Math.round(vh / scale);
            int sx = (bw - sw) / 2;
            int sy = (bh - sh) / 2;
            src.set(sx, sy, sx + sw, sy + sh);
            dst.set(0, 0, vw, vh);
        } else {
            float scale = Math.min(vw / (float) bw, vh / (float) bh);
            float dw = bw * scale;
            float dh = bh * scale;
            src.set(0, 0, bw, bh);
            dst.set((vw - dw) / 2, (vh - dh) / 2, (vw + dw) / 2, (vh + dh) / 2);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (before == null || after == null || dst.width() <= 0) {
            return super.onTouchEvent(event);
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE: {
                ViewParent parent = getParent();
                if (parent != null) {
                    parent.requestDisallowInterceptTouchEvent(true);
                }
                split = Math.max(0f, Math.min(1f, (event.getX() - dst.left) / dst.width()));
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
                performClick();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }
}
