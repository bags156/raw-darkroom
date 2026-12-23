package io.github.bags156.rawdarkroom;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoConvert;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.auto.Scanner;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** The home screen: the photos on this phone. Touching one edits it. */
public class HomeActivity extends Activity {

    private static final int REQUEST_PHOTOS = 10;
    private static final int REQUEST_PICK = 11;
    private static final int COLUMNS = 3;
    private static final String ACTION_CONVERT = "convert";

    /** Photos shared here together keep being edited if the screen is closed. */
    private static final ExecutorService MANUAL = Executors.newSingleThreadExecutor();
    private static volatile String manualStatus;
    private static volatile boolean manualRunning;
    private static WeakReference<HomeActivity> visible = new WeakReference<>(null);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newFixedThreadPool(3);
    private final LruCache<Long, Bitmap> thumbs = new LruCache<Long, Bitmap>(48 << 20) {
        @Override
        protected int sizeOf(Long id, Bitmap b) {
            return b.getByteCount();
        }
    };

    private final List<Media.Item> items = new ArrayList<>();
    private Photos adapter;
    private GridView grid;
    private TextView photosTab;
    private TextView editedTab;
    private LinearLayout empty;
    private TextView emptyTitle;
    private TextView emptyText;
    private TextView choose;
    private TextView allow;
    private TextView pill;
    private boolean edited;
    private boolean denied;

    // ------------------------------------------------------------------------------- Layout

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // New Android versions always draw behind the bars; do the same on older ones.
        getWindow().setDecorFitsSystemWindows(false);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        photosTab = tab("Photos", false);
        editedTab = tab("Edited", true);
        top.addView(photosTab);
        top.addView(editedTab);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageView settings = Ui.icon(this, R.drawable.ic_settings, "Settings");
        settings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        top.addView(settings);
        column.addView(top, Ui.matchWidth());

        FrameLayout body = new FrameLayout(this);
        grid = new GridView(this);
        grid.setNumColumns(COLUMNS);
        int gap = Ui.dp(this, 2);
        grid.setHorizontalSpacing(gap);
        grid.setVerticalSpacing(gap);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(android.R.color.transparent);
        grid.setVerticalScrollBarEnabled(false);
        grid.setClipToPadding(false);
        adapter = new Photos();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, v, position, id) -> open(items.get(position)));
        body.addView(grid);

        empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);
        int side = Ui.dp(this, 32);
        empty.setPadding(side, 0, side, Ui.dp(this, 48));
        emptyTitle = Ui.text(this, "", 22, Ui.TEXT, true);
        emptyTitle.setGravity(Gravity.CENTER);
        empty.addView(emptyTitle, Ui.matchWidth());
        emptyText = Ui.text(this, "", 15, Ui.TEXT_2, false);
        emptyText.setGravity(Gravity.CENTER);
        empty.addView(emptyText, Ui.matchWidth(this, 8));
        allow = Ui.button(this, "Show my photos", true);
        allow.setOnClickListener(v -> allowPhotos());
        empty.addView(allow, Ui.matchWidth(this, 24));
        choose = Ui.button(this, "Choose one photo", false);
        choose.setOnClickListener(v -> pickPhotos());
        empty.addView(choose, Ui.matchWidth(this, 12));
        empty.setVisibility(View.GONE);
        body.addView(empty);
        column.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(column);

        pill = Ui.pill(this);
        final FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(pill, pillLp);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            column.setPadding(bars.left, bars.top, bars.right, 0);
            top.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8));
            grid.setPadding(0, 0, 0, bars.bottom);
            pillLp.setMargins(Ui.dp(this, 20), 0, Ui.dp(this, 20), Ui.dp(this, 20) + bars.bottom);
            pill.requestLayout();
            return insets;
        });
        setContentView(root);
        if (savedInstanceState == null) {
            handle(getIntent());
        }
    }

    private TextView tab(String label, boolean forEdited) {
        TextView t = Ui.text(this, label, 24, Ui.TEXT, true);
        int p = Ui.dp(this, 9);
        t.setPadding(p, p, p, p);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(v -> {
            if (edited != forEdited) {
                edited = forEdited;
                items.clear();
                adapter.notifyDataSetChanged();
                refresh();
                grid.setSelection(0);
            }
        });
        return t;
    }

    // ---------------------------------------------------------------------------- Lifecycle

    @Override
    protected void onStart() {
        super.onStart();
        visible = new WeakReference<>(this);
        refresh();
        showManualStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Catch up on anything taken while the job was held back.
        AutoConvert.arm(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (visible.get() == this) {
            visible = new WeakReference<>(null);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        background.shutdownNow();
    }

    // ------------------------------------------------------------------------------- Photos

    private void refresh() {
        photosTab.setTextColor(edited ? Ui.TEXT_3 : Ui.TEXT);
        photosTab.setSelected(!edited);
        editedTab.setTextColor(edited ? Ui.TEXT : Ui.TEXT_3);
        editedTab.setSelected(edited);
        final boolean wanted = edited;
        final ContentResolver resolver = getContentResolver();
        try {
            background.execute(() -> {
                final List<Media.Item> found = Media.library(resolver, wanted);
                ui.post(() -> {
                    if (isDestroyed() || wanted != edited) {
                        return;
                    }
                    items.clear();
                    items.addAll(found);
                    adapter.notifyDataSetChanged();
                    showEmpty();
                });
            });
        } catch (RejectedExecutionException ignored) {
            // The screen is closing.
        }
    }

    private void showEmpty() {
        boolean access = Scanner.hasPhotoAccess(this);
        // Without access, Android lists only what this app saved itself.
        boolean nothing = items.isEmpty() || !edited && !access;
        grid.setVisibility(nothing ? View.GONE : View.VISIBLE);
        empty.setVisibility(nothing ? View.VISIBLE : View.GONE);
        if (edited) {
            emptyTitle.setText("Nothing edited yet");
            emptyText.setText("Photos you save show up here.");
        } else {
            emptyTitle.setText("Pick a photo to edit");
            emptyText.setText(access ? "There are no photos on this phone yet."
                    : "See your photos here, or choose just one.");
        }
        allow.setVisibility(!edited && !access ? View.VISIBLE : View.GONE);
        choose.setVisibility(edited ? View.GONE : View.VISIBLE);
    }

    private void open(Media.Item item) {
        if (!edited) {
            startActivity(EditActivity.intent(this, item.uri));
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException e) {
            startActivity(EditActivity.intent(this, item.uri));
        }
    }

    /** The photos as squares. */
    private final class Photos extends BaseAdapter {

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return items.get(position).id;
        }

        @Override
        public View getView(int position, View old, ViewGroup parent) {
            ImageView v = (ImageView) old;
            if (v == null) {
                v = new ImageView(HomeActivity.this) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        super.onMeasure(w, w);
                    }
                };
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setBackgroundColor(Ui.CARD);
            }
            Media.Item item = items.get(position);
            v.setContentDescription(item.name);
            v.setTag(item.id);
            Bitmap b = thumbs.get(item.id);
            v.setImageBitmap(b);
            if (b == null) {
                load(item, v);
            }
            return v;
        }
    }

    private void load(final Media.Item item, final ImageView into) {
        final ContentResolver resolver = getContentResolver();
        final int size = Math.max(1, getResources().getDisplayMetrics().widthPixels / COLUMNS);
        try {
            background.execute(() -> {
                // Scrolled past already?
                if (!Long.valueOf(item.id).equals(into.getTag())) {
                    return;
                }
                Bitmap b;
                try {
                    b = resolver.loadThumbnail(item.uri, new Size(size, size), null);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    return; // The square stays dark.
                }
                final Bitmap found = b;
                ui.post(() -> {
                    thumbs.put(item.id, found);
                    if (Long.valueOf(item.id).equals(into.getTag())) {
                        into.setImageBitmap(found);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            // The screen is closing.
        }
    }

    // ------------------------------------------------------------------------------- Access

    private void allowPhotos() {
        if (!denied) {
            requestPermissions(SettingsActivity.photoPermissions(), REQUEST_PHOTOS);
            return;
        }
        // Android stops showing the dialog after a refusal; App info is the way back.
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) {
            // No settings screen to show.
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        denied = !Scanner.hasPhotoAccess(this);
        refresh();
    }

    private void pickPhotos() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 33) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");
        } else {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*");
        }
        try {
            startActivityForResult(intent, REQUEST_PICK);
        } catch (RuntimeException e) {
            allowPhotos();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            startActivity(EditActivity.intent(this, data.getData()));
        }
    }

    // ----------------------------------------------------------------- Several photos at once

    /** Edits several photos that another app shared, each in its best match. */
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
        if (intent == null || !ACTION_CONVERT.equals(intent.getAction())
                || intent.getClipData() == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = intent.getClipData();
        for (int i = 0; i < clip.getItemCount(); i++) {
            if (clip.getItemAt(i).getUri() != null) {
                uris.add(clip.getItemAt(i).getUri());
            }
        }
        if (manualRunning) {
            pill.setText("Still busy with the last photos. Share these again shortly.");
            pill.setVisibility(View.VISIBLE);
        } else if (!uris.isEmpty()) {
            convert(uris);
        }
    }

    private void convert(final List<Uri> uris) {
        final Context app = getApplicationContext();
        final ContentResolver resolver = app.getContentResolver();
        manualRunning = true;
        setManualStatus("Editing " + uris.size() + " photos…");
        MANUAL.execute(() -> {
            int done = 0;
            String error = null;
            for (int i = 0; i < uris.size(); i++) {
                Uri uri = uris.get(i);
                setManualStatus("Editing " + (i + 1) + " of " + uris.size() + "…");
                try {
                    String name = Media.displayName(resolver, uri);
                    Uri output = Converter.convert(app, uri, name, Media.dateTaken(resolver, uri));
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
            setManualStatus(error == null ? done + " edited copies saved"
                    : done + " of " + uris.size() + " saved: " + error);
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
        final String s = manualStatus;
        pill.setText(s);
        pill.setVisibility(s == null ? View.GONE : View.VISIBLE);
        if (s != null && !manualRunning) {
            if (edited) {
                refresh();
            }
            ui.postDelayed(() -> {
                if (s.equals(manualStatus)) {
                    manualStatus = null;
                    pill.setVisibility(View.GONE);
                }
            }, 4_000);
        }
    }
}
