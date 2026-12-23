package io.github.bags156.rawdarkroom;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.photo.Retoucher;
import io.github.bags156.rawdarkroom.ui.CompareView;
import io.github.bags156.rawdarkroom.ui.Preview;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Opens a photo, improves it at once and shows both versions. One slider makes the edit weaker or
 * stronger; Save writes a full-size copy. Reached from the home screen, and from the Share
 * and Edit menus of other apps.
 */
public class EditActivity extends Activity {

    /** Longest side of the photo on the screen, in pixels. */
    private static final int VIEW_SIZE = 2400;

    /** Saving goes on when the screen is left. */
    private static final ExecutorService SAVING = Executors.newSingleThreadExecutor();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();

    private CompareView compare;
    private Preview preview;
    private TextView message;
    private TextView amount;
    private SeekBar bar;
    private TextView save;
    private TextView share;

    private Uri source;
    private String name = "photo";
    /** What to do with this photo; the same on the screen and in the copy. */
    private Retoucher.Plan plan;
    private boolean ready;
    private boolean saving;
    /** The saved copy, and the slider's position it was saved with. */
    private Uri output;
    private int outputAmount = -1;

    /** Opens one photo of this app's own choosing. */
    static Intent intent(Context context, Uri photo) {
        return new Intent(context, EditActivity.class).setAction(Intent.ACTION_EDIT).setData(photo)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // New Android versions always draw behind the bars; do the same on older ones.
        getWindow().setDecorFitsSystemWindows(false);
        List<Uri> photos = photosIn(getIntent());
        if (photos.isEmpty()) {
            finish();
            return;
        }
        if (photos.size() > 1) {
            HomeActivity.convertAll(this, photos);
            finish();
            return;
        }
        source = photos.get(0);
        name = Media.displayName(getContentResolver(), source);
        if (isRaw(source, name)) {
            Intent raw = new Intent(this, MainActivity.class).setAction(Intent.ACTION_SEND)
                    .putExtra(Intent.EXTRA_STREAM, source)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            raw.setClipData(ClipData.newRawUri(null, source));
            startActivity(raw);
            finish();
            return;
        }
        build();
        load();
    }

    /** The photos another app shared or wants edited. */
    @SuppressWarnings("deprecation") // The typed getParcelableExtra overloads need API 33.
    private static List<Uri> photosIn(Intent intent) {
        List<Uri> list = new ArrayList<>();
        if (intent == null) {
            return list;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) {
                list.add(u);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) {
                for (Uri u : many) {
                    if (u != null) {
                        list.add(u);
                    }
                }
            }
        } else if (intent.getData() != null) {
            list.add(intent.getData());
        }
        return list;
    }

    private boolean isRaw(Uri photo, String name) {
        String type = null;
        try {
            type = getContentResolver().getType(photo);
        } catch (RuntimeException ignored) {
            // The name has to do.
        }
        return "image/x-adobe-dng".equals(type) || name.toLowerCase(Locale.ROOT).endsWith(".dng");
    }

    // ------------------------------------------------------------------------------- Layout

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        final LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView close = Ui.link(this, "Close");
        close.setTextColor(Color.WHITE);
        close.setOnClickListener(v -> finish());
        top.addView(close);
        TextView title = Ui.text(this, name, 14, Ui.TEXT_2, false);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setGravity(Gravity.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = Ui.dp(this, 24);
        top.addView(title, titleLp);
        root.addView(top, Ui.matchWidth());

        FrameLayout middle = new FrameLayout(this);
        compare = new CompareView(this);
        compare.setLabels("Original", "Improved");
        preview = new Preview(compare, work);
        middle.addView(compare, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        message = Ui.text(this, "Opening…", 14, Color.WHITE, true);
        int px = Ui.dp(this, 16);
        int py = Ui.dp(this, 9);
        message.setPadding(px, py, px, py);
        message.setBackground(Ui.rounded(Color.argb(190, 20, 20, 20), 0, 20, this));
        middle.addView(message, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(middle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        labels.addView(Ui.text(this, "Strength", 15, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        amount = Ui.text(this, "", 15, Ui.TEXT_2, true);
        labels.addView(amount);
        bottom.addView(labels, Ui.matchWidth());
        bar = new SeekBar(this);
        bar.setMax(Math.round(100 * AutoSettings.MOST_STRENGTH));
        Ui.tint(bar);
        bar.setContentDescription("How strong the edit is");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                amount.setText(String.format(Locale.US, "%d%%", progress));
                preview.set(progress);
                showButtons();
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
            }
        });
        bottom.addView(bar, Ui.matchWidth(this, 8));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        share = Ui.button(this, "Share", false);
        share.setOnClickListener(v -> save(true));
        save = Ui.button(this, "Save copy", true);
        save.setOnClickListener(v -> save(false));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = Ui.dp(this, 10);
        buttons.addView(share, half);
        buttons.addView(save, half2);
        bottom.addView(buttons, Ui.matchWidth(this, 14));
        root.addView(bottom, Ui.matchWidth());

        final int pad = Ui.dp(this, 16);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(pad + bars.left, Ui.dp(this, 6) + bars.top, pad + bars.right,
                    Ui.dp(this, 6));
            bottom.setPadding(pad + bars.left, pad, pad + bars.right, pad + bars.bottom);
            return insets;
        });
        setContentView(root);
        bar.setProgress(Math.round(100 * AutoSettings.strength(this)));
        amount.setText(String.format(Locale.US, "%d%%", bar.getProgress()));
        showButtons();
    }

    private void showButtons() {
        boolean kept = output != null && outputAmount == bar.getProgress();
        save.setText(saving ? "Saving…" : (kept ? "Saved" : "Save copy"));
        enable(save, ready && !saving && !kept);
        enable(share, ready && !saving);
        bar.setEnabled(ready && !saving);
    }

    private static void enable(TextView button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : 0.45f);
    }

    private void say(String text) {
        message.setText(text);
        message.setVisibility(text == null ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    // ------------------------------------------------------------------------------ Opening

    private void load() {
        final ContentResolver resolver = getContentResolver();
        final int strength = bar.getProgress();
        work.execute(() -> {
            try {
                final Bitmap before = Media.decode(resolver, source, VIEW_SIZE);
                ui.post(() -> {
                    if (!isDestroyed()) {
                        compare.setLabels("Original", "Original");
                        compare.setImages(null, before);
                        say("Improving…");
                    }
                });
                final Preview.Prepared photo = Preview.prepare(before, strength);
                ui.post(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    compare.setLabels("Original", "Improved");
                    preview.show(photo, bar.getProgress());
                    plan = photo.plan;
                    ready = true;
                    say(null);
                    showButtons();
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                ui.post(() -> {
                    if (!isDestroyed()) {
                        say("Could not open this photo: " + describe(e));
                    }
                });
            }
        });
    }

    private static String describe(Throwable e) {
        if (e instanceof OutOfMemoryError) {
            return "not enough memory";
        }
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------------------- Saving

    private void save(final boolean thenShare) {
        if (!ready || saving) {
            return;
        }
        final int progress = bar.getProgress();
        if (output != null && outputAmount == progress) {
            if (thenShare) {
                share();
            }
            return;
        }
        saving = true;
        showButtons();
        final Context app = getApplicationContext();
        final Uri photo = source;
        final String title = name;
        final Retoucher.Plan decided = plan;
        SAVING.execute(() -> {
            Uri saved = null;
            String problem = null;
            try {
                saved = Converter.convert(app.getContentResolver(), photo, title,
                        Media.dateTaken(app.getContentResolver(), photo), progress / 100f, decided);
                AutoSettings.record(app, photo, saved, title);
            } catch (InterruptedException e) {
                problem = "interrupted";
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                problem = describe(e);
            }
            final Uri uri = saved;
            final String why = problem;
            ui.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                saving = false;
                if (uri == null) {
                    say("Could not save: " + why);
                } else {
                    output = uri;
                    outputAmount = progress;
                    // An app that asked for an edit gets the copy.
                    setResult(RESULT_OK, new Intent().setData(uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    say("Saved to Pictures/" + Media.OUTPUT_FOLDER);
                    ui.postDelayed(() -> say(null), 2_000);
                    if (thenShare) {
                        share();
                    }
                }
                showButtons();
            });
        });
    }

    private void share() {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, output)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(null, output));
        try {
            startActivity(Intent.createChooser(send, null));
        } catch (RuntimeException ignored) {
            // Nothing to share to.
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (preview != null) {
            preview.clear();
        }
        work.shutdownNow();
    }
}
