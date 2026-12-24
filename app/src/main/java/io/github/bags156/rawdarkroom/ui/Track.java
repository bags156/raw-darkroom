package io.github.bags156.rawdarkroom.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** The line of a slider, filled from where nothing happens (the left end or the middle) to the knob. */
public final class Track extends Drawable {

    private static final int FULL = 10000;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float half;
    private float zero;

    public Track(Context c) {
        half = Ui.dp(c, 3) / 2f;
    }

    /** @param at where nothing happens, from 0 (left) to 1 (right) */
    public void zero(float at) {
        zero = at;
        invalidateSelf();
    }

    @Override
    protected boolean onLevelChange(int level) {
        invalidateSelf();
        return true;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect r = getBounds();
        float y = r.exactCenterY();
        paint.setColor(Color.rgb(62, 62, 62));
        canvas.drawRoundRect(r.left, y - half, r.right, y + half, half, half, paint);
        float from = r.left + zero * r.width();
        float to = r.left + getLevel() / (float) FULL * r.width();
        paint.setColor(Ui.ACCENT);
        canvas.drawRoundRect(Math.min(from, to), y - half, Math.max(from, to), y + half, half, half,
                paint);
        if (zero > 0f) {
            // A mark to come back to.
            canvas.drawRoundRect(from - half * 0.7f, y - 3.2f * half, from + half * 0.7f,
                    y + 3.2f * half, half, half, paint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        // Always the same.
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        // Always the same.
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
