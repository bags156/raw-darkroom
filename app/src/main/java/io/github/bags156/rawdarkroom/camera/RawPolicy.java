package io.github.bags156.rawdarkroom.camera;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.photo.FilterPattern;

import java.util.Map;

/**
 * Remembers which lenses give usable RAW frames. A lens whose RAW did not work out goes back to
 * the phone's ordinary frames, until the app is updated or the switch is turned off and on.
 */
final class RawPolicy {

    private static final String KEY_WANTED = "raw_wanted";
    private static final String KEY_VERSION = "raw_version";
    private static final String LENS = "raw_lens_";
    private static final String NOTE = "raw_note_";
    /** Which pixels of a lens's sensor are red and blue, once a photo has shown it. */
    private static final String PATTERN = "raw_filter_";
    private static final String EXCHANGED = "frames_exchanged_";
    /** One bad photo can be bad luck; two in a row are not. */
    private static final int STRIKES = 2;

    private RawPolicy() {
    }

    static boolean isWanted(Context context) {
        return prefs(context).getBoolean(KEY_WANTED, true);
    }

    /** Turning it on also gives every lens a new chance. */
    static void setWanted(Context context, boolean wanted) {
        clear(prefs(context)).putBoolean(KEY_WANTED, wanted).apply();
    }

    static String lens(String cameraId, String physicalId) {
        return physicalId == null || physicalId.equals(cameraId) ? cameraId
                : cameraId + "/" + physicalId;
    }

    static boolean allows(Context context, String lens) {
        return isWanted(context) && !prefs(context).getString(LENS + lens, "").startsWith("off");
    }

    static void worked(Context context, String lens) {
        prefs(context).edit().putString(LENS + lens, "in use").apply();
    }

    /** @param certain true if there is no point in trying again */
    static void failed(Context context, String lens, String why, boolean certain) {
        SharedPreferences p = prefs(context);
        boolean again = p.getString(LENS + lens, "").startsWith("failed");
        String word = certain || STRIKES <= 1 || again ? "off: " : "failed once: ";
        p.edit().putString(LENS + lens, word + why).apply();
    }

    /** What {@link #setPattern} stored, or null if no photo has shown it yet. */
    static int[] pattern(Context context, String lens) {
        return FilterPattern.parse(prefs(context).getString(PATTERN + lens, ""));
    }

    static void setPattern(Context context, String lens, int[] cfa) {
        prefs(context).edit().putString(PATTERN + lens, FilterPattern.name(cfa)).apply();
    }

    /** Whether this camera's ordinary frames were last seen with red and blue exchanged. */
    static boolean exchanged(Context context, String cameraId) {
        return prefs(context).getBoolean(EXCHANGED + cameraId, false);
    }

    static void setExchanged(Context context, String cameraId, boolean exchanged) {
        prefs(context).edit().putBoolean(EXCHANGED + cameraId, exchanged).apply();
    }

    /** Why RAW was not even tried, for the lens test. */
    static void note(Context context, String cameraId, String why) {
        prefs(context).edit().putString(NOTE + cameraId, why).apply();
    }

    /** One line per lens, for the lens test. */
    static String describe(Context context) {
        if (!isWanted(context)) {
            return "switched off";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, ?> e : prefs(context).getAll().entrySet()) {
            if (e.getKey().startsWith(LENS) || e.getKey().startsWith(NOTE)) {
                sb.append(sb.length() == 0 ? "" : "\n").append("camera ")
                        .append(e.getKey().substring(LENS.length())).append(": ").append(e.getValue());
            }
        }
        return sb.length() == 0 ? "not tried yet" : sb.toString();
    }

    private static SharedPreferences prefs(Context context) {
        SharedPreferences p = AutoSettings.prefs(context);
        long version = 0;
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0)
                    .getLongVersionCode();
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            // This very app is always there.
        }
        if (p.getLong(KEY_VERSION, 0) != version) {
            clear(p).putLong(KEY_VERSION, version).commit();
        }
        return p;
    }

    private static SharedPreferences.Editor clear(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String key : p.getAll().keySet()) {
            if (key.startsWith(LENS) || key.startsWith(NOTE) || key.startsWith(PATTERN)
                    || key.startsWith(EXCHANGED)) {
                e.remove(key);
            }
        }
        return e;
    }
}
