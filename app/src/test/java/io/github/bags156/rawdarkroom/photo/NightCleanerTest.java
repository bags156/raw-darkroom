package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** The network that cleans night photos. */
public class NightCleanerTest {

    private static final Rows ROWS = new Rows(null, 1);

    /** A dim picture with shapes and texture; the noise is a little blurred, as after a merge. */
    private static Merged picture(int w, int h, int left, int top, double noise) {
        int cw = w / 2;
        int ch = h / 2;
        Merged m = new Merged(w, h, new char[w * h], new short[cw * ch], new short[cw * ch]);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int u = x + left;
                int v = y + top;
                double s = 70 + 25 * Math.sin(u * 0.013) + ((u / 90 + v / 70) % 2 == 0 ? 30 : 0)
                        + (v % 400 < 130 ? 12 * Math.sin(u * 0.7) : 0);
                s += noise * (at(u, v, 1) + 0.5 * at(u - 1, v, 1) + 0.5 * at(u, v - 1, 1)) * 0.82;
                m.y[y * w + x] = (char) Math.max(0, Math.round(64 * s));
            }
        }
        for (int y = 0; y < ch; y++) {
            for (int x = 0; x < cw; x++) {
                int u = x + left / 2;
                int v = y + top / 2;
                double tint = (u / 60 + v / 45) % 3 * 6 - 6;
                m.cb[y * cw + x] = (short) (64 * (tint + noise * at(u, v, 2)));
                m.cr[y * cw + x] = (short) (64 * (-tint + noise * at(u, v, 3)));
            }
        }
        return m;
    }

    private static final double[] BELL = new double[1 << 16];

    static {
        Random random = new Random(1);
        for (int i = 0; i < BELL.length; i++) {
            BELL[i] = random.nextGaussian();
        }
    }

    private static double at(int x, int y, int salt) {
        int k = x * 73856093 ^ y * 19349663 ^ salt * 83492791;
        k ^= k >>> 15;
        k *= 0x2c1b3c6d;
        k ^= k >>> 13;
        return BELL[k & 0xFFFF];
    }

    private static double error(Merged a, Merged b) {
        double s = 0;
        for (int i = 0; i < a.y.length; i++) {
            s += Math.pow((a.y[i] - b.y[i]) / 64.0, 2) / a.y.length;
        }
        for (int i = 0; i < a.cb.length; i++) {
            s += Math.pow((a.cb[i] - b.cb[i]) / 64.0, 2) / a.cb.length;
            s += Math.pow((a.cr[i] - b.cr[i]) / 64.0, 2) / a.cr.length;
        }
        return Math.sqrt(s);
    }

    @Test
    public void noiseGoesAndShapesStay() throws Exception {
        Merged clean = picture(640, 480, 0, 0, 0);
        Merged noisy = picture(640, 480, 0, 0, 9);
        double before = error(noisy, clean);
        NightCleaner.get().clean(noisy, 1f, ROWS);
        double after = error(noisy, clean);
        assertTrue(before + " -> " + after, after < 0.5 * before);
    }

    @Test
    public void aCleanPictureIsLeftAlone() throws Exception {
        Merged clean = picture(640, 480, 0, 0, 0);
        Merged same = picture(640, 480, 0, 0, 0);
        NightCleaner.get().clean(same, 1f, ROWS);
        double change = error(same, clean);
        assertTrue("changed by " + change, change < 2.0);
    }

    @Test
    public void tilesLeaveNoSeams() throws Exception {
        Merged whole = picture(1600, 800, 0, 0, 7);
        Merged part = picture(960, 512, 320, 160, 7);
        NightCleaner.get().clean(whole, 1f, ROWS);
        NightCleaner.get().clean(part, 1f, ROWS);
        for (int y = 64; y < 512 - 64; y += 3) {
            for (int x = 64; x < 960 - 64; x += 3) {
                assertEquals(whole.y[(y + 160) * 1600 + x + 320], part.y[y * 960 + x], 24);
            }
        }
    }

    @Test
    public void onlyNoisyPicturesNeedIt() {
        Merged m = picture(64, 64, 0, 0, 0);
        assertEquals(0f, NightCleaner.need(m), 0f);
        m.noisePixel = new float[256];
        java.util.Arrays.fill(m.noisePixel, 1f);
        assertEquals(0f, NightCleaner.need(m), 0f);
        java.util.Arrays.fill(m.noisePixel, 8f);
        assertEquals(1f, NightCleaner.need(m), 0f);
    }

    @Test
    public void halfPrecisionIsReadCorrectly() {
        assertEquals(1f, NightCleaner.half(0x3C00), 0f);
        assertEquals(-2.5f, NightCleaner.half(0xC100), 0f);
        assertEquals(0f, NightCleaner.half(0), 0f);
        assertEquals(5.9604645e-8f, NightCleaner.half(1), 1e-12f);
    }
}
