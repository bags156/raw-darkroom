package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** Yellow and purple dots must go; the colours of things must stay. */
public class ColourSpecksTest {

    private static final int W = 480;
    private static final int H = 360;
    private static final Rows ROWS = new Rows(null, 1);

    /** Wood grain on the left, a red label on it, a grey wall on the right. */
    private static Merged scene(boolean specks) {
        Random random = new Random(3);
        Merged m = new Merged(W, H, new char[W * H], new short[W * H / 4], new short[W * H / 4]);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double v = x < W / 2 ? 130 + 25 * Math.sin(x / 2.5 + Math.sin(y / 40.0)) : 150;
                m.y[y * W + x] = (char) (v * Merged.SCALE);
            }
        }
        for (int y = 0; y < H / 2; y++) {
            for (int x = 0; x < W / 2; x++) {
                boolean wood = x < W / 4;
                boolean label = Math.abs(x - 60) < 12 && Math.abs(y - 90) < 12;
                double b = label ? -20 : (wood ? -14 : 0);
                double r = label ? 60 : (wood ? 8 : 0);
                if (specks && wood && !label && random.nextInt(12) == 0) {
                    b += random.nextBoolean() ? -14 : 14;
                }
                m.cb[y * W / 2 + x] = (short) (b * Merged.SCALE);
                m.cr[y * W / 2 + x] = (short) (r * Merged.SCALE);
            }
        }
        return m;
    }

    private static double off(short[] a, short[] b, int x0, int x1) {
        double sum = 0;
        int n = 0;
        for (int y = 10; y < H / 2 - 10; y++) {
            for (int x = x0; x < x1; x++) {
                double d = (a[y * W / 2 + x] - b[y * W / 2 + x]) / (double) Merged.SCALE;
                sum += d * d;
                n++;
            }
        }
        return Math.sqrt(sum / n);
    }

    @Test
    public void specksGoAndColoursStay() throws Exception {
        Merged clean = scene(false);
        Merged dotted = scene(true);
        short[][] out = ColourSpecks.remove(dotted, 1f, ROWS);
        double before = off(dotted.cb, clean.cb, 5, W / 4 - 5);
        double after = off(out[0], clean.cb, 5, W / 4 - 5);
        assertTrue(before + " to " + after, after < 0.3 * before);
        // The label keeps its red, and the wall next to the wood stays grey.
        assertEquals(60, out[1][90 * W / 2 + 60] / (double) Merged.SCALE, 3);
        assertEquals(0, out[0][90 * W / 2 + W / 4 + 12] / (double) Merged.SCALE, 1.5);
    }
}
