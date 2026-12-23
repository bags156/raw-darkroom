package io.github.bags156.rawdarkroom.auto;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.net.Uri;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.core.NaturalColour;
import io.github.bags156.rawdarkroom.core.NaturalColour.Gamut;
import io.github.bags156.rawdarkroom.core.RgbaPixels;
import io.github.bags156.rawdarkroom.photo.ProLook;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Applies the pro look to one photo and saves the copy. Thread-safe. */
public final class Converter {

    public static final int JPEG_QUALITY = 95;
    /** Added to the original's name: IMG_1234.jpg -> IMG_1234_NC.jpg. */
    public static final String SUFFIX = "_NC";

    private static final int THREADS = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "natural-colour");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private Converter() {
    }

    /** The table that suits this photo best, for the photo's own colour space. */
    public static Lut3D lut(Bitmap bmp, float strength) {
        ProLook pro = ProLook.get();
        if (pro == null) {
            return NaturalColour.build(gamutOf(bmp), strength);
        }
        // In steps, because one big step would skip most of the pixels.
        Bitmap small = bmp;
        while (small.getWidth() > 2 * ProLook.SEEN && small.getHeight() > 2 * ProLook.SEEN) {
            Bitmap half = Bitmap.createScaledBitmap(small, small.getWidth() / 2,
                    small.getHeight() / 2, true);
            if (small != bmp) {
                small.recycle();
            }
            small = half;
        }
        int w = small.getWidth();
        int h = small.getHeight();
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != bmp) {
            small.recycle();
        }
        return pro.forPicture(px, w, h, strength);
    }

    public static Gamut gamutOf(Bitmap bmp) {
        return Media.isDisplayP3(bmp) ? Gamut.DISPLAY_P3 : Gamut.SRGB;
    }

    /**
     * Decodes {@code source} at full resolution, applies the look and saves the copy to
     * Pictures/RawDarkroom. Blocking; returns the copy's Uri.
     *
     * @param name      the original's file name
     * @param dateTaken capture time in milliseconds, or 0 if unknown
     */
    public static Uri convert(ContentResolver resolver, Uri source, String name, long dateTaken,
            float strength) throws IOException, InterruptedException {
        Bitmap bmp = Media.decode(resolver, source, 0);
        try {
            apply(bmp, lut(bmp, strength));
            return Media.saveJpeg(resolver, bmp, Media.baseName(name) + SUFFIX + ".jpg",
                    dateTaken, JPEG_QUALITY, source);
        } finally {
            bmp.recycle();
        }
    }

    /**
     * Applies a table to a mutable ARGB_8888 bitmap in place, across the cores.
     *
     * <p>Pixels are read raw from the bitmap's memory, in the bitmap's own colour space.
     * ({@code Bitmap.getPixels} would convert Display P3 to sRGB and clip the wide colours.) The
     * table must match that colour space: see {@link #gamutOf}.
     */
    public static void apply(final Bitmap bmp, final Lut3D lut) throws InterruptedException {
        if (bmp.getConfig() != Bitmap.Config.ARGB_8888) {
            throw new IllegalArgumentException("expected ARGB_8888");
        }
        ByteBuffer bytes = ByteBuffer.allocateDirect(bmp.getRowBytes() * bmp.getHeight());
        bmp.copyPixelsToBuffer(bytes);
        RgbaPixels.apply(bytes, bmp.getRowBytes(), bmp.getWidth(), bmp.getHeight(), lut,
                POOL, THREADS);
        bytes.rewind();
        bmp.copyPixelsFromBuffer(bytes);
    }
}
