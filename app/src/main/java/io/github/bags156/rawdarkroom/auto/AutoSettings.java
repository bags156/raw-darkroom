package io.github.bags156.rawdarkroom.auto;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** Settings and history, shared by the screens and the background job. */
public final class AutoSettings {

    public static final String FILE = "natural_colour";

    static final String KEY_ENABLED = "enabled";
    /** How often each look was saved: numbers, comma separated. */
    static final String KEY_LIKED = "liked";
    /** Camera photos added to the library at or after this time (seconds) are converted. */
    static final String KEY_SINCE = "since";
    /** Photos already handled: "id:dateAddedSeconds" pairs, comma separated. */
    static final String KEY_DONE = "done";
    static final String KEY_COUNT = "count";
    static final String KEY_LAST_RUN = "last_run";
    static final String KEY_LAST_ERROR = "last_error";
    static final String KEY_HISTORY = "history";
    /** Most recent conversions kept for the home screen. */
    private static final int HISTORY_SIZE = 30;

    private AutoSettings() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    /** How often each look was chosen, by its number. */
    public static int[] liked(Context context) {
        String raw = prefs(context).getString(KEY_LIKED, "");
        if (raw == null || raw.isEmpty()) {
            return new int[0];
        }
        String[] parts = raw.split(",");
        int[] liked = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                liked[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                // Counts as never.
            }
        }
        return liked;
    }

    /** Remembers that a look was chosen, so that it comes up earlier next time. */
    public static synchronized void like(Context context, int look) {
        int[] old = liked(context);
        int[] liked = java.util.Arrays.copyOf(old, Math.max(old.length, look + 1));
        liked[look]++;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < liked.length; i++) {
            sb.append(i == 0 ? "" : ",").append(liked[i]);
        }
        prefs(context).edit().putString(KEY_LIKED, sb.toString()).apply();
    }

    static long since(Context context) {
        return prefs(context).getLong(KEY_SINCE, Long.MAX_VALUE);
    }

    static void setSince(Context context, long seconds) {
        prefs(context).edit().putLong(KEY_SINCE, seconds).apply();
    }

    /** Ids of photos already handled, with the time each was added (seconds). */
    static java.util.Map<Long, Long> done(Context context) {
        java.util.Map<Long, Long> map = new java.util.HashMap<>();
        String raw = prefs(context).getString(KEY_DONE, "");
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split(",")) {
            int colon = pair.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            try {
                map.put(Long.parseLong(pair.substring(0, colon)),
                        Long.parseLong(pair.substring(colon + 1)));
            } catch (NumberFormatException ignored) {
                // Skip a damaged entry.
            }
        }
        return map;
    }

    static void setDone(Context context, java.util.Map<Long, Long> done) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<Long, Long> e : done.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        prefs(context).edit().putString(KEY_DONE, sb.toString()).apply();
    }

    public static int convertedCount(Context context) {
        return prefs(context).getInt(KEY_COUNT, 0);
    }

    /** When the background job last looked for photos, in milliseconds; 0 if never. */
    public static long lastRun(Context context) {
        return prefs(context).getLong(KEY_LAST_RUN, 0L);
    }

    static void setLastRun(Context context, long time) {
        prefs(context).edit().putLong(KEY_LAST_RUN, time).apply();
    }

    /** The last conversion problem, or null. Cleared by the next successful conversion. */
    public static String lastError(Context context) {
        return prefs(context).getString(KEY_LAST_ERROR, null);
    }

    static void setLastError(Context context, String error) {
        prefs(context).edit().putString(KEY_LAST_ERROR, error).apply();
    }

    /** One converted photo. */
    public static final class Entry {
        /** The original photo. */
        public final Uri source;
        /** The improved copy. */
        public final Uri output;
        public final long time;
        public final String name;

        Entry(Uri source, Uri output, long time, String name) {
            this.source = source;
            this.output = output;
            this.time = time;
            this.name = name;
        }
    }

    /** Most recent first. */
    public static List<Entry> history(Context context) {
        List<Entry> list = new ArrayList<>();
        String raw = prefs(context).getString(KEY_HISTORY, "");
        if (raw == null || raw.isEmpty()) {
            return list;
        }
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length != 4) {
                continue;
            }
            try {
                list.add(new Entry(Uri.parse(f[0]), Uri.parse(f[1]), Long.parseLong(f[2]), f[3]));
            } catch (RuntimeException ignored) {
                // Skip a damaged line.
            }
        }
        return list;
    }

    /** Records a conversion (and counts it). Safe to call from any thread. */
    public static synchronized void record(Context context, Uri source, Uri output, String name) {
        List<Entry> list = history(context);
        list.add(0, new Entry(source, output, System.currentTimeMillis(), name));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size() && i < HISTORY_SIZE; i++) {
            Entry e = list.get(i);
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(e.source).append('\t').append(e.output).append('\t').append(e.time)
                    .append('\t').append(clean(e.name));
        }
        SharedPreferences p = prefs(context);
        p.edit()
                .putString(KEY_HISTORY, sb.toString())
                .putInt(KEY_COUNT, p.getInt(KEY_COUNT, 0) + 1)
                .remove(KEY_LAST_ERROR)
                .apply();
    }

    /** Drops history entries whose copy no longer exists. */
    public static synchronized void forget(Context context, Uri output) {
        List<Entry> list = history(context);
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            if (e.output.equals(output)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(e.source).append('\t').append(e.output).append('\t').append(e.time)
                    .append('\t').append(clean(e.name));
        }
        prefs(context).edit().putString(KEY_HISTORY, sb.toString()).apply();
    }

    private static String clean(String name) {
        return name == null ? "" : name.replace('\t', ' ').replace('\n', ' ');
    }
}
