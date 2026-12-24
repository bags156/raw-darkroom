package io.github.bags156.rawdarkroom;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Size;

import io.github.bags156.rawdarkroom.search.Finder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Reading and writing photos through MediaStore, shared by every screen and the background job. */
public final class Media {

    /** Everything the app saves goes to Pictures/RawDarkroom. */
    public static final String OUTPUT_FOLDER = "RawDarkroom";
    public static final String OUTPUT_PATH = Environment.DIRECTORY_PICTURES + "/" + OUTPUT_FOLDER;

    private static final String DNG = "image/x-adobe-dng";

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

    /** When a photo was taken, in milliseconds, or 0 if its app does not say. */
    public static long dateTaken(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, new String[] {MediaStore.MediaColumns.DATE_TAKEN},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (RuntimeException ignored) {
            // Unknown; Android reads it from the copy's EXIF instead.
        }
        return 0L;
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
        ImageDecoder.Source source = ImageDecoder.createSource(resolver, uri);
        final ColorSpace srgb = ColorSpace.get(ColorSpace.Named.SRGB);
        final ColorSpace p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3);
        final boolean[] dng = {false};
        Bitmap bmp = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
            dng[0] = DNG.equals(info.getMimeType());
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMutableRequired(true);
            // A photo that was cut short, by a broken download say, shows as far as it goes.
            decoder.setOnPartialImageListener(
                    e -> e.getError() != ImageDecoder.DecodeException.SOURCE_EXCEPTION);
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
        if (bmp.hasAlpha()) {
            // A JPEG cannot be transparent. White is what people expect behind a logo or a drawing.
            Bitmap paper = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(),
                    Bitmap.Config.ARGB_8888, false, bmp.getColorSpace());
            Canvas canvas = new Canvas(paper);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(bmp, 0f, 0f, null);
            bmp.recycle();
            bmp = paper;
        }
        return dng[0] || isRaw(resolver, uri, "") ? upright(resolver, uri, bmp, true) : bmp;
    }

    /**
     * A photo in small, upright, for the grid and for searching.
     *
     * @param size about how long its sides are, in pixels
     */
    public static Bitmap thumbnail(ContentResolver resolver, Item photo, int size) throws IOException {
        Bitmap b;
        try {
            b = resolver.loadThumbnail(photo.uri, new Size(size, size), null);
        } catch (IOException | RuntimeException e) {
            // Android gives up on photos that were cut short.
            return decode(resolver, photo.uri, 2 * size);
        }
        // It also leaves RAW photos on their side.
        return isRawName(photo.name) ? upright(resolver, photo.uri, b, false) : b;
    }

    /**
     * Turns a RAW photo the way the camera was held. Android does that for other photos, but passes
     * over the note in a DNG file.
     *
     * @param over whether to turn what is upside down; for a thumbnail Android may have done that
     */
    private static Bitmap upright(ContentResolver resolver, Uri uri, Bitmap bmp, boolean over)
            throws IOException {
        int degrees = 0;
        boolean wide = true;
        try (ParcelFileDescriptor file = resolver.openFileDescriptor(uri, "r")) {
            if (file != null) {
                ExifInterface exif = new ExifInterface(file.getFileDescriptor());
                switch (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    case ExifInterface.ORIENTATION_ROTATE_90:
                        degrees = 90;
                        break;
                    case ExifInterface.ORIENTATION_ROTATE_180:
                        degrees = 180;
                        break;
                    case ExifInterface.ORIENTATION_ROTATE_270:
                        degrees = 270;
                        break;
                    default:
                        break;
                }
                wide = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 1)
                        >= exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0);
            }
        } catch (IOException | RuntimeException ignored) {
            // Then it stays as it is.
        }
        // Some files bring a finished picture along, which may be upright already.
        boolean asStored = bmp.getWidth() >= bmp.getHeight() == wide;
        if (degrees == 0 || (degrees == 180 ? !over : !asStored)) {
            return bmp;
        }
        Matrix turn = new Matrix();
        turn.postRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), turn, false);
        bmp.recycle();
        if (!turned.isMutable() || turned.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap copy = turned.copy(Bitmap.Config.ARGB_8888, true);
            turned.recycle();
            if (copy == null) {
                throw new IOException("not enough memory");
            }
            return copy;
        }
        return turned;
    }

    /** Whether a photo is a DNG file, as the camera's expert mode saves them. */
    public static boolean isRaw(ContentResolver resolver, Uri uri, String name) {
        String type = null;
        try {
            type = resolver.getType(uri);
        } catch (RuntimeException ignored) {
            // The name has to do.
        }
        return DNG.equals(type) || isRawName(name);
    }

    private static boolean isRawName(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).endsWith(".dng");
    }

    /** One photo of the phone's library. */
    public static final class Item implements Finder.Photo {
        public final Uri uri;
        public final long id;
        public final String name;
        /** When it was changed last, in seconds. */
        public final long changed;
        private final long taken;
        private final String folder;

        Item(Uri uri, long id, String name, long changed, long taken, String folder) {
            this.uri = uri;
            this.id = id;
            this.name = name;
            this.changed = changed;
            this.taken = taken;
            this.folder = folder;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public long taken() {
            return taken;
        }

        @Override
        public String folder() {
            return folder;
        }
    }

    /**
     * The photos on this phone, newest first.
     *
     * @param edited this app's copies, rather than everything but those and screenshots
     */
    public static List<Item> library(ContentResolver resolver, boolean edited) {
        List<Item> list = new ArrayList<>();
        Uri images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String path = MediaStore.MediaColumns.RELATIVE_PATH;
        String[] columns = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME};
        String where = edited ? path + " LIKE ?"
                : path + " NOT LIKE ? AND " + path + " NOT LIKE '%Screenshots%'";
        try (Cursor c = resolver.query(images, columns, where, new String[] {OUTPUT_PATH + "%"},
                MediaStore.MediaColumns.DATE_ADDED + " DESC, " + MediaStore.MediaColumns._ID
                        + " DESC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long taken = c.isNull(3) || c.getLong(3) <= 0 ? c.getLong(4) * 1000 : c.getLong(3);
                list.add(new Item(ContentUris.withAppendedId(images, id), id,
                        name == null ? "photo" : name, c.getLong(2), taken, c.getString(5)));
            }
        } catch (RuntimeException ignored) {
            // Without access there is nothing to list.
        }
        return list;
    }

    /** Where and when a photo was taken, as it says itself. */
    public static final class Origin {
        /** NaN if it does not say. */
        public float lat = Float.NaN;
        public float lon = Float.NaN;
        /** The day there, counted from 1970, or {@link Integer#MIN_VALUE}. */
        public int day = Integer.MIN_VALUE;
    }

    public static Origin origin(ContentResolver resolver, Uri uri) {
        Origin o = new Origin();
        // Without this Android blanks the location. It needs ACCESS_MEDIA_LOCATION.
        try (InputStream in = resolver.openInputStream(MediaStore.setRequireOriginal(uri))) {
            if (in == null) {
                return o;
            }
            ExifInterface exif = new ExifInterface(in);
            float[] where = new float[2];
            if (exif.getLatLong(where)) {
                o.lat = where[0];
                o.lon = where[1];
            }
            String when = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (when != null && when.matches("[12]\\d{3}:\\d\\d:\\d\\d.*")) {
                o.day = (int) LocalDate.of(Integer.parseInt(when.substring(0, 4)),
                        Integer.parseInt(when.substring(5, 7)),
                        Integer.parseInt(when.substring(8, 10))).toEpochDay();
            }
        } catch (IOException | RuntimeException ignored) {
            // Then it does not say.
        }
        return o;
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
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, OUTPUT_PATH);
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
            if (exifSource != null) {
                copyExif(resolver, exifSource, target);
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
        ExifInterface source;
        try (InputStream in = openOriginal(resolver, from)) {
            if (in == null) {
                return;
            }
            source = new ExifInterface(in);
        } catch (IOException | RuntimeException e) {
            return; // Metadata is optional.
        }
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(to, "rw")) {
            if (pfd == null) {
                return;
            }
            ExifInterface target = new ExifInterface(pfd.getFileDescriptor());
            for (String tag : EXIF_TAGS) {
                String value = source.getAttribute(tag);
                if (value != null) {
                    target.setAttribute(tag, value);
                }
            }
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
