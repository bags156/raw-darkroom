package io.github.bags156.rawdarkroom;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.ui.CompareView;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One photo full screen: the original and its improved copy, with a draggable divider. */
public class CompareActivity extends Activity {

    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_OUTPUT = "output";
    public static final String EXTRA_NAME = "name";

    private static final int MAX_SIDE = 2400;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();

    private CompareView compare;
    private TextView message;
    private Uri output;

    @Override
    @SuppressWarnings("deprecation") // The typed getParcelableExtra overload needs API 33.
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // New Android versions always draw behind the bars; do the same on older ones.
        getWindow().setDecorFitsSystemWindows(false);
        Intent intent = getIntent();
        final Uri source = intent.getParcelableExtra(EXTRA_SOURCE);
        output = intent.getParcelableExtra(EXTRA_OUTPUT);
        String name = intent.getStringExtra(EXTRA_NAME);
        if (output == null) {
            finish();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        compare = new CompareView(this);
        root.addView(compare, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        message = Ui.text(this, "Opening…", 14, Ui.TEXT_2, false);
        root.addView(message, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // Top bar: close and name.
        final LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Color.argb(140, 0, 0, 0));
        TextView close = Ui.link(this, "Close");
        close.setTextColor(Color.WHITE);
        close.setOnClickListener(v -> finish());
        top.addView(close);
        TextView title = Ui.text(this, name == null ? "" : name, 14, Ui.TEXT_2, false);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setGravity(Gravity.END);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom bar: open in the gallery, share.
        final LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setBackgroundColor(Color.argb(140, 0, 0, 0));
        TextView gallery = Ui.button(this, "Open in Photos", false);
        gallery.setOnClickListener(v -> view());
        TextView share = Ui.button(this, "Share", true);
        share.setOnClickListener(v -> share());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = Ui.dp(this, 10);
        bottom.addView(gallery, half);
        bottom.addView(share, half2);
        root.addView(bottom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        final int pad = Ui.dp(this, 16);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(pad + bars.left, Ui.dp(this, 8) + bars.top, pad + bars.right, Ui.dp(this, 8));
            bottom.setPadding(pad + bars.left, pad, pad + bars.right, pad + bars.bottom);
            return insets;
        });

        setContentView(root);
        load(source);
    }

    private void load(final Uri source) {
        final ContentResolver resolver = getContentResolver();
        work.execute(() -> {
            Bitmap after = null;
            Bitmap before = null;
            try {
                after = Media.decode(resolver, output, MAX_SIDE);
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                after = null;
            }
            if (after != null && source != null) {
                try {
                    before = Media.decode(resolver, source, MAX_SIDE);
                    if (before.getWidth() != after.getWidth()
                            || before.getHeight() != after.getHeight()) {
                        // Match sizes so the two halves line up exactly.
                        Bitmap scaled = Bitmap.createScaledBitmap(before, after.getWidth(),
                                after.getHeight(), true);
                        if (scaled != before) {
                            before.recycle();
                        }
                        before = scaled;
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    before = null;
                }
            }
            final Bitmap a = after;
            final Bitmap b = before;
            ui.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                if (a == null) {
                    AutoSettings.forget(this, output);
                    message.setText("This copy no longer exists.");
                    return;
                }
                message.setVisibility(View.GONE);
                compare.setImages(b, a);
            });
        });
    }

    private void view() {
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(output, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (RuntimeException e) {
            message.setVisibility(View.VISIBLE);
            message.setText("No gallery app can open it.");
        }
    }

    private void share() {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, output)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send, null));
        } catch (RuntimeException ignored) {
            // Nothing to share to.
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        work.shutdownNow();
    }
}
