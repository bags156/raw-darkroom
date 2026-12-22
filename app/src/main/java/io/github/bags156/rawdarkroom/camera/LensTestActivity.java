package io.github.bags156.rawdarkroom.camera;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.ImageFormat;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraExtensionCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.ui.Ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Reports what the phone lets this app use: every camera, its lens, sizes, RAW, night and HDR
 * modes for apps, and which lens each zoom stop really used in the viewfinder. Ends with a plain
 * verdict and a report to copy or share.
 */
public class LensTestActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView verdict;
    private TextView details;
    private String report = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int side = Ui.dp(this, 20);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(side + bars.left, Ui.dp(this, 20) + bars.top,
                    side + bars.right, Ui.dp(this, 28) + bars.bottom);
            return insets;
        });
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(Ui.overline(this, "Raw Darkroom"));
        content.addView(Ui.text(this, "Lens test", 30, Ui.TEXT, true), Ui.matchWidth(this, 4));
        content.addView(Ui.text(this, "What this phone lets the camera use.", 15, Ui.TEXT_2, false),
                Ui.matchWidth(this, 6));

        LinearLayout verdictCard = Ui.card(this);
        verdict = Ui.text(this, "Checking…", 15, Ui.TEXT, false);
        verdict.setLineSpacing(0, 1.3f);
        verdictCard.addView(verdict);
        content.addView(verdictCard, Ui.matchWidth(this, 20));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        TextView copy = Ui.button(this, "Copy report", false);
        copy.setOnClickListener(v -> copyReport());
        TextView share = Ui.button(this, "Share report", true);
        share.setOnClickListener(v -> shareReport());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = Ui.dp(this, 10);
        buttons.addView(copy, half);
        buttons.addView(share, half2);
        content.addView(buttons, Ui.matchWidth(this, 14));

        content.addView(Ui.overline(this, "Details"), Ui.matchWidth(this, 26));
        details = Ui.text(this, "", 12, Ui.TEXT_2, false);
        details.setTypeface(Typeface.MONOSPACE);
        details.setTextIsSelectable(true);
        content.addView(details, Ui.matchWidth(this, 8));

        final TextView raw = Ui.button(this, rawLabel(), false);
        raw.setOnClickListener(v -> {
            RawPolicy.setWanted(this, !RawPolicy.isWanted(this));
            raw.setText(rawLabel());
        });
        content.addView(raw, Ui.matchWidth(this, 18));

        TextView note = Ui.text(this, "Tip: in the camera, tap each zoom button for a second and "
                + "take a photo, then come back here. The report then shows which lens each button "
                + "really used, and how the photo was processed.", 13, Ui.TEXT_3, false);
        note.setGravity(Gravity.START);
        content.addView(note, Ui.matchWidth(this, 18));

        setContentView(scroll);
    }

    private String rawLabel() {
        return RawPolicy.isWanted(this) ? "RAW bursts: on (tap to turn off)"
                : "RAW bursts: off (tap to turn on)";
    }

    @Override
    protected void onResume() {
        super.onResume();
        final CameraManager manager = getSystemService(CameraManager.class);
        final String seen = AutoSettings.prefs(this).getString(CameraActivity.KEY_LENSES_SEEN, "");
        final String last = AutoSettings.prefs(this).getString(CaptureSaver.KEY_LAST_REPORT, "");
        final String raws = RawPolicy.describe(this);
        new Thread(() -> {
            String[] out = build(manager, seen);
            out[0] += "\n\nRAW bursts:\n" + raws;
            out[0] += "\n\nLast photo:\n" + (last == null || last.isEmpty()
                    ? "none yet (take one in the camera first)" : last);
            ui.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                verdict.setText(out[0]);
                details.setText(out[1]);
                report = "RAW DARKROOM LENS TEST\n\n" + out[0] + "\n\n" + out[1];
            });
        }, "lens-test").start();
    }

    /** Returns {verdict, details}. */
    private static String[] build(CameraManager manager, String seen) {
        LensCatalog cat = LensCatalog.load(manager, true);
        StringBuilder d = new StringBuilder();
        d.append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                .append("Build ").append(Build.DISPLAY).append("\n\n");

        String bestJpeg = null;
        String maxRes = null;
        String teleMax = null;
        boolean raw = false;
        List<String> extensions = new ArrayList<>();
        boolean ultraHdr = false;

        for (LensCatalog.Cam cam : cat.cams) {
            CameraCharacteristics c;
            try {
                c = manager.getCameraCharacteristics(cam.id);
            } catch (Exception e) {
                d.append("Camera ").append(cam.id).append(": ").append(e.getMessage()).append("\n\n");
                continue;
            }
            d.append("Camera ").append(cam.id).append(" · ").append(cam.front ? "front" : "back")
                    .append(" · ").append(cam.listed ? "listed" : (isPhysical(cat, cam.id)
                            ? "inside a multi-camera" : "hidden (not listed)"));
            if (cam.logical) {
                d.append(" · multi-camera of ").append(String.join(", ", cam.physicalIds));
            }
            d.append('\n');
            float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            d.append(String.format(Locale.US, "  Lens: %.2f mm", cam.focal));
            if (cam.equivalent > 0) {
                d.append(String.format(Locale.US, " (%.0f mm equiv, %.1f× of main)",
                        cam.equivalent, cat.factorOf(cam)));
            }
            if (focals != null && focals.length > 1) {
                d.append(" · all: ").append(Arrays.toString(focals));
            }
            d.append('\n');
            d.append(String.format(Locale.US, "  Zoom: %.2f–%.1f×\n", cam.zoomMin, cam.zoomMax));
            d.append("  Level: ").append(level(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)))
                    .append(" · ").append(capabilities(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)))
                    .append('\n');

            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] jpegs = map.getOutputSizes(ImageFormat.JPEG);
                Size biggest = largest(jpegs);
                d.append("  JPEG: largest ").append(fmt(biggest)).append('\n');
                Size[] raws = map.getOutputSizes(ImageFormat.RAW_SENSOR);
                d.append("  RAW: ").append(raws == null || raws.length == 0 ? "no" : "yes, " + fmt(largest(raws)))
                        .append('\n');
                boolean hdr = false;
                if (Build.VERSION.SDK_INT >= 34) {
                    Size[] r = map.getOutputSizes(ImageFormat.JPEG_R);
                    hdr = r != null && r.length > 0;
                    d.append("  Ultra HDR JPEG: ").append(hdr ? "yes" : "no").append('\n');
                }
                if (cam == cat.mainBack) {
                    bestJpeg = fmt(biggest);
                    raw = raws != null && raws.length > 0;
                    ultraHdr = hdr;
                }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                StreamConfigurationMap max = c.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
                if (max != null) {
                    Size big = largest(max.getOutputSizes(ImageFormat.JPEG));
                    if (big == null) {
                        big = largest(max.getOutputSizes(ImageFormat.RAW_SENSOR));
                    }
                    d.append("  Max-resolution mode: ").append(fmt(big)).append('\n');
                    if (cam == cat.mainBack && big != null) {
                        maxRes = fmt(big);
                    }
                    if (!cam.front && !cam.logical && cat.factorOf(cam) >= 2.5f && big != null) {
                        teleMax = fmt(big);
                    }
                }
                if (cam.listed) {
                    try {
                        CameraExtensionCharacteristics ext =
                                manager.getCameraExtensionCharacteristics(cam.id);
                        List<String> names = new ArrayList<>();
                        for (int e : ext.getSupportedExtensions()) {
                            names.add(extension(e));
                        }
                        d.append("  Modes for apps: ").append(names.isEmpty() ? "none" : String.join(", ", names))
                                .append('\n');
                        if (cam == cat.mainBack) {
                            extensions = names;
                        }
                    } catch (Exception e) {
                        d.append("  Modes for apps: unknown (").append(e.getMessage()).append(")\n");
                    }
                }
            }
            d.append('\n');
        }
        for (String p : cat.problems) {
            d.append("Problem: ").append(p).append('\n');
        }
        d.append("Zoom buttons offered: ");
        List<String> stops = new ArrayList<>();
        for (LensCatalog.Stop s : cat.backStops) {
            stops.add(s.label(true) + " (camera " + s.cameraId + String.format(Locale.US, " at %.2f", s.zoom) + ")");
        }
        d.append(stops.isEmpty() ? "none" : String.join(", ", stops)).append('\n');

        // The verdict, in plain words.
        StringBuilder v = new StringBuilder();
        LensCatalog.Stop wide = null;
        LensCatalog.Stop tele = null;
        for (LensCatalog.Stop s : cat.backStops) {
            if (s.factor < 0.95f) {
                wide = s;
            } else if (s.factor >= 2.5f && tele == null) {
                tele = s;
            }
        }
        v.append("Ultrawide: ").append(wide != null
                ? String.format(Locale.US, "yes, %.1f×", wide.factor) : "not available to apps").append('\n');
        if (tele != null) {
            v.append(String.format(Locale.US, "Telephoto: yes, %.1f×", tele.factor));
            v.append(teleMax == null ? ", full resolution not offered to apps"
                    : ", full resolution " + teleMax + " possible").append('\n');
        } else {
            LensCatalog.Cam hiddenTele = null;
            for (LensCatalog.Cam c : cat.cams) {
                if (!c.front && cat.factorOf(c) >= 2.5f) {
                    hiddenTele = c;
                }
            }
            v.append(hiddenTele != null
                    ? "Telephoto: the phone has one (camera " + hiddenTele.id + "), but apps can't use it"
                    : "Telephoto: not available to apps").append('\n');
        }
        v.append("Photo size: ").append(bestJpeg == null ? "unknown" : bestJpeg);
        if (maxRes != null) {
            v.append(", full resolution ").append(maxRes).append(" possible");
        }
        v.append('\n');
        v.append("RAW (DNG): ").append(raw ? "yes" : "no").append('\n');
        if (Build.VERSION.SDK_INT >= 31) {
            v.append("Night/HDR modes for apps: ").append(extensions.isEmpty() ? "none"
                    : String.join(", ", extensions)).append('\n');
        }
        if (Build.VERSION.SDK_INT >= 34) {
            v.append("Ultra HDR photos: ").append(ultraHdr ? "yes" : "no").append('\n');
        }
        v.append('\n').append("Seen in the viewfinder:\n");
        if (seen == null || seen.isEmpty()) {
            v.append("nothing yet (use the zoom buttons in the camera first)");
        } else {
            v.append(seen.replace("=", ": "));
        }
        return new String[] {v.toString().trim(), d.toString().trim()};
    }

    private static boolean isPhysical(LensCatalog cat, String id) {
        for (LensCatalog.Cam c : cat.cams) {
            if (c.physicalIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static Size largest(Size[] sizes) {
        Size best = null;
        if (sizes != null) {
            for (Size s : sizes) {
                if (best == null || (long) s.getWidth() * s.getHeight()
                        > (long) best.getWidth() * best.getHeight()) {
                    best = s;
                }
            }
        }
        return best;
    }

    private static String fmt(Size s) {
        if (s == null) {
            return "none";
        }
        double mp = s.getWidth() * (double) s.getHeight() / 1e6;
        return String.format(Locale.US, "%d×%d (%.1f MP)", s.getWidth(), s.getHeight(), mp);
    }

    private static String level(Integer level) {
        if (level == null) {
            return "unknown";
        }
        switch (level) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY:
                return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED:
                return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL:
                return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3:
                return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL:
                return "EXTERNAL";
            default:
                return "level " + level;
        }
    }

    private static String capabilities(int[] caps) {
        if (caps == null) {
            return "no capabilities";
        }
        List<String> names = new ArrayList<>();
        for (int cap : caps) {
            switch (cap) {
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR:
                    names.add("manual");
                    break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW:
                    names.add("RAW");
                    break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE:
                    names.add("burst");
                    break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA:
                    names.add("multi-camera");
                    break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR:
                    names.add("high-res sensor");
                    break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT:
                    names.add("10-bit");
                    break;
                default:
                    break;
            }
        }
        return names.isEmpty() ? "basic" : String.join(", ", names);
    }

    private static String extension(int e) {
        switch (e) {
            case CameraExtensionCharacteristics.EXTENSION_AUTOMATIC:
                return "Auto";
            case CameraExtensionCharacteristics.EXTENSION_BOKEH:
                return "Portrait";
            case CameraExtensionCharacteristics.EXTENSION_HDR:
                return "HDR";
            case CameraExtensionCharacteristics.EXTENSION_NIGHT:
                return "Night";
            case CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH:
                return "Face retouch";
            default:
                return "mode " + e;
        }
    }

    private void copyReport() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null && !report.isEmpty()) {
            cm.setPrimaryClip(ClipData.newPlainText("Lens test", report));
        }
    }

    private void shareReport() {
        if (report.isEmpty()) {
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, report);
        try {
            startActivity(Intent.createChooser(send, "Share the lens test"));
        } catch (RuntimeException ignored) {
            // Nothing to share to.
        }
    }
}
