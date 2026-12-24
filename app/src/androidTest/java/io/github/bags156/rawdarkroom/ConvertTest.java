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
import io.github.bags156.rawdarkroom.photo.Look;
import io.github.bags156.rawdarkroom.photo.Retoucher;
import io.github.bags156.rawdarkroom.photo.Tune;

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

        Uri copy = Converter.convert(context, source, "IMG_1.jpg", 0);
        Bitmap after = Media.decode(resolver, copy, 0);
        assertEquals(W, after.getWidth());
        assertEquals(H, after.getHeight());
        assertTrue("Display P3 is kept", Media.isDisplayP3(after));
        assertTrue("HDR is kept", after.hasGainmap());
        int[] sky = numbers(after, 500, 200);
        assertTrue("the sky stays blue: " + sky[0] + " " + sky[2], sky[2] - sky[0] > 60);
        int[] red = numbers(after, 1050, 780);
        assertTrue("strong red is not cut off: " + red[0] + " " + red[1], red[0] - red[1] > 150);

        try (InputStream in = resolver.openInputStream(copy)) {
            ExifInterface exif = new ExifInterface(in);
            assertEquals("Test camera", exif.getAttribute(ExifInterface.TAG_MODEL));
            assertEquals("2026:10:03 12:34:56",
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            assertEquals("Raw Darkroom", exif.getAttribute(ExifInterface.TAG_SOFTWARE));
        }
    }

    @Test
    public void strengthGoesFromTheOriginalToTheLook() throws Exception {
        Uri source = save(photo(ColorSpace.get(ColorSpace.Named.SRGB)));
        Retoucher.Plan plan = Converter.study(Media.decode(resolver, source, 600), false);
        Look look = plan.blackAndWhite();
        // How much bluer than red the sky is.
        double[] blue = new double[3];
        float[] strengths = {0f, 0.5f, 1f};
        for (int i = 0; i < blue.length; i++) {
            Uri copy = Converter.convert(resolver, source, "IMG_2.jpg", 0, plan, look, strengths[i],
                    Tune.NONE);
            assertNotNull(copy);
            Bitmap b = Media.decode(resolver, copy, 0);
            for (int x = 300; x < 500; x++) {
                int[] c = numbers(b, x, 200);
                blue[i] += (c[2] - c[0]) / 200.0;
            }
        }
        assertEquals(Arrays.toString(blue), 115, blue[0], 4);
        assertEquals(Arrays.toString(blue), 57, blue[1], 6);
        assertEquals(Arrays.toString(blue), 0, blue[2], 6);
    }

    @Test
    public void looksThatWereSavedAreRemembered() {
        int before = AutoSettings.liked(context).length > 7 ? AutoSettings.liked(context)[7] : 0;
        AutoSettings.like(context, 7);
        AutoSettings.like(context, 7);
        assertEquals(before + 2, AutoSettings.liked(context)[7]);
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
