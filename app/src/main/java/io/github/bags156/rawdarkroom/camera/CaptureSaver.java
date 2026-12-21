package io.github.bags156.rawdarkroom.camera;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;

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
 * Turns each camera JPEG into the saved photo: decoded upright, Natural Colour applied (if on),
 * saved to DCIM/Camera with the camera's metadata. One photo at a time, in the background, so
 * the shutter is free again straight away.
 */
public final class CaptureSaver {

    public static final String CAMERA_PATH = Environment.DIRECTORY_DCIM + "/Camera";
    private static final String KEY_LAST_PHOTO = "camera_last_photo";
    private static final int THUMB_SIZE = 240;

    public interface Listener {
        /** Main thread. {@code thumb} is a small version of the saved photo. */
        void onSaved(Uri uri, Bitmap thumb);

        /** Main thread. */
        void onSaveFailed(String message);

        /** Main thread: how many photos are still being processed. */
        void onBusy(int pending);
    }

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

    /** Queues one photo. Safe from any thread. */
    public static void save(Context context, final byte[] jpeg, final long time,
            final boolean look, final float strength) {
        final Context app = context.getApplicationContext();
        final int queued = PENDING.incrementAndGet();
        MAIN.post(() -> notifyBusy(queued));
        WORK.execute(() -> {
            try {
                ContentResolver resolver = app.getContentResolver();
                Bitmap bmp = Media.decode(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)), 0);
                try {
                    if (look && strength > 0f) {
                        Converter.apply(bmp, Converter.lut(Converter.gamutOf(bmp), strength));
                    }
                    ExifInterface exif = null;
                    try {
                        exif = new ExifInterface(new ByteArrayInputStream(jpeg));
                    } catch (IOException | RuntimeException ignored) {
                        exif = null;
                    }
                    String name = "IMG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                            .format(new Date(time)) + ".jpg";
                    final Uri uri = Media.saveJpeg(resolver, bmp, name, time,
                            Converter.JPEG_QUALITY, CAMERA_PATH, exif);
                    SharedPreferences prefs = AutoSettings.prefs(app);
                    prefs.edit().putString(KEY_LAST_PHOTO, uri.toString()).apply();
                    float k = THUMB_SIZE / (float) Math.max(bmp.getWidth(), bmp.getHeight());
                    final Bitmap thumb = Bitmap.createScaledBitmap(bmp,
                            Math.max(1, Math.round(bmp.getWidth() * k)),
                            Math.max(1, Math.round(bmp.getHeight() * k)), true);
                    MAIN.post(() -> {
                        Listener l = listener;
                        if (l != null) {
                            l.onSaved(uri, thumb);
                        }
                    });
                } finally {
                    bmp.recycle();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                final String why = e instanceof OutOfMemoryError ? "not enough memory"
                        : (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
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
}
