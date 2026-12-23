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
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.photo.Look;
import io.github.bags156.rawdarkroom.photo.Retoucher;
import io.github.bags156.rawdarkroom.ui.LookStrip;
import io.github.bags156.rawdarkroom.ui.PhotoView;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Edits one photo: finds photos like it, shows it in the looks photographers gave those, with the
 * best match chosen, and saves a full-size copy. Reached from the home screen, and from the Share
 * and Edit menus of other apps.
 */
public class EditActivity extends Activity {

    /** Longest side of the photo on the screen, in pixels. */
    private static final int VIEW_SIZE = 2400;
    /** Looks to choose from, besides the original and black and white. */
    private static final int LOOKS = 9;
    /** Looks kept at screen size, so that going back to one is immediate. */
    private static final int KEPT = 4;

    /** Saving goes on when the screen is left. */
    private static final ExecutorService SAVING = Executors.newSingleThreadExecutor();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();

    private PhotoView view;
    private TextView pill;
    private TextView headline;
    private TextView detail;
    private LookStrip strip;
    private View strengthRow;
    private SeekBar bar;
    private TextView amount;
    private TextView share;
    private TextView save;

    private Uri source;
    private String name = "photo";
    private Bitmap original;
    /** The same photo, never on the screen, to edit from. */
    private Bitmap raw;
    private Retoucher.Plan plan;
    /** What the strip shows; the original, first, is null. */
    private final List<Look> looks = new ArrayList<>();
    private int picked;
    private boolean ready;
    private boolean busy;
    private boolean hinted;
    private final LinkedHashMap<Integer, Bitmap> kept = new LinkedHashMap<>(8, 0.75f, true);

    private boolean saving;
    /** The saved copy, and the look and strength it was saved with. */
    private Uri output;
    private String outputOf;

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
        ImageView close = Ui.icon(this, R.drawable.ic_close, "Close");
        close.setOnClickListener(v -> finish());
        top.addView(close);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        share = Ui.link(this, "Share");
        share.setTextSize(15);
        share.setTextColor(Ui.TEXT);
        int side = Ui.dp(this, 18);
        share.setPadding(side, Ui.dp(this, 12), side, Ui.dp(this, 12));
        share.setOnClickListener(v -> save(true));
        top.addView(share);
        save = Ui.button(this, "Save", true);
        save.setMinHeight(Ui.dp(this, 42));
        save.setMinWidth(Ui.dp(this, 88));
        save.setOnClickListener(v -> save(false));
        top.addView(save);
        root.addView(top, Ui.matchWidth());

        FrameLayout middle = new FrameLayout(this);
        view = new PhotoView(this);
        view.setListener(holding -> {
            if (holding) {
                hinted = true;
                say("Original");
            } else {
                say(null);
            }
        });
        middle.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pill = Ui.pill(this);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pillLp.bottomMargin = Ui.dp(this, 14);
        pillLp.leftMargin = Ui.dp(this, 16);
        pillLp.rightMargin = Ui.dp(this, 16);
        middle.addView(pill, pillLp);
        root.addView(middle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(Ui.BG);
        final int pad = Ui.dp(this, 16);
        headline = Ui.text(this, "", 17, Ui.TEXT, true);
        headline.setSingleLine(true);
        LinearLayout.LayoutParams textLp = Ui.matchWidth();
        textLp.setMargins(pad, pad, pad, 0);
        bottom.addView(headline, textLp);
        detail = Ui.text(this, "", 13.5f, Ui.TEXT_2, false);
        LinearLayout.LayoutParams detailLp = Ui.matchWidth();
        detailLp.setMargins(pad, Ui.dp(this, 1), pad, 0);
        bottom.addView(detail, detailLp);

        strip = new LookStrip(this);
        strip.setPadding(pad, 0, pad, 0);
        strip.setListener(this::pick);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 124));
        stripLp.topMargin = Ui.dp(this, 12);
        bottom.addView(strip, stripLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(pad, Ui.dp(this, 6), pad, 0);
        row.addView(Ui.text(this, "Strength", 13.5f, Ui.TEXT_2, false));
        bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(100);
        Ui.tint(bar);
        bar.setContentDescription("How strong the look is");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                amount.setText(String.format(Locale.US, "%d%%", progress));
                view.setMix(progress / 100f);
                showButtons();
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));
        amount = Ui.text(this, "100%", 13.5f, Ui.TEXT_2, false);
        amount.setGravity(Gravity.END);
        amount.setMinWidth(Ui.dp(this, 40));
        row.addView(amount);
        strengthRow = row;
        bottom.addView(row, Ui.matchWidth());
        root.addView(bottom, Ui.matchWidth());

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(Ui.dp(this, 6) + bars.left, Ui.dp(this, 6) + bars.top,
                    pad + bars.right, Ui.dp(this, 6));
            bottom.setPadding(bars.left, 0, bars.right, Ui.dp(this, 8) + bars.bottom);
            return insets;
        });
        setContentView(root);
        say(null);
        headline.setText("Opening…");
        detail.setText(" ");
        strip.showPlaceholders(5);
        showButtons();
    }

    private void showButtons() {
        boolean done = output != null && choice().equals(outputOf);
        save.setText(saving ? "Saving…" : (done ? "Saved" : "Save"));
        enable(save, ready && picked > 0 && !saving && !done);
        enable(share, ready && picked > 0 && !saving);
        boolean on = ready && picked > 0 && !saving;
        bar.setEnabled(on);
        strengthRow.setAlpha(on ? 1f : 0.4f);
    }

    private static void enable(TextView button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : 0.45f);
    }

    private void say(String text) {
        pill.removeCallbacks(hush);
        pill.setText(text);
        pill.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private final Runnable hush = () -> say(null);

    private void sayBriefly(String text) {
        say(text);
        pill.postDelayed(hush, 2_600);
    }

    // ------------------------------------------------------------------------------ Opening

    private void load() {
        final ContentResolver resolver = getContentResolver();
        work.execute(() -> {
            try {
                final Bitmap photo = Media.decode(resolver, source, VIEW_SIZE);
                final Bitmap copy = copy(photo);
                show(() -> {
                    original = photo;
                    raw = copy;
                    view.show(photo, null);
                    headline.setText("Finding photos like this…");
                    detail.setText("Comparing it with 25,000 photos by photographers");
                });
                final Retoucher.Plan found = Converter.study(copy);
                List<Look> all = found.looks(AutoSettings.liked(this));
                final List<Look> chosen = new ArrayList<>();
                chosen.add(null);
                chosen.addAll(all.subList(0, Math.min(LOOKS, all.size())));
                chosen.add(found.blackAndWhite());

                // The photo in small, in every look.
                float k = Math.min(1f, LookStrip.pictureSize(this)
                        / (float) Math.max(copy.getWidth(), copy.getHeight()));
                Bitmap small = Bitmap.createScaledBitmap(copy, Math.max(1, Math.round(copy.getWidth() * k)),
                        Math.max(1, Math.round(copy.getHeight() * k)), true);
                small = copy(small);
                final List<Bitmap> pictures = new ArrayList<>();
                pictures.add(copy(small));
                for (Look look : chosen.subList(1, chosen.size())) {
                    Bitmap b = copy(small);
                    Converter.render(found, look, 1f, small, b);
                    pictures.add(b);
                }
                final Bitmap best = copy(copy);
                Converter.render(found, chosen.get(1), 1f, copy, best);
                show(() -> {
                    plan = found;
                    looks.addAll(chosen);
                    strip.clear();
                    for (int i = 0; i < chosen.size(); i++) {
                        strip.add(i == 0 ? "Original" : chosen.get(i).name,
                                i == 1 ? "Best match" : null, pictures.get(i));
                    }
                    describeMatch();
                    kept.put(1, best);
                    ready = true;
                    pick(1);
                    if (!hinted) {
                        sayBriefly("Hold the photo to see the original");
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                show(() -> {
                    strip.clear();
                    headline.setText("Could not open this photo");
                    detail.setText(describe(e));
                });
            }
        });
    }

    private void describeMatch() {
        StringBuilder words = new StringBuilder();
        for (String w : plan.words()) {
            words.append(words.length() == 0 ? "" : " · ").append(w);
        }
        headline.setText(words.length() == 0 ? "Your photo" : words);
        detail.setText(String.format(Locale.US, "Looks from %,d similar photos", plan.photos()));
    }

    private static Bitmap copy(Bitmap b) throws IOException {
        Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
        if (c == null) {
            throw new IOException("not enough memory");
        }
        return c;
    }

    /** Runs something on the main thread, unless the screen is gone by then. */
    private void show(Runnable r) {
        ui.post(() -> {
            if (!isDestroyed()) {
                r.run();
            }
        });
    }

    private static String describe(Throwable e) {
        if (e instanceof OutOfMemoryError) {
            return "There is not enough memory.";
        }
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    // -------------------------------------------------------------------------------- Looks

    private void pick(int index) {
        if (!ready || saving) {
            return;
        }
        if (index != picked) {
            // A new look starts at full strength.
            bar.setProgress(100);
        }
        picked = index;
        strip.pick(index);
        showPicked();
        showButtons();
    }

    private void showPicked() {
        if (picked == 0) {
            view.show(original, null);
            return;
        }
        Bitmap b = kept.get(picked);
        if (b != null) {
            view.show(original, b);
        } else if (!busy) {
            render(picked);
        }
    }

    private void render(final int index) {
        busy = true;
        final Look look = looks.get(index);
        Bitmap spare = null;
        if (kept.size() >= KEPT) {
            // The one not looked at for longest makes room; it is not on the screen.
            Map.Entry<Integer, Bitmap> oldest = kept.entrySet().iterator().next();
            spare = oldest.getValue();
            kept.remove(oldest.getKey());
        }
        final Bitmap into = spare;
        try {
            work.execute(() -> {
                Bitmap done = null;
                String problem = null;
                try {
                    done = into != null ? into : copy(raw);
                    Converter.render(plan, look, 1f, raw, done);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    done = null;
                    problem = describe(e);
                }
                final Bitmap b = done;
                final String why = problem;
                show(() -> {
                    busy = false;
                    if (b == null) {
                        sayBriefly("Could not show this look: " + why);
                        return;
                    }
                    kept.put(index, b);
                    showPicked();
                });
            });
        } catch (RejectedExecutionException e) {
            busy = false; // The screen is closing.
        }
    }

    // ------------------------------------------------------------------------------- Saving

    /** What would be saved now. */
    private String choice() {
        return picked + "@" + bar.getProgress();
    }

    private void save(final boolean thenShare) {
        if (!ready || saving || picked == 0) {
            return;
        }
        final String choice = choice();
        if (output != null && choice.equals(outputOf)) {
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
        final Look look = looks.get(picked);
        final float strength = bar.getProgress() / 100f;
        SAVING.execute(() -> {
            Uri saved = null;
            String problem = null;
            try {
                ContentResolver resolver = app.getContentResolver();
                saved = Converter.convert(resolver, photo, title, Media.dateTaken(resolver, photo),
                        decided, look, strength);
                AutoSettings.like(app, Retoucher.number(look));
                AutoSettings.record(app, photo, saved, title);
            } catch (InterruptedException e) {
                problem = "interrupted";
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                problem = describe(e);
            }
            final Uri uri = saved;
            final String why = problem;
            show(() -> {
                saving = false;
                if (uri == null) {
                    say("Could not save: " + why);
                } else {
                    output = uri;
                    outputOf = choice;
                    // An app that asked for an edit gets the copy.
                    setResult(RESULT_OK, new Intent().setData(uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    sayBriefly("Saved as a copy in your gallery");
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
        work.shutdownNow();
    }
}
