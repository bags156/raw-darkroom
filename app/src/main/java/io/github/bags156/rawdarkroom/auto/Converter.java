package io.github.bags156.rawdarkroom.auto;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.photo.Finisher;
import io.github.bags156.rawdarkroom.photo.Planes;
import io.github.bags156.rawdarkroom.photo.Rows;
import io.github.bags156.rawdarkroom.photo.Style;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Improves a photo, and saves improved copies. Thread-safe. */
public final class Converter {

    public static final int JPEG_QUALITY = 95;
    /** Added to the original's name: IMG_1234.jpg -> IMG_1234_edited.jpg. */
    public static final String SUFFIX = "_edited";

    private static final int THREADS = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "darkroom");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Rows ROWS = new Rows(POOL, THREADS);

    private Converter() {
    }

    /**
     * Improves {@code source} at full resolution and saves the copy to Pictures/RawDarkroom.
     * Blocking; returns the copy's Uri.
     *
     * @param name      the original's file name
     * @param dateTaken capture time in milliseconds, or 0 if unknown
     * @param strength  0 for a plain copy to 1
     */
    public static Uri convert(ContentResolver resolver, Uri source, String name, long dateTaken,
            float strength) throws IOException, InterruptedException {
        Bitmap bmp = Media.decode(resolver, source, 0);
        try {
            improve(bmp, Shot.of(resolver, source, bmp), strength);
            return Media.saveJpeg(resolver, bmp, Media.baseName(name) + SUFFIX + ".jpg",
                    dateTaken, JPEG_QUALITY, source);
        } finally {
            bmp.recycle();
        }
    }

    /**
     * Improves an upright, mutable ARGB_8888 bitmap in place.
     *
     * @param strength how much of the change to keep, 0..1
     */
    public static void improve(final Bitmap bmp, Shot shot, final float strength)
            throws InterruptedException {
        if (bmp.getConfig() != Bitmap.Config.ARGB_8888 || !bmp.isMutable()) {
            throw new IllegalArgumentException("expected a mutable ARGB_8888 bitmap");
        }
        if (strength <= 0f) {
            return;
        }
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        long start = SystemClock.elapsedRealtime();
        // Reading the pixels of a Display P3 photo would convert them to sRGB, and cut off its
        // strongest colours. Called sRGB for the moment, they come out as they are.
        ColorSpace own = bmp.getColorSpace();
        boolean wide = Media.isDisplayP3(bmp);
        if (wide) {
            bmp.setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        }
        try {
            Planes planes = Planes.from((y, count, px) -> {
                synchronized (bmp) {
                    bmp.getPixels(px, 0, w, 0, y, w, count);
                }
            }, w, h, ROWS);
            Style style = Style.forPhoto(Math.max(w, h), shot.night, shot.faces);
            final int stride = planes.width;
            final int part = Math.round(256 * Math.min(1f, strength));
            Finisher.Result r = Finisher.finish(planes, style, ROWS, (argb, y, count) -> {
                int n = Math.min(count, h - y);
                if (n <= 0) {
                    return;
                }
                if (part < 256) {
                    int[] was = new int[w * n];
                    synchronized (bmp) {
                        bmp.getPixels(was, 0, w, 0, y, w, n);
                    }
                    for (int row = 0; row < n; row++) {
                        for (int x = 0; x < w; x++) {
                            int i = row * stride + x;
                            argb[i] = mix(was[row * w + x], argb[i], part);
                        }
                    }
                }
                synchronized (bmp) {
                    bmp.setPixels(argb, 0, stride, 0, y, w, n);
                }
            });
            Log.i("Darkroom", String.format(Locale.US, "improved %dx%d in %d ms: %d faces, night %.2f, "
                    + "exposure %+.2f, shadows %.2f, noise %.2f", w, h,
                    SystemClock.elapsedRealtime() - start, shot.faces.length, shot.night,
                    r.exposureStops, r.shadowLift, r.noise));
        } finally {
            if (wide) {
                bmp.setColorSpace(own);
            }
        }
    }

    /** {@code part} 256ths of the way from one colour to another. */
    static int mix(int from, int to, int part) {
        int c = 0xFF;
        for (int s = 16; s >= 0; s -= 8) {
            int a = from >> s & 255;
            int b = to >> s & 255;
            c = c << 8 | (a * (256 - part) + b * part + 128) >> 8;
        }
        return c;
    }
}
