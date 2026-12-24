package io.github.bags156.rawdarkroom.auto;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.photo.Look;
import io.github.bags156.rawdarkroom.photo.Picture;
import io.github.bags156.rawdarkroom.photo.Retoucher;
import io.github.bags156.rawdarkroom.photo.Rows;
import io.github.bags156.rawdarkroom.photo.Space;
import io.github.bags156.rawdarkroom.photo.Tune;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Gives photos their looks, and saves edited copies. Thread-safe. */
public final class Converter {

    public static final int JPEG_QUALITY = 95;
    /** Added to the original's name: IMG_1234.jpg -> IMG_1234_edited.jpg. */
    public static final String SUFFIX = "_edited";

    private static final String TAG = "Darkroom";
    private static final int THREADS = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "darkroom");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Rows ROWS = new Rows(POOL, THREADS);
    private static final Rows ALONE = new Rows(null, 1);

    private Converter() {
    }

    /**
     * Edits {@code source} at full resolution and saves the copy to Pictures/RawDarkroom.
     * Blocking; returns the copy's Uri.
     *
     * @param name      the original's file name
     * @param dateTaken capture time in milliseconds, or 0 if unknown
     * @param plan      what was found out about this photo, and {@code look} one of its looks
     * @param strength  0 for a plain copy, 1 for all of the look
     * @param tune      what the hand adds
     */
    public static Uri convert(ContentResolver resolver, Uri source, String name, long dateTaken,
            Retoucher.Plan plan, Look look, float strength, Tune tune)
            throws IOException, InterruptedException {
        Bitmap bmp = Media.decode(resolver, source, 0);
        try {
            if (strength > 0f || !tune.isNone()) {
                render(plan, look, strength, tune, bmp, bmp);
            }
            return save(resolver, bmp, source, name, dateTaken);
        } finally {
            bmp.recycle();
        }
    }

    /** The same, with the look that suits the photo best. */
    public static Uri convert(Context context, Uri source, String name, long dateTaken)
            throws IOException, InterruptedException {
        ContentResolver resolver = context.getContentResolver();
        Bitmap bmp = Media.decode(resolver, source, 0);
        try {
            Retoucher.Plan plan = study(bmp, Media.isRaw(resolver, source, name));
            render(plan, plan.looks(AutoSettings.liked(context)).get(0), 1f, Tune.NONE, bmp, bmp);
            return save(resolver, bmp, source, name, dateTaken);
        } finally {
            bmp.recycle();
        }
    }

    private static Uri save(ContentResolver resolver, Bitmap bmp, Uri source, String name,
            long dateTaken) throws IOException {
        return Media.saveJpeg(resolver, bmp, Media.baseName(name) + SUFFIX + ".jpg", dateTaken,
                JPEG_QUALITY, source);
    }

    /** The fingerprint of a photo, for searching. Works on the calling thread alone. */
    public static float[] mark(Bitmap photo) throws IOException, InterruptedException {
        Retoucher retoucher = Retoucher.get();
        try (Numbers in = new Numbers(photo)) {
            return retoucher.mark(in, in.space(), ALONE);
        }
    }

    /**
     * Looks at an upright photo and finds the looks for it. Not for a bitmap on the screen.
     *
     * @param raw whether it comes from a RAW file
     */
    public static Retoucher.Plan study(Bitmap photo, boolean raw) throws IOException, InterruptedException {
        long start = SystemClock.elapsedRealtime();
        Retoucher retoucher = Retoucher.get();
        long ready = SystemClock.elapsedRealtime();
        try (Numbers in = new Numbers(photo)) {
            Retoucher.Plan plan = retoucher.study(in, in.space(), ROWS, raw);
            Log.i(TAG, "studied " + photo.getWidth() + "x" + photo.getHeight() + " in "
                    + (SystemClock.elapsedRealtime() - ready) + " ms, after " + (ready - start)
                    + " ms to get ready: " + plan);
            return plan;
        }
    }

    /**
     * Edits a photo into another bitmap of the same size and colour space, or into itself. Neither
     * may be on the screen.
     */
    public static void render(Retoucher.Plan plan, Look look, float strength, Tune tune, Bitmap photo,
            Bitmap into) throws InterruptedException {
        long start = SystemClock.elapsedRealtime();
        try (Numbers in = new Numbers(photo); Numbers out = into == photo ? in : new Numbers(into)) {
            Retoucher.apply(plan, look, strength, tune, in, in.space(), ROWS, out);
        }
        Log.i(TAG, look.name + tune + " on " + photo.getWidth() + "x" + photo.getHeight() + " in "
                + (SystemClock.elapsedRealtime() - start) + " ms");
    }

    /**
     * A bitmap's numbers as they are. Reading the pixels of a Display P3 photo would convert them
     * to sRGB, and cut off its strongest colours. Called sRGB for the moment, they stay the same.
     */
    private static final class Numbers implements Picture, Picture.Sink, AutoCloseable {

        private final Bitmap bmp;
        private final ColorSpace own;
        private final boolean wide;

        Numbers(Bitmap bmp) {
            if (bmp.getConfig() != Bitmap.Config.ARGB_8888 || !bmp.isMutable()) {
                throw new IllegalArgumentException("expected a mutable ARGB_8888 bitmap");
            }
            this.bmp = bmp;
            own = bmp.getColorSpace();
            wide = Media.isDisplayP3(bmp);
            if (wide) {
                bmp.setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            }
        }

        Space space() {
            return wide ? Space.DISPLAY_P3 : Space.SRGB;
        }

        @Override
        public int width() {
            return bmp.getWidth();
        }

        @Override
        public int height() {
            return bmp.getHeight();
        }

        @Override
        public void read(int y, int count, int[] argb) {
            synchronized (bmp) {
                bmp.getPixels(argb, 0, bmp.getWidth(), 0, y, bmp.getWidth(), count);
            }
        }

        @Override
        public void rows(int[] argb, int y, int count) {
            synchronized (bmp) {
                bmp.setPixels(argb, 0, bmp.getWidth(), 0, y, bmp.getWidth(), count);
            }
        }

        @Override
        public void close() {
            if (wide) {
                bmp.setColorSpace(own);
            }
        }
    }
}
