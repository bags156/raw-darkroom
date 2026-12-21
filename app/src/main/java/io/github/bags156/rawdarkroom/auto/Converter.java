package io.github.bags156.rawdarkroom.auto;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.net.Uri;

import io.github.bags156.rawdarkroom.Media;
import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.core.NaturalColour;
import io.github.bags156.rawdarkroom.core.NaturalColour.Gamut;
import io.github.bags156.rawdarkroom.core.RgbaPixels;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Applies Natural Colour to one photo and saves the copy. Thread-safe. */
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

    private static final Object LUT_LOCK = new Object();
    private static Lut3D cachedLut;
    private static Gamut cachedGamut;
    private static float cachedStrength = -1f;

    private Converter() {
    }

    /** The baked profile for a gamut and strength. Building takes a moment, so it is cached. */
    public static Lut3D lut(Gamut gamut, float strength) {
        float s = Math.round(strength * 100f) / 100f;
        synchronized (LUT_LOCK) {
            if (cachedLut == null || cachedGamut != gamut || cachedStrength != s) {
                cachedLut = NaturalColour.build(gamut, s);
                cachedGamut = gamut;
                cachedStrength = s;
            }
            return cachedLut;
        }
    }

    public static Gamut gamutOf(Bitmap bmp) {
        return Media.isDisplayP3(bmp) ? Gamut.DISPLAY_P3 : Gamut.SRGB;
    }

    /**
     * Decodes {@code source} at full resolution, applies Natural Colour and saves the copy to
     * Pictures/RawDarkroom. Blocking; returns the copy's Uri.
     *
     * @param name      the original's file name
     * @param dateTaken capture time in milliseconds, or 0 if unknown
     */
    public static Uri convert(ContentResolver resolver, Uri source, String name, long dateTaken,
            float strength) throws IOException, InterruptedException {
        Bitmap bmp = Media.decode(resolver, source, 0);
        try {
            apply(bmp, lut(gamutOf(bmp), strength));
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
