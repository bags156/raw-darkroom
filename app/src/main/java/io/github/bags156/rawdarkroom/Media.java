package io.github.bags156.rawdarkroom;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Size;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Reading and writing photos through MediaStore, shared by every screen and the background job. */
public final class Media {

    /** Everything the app saves goes to Pictures/RawDarkroom. */
    public static final String OUTPUT_FOLDER = "RawDarkroom";
    public static final String OUTPUT_PATH = Environment.DIRECTORY_PICTURES + "/" + OUTPUT_FOLDER;

    private static final String[] EXIF_TAGS = {
        "DateTime", "DateTimeOriginal", "DateTimeDigitized", "OffsetTime", "OffsetTimeOriginal",
        "OffsetTimeDigitized", "SubSecTime", "SubSecTimeOriginal", "SubSecTimeDigitized",
        "Make", "Model", "LensMake", "LensModel", "FNumber", "ApertureValue", "ExposureTime",
        "ShutterSpeedValue", "ISOSpeedRatings", "PhotographicSensitivity", "ExposureBiasValue",
        "ExposureProgram", "MeteringMode", "Flash", "WhiteBalance", "FocalLength",
        "FocalLengthIn35mmFilm", "DigitalZoomRatio",
        "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef",
        "GPSAltitude", "GPSAltitudeRef", "GPSTimeStamp", "GPSDateStamp",
    };

    private Media() {
    }

    /** The file name a content Uri reports, or "photo". */
    public static String displayName(ContentResolver resolver, Uri uri) {
        String name = null;
        try (Cursor c = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (RuntimeException ignored) {
            // Fall through to a generic name.
        }
        return name == null || name.isEmpty() ? "photo" : name;
    }

    /** "IMG_1234.jpg" -> "IMG_1234". */
    public static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * Decodes a photo upright (EXIF rotation applied) into a mutable ARGB_8888 bitmap. Display P3
     * photos stay in Display P3, so wide colours survive; anything else becomes sRGB. An Ultra HDR
     * gain map, if the photo has one, stays attached and is written back out by
     * {@link #saveJpeg}.
     *
     * @param maxSide longest side in pixels, or 0 for full resolution
     */
    public static Bitmap decode(ContentResolver resolver, Uri uri, int maxSide) throws IOException {
        return decode(ImageDecoder.createSource(resolver, uri), maxSide);
    }

    /** Like {@link #decode(ContentResolver, Uri, int)}, from any source (camera JPEG bytes, say). */
    public static Bitmap decode(ImageDecoder.Source source, int maxSide) throws IOException {
        final ColorSpace srgb = ColorSpace.get(ColorSpace.Named.SRGB);
        final ColorSpace p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3);
        Bitmap bmp = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMutableRequired(true);
            ColorSpace own = info.getColorSpace();
            decoder.setTargetColorSpace(own != null && own.equals(p3) ? p3 : srgb);
            Size size = info.getSize();
            int longest = Math.max(size.getWidth(), size.getHeight());
            if (maxSide > 0 && longest > maxSide) {
                float k = maxSide / (float) longest;
                decoder.setTargetSize(
                        Math.max(1, Math.round(size.getWidth() * k)),
                        Math.max(1, Math.round(size.getHeight() * k)));
            }
        });
        if (bmp.getConfig() != Bitmap.Config.ARGB_8888 || !bmp.isMutable()) {
            Bitmap converted = bmp.copy(Bitmap.Config.ARGB_8888, true);
            bmp.recycle();
            if (converted == null) {
                throw new IOException("unsupported pixel format");
            }
            bmp = converted;
        }
        return bmp;
    }

    /** True if the bitmap's pixels are Display P3 rather than sRGB. */
    public static boolean isDisplayP3(Bitmap bmp) {
        ColorSpace cs = bmp.getColorSpace();
        return cs != null && cs.equals(ColorSpace.get(ColorSpace.Named.DISPLAY_P3));
    }

    /**
     * Saves a bitmap as a JPEG in Pictures/RawDarkroom and copies capture details over from
     * {@code exifSource}. Returns the new photo's Uri.
     *
     * @param dateTaken capture time in milliseconds, or 0 to let Android read it from the EXIF
     */
    public static Uri saveJpeg(ContentResolver resolver, Bitmap bmp, String displayName,
            long dateTaken, int quality, Uri exifSource) throws IOException {
        ExifInterface exif = null;
        if (exifSource != null) {
            try (InputStream in = openOriginal(resolver, exifSource)) {
                exif = in == null ? null : new ExifInterface(in);
            } catch (IOException | RuntimeException e) {
                exif = null; // Metadata is optional.
            }
        }
        final ExifInterface details = exif;
        return saveJpeg(resolver, bmp, displayName, dateTaken, quality, OUTPUT_PATH,
                exif == null ? null : target -> copyTags(details, target));
    }

    /** Fills in a saved photo's metadata. */
    public interface Tagger {
        void tag(ExifInterface target);
    }

    /**
     * Saves a bitmap as a JPEG in {@code relativePath} (such as "DCIM/Camera") with the metadata
     * {@code tagger} supplies, which may be null. Returns the new photo's Uri.
     */
    public static Uri saveJpeg(ContentResolver resolver, Bitmap bmp, String displayName,
            long dateTaken, int quality, String relativePath, Tagger tagger)
            throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, relativePath);
        if (dateTaken > 0) {
            // Sorts the photo by when it was taken, next to its original if it is a copy.
            values.put(MediaStore.Images.Media.DATE_TAKEN, dateTaken);
        }
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri target = resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (target == null) {
            throw new IOException("could not create the output file");
        }
        boolean ok = false;
        try {
            try (OutputStream os = resolver.openOutputStream(target)) {
                if (os == null || !bmp.compress(Bitmap.CompressFormat.JPEG, quality, os)) {
                    throw new IOException("could not write the JPEG");
                }
            }
            if (tagger != null) {
                writeTags(tagger, resolver, target);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(target, done, null, null);
            ok = true;
        } finally {
            if (!ok) {
                resolver.delete(target, null, null);
            }
        }
        return target;
    }

    /**
     * Carries capture details (time, camera, exposure, location) over to a saved copy. Best
     * effort: a photo without readable metadata still saves.
     */
    public static void copyExif(ContentResolver resolver, Uri from, Uri to) {
        try (InputStream in = openOriginal(resolver, from)) {
            if (in != null) {
                copyExif(new ExifInterface(in), resolver, to);
            }
        } catch (IOException | RuntimeException ignored) {
            // Metadata is optional.
        }
    }

    /** Copies capture details from {@code source} into the saved photo {@code to}. */
    public static void copyExif(ExifInterface source, ContentResolver resolver, Uri to) {
        writeTags(target -> copyTags(source, target), resolver, to);
    }

    public static void copyTags(ExifInterface source, ExifInterface target) {
        for (String tag : EXIF_TAGS) {
            String value = source.getAttribute(tag);
            if (value != null) {
                target.setAttribute(tag, value);
            }
        }
    }

    private static void writeTags(Tagger tagger, ContentResolver resolver, Uri to) {
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(to, "rw")) {
            if (pfd == null) {
                return;
            }
            ExifInterface target = new ExifInterface(pfd.getFileDescriptor());
            tagger.tag(target);
            // The pixels are already upright, so the photo must not carry a rotation flag.
            target.setAttribute(ExifInterface.TAG_ORIENTATION, "1");
            target.setAttribute(ExifInterface.TAG_SOFTWARE, "Raw Darkroom");
            target.saveAttributes();
        } catch (IOException | RuntimeException ignored) {
            // Metadata is optional.
        }
    }

    /**
     * Opens a photo with its location data intact where Android allows it (MediaStore hides GPS
     * tags unless the app holds ACCESS_MEDIA_LOCATION and asks for the original).
     */
    private static InputStream openOriginal(ContentResolver resolver, Uri uri) throws IOException {
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            try {
                return resolver.openInputStream(MediaStore.setRequireOriginal(uri));
            } catch (SecurityException | UnsupportedOperationException | IOException e) {
                // No location permission, or a picker Uri: fall back to the redacted stream.
            }
        }
        return resolver.openInputStream(uri);
    }
}
