package io.github.bags156.rawdarkroom;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoConvert;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Scanner;
import io.github.bags156.rawdarkroom.ui.Ui;

/** Editing new photos by itself, the RAW darkroom, and what this app is. */
public class SettingsActivity extends Activity
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final int REQUEST_PHOTOS = 10;

    private Switch autoSwitch;
    private TextView status;
    private TextView fix;
    private TextView hint;
    private boolean updating;
    private boolean denied;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = Ui.icon(this, R.drawable.ic_back, "Back");
        back.setOnClickListener(v -> finish());
        top.addView(back);
        TextView title = Ui.text(this, "Settings", 20, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 8), 0, 0, 0);
        top.addView(title);
        root.addView(top, Ui.matchWidth());

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        list.setPadding(pad, Ui.dp(this, 12), pad, Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // New photos, by themselves.
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(Ui.text(this, "Edit new photos automatically", 17, Ui.TEXT, true));
        status = Ui.text(this, "", 14, Ui.TEXT_2, false);
        words.addView(status, Ui.matchWidth(this, 3));
        row.addView(words, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoSwitch = new Switch(this);
        Ui.tint(autoSwitch);
        autoSwitch.setPadding(Ui.dp(this, 16), 0, 0, 0);
        autoSwitch.setContentDescription("Edit new photos automatically");
        autoSwitch.setOnCheckedChangeListener((b, on) -> {
            if (!updating) {
                onSwitch(on);
            }
        });
        row.addView(autoSwitch);
        row.setOnClickListener(v -> autoSwitch.toggle());
        list.addView(row, Ui.matchWidth());
        fix = Ui.link(this, "");
        list.addView(fix, Ui.matchWidth(this, 4));
        hint = Ui.text(this, "If copies arrive late, open App info and turn on Auto launch and "
                + "background activity.", 13, Ui.TEXT_3, false);
        hint.setOnClickListener(v -> openAppSettings());
        list.addView(hint, Ui.matchWidth(this, 8));

        list.addView(Ui.divider(this));
        list.addView(link("Develop RAW photos", "For DNG files, with sliders",
                v -> startActivity(new Intent(this, MainActivity.class))), Ui.matchWidth());

        list.addView(Ui.divider(this));
        list.addView(Ui.text(this, "How it works", 17, Ui.TEXT, true));
        list.addView(Ui.text(this, "The looks come from 25,000 photos by photographers. For each "
                + "photo you open, the app finds the ones most like it and works out how to give "
                + "yours the same look. It also remembers which looks you save, and moves those "
                + "up.\n\nSearching works the same way: the app looks at each photo once and "
                + "remembers what is in it, where it was taken and when.\n\n"
                + "Everything happens on this phone. Copies go to your gallery, in "
                + Media.OUTPUT_FOLDER + ". Your originals are never changed.",
                14, Ui.TEXT_2, false), Ui.matchWidth(this, 4));
        list.addView(Ui.text(this, "Version " + version() + "\nPlace names: GeoNames, CC BY 4.0", 13, Ui.TEXT_3, false),
                Ui.matchWidth(this, 20));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            top.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), 0, Ui.dp(this, 6));
            return insets;
        });
        setContentView(root);
    }

    private View link(String title, String text, View.OnClickListener action) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(Ui.text(this, title, 17, Ui.TEXT, true));
        l.addView(Ui.text(this, text, 14, Ui.TEXT_2, false), Ui.matchWidth(this, 3));
        l.setClickable(true);
        l.setFocusable(true);
        l.setOnClickListener(action);
        return l;
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        AutoSettings.prefs(this).registerOnSharedPreferenceChangeListener(this);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onStop() {
        super.onStop();
        AutoSettings.prefs(this).unregisterOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        refresh();
    }

    private void refresh() {
        boolean on = AutoSettings.isEnabled(this);
        boolean access = Scanner.hasPhotoAccess(this);
        updating = true;
        autoSwitch.setChecked(on);
        updating = false;
        String error = AutoSettings.lastError(this);
        String text = "Saves an edited copy of every photo you take, in its best match.";
        String repair = null;
        Runnable action = null;
        if (on && !access) {
            text = "Paused: the app may not see your photos.";
            repair = denied ? "Allow photos in App info" : "Allow access to photos";
            action = denied ? this::openAppSettings : this::requestAccess;
        } else if (on && AutoConvert.isRestricted(this)) {
            text = "On, but Android may hold it back for hours.";
            repair = "Let it run in the background";
            action = this::requestUnrestricted;
        } else if (on && error != null) {
            text = "On. Last problem: " + error;
        } else if (on) {
            text = "On. Every photo you take gets a copy in its best match.";
        }
        status.setText(text);
        fix.setVisibility(repair == null ? View.GONE : View.VISIBLE);
        if (repair != null) {
            final Runnable run = action;
            fix.setText(repair);
            fix.setOnClickListener(v -> run.run());
        }
        hint.setVisibility(on && access ? View.VISIBLE : View.GONE);
    }

    private void onSwitch(boolean on) {
        if (!on) {
            AutoConvert.disable(this);
        } else {
            AutoConvert.enable(this);
            if (!Scanner.hasPhotoAccess(this)) {
                requestAccess();
            } else if (AutoConvert.isRestricted(this)) {
                requestUnrestricted();
            }
        }
        refresh();
    }

    private void requestAccess() {
        requestPermissions(photoPermissions(), REQUEST_PHOTOS);
    }

    /** What to ask for to see the photos on this phone. */
    static String[] photoPermissions() {
        return new String[] {
            Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                    : Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        };
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        // Android stops showing the dialog after a refusal; App info is the way back.
        denied = !Scanner.hasPhotoAccess(this);
        if (!denied && AutoSettings.isEnabled(this)) {
            // Start from the newest photo now that the library can be seen.
            AutoConvert.enable(this);
            if (AutoConvert.isRestricted(this)) {
                requestUnrestricted();
            }
        }
        refresh();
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
}
