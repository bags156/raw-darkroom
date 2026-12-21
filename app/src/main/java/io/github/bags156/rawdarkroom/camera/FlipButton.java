package io.github.bags156.rawdarkroom.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.View;

/** A round button with two circling arrows: switch between the back and front cameras. */
public final class FlipButton extends View {

    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final Path heads = new Path();

    public FlipButton(Context context) {
        super(context);
        background.setColor(Color.argb(46, 255, 255, 255));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(Color.WHITE);
        setClickable(true);
        setFocusable(true);
        setContentDescription("Switch camera");
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy);
        canvas.drawCircle(cx, cy, r, background);
        float a = r * 0.42f;
        arc.set(cx - a, cy - a, cx + a, cy + a);
        // Two arcs, each ending in an arrowhead, chasing each other round.
        canvas.drawArc(arc, 200f, 130f, false, stroke);
        canvas.drawArc(arc, 20f, 130f, false, stroke);
        heads.reset();
        arrowHead(cx, cy, a, 330f, 1f);
        arrowHead(cx, cy, a, 150f, 1f);
        canvas.drawPath(heads, stroke);
    }

    private void arrowHead(float cx, float cy, float radius, float angleDeg, float dir) {
        double t = Math.toRadians(angleDeg);
        float x = cx + (float) (radius * Math.cos(t));
        float y = cy + (float) (radius * Math.sin(t));
        // Tangent direction (clockwise on screen).
        float tx = (float) -Math.sin(t) * dir;
        float ty = (float) Math.cos(t) * dir;
        float nx = (float) Math.cos(t);
        float ny = (float) Math.sin(t);
        float s = dp(4.5f);
        heads.moveTo(x - tx * s + nx * s * 0.8f, y - ty * s + ny * s * 0.8f);
        heads.lineTo(x, y);
        heads.lineTo(x - tx * s - nx * s * 0.8f, y - ty * s - ny * s * 0.8f);
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
