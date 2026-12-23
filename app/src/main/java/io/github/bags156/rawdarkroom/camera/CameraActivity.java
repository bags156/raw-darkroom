package io.github.bags156.rawdarkroom.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaActionSound;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.HomeActivity;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.photo.Glimpse;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The camera. A 3:4 viewfinder showing Natural Colour live, zoom stops for the lenses the phone
 * exposes, tap to focus, pinch to zoom, touch and hold to see the photo without the look, and a
 * shutter (or either volume key) that saves straight to the camera roll.
 */
public class CameraActivity extends Activity implements CameraController.Callback,
        CaptureSaver.Listener, ViewfinderOverlay.Listener, PreviewRenderer.Listener {

    private static final int REQUEST_CAMERA = 20;
    static final String KEY_LOOK = "camera_look";
    static final String KEY_FLASH = "camera_flash";
    static final String KEY_LENSES_SEEN = "camera_lenses_seen";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private CameraController controller;
    private PreviewRenderer renderer;
    private GLSurfaceView preview;
    private ViewfinderOverlay overlay;
    private ShutterButton shutter;
    private FlipButton flip;
    private ImageView thumbnail;
    private TextView flashChip;
    private TextView lookChip;
    private TextView moreChip;
    private LinearLayout zoomRow;
    private TextView message;
    private final List<View> rotating = new ArrayList<>();
    private final List<TextView> zoomChips = new ArrayList<>();

    private LensCatalog catalog;
    /** Cameras that have opened since the app started. */
    private final Set<String> worked = new HashSet<>();
    private SurfaceTexture surfaceTexture;
    private CameraController.Info info;
    private OrientationEventListener orientationListener;
    private MediaActionSound sound;
    private SharedPreferences prefs;

    private boolean resumed;
    private boolean askedForCamera;
    private boolean front;
    private String cameraId;
    /** Zoom ratio on the open camera. */
    private float zoom = 1f;
    /** How the open camera compares with the main lens (0.6 for a separate ultrawide). */
    private float cameraFactor = 1f;
    private boolean look = true;
    /** What the look makes of the current view, or null before the first glimpse of it. */
    private float[] lookMix;
    private static final long LOOK_EVERY_MS = 700;
    private final Runnable followView = this::followView;
    private int flash = CameraController.FLASH_OFF;
    private int deviceOrientation;
    private float controlsRotation;
    private Uri lastPhoto;
    /** What the viewfinder showed at the last press of the shutter. */
    private volatile Glimpse pressed;

    // ------------------------------------------------------------------------------- Layout

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = AutoSettings.prefs(this);
        look = prefs.getBoolean(KEY_LOOK, true);
        flash = prefs.getInt(KEY_FLASH, CameraController.FLASH_OFF);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        final LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int side = Ui.dp(this, 14);
        top.setPadding(side, 0, side, 0);
        flashChip = chip("");
        flashChip.setOnClickListener(v -> cycleFlash());
        lookChip = chip("PRO LOOK");
        lookChip.setOnClickListener(v -> toggleLook());
        moreChip = chip("•••");
        moreChip.setContentDescription("Settings and library");
        moreChip.setOnClickListener(v -> startActivity(new Intent(this, HomeActivity.class)));
        moreChip.setOnLongClickListener(v -> {
            copyReport();
            return true;
        });
        top.addView(flashChip);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(lookChip);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(moreChip);
        rotating.add(flashChip);
        rotating.add(lookChip);
        rotating.add(moreChip);
        column.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)));

        // Viewfinder, 3:4.
        FrameLayout finder = new FrameLayout(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int w = MeasureSpec.getSize(widthSpec);
                int h = Math.round(w * 4f / 3f);
                int exactW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
                int exactH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
                super.onMeasure(exactW, exactH);
            }
        };
        preview = new GLSurfaceView(this);
        preview.setEGLContextClientVersion(3);
        preview.setPreserveEGLContextOnPause(true);
        renderer = new PreviewRenderer(preview, this);
        preview.setRenderer(renderer);
        preview.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        finder.addView(preview, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new ViewfinderOverlay(this);
        overlay.setListener(this);
        finder.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        column.addView(finder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Below the viewfinder: zoom stops, modes, then the shutter row.
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        column.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        zoomRow = new LinearLayout(this);
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);
        int zp = Ui.dp(this, 4);
        zoomRow.setPadding(zp, zp, zp, zp);
        zoomRow.setBackground(Ui.rounded(Color.argb(38, 255, 255, 255), 0, 24, this));
        LinearLayout.LayoutParams zoomLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zoomLp.topMargin = Ui.dp(this, 14);
        controls.addView(zoomRow, zoomLp);

        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        modes.setGravity(Gravity.CENTER);
        TextView photoMode = Ui.text(this, "PHOTO", 13, Ui.ACCENT, true);
        photoMode.setLetterSpacing(0.12f);
        TextView videoMode = Ui.text(this, "VIDEO", 13, Ui.TEXT_2, true);
        videoMode.setLetterSpacing(0.12f);
        videoMode.setContentDescription("Record video with the stock camera");
        videoMode.setOnClickListener(v -> openVideo());
        int mp = Ui.dp(this, 14);
        photoMode.setPadding(mp, mp, mp, mp);
        videoMode.setPadding(mp, mp, mp, mp);
        modes.addView(photoMode);
        modes.addView(videoMode);
        LinearLayout.LayoutParams modesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modesLp.topMargin = Ui.dp(this, 2);
        controls.addView(modes, modesLp);

        controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        final LinearLayout shutterRow = new LinearLayout(this);
        shutterRow.setOrientation(LinearLayout.HORIZONTAL);
        shutterRow.setGravity(Gravity.CENTER_VERTICAL);
        thumbnail = new ImageView(this);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.rgb(28, 28, 28));
        ring.setStroke(Ui.dp(this, 2), Color.argb(200, 255, 255, 255));
        thumbnail.setBackground(ring);
        int tp = Ui.dp(this, 2);
        thumbnail.setPadding(tp, tp, tp, tp);
        thumbnail.setClipToOutline(true);
        thumbnail.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        thumbnail.setContentDescription("Last photo");
        thumbnail.setOnClickListener(v -> openLastPhoto());
        shutter = new ShutterButton(this);
        shutter.setOnClickListener(v -> takePhoto());
        flip = new FlipButton(this);
        flip.setOnClickListener(v -> flipCamera());
        int small = Ui.dp(this, 52);
        int big = Ui.dp(this, 80);
        shutterRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        shutterRow.addView(thumbnail, new LinearLayout.LayoutParams(small, small));
        shutterRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1.2f));
        shutterRow.addView(shutter, new LinearLayout.LayoutParams(big, big));
        shutterRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1.2f));
        shutterRow.addView(flip, new LinearLayout.LayoutParams(small, small));
        shutterRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        rotating.add(thumbnail);
        rotating.add(flip);
        controls.addView(shutterRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        message = Ui.text(this, "", 14, Color.WHITE, false);
        message.setGravity(Gravity.CENTER);
        int pad = Ui.dp(this, 16);
        message.setPadding(pad, Ui.dp(this, 12), pad, Ui.dp(this, 12));
        message.setBackground(Ui.rounded(Color.argb(200, 20, 20, 20), 0, 18, this));
        message.setVisibility(View.GONE);
        FrameLayout.LayoutParams msgLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        msgLp.leftMargin = Ui.dp(this, 32);
        msgLp.rightMargin = Ui.dp(this, 32);
        root.addView(message, msgLp);

        // Full screen: the status bar hides; controls keep clear of the cut-out and gesture bar.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets cutout = insets.getInsets(WindowInsets.Type.displayCutout());
            column.setPadding(0, cutout.top, 0, bars.bottom);
            return insets;
        });
        setContentView(root);
        WindowInsetsController wic = getWindow().getInsetsController();
        if (wic != null) {
            wic.hide(WindowInsets.Type.statusBars());
            wic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }

        controller = new CameraController(this, this);
        catalog = LensCatalog.load(controller.manager(), false);
        if (catalog.mainBack != null) {
            cameraId = catalog.mainBack.id;
        } else if (catalog.mainFront != null) {
            cameraId = catalog.mainFront.id;
            front = true;
        }

        orientationListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) {
                    return;
                }
                deviceOrientation = orientation;
                int rounded = ((orientation + 45) / 90 * 90) % 360;
                rotateControls(-rounded);
            }
        };
        sound = new MediaActionSound();
        sound.load(MediaActionSound.SHUTTER_CLICK);

        updateFlashChip();
        updateLookChip();
        buildZoomRow();
    }

    private TextView chip(String text) {
        TextView t = Ui.text(this, text, 12.5f, Color.WHITE, true);
        t.setLetterSpacing(0.1f);
        t.setGravity(Gravity.CENTER);
        int px = Ui.dp(this, 12);
        int py = Ui.dp(this, 7);
        t.setPadding(px, py, px, py);
        t.setBackground(Ui.rounded(Color.argb(38, 255, 255, 255), 0, 16, this));
        return t;
    }

    // ---------------------------------------------------------------------------- Lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        preview.onResume();
        CaptureSaver.setListener(this);
        shutter.setBusy(CaptureSaver.pending() > 0);
        orientationListener.enable();
        // Settings may have changed on the settings screen.
        look = prefs.getBoolean(KEY_LOOK, true);
        updateLookChip();
        showLook();
        loadLastThumbnail();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            hideMessage();
            openCamera();
        } else if (!askedForCamera) {
            askedForCamera = true;
            requestPermissions(new String[] {Manifest.permission.CAMERA}, REQUEST_CAMERA);
        } else {
            showCameraNeeded();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(followView);
        orientationListener.disable();
        CaptureSaver.setListener(null);
        controller.close();
        info = null;
        preview.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        controller.release();
        sound.release();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQUEST_CAMERA) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            hideMessage();
            openCamera();
        } else {
            showCameraNeeded();
        }
    }

    private void showCameraNeeded() {
        showMessage("Raw Darkroom needs the camera to take photos.\nTap here to allow it in settings.", 0);
        message.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException ignored) {
                // No settings screen.
            }
        });
    }

    // ------------------------------------------------------------------------------- Camera

    @Override
    public void onSurfaceTextureReady(final SurfaceTexture texture) {
        ui.post(() -> {
            surfaceTexture = texture;
            if (resumed && checkSelfPermission(Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                openCamera();
            }
        });
    }

    private void openCamera() {
        if (surfaceTexture == null || cameraId == null) {
            if (cameraId == null) {
                showMessage("This phone reports no camera Raw Darkroom can open.", 0);
            }
            return;
        }
        controller.open(cameraId, surfaceTexture, zoom);
    }

    @Override
    public void onOpened(CameraController.Info opened) {
        info = opened;
        worked.add(opened.id);
        zoom = Math.max(opened.zoomMin, Math.min(opened.zoomMax, zoom));
        flashChip.setVisibility(opened.flash ? View.VISIBLE : View.INVISIBLE);
        if (opened.flash) {
            controller.setFlash(flash);
        }
        highlightZoom();
    }

    @Override
    public void onError(String text) {
        info = null;
        if (!front && catalog.mainBack != null && cameraId != null
                && !cameraId.equals(catalog.mainBack.id) && !worked.contains(cameraId)
                && !catalog.isRefused(cameraId)) {
            // The phone keeps this lens for its own camera. Crop the main one instead.
            float factor = currentFactor();
            RawPolicy.note(this, cameraId, "would not open: " + text);
            catalog.refuse(cameraId);
            useCamera(catalog.mainBack.id, factor);
            buildZoomRow();
            showMessage("This phone keeps that lens for its own camera. Zooming with the main lens.",
                    4000);
            return;
        }
        showMessage(text + "\nTap to try again.", 0);
        message.setOnClickListener(v -> {
            hideMessage();
            openCamera();
        });
    }

    @Override
    public void onNotice(String text) {
        showMessage(text, 3000);
    }

    @Override
    public void onLens(float focalMm, String physicalId) {
        // Remember which physical lens each zoom stop really used, for the lens test.
        String key = String.format(Locale.US, "%s %.1f×", front ? "front" : "back", currentFactor());
        String value = String.format(Locale.US, "%.2f mm%s", focalMm,
                physicalId == null ? "" : " (camera " + physicalId + ")");
        String seen = prefs.getString(KEY_LENSES_SEEN, "");
        StringBuilder sb = new StringBuilder();
        if (seen != null && !seen.isEmpty()) {
            for (String line : seen.split("\n")) {
                if (!line.startsWith(key + "=")) {
                    sb.append(line).append('\n');
                }
            }
        }
        sb.append(key).append('=').append(value);
        prefs.edit().putString(KEY_LENSES_SEEN, sb.toString()).apply();
    }

    @Override
    public void onBurst(Burst burst) {
        // Camera thread.
        burst.glimpse = pressed;
        CaptureSaver.save(this, burst, look, AutoSettings.strength(this));
    }

    @Override
    public void onJpeg(byte[] jpeg, long time) {
        // Camera thread.
        CaptureSaver.save(this, jpeg, time, look, AutoSettings.strength(this));
    }

    private void takePhoto() {
        if (info == null) {
            return;
        }
        if (CaptureSaver.pending() >= CaptureSaver.MAX_PENDING) {
            showMessage("Still finishing your last photos…", 1500);
            return;
        }
        pressed = renderer.glimpse();
        if (pressed != null) {
            // Something to see at once; the finished photo takes its place.
            thumbnail.setImageBitmap(Bitmap.createBitmap(pressed.picture(), pressed.width,
                    pressed.height, Bitmap.Config.ARGB_8888));
            thumbnail.setImageAlpha(130);
        }
        controller.capture(deviceOrientation);
        sound.play(MediaActionSound.SHUTTER_CLICK);
        overlay.blink();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA) {
            if (event.getRepeatCount() == 0) {
                takePhoto();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // -------------------------------------------------------------------------- Saved photo

    @Override
    public void onSaved(Uri uri, Bitmap thumb) {
        lastPhoto = uri;
        thumbnail.setImageBitmap(thumb);
        thumbnail.setImageAlpha(255);
    }

    @Override
    public void onSaveFailed(String text) {
        thumbnail.setImageAlpha(255);
        showMessage(text, 4000);
    }

    @Override
    public void onBusy(int pending) {
        shutter.setBusy(pending > 0);
    }

    private void loadLastThumbnail() {
        final Uri uri = CaptureSaver.lastPhoto(this);
        if (uri == null || uri.equals(lastPhoto)) {
            return;
        }
        new Thread(() -> {
            Bitmap b;
            try {
                b = getContentResolver().loadThumbnail(uri, new Size(240, 240), null);
            } catch (java.io.IOException | RuntimeException e) {
                b = null;
            }
            final Bitmap bitmap = b;
            ui.post(() -> {
                if (bitmap != null && !isDestroyed()) {
                    lastPhoto = uri;
                    thumbnail.setImageBitmap(bitmap);
                }
            });
        }, "thumbnail").start();
    }

    private void openLastPhoto() {
        if (lastPhoto == null) {
            return;
        }
        Intent review = new Intent(MediaStore.ACTION_REVIEW, lastPhoto)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(lastPhoto, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(review);
        } catch (RuntimeException e) {
            try {
                startActivity(view);
            } catch (RuntimeException e2) {
                showMessage("No gallery app can open the photo.", 3000);
            }
        }
    }

    private void openVideo() {
        try {
            startActivity(new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA));
        } catch (RuntimeException e) {
            showMessage("No video camera found.", 3000);
        }
    }

    // ------------------------------------------------------------------------ Look and flash

    private void toggleLook() {
        look = !look;
        prefs.edit().putBoolean(KEY_LOOK, look).apply();
        showLook();
        updateLookChip();
    }

    /** Makes the viewfinder match the finished photo. Building the table takes a moment. */
    private void showLook() {
        final boolean natural = look;
        final float strength = AutoSettings.strength(this);
        final float[] mix = lookMix;
        renderer.setMix(1f);
        new Thread(() -> {
            final Lut3D table = CaptureSaver.viewfinderLook(natural, strength, mix);
            ui.post(() -> {
                if (natural == look) {
                    renderer.setLut(table);
                }
            });
        }, "viewfinder-look").start();
        ui.removeCallbacks(followView);
        ui.postDelayed(followView, LOOK_EVERY_MS);
    }

    /** Lets the look follow what is in view, a little at a time so that nothing flickers. */
    private void followView() {
        if (!resumed || !look) {
            return;
        }
        final Glimpse seen = renderer.glimpse();
        final float strength = AutoSettings.strength(this);
        final float[] before = lookMix;
        if (seen == null) {
            ui.postDelayed(followView, LOOK_EVERY_MS);
            return;
        }
        Thread t = new Thread(() -> {
            float[] now = CaptureSaver.viewfinderMix(seen);
            boolean changed = false;
            for (int i = 0; now != null && before != null && i < now.length; i++) {
                now[i] = before[i] + 0.5f * (now[i] - before[i]);
                changed |= Math.abs(now[i] - before[i]) > 0.015f;
            }
            final float[] mix = now != null && (before == null || changed) ? now : null;
            final Lut3D table = mix == null ? null : CaptureSaver.viewfinderLook(true, strength, mix);
            ui.post(() -> {
                if (table != null && look && resumed) {
                    lookMix = mix;
                    renderer.setLut(table);
                }
                ui.removeCallbacks(followView);
                ui.postDelayed(followView, LOOK_EVERY_MS);
            });
        }, "viewfinder-look");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private void updateLookChip() {
        lookChip.setText(look ? "PRO LOOK" : "LOOK OFF");
        lookChip.setTextColor(look ? Ui.ACCENT : Ui.TEXT_2);
        lookChip.setBackground(Ui.rounded(look ? Color.argb(46, 232, 163, 61)
                : Color.argb(38, 255, 255, 255), 0, 16, this));
        lookChip.setContentDescription(look ? "Pro look on" : "Pro look off");
        shutter.setLook(look);
    }

    private void cycleFlash() {
        flash = (flash + 1) % 3;
        prefs.edit().putInt(KEY_FLASH, flash).apply();
        controller.setFlash(flash);
        updateFlashChip();
    }

    private void updateFlashChip() {
        String[] labels = {"FLASH OFF", "FLASH AUTO", "FLASH ON"};
        flashChip.setText(labels[flash]);
        flashChip.setTextColor(flash == CameraController.FLASH_OFF ? Color.WHITE : Ui.ACCENT);
    }

    // ---------------------------------------------------------------------- Zoom and lenses

    private void buildZoomRow() {
        zoomRow.removeAllViews();
        rotating.removeAll(zoomChips);
        zoomChips.clear();
        List<LensCatalog.Stop> stops = front ? new ArrayList<>() : catalog.backStops;
        zoomRow.setVisibility(stops.size() > 1 ? View.VISIBLE : View.INVISIBLE);
        int size = Ui.dp(this, 40);
        for (final LensCatalog.Stop stop : stops) {
            TextView t = Ui.text(this, stop.label(false), 13, Color.WHITE, true);
            t.setGravity(Gravity.CENTER);
            t.setTag(stop);
            t.setOnClickListener(v -> goToStop(stop));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.leftMargin = Ui.dp(this, 2);
            lp.rightMargin = Ui.dp(this, 2);
            zoomRow.addView(t, lp);
            t.setRotation(controlsRotation);
            zoomChips.add(t);
            rotating.add(t);
        }
        highlightZoom();
    }

    private void goToStop(LensCatalog.Stop stop) {
        useCamera(stop.cameraId, stop.factor);
        overlay.showZoom(stop.factor);
        highlightZoom();
    }

    /** Shows {@code factor} times the main lens with this camera, opening it if needed. */
    private void useCamera(String id, float factor) {
        float start = front ? 1f : catalog.plan.startOf(id);
        zoom = factor / start;
        if (id.equals(cameraId)) {
            controller.setZoom(zoom);
        } else {
            cameraId = id;
            cameraFactor = start;
            info = null;
            openCamera();
        }
    }

    private float currentFactor() {
        return zoom * cameraFactor;
    }

    /** Marks the stop the current zoom is at (or just past). */
    private void highlightZoom() {
        float f = currentFactor();
        TextView active = null;
        for (TextView t : zoomChips) {
            LensCatalog.Stop s = (LensCatalog.Stop) t.getTag();
            if (s.factor <= f + 0.05f) {
                active = t;
            }
        }
        if (active == null && !zoomChips.isEmpty()) {
            active = zoomChips.get(0);
        }
        for (TextView t : zoomChips) {
            LensCatalog.Stop s = (LensCatalog.Stop) t.getTag();
            boolean on = t == active;
            boolean exact = Math.abs(s.factor - f) < 0.05f;
            if (on && !exact) {
                t.setText(String.format(Locale.US, f < 10 ? "%.1f×" : "%.0f×", f));
            } else {
                t.setText(s.label(on));
            }
            t.setTextColor(on ? Ui.ACCENT : Color.WHITE);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(on ? Color.argb(110, 0, 0, 0) : Color.TRANSPARENT);
            t.setBackground(d);
        }
    }

    @Override
    public void onPinch(float factor) {
        if (info == null) {
            return;
        }
        if (!front) {
            // Another lens may be better at this zoom.
            float wanted = currentFactor() * factor;
            String best = catalog.plan.cameraFor(wanted, cameraId);
            if (!best.equals(cameraId)) {
                useCamera(best, wanted);
                overlay.showZoom(wanted);
                highlightZoom();
                return;
            }
        }
        float z = Math.max(info.zoomMin, Math.min(info.zoomMax, zoom * factor));
        if (Math.abs(z - zoom) < 0.001f) {
            return;
        }
        zoom = z;
        controller.setZoom(zoom);
        overlay.showZoom(currentFactor());
        highlightZoom();
    }

    private void flipCamera() {
        LensCatalog.Cam target = front ? catalog.mainBack : catalog.mainFront;
        if (target == null) {
            showMessage(front ? "No back camera found." : "No front camera found.", 2500);
            return;
        }
        front = !front;
        cameraId = target.id;
        zoom = 1f;
        cameraFactor = 1f;
        flip.animate().rotationBy(180f).setDuration(250).start();
        buildZoomRow();
        openCamera();
    }

    // ---------------------------------------------------------------------- Touch on preview

    @Override
    public void onTap(float x, float y) {
        controller.focusAt(x, y);
    }

    @Override
    public void onHoldStart() {
        renderer.setMix(0f);
    }

    @Override
    public void onHoldEnd() {
        renderer.setMix(1f);
    }

    // ------------------------------------------------------------------------------ Helpers

    private void rotateControls(float target) {
        // Turn the shortest way round, so 270 -> 0 goes through 360, not back through 180.
        float delta = ((target - controlsRotation) % 360f + 540f) % 360f - 180f;
        if (Math.abs(delta) < 1f) {
            return;
        }
        controlsRotation += delta;
        for (View v : rotating) {
            v.animate().rotation(controlsRotation).setDuration(220).start();
        }
    }

    private void showMessage(String text, long hideAfterMs) {
        message.setText(text);
        message.setOnClickListener(null);
        message.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideMessage);
        if (hideAfterMs > 0) {
            ui.postDelayed(hideMessage, hideAfterMs);
        }
    }

    private final Runnable hideMessage = this::hideMessage;

    private void hideMessage() {
        message.setVisibility(View.GONE);
    }

    /** How the last photo was made, ready to paste into a message. */
    private void copyReport() {
        String report = CaptureSaver.lastReport(this);
        android.content.ClipboardManager clip =
                getSystemService(android.content.ClipboardManager.class);
        if (clip == null || report == null) {
            android.widget.Toast.makeText(this, "Take a photo first", android.widget.Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        clip.setPrimaryClip(android.content.ClipData.newPlainText("Photo report", report));
        android.widget.Toast.makeText(this, "Report on the last photo copied",
                android.widget.Toast.LENGTH_SHORT).show();
    }
}
