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
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import io.github.bags156.rawdarkroom.auto.AutoConvert;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.auto.Scanner;
import io.github.bags156.rawdarkroom.search.Finder;
import io.github.bags156.rawdarkroom.search.Indexer;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The home screen: the photos on this phone, and a search for what is in them. Touching one edits
 * it.
 */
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

    /** Searches one after the other, only the newest one that waits. */
    private final ExecutorService searching = Executors.newSingleThreadExecutor();
    private final AtomicInteger latest = new AtomicInteger();

    /** All photos of the tab, and those shown. */
    private List<Media.Item> library = new ArrayList<>();
    private final List<Media.Item> items = new ArrayList<>();
    private LinearLayout column;
    private View searchBox;
    private EditText query;
    private ImageView clear;
    private HorizontalScrollView chipsRow;
    private LinearLayout chips;
    private TextView status;
    /** What the last search came up with, or null. */
    private Finder.Result<Media.Item> found;
    private boolean wasRunning;
    private int ticks;
    private Object backCallback;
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
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        // Takes the focus when the search field gives it up.
        column.setFocusableInTouchMode(true);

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
        searchBox = searchField();
        searchBox.setVisibility(View.GONE);
        column.addView(searchBox, searchLp());
        chips = new LinearLayout(this);
        chips.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), Ui.dp(this, 12));
        chipsRow = new HorizontalScrollView(this);
        chipsRow.setHorizontalScrollBarEnabled(false);
        chipsRow.addView(chips);
        chipsRow.setVisibility(View.GONE);
        column.addView(chipsRow, Ui.matchWidth());
        status = Ui.text(this, "", 13.5f, Ui.TEXT_2, false);
        status.setPadding(Ui.dp(this, 17), 0, Ui.dp(this, 17), Ui.dp(this, 10));
        status.setVisibility(View.GONE);
        column.addView(status, Ui.matchWidth());

        final FrameLayout body = new FrameLayout(this);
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
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView v, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) {
                    hideKeyboard();
                }
            }

            @Override
            public void onScroll(AbsListView v, int first, int visible, int total) {
            }
        });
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
            int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            grid.setPadding(0, 0, 0, Math.max(bars.bottom, keyboard));
            body.setPadding(0, 0, 0, grid.getVisibility() == View.VISIBLE ? 0 : keyboard);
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
                library = new ArrayList<>();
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
        Indexer.open(this);
        ui.removeCallbacks(tick);
        ui.post(tick);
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
        ui.removeCallbacks(tick);
        Indexer.closed(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        background.shutdownNow();
        searching.shutdownNow();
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
                    library = found;
                    search();
                    if (chips.getChildCount() == 0) {
                        suggest();
                    }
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
        boolean looking = isSearching() && !library.isEmpty() && (edited || access);
        if (looking) {
            boolean waiting = Indexer.isRunning();
            emptyTitle.setText(waiting ? "Nothing yet" : "Nothing found");
            emptyText.setText(waiting ? "Your photos are still being looked at."
                    : "Try other words, a place, or a date.");
        } else if (edited) {
            emptyTitle.setText("Nothing edited yet");
            emptyText.setText("Photos you save show up here.");
        } else {
            emptyTitle.setText("Pick a photo to edit");
            emptyText.setText(access ? "There are no photos on this phone yet."
                    : "See your photos here, or choose just one.");
        }
        searchBox.setVisibility(library.isEmpty() || !edited && !access ? View.GONE : View.VISIBLE);
        allow.setVisibility(!looking && !edited && !access ? View.VISIBLE : View.GONE);
        choose.setVisibility(looking || edited ? View.GONE : View.VISIBLE);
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
                v.setBackgroundColor(Ui.CARD);
            }
            Media.Item item = items.get(position);
            v.setContentDescription(item.name);
            v.setTag(item.id);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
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
                Bitmap b = null;
                try {
                    b = Media.thumbnail(resolver, item, size);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    Log.i("Darkroom", "no thumbnail of " + item.name + ": " + e);
                }
                final Bitmap found = b;
                ui.post(() -> {
                    if (found != null) {
                        thumbs.put(item.id, found);
                    }
                    if (!Long.valueOf(item.id).equals(into.getTag())) {
                        return;
                    }
                    if (found != null) {
                        into.setImageBitmap(found);
                    } else {
                        // Damaged. A sign says more than an empty square.
                        into.setScaleType(ImageView.ScaleType.CENTER);
                        into.setImageResource(R.drawable.ic_damaged);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            // The screen is closing.
        }
    }

    // ------------------------------------------------------------------------------- Search

    private View searchField() {
        LinearLayout field = new LinearLayout(this);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(Ui.rounded(Ui.CARD, Ui.CARD_EDGE, 24, this));
        ImageView glass = new ImageView(this);
        glass.setImageResource(R.drawable.ic_search);
        glass.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 10), 0);
        field.addView(glass);
        query = new EditText(this);
        query.setHint("Search your photos");
        query.setTextSize(16);
        query.setTextColor(Ui.TEXT);
        query.setHintTextColor(Ui.TEXT_2);
        query.setBackground(null);
        query.setPadding(0, 0, 0, 0);
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setOnEditorActionListener((v, action, event) -> {
            hideKeyboard();
            return true;
        });
        query.setOnFocusChangeListener((v, focused) -> showSearch());
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                showSearch();
                ui.removeCallbacks(typed);
                ui.postDelayed(typed, isSearching() ? 180 : 0);
            }
        });
        field.addView(query, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f));
        clear = Ui.icon(this, R.drawable.ic_close, "Clear search");
        clear.setScaleX(0.8f);
        clear.setScaleY(0.8f);
        clear.setOnClickListener(v -> leaveSearch());
        clear.setVisibility(View.GONE);
        field.addView(clear);
        return field;
    }

    private LinearLayout.LayoutParams searchLp() {
        LinearLayout.LayoutParams lp = Ui.matchWidth();
        int side = Ui.dp(this, 12);
        lp.setMargins(side, 0, side, side);
        return lp;
    }

    private final Runnable typed = () -> {
        grid.setSelection(0);
        search();
    };

    private String text() {
        return query.getText().toString().trim();
    }

    private boolean isSearching() {
        return !text().isEmpty();
    }

    private void leaveSearch() {
        query.setText("");
        column.requestFocus();
        hideKeyboard();
    }

    private void hideKeyboard() {
        InputMethodManager m = getSystemService(InputMethodManager.class);
        if (m != null) {
            m.hideSoftInputFromWindow(query.getWindowToken(), 0);
        }
    }

    /** Shows the photos that fit what was typed, or all of them. */
    private void search() {
        final int number = latest.incrementAndGet();
        final String text = text();
        final List<Media.Item> all = library;
        if (text.isEmpty()) {
            show(all, null);
            return;
        }
        final Context app = getApplicationContext();
        try {
            searching.execute(() -> {
                if (number != latest.get()) {
                    return; // Something newer has been typed.
                }
                Finder.Result<Media.Item> r;
                try {
                    r = Indexer.finder(app).find(text, all, LocalDate.now());
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    r = new Finder.Result<>();
                }
                final Finder.Result<Media.Item> result = r;
                ui.post(() -> {
                    if (!isDestroyed() && number == latest.get()) {
                        show(result.photos, result);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            // The screen is closing.
        }
    }

    private void show(List<Media.Item> photos, Finder.Result<Media.Item> result) {
        found = result;
        items.clear();
        items.addAll(photos);
        adapter.notifyDataSetChanged();
        showEmpty();
        showSearch();
    }

    /** Everything around the search field. */
    private void showSearch() {
        boolean on = isSearching();
        boolean open = on || query.hasFocus();
        clear.setVisibility(open ? View.VISIBLE : View.GONE);
        chipsRow.setVisibility(open && !on && chips.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        String text = "";
        if (on && found != null && !items.isEmpty()) {
            int n = items.size();
            text = !found.sure ? "Nothing fits well. These come closest:"
                    : String.format(Locale.US, n == 1 ? "%,d photo" : "%,d photos", n)
                    + (found.ranked && n > 1 ? ", best match first" : "");
        }
        if (open && Indexer.isRunning() && Indexer.done() < Indexer.total()) {
            text += (text.isEmpty() ? "" : "\n") + String.format(Locale.US,
                    "Getting your photos ready to search: %,d of %,d", Indexer.done(), Indexer.total());
        }
        status.setText(text);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        catchBack(open);
    }

    /** Going back leaves the search first. */
    private void catchBack(boolean on) {
        if (Build.VERSION.SDK_INT < 33 || on == (backCallback != null)) {
            return;
        }
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (on) {
            OnBackInvokedCallback c = this::leaveSearch;
            d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, c);
            backCallback = c;
        } else {
            d.unregisterOnBackInvokedCallback((OnBackInvokedCallback) backCallback);
            backCallback = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation") // Up to Android 12.
    public void onBackPressed() {
        if (isSearching() || query.hasFocus()) {
            leaveSearch();
        } else {
            super.onBackPressed();
        }
    }

    /** Follows the photos as they get ready. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean running = Indexer.isRunning();
            boolean finished = wasRunning && !running;
            wasRunning = running;
            if (isSearching() && (finished || running && ticks % 3 == 2)) {
                search();
            } else {
                showSearch();
            }
            if (finished || chips.getChildCount() == 0 && running && ticks % 8 == 7) {
                suggest();
            }
            ticks++;
            ui.postDelayed(this, running ? 1_000 : 4_000);
        }
    };

    /** Offers searches that will find something. */
    private void suggest() {
        final Context app = getApplicationContext();
        final List<Media.Item> all = library;
        if (edited || all.isEmpty()) {
            return;
        }
        try {
            searching.execute(() -> {
                List<String> names;
                try {
                    names = Indexer.finder(app).suggestions(all, 12);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    return;
                }
                final List<String> list = names;
                ui.post(() -> {
                    if (isDestroyed() || list.isEmpty()) {
                        return;
                    }
                    chips.removeAllViews();
                    for (String s : list) {
                        chips.addView(chip(s));
                    }
                    showSearch();
                });
            });
        } catch (RejectedExecutionException ignored) {
            // The screen is closing.
        }
    }

    private View chip(final String s) {
        TextView t = Ui.text(this, s, 14, Ui.TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Ui.dp(this, 38));
        int p = Ui.dp(this, 15);
        t.setPadding(p, 0, p, 0);
        t.setBackground(Ui.rounded(Ui.CARD, Ui.CARD_EDGE, 19, this));
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(v -> {
            query.setText(s);
            query.setSelection(s.length());
            hideKeyboard();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 8);
        t.setLayoutParams(lp);
        return t;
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
        Indexer.open(this);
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
