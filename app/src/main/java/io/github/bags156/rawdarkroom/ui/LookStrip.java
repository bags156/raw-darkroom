package io.github.bags156.rawdarkroom.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A row of small pictures to choose from: the photo itself in every look. */
public final class LookStrip extends HorizontalScrollView {

    /** Told which picture was touched. */
    public interface Listener {
        void onPick(int index);
    }

    private static final int WIDTH = 78;
    private static final int HEIGHT = 98;

    private final LinearLayout row;
    private Listener listener;
    private int picked = -1;

    public LookStrip(Context context) {
        super(context);
        setHorizontalScrollBarEnabled(false);
        setClipToPadding(false);
        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        addView(row);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Longest side worth rendering for one picture, in pixels. */
    public static int pictureSize(Context context) {
        return Ui.dp(context, 150);
    }

    /** Empty places, while the looks are being worked out. */
    public void showPlaceholders(int count) {
        row.removeAllViews();
        picked = -1;
        for (int i = 0; i < count; i++) {
            View v = new View(getContext());
            v.setBackground(Ui.rounded(Ui.CARD, 0, 12, getContext()));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(getContext(), WIDTH), Ui.dp(getContext(), HEIGHT));
            lp.setMarginEnd(Ui.dp(getContext(), 10));
            row.addView(v, lp);
        }
    }

    /** @param tag a word on the picture itself, or null */
    public void add(String name, String tag, Bitmap picture) {
        final int index = row.getChildCount();
        Context c = getContext();
        LinearLayout item = new LinearLayout(c);
        item.setOrientation(LinearLayout.VERTICAL);
        FrameLayout frame = new FrameLayout(c);
        int edge = Ui.dp(c, 3);
        frame.setPadding(edge, edge, edge, edge);
        ImageView image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageBitmap(picture);
        Ui.roundCorners(image, 11);
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (tag != null) {
            TextView t = Ui.text(c, tag, 10.5f, Color.rgb(20, 14, 6), true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(Ui.dp(c, 6), Ui.dp(c, 1), Ui.dp(c, 6), Ui.dp(c, 1));
            t.setBackground(Ui.rounded(Ui.ACCENT, 0, 8, c));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = Ui.dp(c, 5);
            frame.addView(t, lp);
        }
        item.addView(frame, new LinearLayout.LayoutParams(Ui.dp(c, WIDTH), Ui.dp(c, HEIGHT)));
        TextView label = Ui.text(c, name, 12.5f, Ui.TEXT_2, true);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        LinearLayout.LayoutParams labelLp = Ui.matchWidth(c, 5);
        item.addView(label, labelLp);
        item.setClickable(true);
        item.setFocusable(true);
        item.setContentDescription(tag == null ? name : name + ", " + tag);
        item.setOnClickListener(v -> {
            if (listener != null) {
                listener.onPick(index);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(c, WIDTH),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Ui.dp(c, 8));
        row.addView(item, lp);
    }

    public void clear() {
        row.removeAllViews();
        picked = -1;
    }

    /** Marks one picture as the chosen one and brings it into view. */
    public void pick(int index) {
        mark(picked, false);
        picked = index;
        mark(index, true);
        final View v = row.getChildAt(index);
        if (v != null) {
            post(() -> {
                int from = v.getLeft() - v.getWidth();
                int to = v.getRight() + v.getWidth() - getWidth();
                if (getScrollX() > from) {
                    smoothScrollTo(from, 0);
                } else if (getScrollX() < to) {
                    smoothScrollTo(to, 0);
                }
            });
        }
    }

    private void mark(int index, boolean on) {
        View v = row.getChildAt(index);
        if (!(v instanceof LinearLayout)) {
            return;
        }
        LinearLayout item = (LinearLayout) v;
        item.setSelected(on);
        item.getChildAt(0).setBackground(on ? Ui.ring(getContext(), 14) : null);
        ((TextView) item.getChildAt(1)).setTextColor(on ? Ui.ACCENT : Ui.TEXT_2);
    }
}
