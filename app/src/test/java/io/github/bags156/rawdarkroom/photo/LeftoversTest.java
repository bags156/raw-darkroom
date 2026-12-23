package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;

/** Specks on a plain wall go; a carpet, a weave and faint lines stay. */
public class LeftoversTest {

    private static final int W = 800;
    private static final int H = 640;
    private static final float NOISE = 2.5f;

    private final Random random = new Random(5);
    private final double[] scene = new double[W * H];
    private final Merged before = new Merged(W, H, new char[W * H], new short[W * H / 4],
            new short[W * H / 4]);
    private final char[] after = new char[W * H];
    private final short[] cb = new short[W * H / 4];
    private final short[] cr = new short[W * H / 4];

    /** A wall, a slightly lighter ceiling above row 200, and texture on the right. */
    private void shoot(boolean patch) throws Exception {
        before.noisePixel = new float[256];
        Arrays.fill(before.noisePixel, 1.2f * NOISE);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int i = y * W + x;
                scene[i] = (y < 200 ? 98 : 90) + (x >= 560 ? 6 * random.nextGaussian() : 0);
                double noise = NOISE * random.nextGaussian();
                before.y[i] = (char) (Merged.SCALE * (scene[i] + noise));
                // The network cleaned nearly everything, but not one patch and not the rim.
                boolean missed = patch && (x > 200 && x < 290 && y > 380 && y < 440 || x < 8);
                after[i] = (char) (Merged.SCALE * (scene[i] + (missed ? 0.8 : 0.06) * noise));
            }
        }
        Leftovers.sweep(before, after, cb, cr, new Rows(null, 1));
    }

    private double error(int x0, int x1, int y0, int y1) {
        double sum = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                double d = after[y * W + x] / (double) Merged.SCALE - scene[y * W + x];
                sum += d * d;
            }
        }
        return Math.sqrt(sum / (x1 - x0) / (y1 - y0));
    }

    @Test
    public void aPatchOfSpecksGoes() throws Exception {
        shoot(true);
        assertTrue("patch " + error(210, 280, 390, 430), error(210, 280, 390, 430) < 0.35 * NOISE);
        assertTrue("rim " + error(0, 8, 260, 600), error(0, 8, 260, 600) < 0.45 * NOISE);
    }

    @Test
    public void textureStays() throws Exception {
        shoot(true);
        assertEquals(0, error(580, 790, 220, 620), 0.1 * NOISE);
    }

    @Test
    public void aFaintLineStaysSharp() throws Exception {
        shoot(false);
        assertEquals(0, error(20, 540, 196, 204), 0.2 * NOISE);
    }

    @Test
    public void nothingHappensWithoutKnowingTheNoise() throws Exception {
        before.noisePixel = null;
        assertEquals(0f, Leftovers.sweep(before, after, cb, cr, new Rows(null, 1)), 0f);
    }
}
