package io.github.bags156.rawdarkroom.auto;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PointF;
import android.media.ExifInterface;
import android.media.FaceDetector;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** What can be told about a photo besides its pixels: how dark it was, and where faces are. */
public final class Shot {

    /** Longest side of the copy that faces are looked for in. */
    private static final int LOOK_AT = 640;
    private static final int MOST_FACES = 12;

    /** 0 in daylight to 1 at night, or 0 if unknown. */
    public final float night;
    /** Faces as {left, top, right, bottom}, 0..1 of the picture. */
    public final float[][] faces;

    private Shot(float night, float[][] faces) {
        this.night = night;
        this.faces = faces;
    }

    /** @param bmp the photo, upright, at any size */
    public static Shot of(ContentResolver resolver, Uri uri, Bitmap bmp) {
        return new Shot(night(resolver, uri), faces(bmp));
    }

    /** By how much light the camera needed. */
    private static float night(ContentResolver resolver, Uri uri) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return 0f;
            }
            ExifInterface exif = new ExifInterface(in);
            double seconds = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0);
            double iso = exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0);
            double f = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 1.8);
            boolean flash = (exif.getAttributeInt(ExifInterface.TAG_FLASH, 0) & 1) != 0;
            return night(seconds, iso, f, flash);
        } catch (IOException | RuntimeException e) {
            return 0f; // No details, no guess.
        }
    }

    static float night(double seconds, double iso, double f, boolean flash) {
        if (!(seconds > 0) || !(iso > 0) || flash) {
            return 0f;
        }
        // As photographers count it: 15 in sunlight, 5 in a living room, 1 in a street at night.
        double light = Math.log((f > 0.5 ? f * f : 3.24) / seconds * 100 / iso) / Math.log(2);
        double t = Math.max(0, Math.min(1, (5.5 - light) / 4));
        return (float) (t * t * (3 - 2 * t));
    }

    private static float[][] faces(Bitmap bmp) {
        List<float[]> found = new ArrayList<>();
        Bitmap small = null;
        try {
            float k = Math.min(1f, LOOK_AT / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
            // The detector wants an even width and this one format.
            int w = Math.round(bmp.getWidth() * k) & ~1;
            int h = Math.round(bmp.getHeight() * k);
            if (w < 64 || h < 64) {
                return new float[0][];
            }
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, h, true);
            small = scaled.copy(Bitmap.Config.RGB_565, false);
            if (scaled != bmp) {
                scaled.recycle();
            }
            FaceDetector.Face[] faces = new FaceDetector.Face[MOST_FACES];
            int n = new FaceDetector(w, h, MOST_FACES).findFaces(small, faces);
            PointF between = new PointF();
            for (int i = 0; i < n; i++) {
                FaceDetector.Face face = faces[i];
                if (face == null || face.confidence() < 0.45f) {
                    continue;
                }
                face.getMidPoint(between);
                float eyes = face.eyesDistance();
                if (!looksLikeSkin(small, between.x, between.y + 0.6f * eyes, 0.5f * eyes)) {
                    continue;
                }
                found.add(new float[] {
                    clamp((between.x - 1.1f * eyes) / w), clamp((between.y - 1.0f * eyes) / h),
                    clamp((between.x + 1.1f * eyes) / w), clamp((between.y + 1.8f * eyes) / h),
                });
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            // Faces are a refinement; the photo works without.
        } finally {
            if (small != null) {
                small.recycle();
            }
        }
        return found.toArray(new float[0][]);
    }

    /** The detector also sees faces in leaves and brick walls. Skin of any tone is orange. */
    private static boolean looksLikeSkin(Bitmap b, float x, float y, float r) {
        int step = Math.max(1, Math.round(r / 4));
        int red = 0;
        int green = 0;
        int blue = 0;
        int n = 0;
        for (int j = Math.round(y - r); j <= y + r; j += step) {
            for (int i = Math.round(x - r); i <= x + r; i += step) {
                if (i >= 0 && j >= 0 && i < b.getWidth() && j < b.getHeight()) {
                    int c = b.getPixel(i, j);
                    red += Color.red(c);
                    green += Color.green(c);
                    blue += Color.blue(c);
                    n++;
                }
            }
        }
        if (n == 0 || red <= green || green < blue) {
            return false;
        }
        float hue = 60f * (green - blue) / (float) (red - blue);
        float purity = (red - blue) / (float) red;
        return hue < 44f && purity > 0.10f && purity < 0.75f;
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
