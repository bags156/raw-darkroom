package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.Test;

public class RgbaPixelsTest {

    private static final Lut3D INVERT = Lut3D.build(17, rgb -> {
        rgb[0] = 1.0 - rgb[0];
        rgb[1] = 1.0 - rgb[1];
        rgb[2] = 1.0 - rgb[2];
    });

    /**
     * Fills a buffer the way Bitmap.copyPixelsToBuffer does: by writing into it, which leaves
     * its position at the end. This is the case that broke saving in v0.3.0.
     */
    private static ByteBuffer filled(byte[] content) {
        ByteBuffer b = ByteBuffer.allocateDirect(content.length);
        b.put(content);
        assertEquals(0, b.remaining());
        return b;
    }

    private static byte[] randomPixels(int rowBytes, int height, long seed) {
        byte[] px = new byte[rowBytes * height];
        new Random(seed).nextBytes(px);
        return px;
    }

    @Test
    public void processesTheWholeBufferEvenWhenItsPositionIsAtTheEnd() throws Exception {
        int width = 640;
        int height = 480;
        int rowBytes = width * 4;
        byte[] original = randomPixels(rowBytes, height, 1);
        ByteBuffer pixels = filled(original);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            RgbaPixels.apply(pixels, rowBytes, width, height, INVERT, pool, 3);
        } finally {
            pool.shutdownNow();
        }
        for (int i = 0; i < original.length; i++) {
            int expected = (i % 4 == 3) ? original[i] & 0xFF : 255 - (original[i] & 0xFF);
            assertEquals("byte " + i, expected, pixels.get(i) & 0xFF);
        }
    }

    @Test
    public void leavesRowPaddingAndAlphaAlone() throws Exception {
        int width = 50;
        int height = 7;
        int rowBytes = width * 4 + 24; // padded rows
        byte[] original = randomPixels(rowBytes, height, 2);
        ByteBuffer pixels = filled(original);
        RgbaPixels.apply(pixels, rowBytes, width, height, INVERT, null, 1);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < rowBytes; x++) {
                int i = y * rowBytes + x;
                int o = original[i] & 0xFF;
                int now = pixels.get(i) & 0xFF;
                boolean inImage = x < width * 4;
                boolean alpha = x % 4 == 3;
                assertEquals("byte " + i, inImage && !alpha ? 255 - o : o, now);
            }
        }
    }

    @Test
    public void redIsTheFirstByteOfEachPixel() throws Exception {
        // A table that zeroes red only: in RGBA memory, byte 0 of each pixel must become 0.
        Lut3D noRed = Lut3D.build(9, rgb -> rgb[0] = 0.0);
        ByteBuffer pixels = filled(new byte[] {(byte) 200, 100, 50, (byte) 255});
        RgbaPixels.apply(pixels, 4, 1, 1, noRed, null, 1);
        assertEquals(0, pixels.get(0) & 0xFF);
        assertTrue(Math.abs((pixels.get(1) & 0xFF) - 100) <= 1);
        assertTrue(Math.abs((pixels.get(2) & 0xFF) - 50) <= 1);
        assertEquals(255, pixels.get(3) & 0xFF);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsABufferThatIsTooSmall() throws Exception {
        RgbaPixels.apply(ByteBuffer.allocateDirect(16), 16, 4, 2, INVERT, null, 1);
    }
}
