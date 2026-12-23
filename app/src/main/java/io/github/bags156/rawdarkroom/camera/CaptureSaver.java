package io.github.bags156.rawdarkroom.camera;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.Gainmap;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;
import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.photo.BurstMerger;
import io.github.bags156.rawdarkroom.photo.Finisher;
import io.github.bags156.rawdarkroom.photo.Glimpse;
import io.github.bags156.rawdarkroom.photo.Frame;
import io.github.bags156.rawdarkroom.photo.Merged;
import io.github.bags156.rawdarkroom.photo.Native;
import io.github.bags156.rawdarkroom.photo.NaturalLook;
import io.github.bags156.rawdarkroom.photo.ProLook;
import io.github.bags156.rawdarkroom.photo.NightCleaner;
import io.github.bags156.rawdarkroom.photo.Plain;
import io.github.bags156.rawdarkroom.photo.PreviewLook;
import io.github.bags156.rawdarkroom.photo.RawFrame;
import io.github.bags156.rawdarkroom.photo.RawMerger;
import io.github.bags156.rawdarkroom.photo.Rows;
import io.github.bags156.rawdarkroom.photo.SameScene;
import io.github.bags156.rawdarkroom.photo.Scene;
import io.github.bags156.rawdarkroom.photo.Style;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Turns what the camera captured into the saved photo: merges the burst, finishes it (tone,
 * detail, colour, HDR), and saves it to DCIM/Camera with its metadata. One photo at a time, in
 * the background, so the shutter is free again straight away.
 *
 * <p>If the full processing fails for any reason, the best single frame is saved instead.
 */
public final class CaptureSaver {

    public static final String CAMERA_PATH = Environment.DIRECTORY_DCIM + "/Camera";
    /** What happened to the last photo, for the lens test. */
    static final String KEY_LAST_REPORT = "camera_last_report";
    /**
     * Only for tools/camera-test.sh: "frames" or "raw" makes this app misread red and blue there,
     * to see that it notices.
     */
    private static final String KEY_TEST_FAULT = "test_fault";
    /** Photos that may wait their turn. Each holds a few hundred megabytes. */
    static final int MAX_PENDING = 3;

    private static final String TAG = "CaptureSaver";
    private static final String KEY_LAST_PHOTO = "camera_last_photo";
    private static final int THUMB_SIZE = 240;
    private static final int JPEG_QUALITY = 96;

    public interface Listener {
        /** Main thread. {@code thumb} is a small version of the saved photo. */
        void onSaved(Uri uri, Bitmap thumb);

        /** Main thread. */
        void onSaveFailed(String message);

        /** Main thread: how many photos are still being processed. */
        void onBusy(int pending);
    }

    private static final int THREADS = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
    private static final Rows ROWS = new Rows(Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "photo");
        t.setDaemon(true);
        return t;
    }), THREADS);

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "capture-saver");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger PENDING = new AtomicInteger();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;

    private CaptureSaver() {
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    public static int pending() {
        return PENDING.get();
    }

    /** The last photo this camera saved, or null. */
    public static Uri lastPhoto(Context context) {
        String s = AutoSettings.prefs(context).getString(KEY_LAST_PHOTO, null);
        return s == null ? null : Uri.parse(s);
    }

    /** How photos are finished: with the Natural look at a strength, or without it. */
    private static Style style(boolean look, float strength) {
        return Style.camera(NaturalLook.Source.PHONE, look, strength);
    }

    /**
     * A table that makes the viewfinder look like the finished photo.
     *
     * @param mix from {@link #viewfinderMix}, or null for a usual scene
     */
    public static Lut3D viewfinderLook(boolean look, float strength, float[] mix) {
        return PreviewLook.build(style(look, strength), mix);
    }

    /** What the pro look would do with what is in view; null if it is not there. */
    public static float[] viewfinderMix(Glimpse g) {
        ProLook pro = ProLook.get();
        return pro == null ? null : pro.weigh(ProLook.small(g.picture(), g.width, g.height));
    }

    // ------------------------------------------------------------------------------- Queueing

    /** Queues a burst, and closes it when done. Safe from any thread. */
    public static void save(Context context, final Burst burst, final boolean look,
            final float strength) {
        final Context app = context.getApplicationContext();
        queue(app, () -> {
            try {
                return process(app, burst, look, strength);
            } finally {
                burst.close();
            }
        });
    }

    /** Queues a single JPEG, from cameras without burst support. Safe from any thread. */
    public static void save(Context context, final byte[] jpeg, final long time,
            final boolean look, final float strength) {
        final Context app = context.getApplicationContext();
        queue(app, () -> process(app, jpeg, time, look, strength));
    }

    private interface Job {
        /** Saves the photo and returns it with a thumbnail. */
        Saved run() throws IOException, InterruptedException;
    }

    private static final class Saved {
        final Uri uri;
        final Bitmap thumb;

        Saved(Uri uri, Bitmap thumb) {
            this.uri = uri;
            this.thumb = thumb;
        }
    }

    private static void queue(final Context app, final Job job) {
        final int queued = PENDING.incrementAndGet();
        MAIN.post(() -> notifyBusy(queued));
        WORK.execute(() -> {
            try {
                final Saved saved = job.run();
                AutoSettings.prefs(app).edit()
                        .putString(KEY_LAST_PHOTO, saved.uri.toString()).apply();
                MAIN.post(() -> {
                    Listener l = listener;
                    if (l != null) {
                        l.onSaved(saved.uri, saved.thumb);
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.e(TAG, "photo not saved", e);
                final String why = reason(e);
                report(app, "Not saved: " + why);
                MAIN.post(() -> {
                    Listener l = listener;
                    if (l != null) {
                        l.onSaveFailed("The photo could not be saved: " + why);
                    }
                });
            } finally {
                final int left = PENDING.decrementAndGet();
                MAIN.post(() -> notifyBusy(left));
            }
        });
    }

    private static void notifyBusy(int pending) {
        Listener l = listener;
        if (l != null) {
            l.onBusy(pending);
        }
    }

    private static String reason(Throwable e) {
        return e instanceof OutOfMemoryError ? "not enough memory"
                : (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }

    /** A short report on the last photo and on RAW, or null if there is no photo yet. */
    static String lastReport(Context app) {
        String last = AutoSettings.prefs(app).getString(KEY_LAST_REPORT, "");
        if (last == null || last.isEmpty()) {
            return null;
        }
        String version = "?";
        try {
            version = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            // This very app is always there.
        }
        return "Raw Darkroom " + version + ", " + android.os.Build.MODEL + "\n" + last
                + "\nRAW: " + RawPolicy.describe(app);
    }

    private static void report(Context app, String text) {
        Log.i(TAG, text);
        AutoSettings.prefs(app).edit().putString(KEY_LAST_REPORT, text).apply();
    }

    // -------------------------------------------------------------------------------- Bursts

    private static Saved process(Context app, Burst burst, boolean look, float strength)
            throws IOException, InterruptedException {
        long started = SystemClock.elapsedRealtime();
        Style style = style(look, strength);
        Bitmap photo = null;
        String how = String.format(Locale.US, "Capture %d ms, %s engine\n", burst.took,
                Native.ready() ? "fast" : "slow") + checkColours(app, burst);
        if (burst.raw != null) {
            try {
                Developed d = develop(app, burst, look, strength, started);
                photo = d.photo;
                how += d.how;
                RawPolicy.worked(app, burst.raw.lens);
            } catch (RawSetup.Unusable | RuntimeException | OutOfMemoryError e) {
                // The ordinary frames of the same moment are still there.
                Log.w(TAG, "RAW not used", e);
                if (!(e instanceof RawSetup.Unusable) || !((RawSetup.Unusable) e).undecided) {
                    // Waiting for frames that never come again would only cost time.
                    RawPolicy.failed(app, burst.raw.lens, reason(e), burst.raw.shots.isEmpty());
                }
                how += "RAW not used: " + reason(e) + "\n";
            }
        }
        try {
            if (photo == null) {
                Merged merged = burst.jpeg != null ? decoded(burst.jpeg) : merge(burst);
                long mergedAt = SystemClock.elapsedRealtime();
                Finisher.Result[] result = new Finisher.Result[1];
                style.night = burst.night();
                style.dim = burst.dim();
                style.whiteBalance = burst.whiteBalance;
                style.expectSpecks(burst.specks());
                style.faces = burst.faces;
                photo = finish(merged, style, burst.rotation, result);
                long done = SystemClock.elapsedRealtime();
                how += describe(burst, merged, result[0], mergedAt - started, done - mergedAt);
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            // Never lose the photo: save the best frame with the colour look alone.
            Log.e(TAG, "full processing failed", e);
            photo = plain(burst, usual(style));
            how += "Saved a single frame: " + reason(e);
        }
        try {
            final Bitmap b = photo;
            final String details = how;
            Uri uri = Media.saveJpeg(app.getContentResolver(), b, name(burst.time), burst.time,
                    JPEG_QUALITY, CAMERA_PATH, target -> tag(target, burst, details));
            report(app, how);
            return new Saved(uri, thumbnail(b));
        } finally {
            photo.recycle();
        }
    }

    /**
     * Makes sure that red and blue are where they belong in the ordinary frames, which everything
     * else is judged by: they must look like the viewfinder did.
     *
     * @return a line for the report
     */
    private static String checkColours(Context app, Burst burst) {
        if (burst.jpeg != null || burst.shots.isEmpty()) {
            return "";
        }
        burst.fault = AutoSettings.prefs(app).getString(KEY_TEST_FAULT, "");
        Boolean exchanged = null;
        if (burst.glimpse != null) {
            Burst.Shot reference = burst.reference();
            try {
                exchanged = burst.glimpse.exchanged(new SameScene.Stamp(
                        burst.load(reference != null ? reference : burst.shots.get(0), null)));
            } catch (RuntimeException | OutOfMemoryError e) {
                Log.w(TAG, "colours not checked", e); // The photo matters more.
            }
        }
        String by = "checked with the viewfinder";
        if (exchanged == null) {
            exchanged = RawPolicy.exchanged(app, burst.lens);
            by = "as before; the viewfinder could not tell";
        } else {
            RawPolicy.setExchanged(app, burst.lens, exchanged);
        }
        burst.exchanged = exchanged;
        return (exchanged ? "Red and blue were exchanged in the ordinary frames, put right ("
                : "Red and blue are in place in the ordinary frames (") + by + ")\n";
    }

    private static final class Developed {
        Bitmap photo;
        String how;
    }

    /** Merges and develops the RAW frames, and makes sure the result is the picture it should be. */
    private static Developed develop(Context app, Burst burst, boolean look, float strength,
            long started) throws RawSetup.Unusable, InterruptedException {
        SameScene.Stamp phone = new SameScene.Stamp(burst.jpeg != null ? decoded(burst.jpeg)
                : new BurstMerger(burst.load(burst.reference(), null), ROWS).finish());
        RawSetup setup = RawSetup.of(app, burst, phone);
        int reference = RawMerger.sharpest(setup.info, setup.frames);
        RawMerger.Outcome o = RawMerger.merge(setup.info, setup.frames, reference, setup.view, ROWS);
        long mergedAt = SystemClock.elapsedRealtime();
        setup.check(app, burst, o.merged, phone);
        Style style = Style.camera(NaturalLook.Source.RAW, look, strength);
        style.expected = phone.middle;
        style.expectedBright = phone.bright;
        float dirt = NightCleaner.need(o.merged);
        long cleaned = 0;
        if (dirt > 0f) {
            try {
                NightCleaner.get().clean(o.merged, dirt, ROWS);
                // Sharpening would bring out the traces that cleaning leaves in a real sensor's noise.
                style.detailFine -= 0.45f * dirt * (style.detailFine - 1f);
                style.detailMedium -= 0.4f * dirt * (style.detailMedium - 1f);
                cleaned = SystemClock.elapsedRealtime() - mergedAt;
            } catch (IOException | OutOfMemoryError e) {
                Log.w(TAG, "no night cleaning", e); // The finisher cleans too, just not as well.
            }
        }
        style.night = burst.night();
        style.dim = burst.dim();
        style.whiteBalance = burst.whiteBalance;
        style.faces = burst.faces;
        Finisher.Result[] result = new Finisher.Result[1];
        Developed d = new Developed();
        d.photo = finish(o.merged, style, burst.rotation, result);
        long done = SystemClock.elapsedRealtime();
        int[] kinds = new int[3];
        for (RawFrame f : setup.frames) {
            kinds[f.isShort() ? 1 : (f.isLong() ? 2 : 0)]++;
        }
        Finisher.Result r = result[0];
        d.how = String.format(Locale.US, "RAW burst: %d×%d, camera %s at %.2f×, ISO %d, %s s\n"
                        + "%d normal, %d short, %d long frames; %.0f%% agreed\n"
                        + "Dark frames ×%.2f, long ×%.2f of what was reported; lamp light %.0f%% (%.2f)\n"
                        + "Noise %.1f, exposure %+.1f, shadows %+.1f stops, night %.1f, faces %d, HDR %s\n"
                        + "Phone's own picture %.0f, room %.0f%%, tint %+.1f%%, look %s\n"
                        + "Merge %d ms, night cleaning %d ms (%.0f%%), finish %d ms, memory %d of %d MB\n"
                        + "%s, noise ×%.1f",
                o.merged.width, o.merged.height, burst.raw.lens, burst.zoom, burst.iso,
                shutter(burst.exposureNs), kinds[0], kinds[1], kinds[2], 100 * o.agreement,
                o.darkMatch, o.longMatch, 100 * r.lampLight, burst.whiteBalance,
                r.noise, r.exposureStops, r.shadowLift, style.night, burst.faces.length,
                r.gainMap != null ? "yes" : "no", style.expected, 100 * r.room, 100 * r.tint,
                mixed(r), mergedAt - started, cleaned, 100 * dirt,
                done - mergedAt - cleaned,
                (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20,
                Runtime.getRuntime().maxMemory() >> 20, setup.notes, o.noiseCorrection);
        return d;
    }

    private static Merged decoded(byte[] jpeg) throws InterruptedException {
        try {
            // The pixels as they are in the file, without the turn its tags ask for.
            Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            if (b == null) {
                throw new IllegalStateException("the camera's JPEG could not be read");
            }
            int w = b.getWidth() & ~1;
            int h = b.getHeight() & ~1;
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            b.recycle();
            return Merged.fromArgb(px, w, h, ROWS);
        } catch (OutOfMemoryError e) {
            throw new IllegalStateException("not enough memory for the camera's JPEG", e);
        }
    }

    private static Merged merge(Burst burst) throws InterruptedException {
        Burst.Shot reference = burst.reference();
        BurstMerger merger = new BurstMerger(burst.load(reference, null), ROWS);
        Frame scratch = null;
        for (int pass = 0; pass < 2; pass++) {
            for (Burst.Shot shot : burst.shots) {
                if (shot == reference || shot.dark != (pass == 1)) {
                    continue;
                }
                scratch = burst.load(shot, scratch);
                if (pass == 0) {
                    merger.add(scratch);
                } else {
                    merger.addDark(scratch);
                }
                // The reference stays until the end, in case it has to stand in for the photo.
                burst.free(shot);
            }
        }
        return merger.finish();
    }

    private static Bitmap finish(Merged merged, Style style, int rotation,
            Finisher.Result[] result) throws InterruptedException {
        final int w = merged.width;
        final int h = merged.height;
        style.turn = rotation;
        boolean turned = rotation == 90 || rotation == 270;
        Bitmap out = Bitmap.createBitmap(turned ? h : w, turned ? w : h, Bitmap.Config.ARGB_8888,
                false, ColorSpace.get(ColorSpace.Named.SRGB));
        Finisher.Result r = Finisher.finish(merged, style, ROWS, upright(out, w, h, rotation));
        if (Build.VERSION.SDK_INT >= 34 && r.gainMap != null) {
            attachGainMap(out, r, rotation);
        }
        result[0] = r;
        return out;
    }

    /** The style's look as set for an ordinary scene, or null. */
    private static Lut3D usual(Style style) {
        ProLook pro = style.pro > 0f ? ProLook.get() : null;
        return pro != null ? pro.usual(style.pro)
                : (style.look == null ? null : style.look.forScene(new Scene()));
    }

    private static Bitmap plain(Burst burst, Lut3D look) throws InterruptedException {
        if (burst.jpeg != null) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inMutable = true;
            Bitmap b = BitmapFactory.decodeByteArray(burst.jpeg, 0, burst.jpeg.length, o);
            Matrix turn = new Matrix();
            turn.postRotate(burst.rotation);
            Bitmap t = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), turn, true);
            if (look != null && t.isMutable()) {
                Converter.apply(t, look);
            }
            return t;
        }
        Frame f = burst.load(burst.reference(), null);
        boolean turned = burst.rotation == 90 || burst.rotation == 270;
        Bitmap out = Bitmap.createBitmap(turned ? f.height : f.width, turned ? f.width : f.height,
                Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB));
        Plain.render(f, look, ROWS, upright(out, f.width, f.height, burst.rotation));
        return out;
    }

    /** Writes finished rows into an upright bitmap, turning them on the way. */
    private static Finisher.Sink upright(final Bitmap out, final int w, final int h,
            final int rotation) {
        return (argb, y, count) -> {
            if (rotation == 0) {
                synchronized (out) {
                    out.setPixels(argb, 0, w, 0, y, w, count);
                }
                return;
            }
            int[] t = new int[w * count];
            if (rotation == 180) {
                for (int i = 0, n = w * count; i < n; i++) {
                    t[n - 1 - i] = argb[i];
                }
                synchronized (out) {
                    out.setPixels(t, 0, w, 0, h - y - count, w, count);
                }
                return;
            }
            // A band of rows becomes a band of columns.
            for (int r = 0; r < count; r++) {
                int s = r * w;
                if (rotation == 90) {
                    for (int x = 0, i = count - 1 - r; x < w; x++, i += count) {
                        t[i] = argb[s + x];
                    }
                } else {
                    for (int x = 0, i = (w - 1) * count + r; x < w; x++, i -= count) {
                        t[i] = argb[s + x];
                    }
                }
            }
            synchronized (out) {
                out.setPixels(t, 0, count, rotation == 90 ? h - y - count : y, 0, count, w);
            }
        };
    }

    /** Lets HDR screens show highlights brighter than white; other screens ignore it. */
    private static void attachGainMap(Bitmap photo, Finisher.Result r, int rotation) {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        try {
            boolean turned = rotation == 90 || rotation == 270;
            Bitmap map = Bitmap.createBitmap(turned ? r.gainHeight : r.gainWidth,
                    turned ? r.gainWidth : r.gainHeight, Bitmap.Config.ARGB_8888);
            int[] px = new int[r.gainMap.length];
            for (int i = 0; i < px.length; i++) {
                px[i] = 0xFF000000 | (r.gainMap[i] & 0xFF) * 0x010101;
            }
            upright(map, r.gainWidth, r.gainHeight, rotation).rows(px, 0, r.gainHeight);
            float most = (float) Math.pow(2, r.gainStops);
            Gainmap gain = new Gainmap(map);
            gain.setRatioMin(1f, 1f, 1f);
            gain.setRatioMax(most, most, most);
            gain.setGamma(1f, 1f, 1f);
            gain.setEpsilonSdr(1f / 64f, 1f / 64f, 1f / 64f);
            gain.setEpsilonHdr(1f / 64f, 1f / 64f, 1f / 64f);
            gain.setMinDisplayRatioForHdrTransition(1f);
            gain.setDisplayRatioForFullHdr(most);
            photo.setGainmap(gain);
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "no gain map", e); // The photo is complete without it.
        }
    }

    // --------------------------------------------------------------------------- Single JPEGs

    private static Saved process(Context app, byte[] jpeg, long time, boolean look,
            float strength) throws IOException, InterruptedException {
        Style style = style(look, strength);
        Bitmap source = Media.decode(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)), 0);
        Bitmap photo = source;
        String how;
        try {
            int w = source.getWidth() & ~1;
            int h = source.getHeight() & ~1;
            int[] px = new int[w * h];
            source.getPixels(px, 0, w, 0, 0, w, h);
            Merged one = Merged.fromArgb(px, w, h, ROWS);
            px = null;
            Finisher.Result[] result = new Finisher.Result[1];
            photo = finish(one, style, 0, result);
            how = "One JPEG frame: this camera does not offer bursts";
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.e(TAG, "full processing failed", e);
            photo = source;
            Lut3D table = usual(style);
            if (table != null) {
                Converter.apply(source, table);
            }
            how = "Saved a single frame: " + reason(e);
        }
        ExifInterface exif = null;
        try {
            exif = new ExifInterface(new ByteArrayInputStream(jpeg));
        } catch (IOException | RuntimeException ignored) {
            exif = null;
        }
        try {
            final ExifInterface details = exif;
            Uri uri = Media.saveJpeg(app.getContentResolver(), photo, name(time), time,
                    JPEG_QUALITY, CAMERA_PATH,
                    details == null ? null : target -> Media.copyTags(details, target));
            report(app, how);
            return new Saved(uri, thumbnail(photo));
        } finally {
            photo.recycle();
            source.recycle();
        }
    }

    // -------------------------------------------------------------------------------- Details

    private static String name(long time) {
        return "IMG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(time))
                + ".jpg";
    }

    private static Bitmap thumbnail(Bitmap photo) {
        float k = THUMB_SIZE / (float) Math.max(photo.getWidth(), photo.getHeight());
        return Bitmap.createScaledBitmap(photo, Math.max(1, Math.round(photo.getWidth() * k)),
                Math.max(1, Math.round(photo.getHeight() * k)), true);
    }

    /** @param how what the photo engine did, kept with the photo so that it can be looked into later */
    private static void tag(ExifInterface e, Burst b, String how) {
        String taken = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(b.time));
        String offset = new SimpleDateFormat("XXX", Locale.US).format(new Date(b.time));
        e.setAttribute(ExifInterface.TAG_DATETIME, taken);
        e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, taken);
        e.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, taken);
        e.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset);
        e.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
        e.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER);
        e.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL);
        if (b.exposureNs > 0) {
            e.setAttribute(ExifInterface.TAG_EXPOSURE_TIME,
                    String.format(Locale.US, "%.6f", b.exposureNs / 1e9));
        }
        if (b.iso > 0) {
            e.setAttribute("ISOSpeedRatings", Integer.toString(b.iso));
        }
        if (b.aperture > 0f) {
            e.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", b.aperture));
        }
        if (b.focal > 0f) {
            e.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, Math.round(b.focal * 1000f) + "/1000");
        }
        e.setAttribute(ExifInterface.TAG_FLASH, b.flash ? "1" : "0");
        if (b.zoom > 0f) {
            e.setAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, Math.round(b.zoom * 100f) + "/100");
        }
        e.setAttribute(ExifInterface.TAG_USER_COMMENT, how.replace('×', 'x').replace('–', '-')
                .replaceAll("[^\\x20-\\x7E\n]", "?"));
    }

    private static String describe(Burst b, Merged m, Finisher.Result r, long mergeMs, long finishMs) {
        int dark = 0;
        for (Burst.Shot s : b.shots) {
            dark += s.dark ? 1 : 0;
        }
        return String.format(Locale.US, "%d×%d, camera %s at %.2f×, ISO %d, %s s\n"
                        + "%d frames merged, %d of %d dark frames used%s\n"
                        + "Noise %.1f, exposure %+.1f, shadows %+.1f stops, HDR %s\n"
                        + "Phone's own picture %.0f, room %.0f%%, lamp light %.0f%%, tint %+.1f%%, look %s\n"
                        + "Merge %d ms, finish %d ms, memory %d of %d MB",
                b.width, b.height, b.cameraId, b.zoom, b.iso, shutter(b.exposureNs),
                m.frames, m.darkFrames, dark,
                m.darkFrames > 0 ? String.format(Locale.US, " (%.1f× darker)", m.headroom) : "",
                r.noise, r.exposureStops, r.shadowLift, r.gainMap != null ? "yes" : "no",
                m.middle(), 100 * r.room, 100 * r.lampLight, 100 * r.tint, mixed(r),
                mergeMs, finishMs,
                (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20,
                Runtime.getRuntime().maxMemory() >> 20);
    }

    private static String mixed(Finisher.Result r) {
        return r.mix == null ? "plain"
                : String.format(Locale.US, "%.2f/%.2f/%.2f", r.mix[0], r.mix[1], r.mix[2]);
    }

    private static String shutter(long ns) {
        if (ns <= 0) {
            return "?";
        }
        double s = ns / 1e9;
        return s >= 0.4 ? String.format(Locale.US, "%.1f", s) : "1/" + Math.round(1 / s);
    }
}
