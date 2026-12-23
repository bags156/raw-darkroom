package io.github.bags156.rawdarkroom;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoConvert;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.auto.Scanner;
import io.github.bags156.rawdarkroom.ui.CompareView;
import io.github.bags156.rawdarkroom.ui.Preview;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The home screen: open photos, improve new ones automatically, how strong, and what was improved
 * lately. The RAW darkroom is one tap away.
 */
public class HomeActivity extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final int REQUEST_PHOTOS = 10;
    private static final int REQUEST_PICK = 11;
    /** Longest side of the before/after preview, in pixels. */
    private static final int HERO_SIZE = 1280;
    private static final int RECENT_COUNT = 12;

    /** Conversions of picked photos keep going if the screen is rotated or closed. */
    private static final ExecutorService MANUAL = Executors.newSingleThreadExecutor();
    private static volatile String manualStatus;
    private static volatile boolean manualRunning;
    private static WeakReference<HomeActivity> visible = new WeakReference<>(null);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final AtomicInteger heroGeneration = new AtomicInteger();

    private LinearLayout heroCard;
    private LinearLayout emptyCard;
    private CompareView hero;
    private Preview heroPreview;
    private TextView heroCaption;
    private Switch autoSwitch;
    private View statusDot;
    private TextView statusLine;
    private TextView statsLine;
    private TextView errorLine;
    private TextView fixLink;
    private View colorOsHint;
    private SeekBar strengthBar;
    private TextView strengthValue;
    private View recentSection;
    private LinearLayout recentRow;
    private TextView openButton;
    private TextView progressLine;

    private String shownHistory;
    private boolean updatingSwitch;
    private boolean photoAccessDenied;

    // ------------------------------------------------------------------------------- Layout

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // New Android versions always draw behind the bars; do the same on older ones.
        getWindow().setDecorFitsSystemWindows(false);

        FrameLayout root = new FrameLayout(this);
        // Keeps the text from running into the clock when the page is scrolled.
        final View behindClock = new View(this);
        behindClock.setBackgroundColor(Ui.BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int side = Ui.dp(this, 20);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(side + bars.left, Ui.dp(this, 20) + bars.top,
                    side + bars.right, Ui.dp(this, 28) + bars.bottom);
            behindClock.getLayoutParams().height = bars.top;
            behindClock.requestLayout();
            return insets;
        });
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header.
        content.addView(Ui.overline(this, "Raw Darkroom"));
        TextView title = Ui.text(this, "Better photos", 32, Ui.TEXT, true);
        content.addView(title, Ui.matchWidth(this, 4));
        TextView subtitle = Ui.text(this, "Open a photo and its light and color are edited to "
                + "suit what is in it.", 15, Ui.TEXT_2, false);
        content.addView(subtitle, Ui.matchWidth(this, 6));

        openButton = Ui.button(this, "Open photos", true);
        openButton.setOnClickListener(v -> pickPhotos());
        content.addView(openButton, Ui.matchWidth(this, 20));
        progressLine = Ui.text(this, "", 13, Ui.TEXT_2, false);
        progressLine.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(progressLine, Ui.matchWidth(this, 10));

        // Latest photo, before and after.
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setBackground(Ui.rounded(Ui.CARD, Ui.CARD_EDGE, 22, this));
        hero = new CompareView(this);
        hero.setCropToFill(true, 22);
        hero.setAutoHeight(true);
        heroPreview = new Preview(hero, background);
        heroCard.addView(hero, Ui.matchWidth());
        LinearLayout captionRow = row();
        int cp = Ui.dp(this, 16);
        captionRow.setPadding(cp, Ui.dp(this, 12), cp, Ui.dp(this, 12));
        heroCaption = Ui.text(this, "", 13, Ui.TEXT_2, false);
        heroCaption.setSingleLine(true);
        heroCaption.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        captionRow.addView(heroCaption, weighted());
        TextView fullScreen = Ui.link(this, "Full screen");
        fullScreen.setOnClickListener(v -> openLatest());
        captionRow.addView(fullScreen);
        heroCard.addView(captionRow, Ui.matchWidth());
        heroCard.setVisibility(View.GONE);
        content.addView(heroCard, Ui.matchWidth(this, 22));

        emptyCard = Ui.card(this);
        emptyCard.addView(Ui.text(this, "Your photos show up here", 17, Ui.TEXT, true));
        TextView emptyText = Ui.text(this, "Open one above, share one to Raw Darkroom from your "
                + "gallery, or have new photos improved automatically below.",
                14, Ui.TEXT_2, false);
        emptyCard.addView(emptyText, Ui.matchWidth(this, 6));
        content.addView(emptyCard, Ui.matchWidth(this, 22));

        // Automatic conversion.
        LinearLayout autoCard = Ui.card(this);
        LinearLayout switchRow = row();
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(Ui.text(this, "Improve new photos automatically", 17, Ui.TEXT, true));
        LinearLayout statusRow = row();
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        int dot = Ui.dp(this, 8);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dot, dot);
        dotLp.rightMargin = Ui.dp(this, 8);
        statusRow.addView(statusDot, dotLp);
        statusLine = Ui.text(this, "", 14, Ui.TEXT_2, false);
        statusRow.addView(statusLine, weighted());
        labels.addView(statusRow, Ui.matchWidth(this, 4));
        switchRow.addView(labels, weighted());
        autoSwitch = new Switch(this);
        Ui.tint(autoSwitch);
        autoSwitch.setContentDescription("Improve new photos from your camera automatically");
        autoSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (!updatingSwitch) {
                onSwitch(checked);
            }
        });
        switchRow.addView(autoSwitch);
        autoCard.addView(switchRow, Ui.matchWidth());
        statsLine = Ui.text(this, "", 13, Ui.TEXT_3, false);
        autoCard.addView(statsLine, Ui.matchWidth(this, 10));
        errorLine = Ui.text(this, "", 13, Ui.BAD, false);
        autoCard.addView(errorLine, Ui.matchWidth(this, 6));
        fixLink = Ui.link(this, "");
        autoCard.addView(fixLink, Ui.matchWidth(this, 4));

        LinearLayout hint = new LinearLayout(this);
        hint.setOrientation(LinearLayout.VERTICAL);
        hint.addView(Ui.divider(this));
        hint.addView(Ui.text(this, "Photos arriving late? On ColorOS, also turn on Auto launch "
                + "and Allow background activity for Raw Darkroom.", 13, Ui.TEXT_3, false));
        TextView appSettings = Ui.link(this, "App settings");
        appSettings.setOnClickListener(v -> openAppSettings());
        hint.addView(appSettings, Ui.matchWidth(this, 2));
        colorOsHint = hint;
        autoCard.addView(hint, Ui.matchWidth());
        content.addView(autoCard, Ui.matchWidth(this, 14));

        // Strength.
        LinearLayout strengthCard = Ui.card(this);
        LinearLayout strengthRow = row();
        strengthRow.addView(Ui.text(this, "Strength", 17, Ui.TEXT, true), weighted());
        strengthValue = Ui.text(this, "", 15, Ui.TEXT_2, true);
        strengthRow.addView(strengthValue);
        strengthCard.addView(strengthRow, Ui.matchWidth());
        strengthBar = new SeekBar(this);
        strengthBar.setMax(Math.round(100 * AutoSettings.MOST_STRENGTH));
        Ui.tint(strengthBar);
        strengthBar.setContentDescription("How strong the edit is");
        strengthBar.setProgress(Math.round(AutoSettings.strength(this) * 100f));
        showStrength(strengthBar.getProgress());
        strengthBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                showStrength(progress);
                heroPreview.set(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                AutoSettings.setStrength(HomeActivity.this, bar.getProgress() / 100f);
            }
        });
        LinearLayout.LayoutParams barLp = Ui.matchWidth(this, 10);
        strengthCard.addView(strengthBar, barLp);
        strengthCard.addView(Ui.text(this, "For new photos. 100% is what the app thinks suits a "
                + "photo; drag to see less or more on the latest one.", 13, Ui.TEXT_3, false),
                Ui.matchWidth(this, 10));
        content.addView(strengthCard, Ui.matchWidth(this, 14));

        // Recent conversions.
        LinearLayout recent = new LinearLayout(this);
        recent.setOrientation(LinearLayout.VERTICAL);
        recent.addView(Ui.overline(this, "Recent"));
        HorizontalScrollView recentScroll = new HorizontalScrollView(this);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentRow = row();
        recentScroll.addView(recentRow);
        recent.addView(recentScroll, Ui.matchWidth(this, 10));
        recentSection = recent;
        content.addView(recent, Ui.matchWidth(this, 24));

        // Actions.
        TextView darkroom = Ui.button(this, "Open the RAW darkroom", false);
        darkroom.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)));
        content.addView(darkroom, Ui.matchWidth(this, 24));

        TextView footer = Ui.text(this, "Improved copies are saved to Pictures/"
                + Media.OUTPUT_FOLDER + ". Your originals are never changed.",
                12, Ui.TEXT_3, false);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(footer, Ui.matchWidth(this, 22));

        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(behindClock, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP));
        setContentView(root);
        if (savedInstanceState == null) {
            handle(getIntent());
        }
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private static LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    // ---------------------------------------------------------------------------- Lifecycle

    @Override
    protected void onStart() {
        super.onStart();
        visible = new WeakReference<>(this);
        AutoSettings.prefs(this).registerOnSharedPreferenceChangeListener(this);
        refreshAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        // Catch up on anything taken while the job was held back.
        AutoConvert.arm(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        AutoSettings.prefs(this).unregisterOnSharedPreferenceChangeListener(this);
        if (visible.get() == this) {
            visible = new WeakReference<>(null);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        background.shutdownNow();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        refreshAll();
    }

    private void refreshAll() {
        refreshStatus();
        refreshHistory();
        showManualStatus();
    }

    // ------------------------------------------------------------------------------ Status

    private void refreshStatus() {
        boolean enabled = AutoSettings.isEnabled(this);
        boolean access = Scanner.hasPhotoAccess(this);
        boolean restricted = AutoConvert.isRestricted(this);
        updatingSwitch = true;
        autoSwitch.setChecked(enabled);
        updatingSwitch = false;

        int dotColour;
        String status;
        String fix = null;
        Runnable fixAction = null;
        if (!enabled) {
            dotColour = Ui.TEXT_3;
            status = "Off · for photos you take with your camera";
        } else if (!access) {
            dotColour = Ui.BAD;
            status = "Paused · needs access to all your photos";
            fix = photoAccessDenied ? "Allow photo access in app settings" : "Allow photo access";
            fixAction = photoAccessDenied ? this::openAppSettings : this::requestPhotoAccess;
        } else if (restricted) {
            dotColour = Ui.ACCENT;
            status = "On · Android may hold it back for hours";
            fix = "Let it run in the background";
            fixAction = this::requestUnrestricted;
        } else {
            dotColour = Ui.GOOD;
            status = "On · watching your camera";
        }
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(dotColour);
        statusDot.setBackground(d);
        statusLine.setText(status);

        if (fix != null) {
            final Runnable action = fixAction;
            fixLink.setText(fix);
            fixLink.setOnClickListener(v -> action.run());
            fixLink.setVisibility(View.VISIBLE);
        } else {
            fixLink.setVisibility(View.GONE);
        }

        int count = AutoSettings.convertedCount(this);
        long lastRun = AutoSettings.lastRun(this);
        StringBuilder stats = new StringBuilder();
        stats.append(count == 0 ? "Nothing improved yet"
                : count + (count == 1 ? " photo improved" : " photos improved"));
        if (enabled && lastRun > 0) {
            stats.append(" · last checked ").append(ago(lastRun));
        }
        statsLine.setText(stats);

        String error = AutoSettings.lastError(this);
        errorLine.setText(error == null ? "" : "Last problem: " + error);
        errorLine.setVisibility(error == null ? View.GONE : View.VISIBLE);
        colorOsHint.setVisibility(enabled && access ? View.VISIBLE : View.GONE);
    }

    private static String ago(long time) {
        long d = System.currentTimeMillis() - time;
        if (d < 60_000) {
            return "just now";
        }
        if (d < 3_600_000) {
            return (d / 60_000) + " min ago";
        }
        if (d < 86_400_000) {
            return (d / 3_600_000) + " h ago";
        }
        return DateUtils.formatDateTime(null, time,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH);
    }

    private void showStrength(int progress) {
        strengthValue.setText(String.format(Locale.US, "%d%%", progress));
    }

    // ------------------------------------------------------------------------------ Switch

    private void onSwitch(boolean on) {
        if (on) {
            AutoConvert.enable(this);
            if (!Scanner.hasPhotoAccess(this)) {
                requestPhotoAccess();
            } else if (AutoConvert.isRestricted(this)) {
                requestUnrestricted();
            }
        } else {
            AutoConvert.disable(this);
        }
        refreshStatus();
    }

    private void requestPhotoAccess() {
        String read = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        requestPermissions(new String[] {read, Manifest.permission.ACCESS_MEDIA_LOCATION},
                REQUEST_PHOTOS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQUEST_PHOTOS) {
            return;
        }
        if (Scanner.hasPhotoAccess(this)) {
            photoAccessDenied = false;
            if (AutoSettings.isEnabled(this)) {
                // Start from the newest photo now that the library can be seen.
                AutoConvert.enable(this);
                if (AutoConvert.isRestricted(this)) {
                    requestUnrestricted();
                }
            }
        } else {
            // Android stops showing the dialog after a refusal; settings is the way back.
            photoAccessDenied = true;
        }
        refreshStatus();
    }

    @android.annotation.SuppressLint("BatteryLife")
    private void requestUnrestricted() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            openAppSettings();
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) {
            // No settings screen to show.
        }
    }

    // ----------------------------------------------------------------------- Latest photo

    private void refreshHistory() {
        List<AutoSettings.Entry> history = AutoSettings.history(this);
        String key = history.isEmpty() ? "" : history.get(0).output + "#" + history.size();
        if (key.equals(shownHistory)) {
            if (!history.isEmpty()) {
                heroCaption.setText(caption(history.get(0)));
            }
            return;
        }
        shownHistory = key;
        loadHero(history.isEmpty() ? null : history.get(0));
        loadRecent(history);
    }

    private String caption(AutoSettings.Entry e) {
        return e.name + "  ·  " + ago(e.time);
    }

    private void loadHero(final AutoSettings.Entry entry) {
        final int generation = heroGeneration.incrementAndGet();
        if (entry == null) {
            heroCard.setVisibility(View.GONE);
            emptyCard.setVisibility(View.VISIBLE);
            return;
        }
        heroCaption.setText(caption(entry));
        final ContentResolver resolver = getContentResolver();
        final int strength = strengthBar.getProgress();
        background.execute(() -> {
            Preview.Prepared photo = null;
            Bitmap after = null;
            try {
                photo = Preview.prepare(Media.decode(resolver, entry.source, HERO_SIZE), strength);
            } catch (IOException | RuntimeException | OutOfMemoryError | InterruptedException e) {
                photo = null;
            }
            if (photo == null) {
                // The original is gone (or unreadable): show the copy alone.
                try {
                    after = Media.decode(resolver, entry.output, HERO_SIZE);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    after = null;
                }
            }
            final Preview.Prepared p = photo;
            final Bitmap a = after;
            ui.post(() -> {
                if (generation != heroGeneration.get() || isDestroyed()) {
                    return;
                }
                if (p != null) {
                    heroPreview.show(p, strengthBar.getProgress());
                } else if (a != null) {
                    heroPreview.clear();
                    hero.setImages(null, a);
                    hero.setMix(1f);
                } else {
                    AutoSettings.forget(this, entry.output);
                    return;
                }
                heroCard.setVisibility(View.VISIBLE);
                emptyCard.setVisibility(View.GONE);
            });
        });
    }

    private void openLatest() {
        List<AutoSettings.Entry> history = AutoSettings.history(this);
        if (!history.isEmpty()) {
            openCompare(history.get(0));
        }
    }

    private void openCompare(AutoSettings.Entry e) {
        Intent intent = new Intent(this, CompareActivity.class);
        intent.putExtra(CompareActivity.EXTRA_SOURCE, e.source);
        intent.putExtra(CompareActivity.EXTRA_OUTPUT, e.output);
        intent.putExtra(CompareActivity.EXTRA_NAME, e.name);
        startActivity(intent);
    }

    // ------------------------------------------------------------------------------ Recent

    private void loadRecent(List<AutoSettings.Entry> history) {
        recentRow.removeAllViews();
        recentSection.setVisibility(history.size() > 1 ? View.VISIBLE : View.GONE);
        final ContentResolver resolver = getContentResolver();
        final int size = Ui.dp(this, 84);
        final int px = Math.min(320, size);
        for (int i = 0; i < history.size() && i < RECENT_COUNT; i++) {
            final AutoSettings.Entry e = history.get(i);
            final ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(Ui.rounded(Ui.CARD, 0, 16, this));
            thumb.setContentDescription(e.name);
            Ui.roundCorners(thumb, 16);
            thumb.setOnClickListener(v -> openCompare(e));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = Ui.dp(this, 10);
            recentRow.addView(thumb, lp);
            background.execute(() -> {
                Bitmap b = null;
                try {
                    b = resolver.loadThumbnail(e.output, new Size(px, px), null);
                } catch (IOException | RuntimeException ignored) {
                    b = null;
                }
                final Bitmap bitmap = b;
                ui.post(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    if (bitmap == null) {
                        recentRow.removeView(thumb);
                    } else {
                        thumb.setImageBitmap(bitmap);
                    }
                });
            });
        }
    }

    // -------------------------------------------------------------------- Converting picked

    private void pickPhotos() {
        if (manualRunning) {
            return;
        }
        Intent intent;
        if (Build.VERSION.SDK_INT >= 33) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.setType("image/*");
            intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,
                    Math.min(50, MediaStore.getPickImagesMaxLimit()));
        } else {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(intent, REQUEST_PICK);
        } catch (RuntimeException e) {
            progressLine.setText("No photo picker is available on this phone.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK || resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = urisIn(data);
        if (uris.size() == 1) {
            startActivity(EditActivity.intent(this, uris.get(0)));
        } else if (!uris.isEmpty()) {
            convertPicked(uris);
        }
    }

    private static List<Uri> urisIn(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) {
                    uris.add(u);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        return uris;
    }

    private static final String ACTION_CONVERT = "convert";

    /** Improves several photos that another app shared, with the progress on the home screen. */
    static void convertAll(Activity from, List<Uri> photos) {
        ClipData clip = ClipData.newRawUri(null, photos.get(0));
        for (int i = 1; i < photos.size(); i++) {
            clip.addItem(new ClipData.Item(photos.get(i)));
        }
        Intent intent = new Intent(from, HomeActivity.class).setAction(ACTION_CONVERT)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(clip);
        from.startActivity(intent);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        if (intent == null || !ACTION_CONVERT.equals(intent.getAction())) {
            return;
        }
        List<Uri> uris = urisIn(intent);
        if (manualRunning) {
            progressLine.setText("Still busy with the previous photos. Share these again shortly.");
        } else if (!uris.isEmpty()) {
            convertPicked(uris);
        }
    }

    private void convertPicked(final List<Uri> uris) {
        final Context app = getApplicationContext();
        final ContentResolver resolver = app.getContentResolver();
        final float strength = AutoSettings.strength(this);
        manualRunning = true;
        setManualStatus("Improving " + uris.size() + (uris.size() == 1 ? " photo…" : " photos…"));
        MANUAL.execute(() -> {
            int done = 0;
            String error = null;
            for (int i = 0; i < uris.size(); i++) {
                Uri uri = uris.get(i);
                setManualStatus("Improving " + (i + 1) + " of " + uris.size() + "…");
                try {
                    String name = Media.displayName(resolver, uri);
                    Uri output = Converter.convert(resolver, uri, name, Media.dateTaken(resolver, uri),
                            strength, null);
                    AutoSettings.record(app, uri, output, name);
                    done++;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    error = e instanceof OutOfMemoryError ? "not enough memory"
                            : (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
            manualRunning = false;
            setManualStatus((done == uris.size() ? "Done: " : "Improved " + done + " of "
                    + uris.size() + ": ") + (done == 1 ? "1 copy" : done + " copies")
                    + " saved to Pictures/" + Media.OUTPUT_FOLDER
                    + (error == null ? "" : " · " + error));
        });
    }


    private static void setManualStatus(String status) {
        manualStatus = status;
        new Handler(Looper.getMainLooper()).post(() -> {
            HomeActivity home = visible.get();
            if (home != null) {
                home.showManualStatus();
            }
        });
    }

    private void showManualStatus() {
        String s = manualStatus;
        progressLine.setText(s == null ? "" : s);
        progressLine.setVisibility(s == null ? View.GONE : View.VISIBLE);
        openButton.setEnabled(!manualRunning);
        openButton.setAlpha(manualRunning ? 0.5f : 1f);
    }
}
