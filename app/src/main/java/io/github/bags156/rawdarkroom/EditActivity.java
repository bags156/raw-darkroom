package io.github.bags156.rawdarkroom;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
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
import io.github.bags156.rawdarkroom.photo.Tune;
import io.github.bags156.rawdarkroom.ui.LookStrip;
import io.github.bags156.rawdarkroom.ui.PhotoView;
import io.github.bags156.rawdarkroom.ui.Track;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.FileNotFoundException;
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

    /** Longest side of the photo while a slider is moved, so that it follows the finger. */
    private static final int MOVING_SIZE = 1000;

    private static final int STRENGTH = 0;
    private static final String[] CONTROLS = {"Strength", "Light", "Contrast", "Warmth", "Color"};
    private static final String[] SPOKEN = {"How strong the look is", "Lighter or darker",
        "More or less contrast", "Warmer or cooler", "More or less color"};
    /** So close to the middle, the slider means nothing at all. */
    private static final int SNAP = 4;

    /** Saving goes on when the screen is left. */
    private static final ExecutorService SAVING = Executors.newSingleThreadExecutor();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();

    private PhotoView view;
    private TextView pill;
    private TextView headline;
    private TextView detail;
    private LookStrip strip;
    private View controls;
    private final TextView[] tabs = new TextView[CONTROLS.length];
    private SeekBar bar;
    private Track track;
    private TextView amount;
    /** The control that the slider moves now. */
    private int control;
    /** How strong the look is, 0 to 100, and what the hand adds, -100 to 100 each. */
    private final int[] values = {100, 0, 0, 0, 0};
    private boolean moving;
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
    /** The photo for {@link #MOVING_SIZE}. */
    private Bitmap rawSmall;
    /** The tuned photo on the screen, and what it shows; one more of each size waits its turn. */
    private Bitmap tuned;
    private String tunedOf;
    private Bitmap spareSmall;
    private Bitmap spareLarge;
    private boolean tuning;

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

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout names = new LinearLayout(this);
        names.setPadding(Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), 0);
        for (int i = 0; i < CONTROLS.length; i++) {
            final int which = i;
            TextView t = Ui.text(this, CONTROLS[i], 14, Ui.TEXT_2, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setMinHeight(Ui.dp(this, 44));
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(v -> control(which));
            tabs[i] = t;
            names.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, CONTROLS[i].length() > 6 ? 1.25f : 1f));
        }
        panel.addView(names, Ui.matchWidth());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(pad, 0, pad, 0);
        bar = new SeekBar(this);
        Ui.tint(bar);
        track = new Track(this);
        bar.setProgressDrawable(track);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                if (fromUser) {
                    int v = control == STRENGTH ? progress : progress - 100;
                    values[control] = control != STRENGTH && Math.abs(v) <= SNAP ? 0 : v;
                    showValue();
                    changed();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
                moving = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                moving = false;
                control(control);
                changed();
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));
        amount = Ui.text(this, "", 13.5f, Ui.TEXT_2, false);
        amount.setGravity(Gravity.END);
        amount.setMinWidth(Ui.dp(this, 42));
        row.addView(amount);
        panel.addView(row, Ui.matchWidth());
        controls = panel;
        bottom.addView(panel, Ui.matchWidth());
        control(STRENGTH);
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
        for (TextView t : tabs) {
            t.setEnabled(on);
        }
        controls.setAlpha(on ? 1f : 0.4f);
    }

    // ----------------------------------------------------------------------------- Controls

    /** Gives the slider to one of the controls. */
    private void control(int which) {
        control = which;
        track.zero(which == STRENGTH ? 0f : 0.5f);
        bar.setMax(which == STRENGTH ? 100 : 200);
        bar.setProgress(which == STRENGTH ? values[which] : values[which] + 100);
        bar.setContentDescription(SPOKEN[which]);
        showValue();
    }

    private void showValue() {
        int v = values[control];
        amount.setText(control == STRENGTH ? String.format(Locale.US, "%d%%", v)
                : (v == 0 ? "0" : String.format(Locale.US, "%+d", v)));
        for (int i = 0; i < tabs.length; i++) {
            // What was changed stays marked, so that it can be found again.
            boolean used = i != STRENGTH && values[i] != 0;
            tabs[i].setText(used ? CONTROLS[i] + " •" : CONTROLS[i]);
            tabs[i].setTextColor(i == control ? Ui.TEXT : (used ? Ui.ACCENT : Ui.TEXT_3));
        }
    }

    private Tune tune() {
        return new Tune(values[1] / 100f, values[2] / 100f, values[3] / 100f, values[4] / 100f);
    }

    /** A slider moved: shows what it does. */
    private void changed() {
        showPicked();
        showButtons();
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
                final boolean isRaw = Media.isRaw(resolver, source, name);
                final Bitmap photo = Media.decode(resolver, source, VIEW_SIZE);
                final Bitmap copy = copy(photo);
                show(() -> {
                    original = photo;
                    raw = copy;
                    view.show(photo, null);
                    headline.setText("Finding photos like this…");
                    detail.setText("Comparing it with 25,000 photos by photographers");
                });
                final Retoucher.Plan found = Converter.study(copy, isRaw);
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
                    Converter.render(found, look, 1f, Tune.NONE, small, b);
                    pictures.add(b);
                }
                float m = Math.min(1f, MOVING_SIZE
                        / (float) Math.max(copy.getWidth(), copy.getHeight()));
                final Bitmap forMoving = copy(Bitmap.createScaledBitmap(copy,
                        Math.max(1, Math.round(copy.getWidth() * m)),
                        Math.max(1, Math.round(copy.getHeight() * m)), true));
                final Bitmap best = copy(copy);
                Converter.render(found, chosen.get(1), 1f, Tune.NONE, copy, best);
                show(() -> {
                    plan = found;
                    rawSmall = forMoving;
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
                    controls.setVisibility(View.INVISIBLE);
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
        if (e instanceof FileNotFoundException || e instanceof SecurityException) {
            return "It is no longer there, or this app is not allowed to see it.";
        }
        if (e instanceof ImageDecoder.DecodeException) {
            return "The file is damaged, or of a kind that Android cannot read.";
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
            // A new look starts at full strength. What the hand added is about the photo and stays.
            values[STRENGTH] = 100;
            control(control);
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
        if (!tune().isNone()) {
            showTuned();
            return;
        }
        view.setMix(values[STRENGTH] / 100f);
        Bitmap b = kept.get(picked);
        if (b != null) {
            view.show(original, b);
        } else if (!busy) {
            render(picked);
        }
    }

    /** Works out the photo with everything the sliders say, always for the newest position. */
    private void showTuned() {
        final String wanted = choice() + (moving ? " small" : "");
        if (wanted.equals(tunedOf)) {
            view.setMix(1f);
            view.show(original, tuned);
            return;
        }
        if (tuning) {
            return; // It looks again when it is done.
        }
        tuning = true;
        final boolean small = moving;
        final Look look = looks.get(picked);
        final float strength = values[STRENGTH] / 100f;
        final Tune tune = tune();
        final Bitmap from = small ? rawSmall : raw;
        final Bitmap spare = small ? spareSmall : spareLarge;
        if (small) {
            spareSmall = null;
        } else {
            spareLarge = null;
        }
        try {
            work.execute(() -> {
                Bitmap done;
                try {
                    done = spare != null ? spare : copy(from);
                    Converter.render(plan, look, strength, tune, from, done);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    show(() -> {
                        tuning = false;
                        sayBriefly("Could not show this: " + describe(e));
                    });
                    return;
                }
                final Bitmap b = done;
                show(() -> {
                    tuning = false;
                    Bitmap before = tuned;
                    tuned = b;
                    tunedOf = wanted;
                    if (picked > 0 && !tune().isNone()) {
                        view.setMix(1f);
                        view.show(original, b);
                    }
                    // The one before is off the screen now and can be used again.
                    if (before != null && before.getWidth() == rawSmall.getWidth()) {
                        spareSmall = before;
                    } else if (before != null) {
                        spareLarge = before;
                    }
                    showPicked();
                });
            });
        } catch (RejectedExecutionException e) {
            tuning = false; // The screen is closing.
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
                    Converter.render(plan, look, 1f, Tune.NONE, raw, done);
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
        return picked + "@" + values[STRENGTH] + tune();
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
        final float strength = values[STRENGTH] / 100f;
        final Tune tune = tune();
        SAVING.execute(() -> {
            Uri saved = null;
            String problem = null;
            try {
                ContentResolver resolver = app.getContentResolver();
                saved = Converter.convert(resolver, photo, title, Media.dateTaken(resolver, photo),
                        decided, look, strength, tune);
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
