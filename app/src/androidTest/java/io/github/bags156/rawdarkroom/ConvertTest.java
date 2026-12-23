package io.github.bags156.rawdarkroom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Gainmap;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import io.github.bags156.rawdarkroom.auto.AutoSettings;
import io.github.bags156.rawdarkroom.auto.Converter;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Test;
import org.junit.runner.RunWith;

/** On a real Android: what has to survive when a photo is improved and saved. */
@RunWith(AndroidJUnit4.class)
public class ConvertTest {

    private static final int W = 1200;
    private static final int H = 900;

    private final Context context =
            InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final ContentResolver resolver = context.getContentResolver();

    /** A sky above grass, with a red patch as strong as a Display P3 screen can show. */
    private static Bitmap photo(ColorSpace space) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888, false, space);
        b.setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int t = (int) (10 * Math.sin(x * 0.3) * Math.sin(y * 0.2));
                px[y * W + x] = y < 400 ? Color.rgb(90, 140, 205)
                        : (x > 900 && y > 650 ? Color.rgb(230, 30, 35)
                        : Color.rgb(60 + t, 75 + t, 45 + t));
            }
        }
        b.setPixels(px, 0, W, 0, 0, W, H);
        b.setColorSpace(space);
        return b;
    }

    private Uri save(Bitmap b) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, "test_" + System.nanoTime() + ".jpg");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        try (OutputStream out = resolver.openOutputStream(uri)) {
            assertTrue(b.compress(Bitmap.CompressFormat.JPEG, 97, out));
        }
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "rw")) {
            ExifInterface exif = new ExifInterface(pfd.getFileDescriptor());
            exif.setAttribute(ExifInterface.TAG_MODEL, "Test camera");
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:10:03 12:34:56");
            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "0.002");
            exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, "50");
            exif.saveAttributes();
        }
        return uri;
    }

    /** The numbers as they are, in the photo's own colour space. */
    private static int[] numbers(Bitmap b, int x, int y) {
        b.setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        int c = b.getPixel(x, y);
        return new int[] {Color.red(c), Color.green(c), Color.blue(c)};
    }

    @Test
    public void wideColoursHdrAndDetailsSurvive() throws Exception {
        ColorSpace p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3);
        Bitmap before = photo(p3);
        Bitmap light = Bitmap.createBitmap(W / 4, H / 4, Bitmap.Config.ALPHA_8);
        light.eraseColor(0x80000000);
        Gainmap gainmap = new Gainmap(light);
        gainmap.setRatioMax(4f, 4f, 4f);
        gainmap.setDisplayRatioForFullHdr(4f);
        before.setGainmap(gainmap);
        Uri source = save(before);
        assertTrue("the test photo is HDR", Media.decode(resolver, source, 0).hasGainmap());

        Uri copy = Converter.convert(resolver, source, "IMG_1.jpg", 0, 1f);
        Bitmap after = Media.decode(resolver, copy, 0);
        assertEquals(W, after.getWidth());
        assertEquals(H, after.getHeight());
        assertTrue("Display P3 is kept", Media.isDisplayP3(after));
        assertTrue("HDR is kept", after.hasGainmap());
        int[] sky = numbers(after, 500, 200);
        assertTrue("the sky stays blue: " + sky[0] + " " + sky[2], sky[2] - sky[0] > 108);
        int[] red = numbers(after, 1050, 780);
        assertTrue("strong red is not cut off: " + red[0] + " " + red[1], red[0] - red[1] > 185);
        int[] ground = numbers(after, 400, 600);
        assertTrue("the ground gets lighter: " + ground[1], ground[1] > 82);

        try (InputStream in = resolver.openInputStream(copy)) {
            ExifInterface exif = new ExifInterface(in);
            assertEquals("Test camera", exif.getAttribute(ExifInterface.TAG_MODEL));
            assertEquals("2026:10:03 12:34:56",
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            assertEquals("Raw Darkroom", exif.getAttribute(ExifInterface.TAG_SOFTWARE));
        }
    }

    @Test
    public void noStrengthChangesNothingAndHalfLandsBetween() throws Exception {
        Uri source = save(photo(ColorSpace.get(ColorSpace.Named.SRGB)));
        int[][] ground = new int[3][];
        float[] strengths = {0f, 0.5f, 1f};
        for (int i = 0; i < 3; i++) {
            Uri copy = Converter.convert(resolver, source, "IMG_2.jpg", 0, strengths[i]);
            assertNotNull(copy);
            Bitmap b = Media.decode(resolver, copy, 0);
            long sum = 0;
            for (int x = 300; x < 500; x++) {
                sum += numbers(b, x, 600)[1];
            }
            ground[i] = new int[] {(int) (sum / 200)};
        }
        assertEquals(75, ground[0][0], 2);
        assertTrue(ground[2][0] > ground[0][0] + 6);
        assertEquals((ground[0][0] + ground[2][0]) / 2f, ground[1][0], 2);
    }

    @Test
    public void severalSharedPhotosAreAllImproved() throws Exception {
        Bitmap b = photo(ColorSpace.get(ColorSpace.Named.SRGB));
        ArrayList<Uri> photos = new ArrayList<>(Arrays.asList(save(b), save(b), save(b)));
        int before = AutoSettings.convertedCount(context);
        context.startActivity(new Intent(Intent.ACTION_SEND_MULTIPLE)
                .setClass(context, EditActivity.class).setType("image/jpeg")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, photos)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION));
        for (int i = 0; i < 60 && AutoSettings.convertedCount(context) < before + 3; i++) {
            Thread.sleep(500);
        }
        assertEquals(before + 3, AutoSettings.convertedCount(context));
        assertEquals(photos.get(2), AutoSettings.history(context).get(0).source);
    }
}
