package io.github.bags156.rawdarkroom.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** The app's look, in code: colours, type and a few styled widgets. */
public final class Ui {

    public static final int BG = Color.rgb(13, 13, 13);
    public static final int CARD = Color.rgb(23, 23, 23);
    public static final int CARD_EDGE = Color.rgb(36, 36, 36);
    public static final int TEXT = Color.rgb(242, 242, 242);
    public static final int TEXT_2 = Color.rgb(160, 160, 160);
    public static final int TEXT_3 = Color.rgb(110, 110, 110);
    /** The orange of a Hasselblad-era OnePlus shutter button. */
    public static final int ACCENT = Color.rgb(232, 163, 61);
    public static final int GOOD = Color.rgb(123, 196, 127);
    public static final int BAD = Color.rgb(229, 103, 91);

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    public static TextView text(Context c, String s, float sp, int color, boolean medium) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (medium) {
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return t;
    }

    /** A small all-caps label above a section. */
    public static TextView overline(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.ROOT), 11.5f, TEXT_3, true);
        t.setLetterSpacing(0.16f);
        return t;
    }

    public static Drawable rounded(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) {
            d.setStroke(dp(c, 1), stroke);
        }
        return d;
    }

    /** A rounded surface holding a column of content. */
    public static LinearLayout card(Context c) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(CARD, CARD_EDGE, 22, c));
        int p = dp(c, 18);
        card.setPadding(p, p, p, p);
        return card;
    }

    /** A pill button: filled in the accent colour, or outlined. */
    public static TextView button(Context c, String label, boolean primary) {
        TextView b = text(c, label, 15, primary ? Color.rgb(20, 14, 6) : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 50));
        int px = dp(c, 20);
        b.setPadding(px, 0, px, 0);
        Drawable shape = primary
                ? rounded(ACCENT, 0, 25, c)
                : rounded(Color.TRANSPARENT, Color.rgb(70, 70, 70), 25, c);
        int ripple = primary ? Color.argb(60, 0, 0, 0) : Color.argb(40, 255, 255, 255);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), shape,
                rounded(Color.WHITE, 0, 25, c)));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    /** An outline in the accent colour, around what is chosen. */
    public static Drawable ring(Context c, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setCornerRadius(dp(c, radiusDp));
        d.setStroke(dp(c, 2), ACCENT);
        return d;
    }

    /** A round button with nothing but a symbol, 48 dp to touch. */
    public static ImageView icon(Context c, int drawable, String description) {
        ImageView v = new ImageView(c);
        v.setImageResource(drawable);
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setContentDescription(description);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                null, rounded(Color.WHITE, 0, 24, c)));
        v.setClickable(true);
        v.setFocusable(true);
        v.setMinimumWidth(dp(c, 48));
        v.setMinimumHeight(dp(c, 48));
        return v;
    }

    /** A short message on top of something else. */
    public static TextView pill(Context c) {
        TextView t = text(c, "", 14, Color.WHITE, true);
        int px = dp(c, 16);
        int py = dp(c, 9);
        t.setPadding(px, py, px, py);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rounded(Color.argb(205, 24, 24, 24), 0, 20, c));
        return t;
    }

    /** A quiet text link in the accent colour. */
    public static TextView link(Context c, String label) {
        TextView t = text(c, label, 14, ACCENT, true);
        int p = dp(c, 6);
        t.setPadding(0, p, 0, p);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                null, new ColorDrawable(Color.WHITE)));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    public static void tint(Switch s) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[] {ACCENT, Color.rgb(200, 200, 200)}));
        s.setTrackTintList(new ColorStateList(states,
                new int[] {Color.argb(120, 232, 163, 61), Color.rgb(70, 70, 70)}));
    }

    public static void tint(SeekBar s) {
        s.setProgressTintList(ColorStateList.valueOf(ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(ACCENT));
        s.setProgressBackgroundTintList(ColorStateList.valueOf(Color.rgb(80, 80, 80)));
    }

    /** Clips a view (an image, say) to rounded corners. */
    public static void roundCorners(View v, float radiusDp) {
        final float r = dp(v.getContext(), radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    public static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams matchWidth(Context c, int topDp) {
        LinearLayout.LayoutParams lp = matchWidth();
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(CARD_EDGE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        lp.topMargin = dp(c, 14);
        lp.bottomMargin = dp(c, 12);
        v.setLayoutParams(lp);
        return v;
    }
}
