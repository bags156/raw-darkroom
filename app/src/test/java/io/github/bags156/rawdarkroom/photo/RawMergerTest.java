package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** The RAW merge, on synthetic sensor data where the right answer is known. */
public class RawMergerTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    private interface Scene {
        /** Linear light in the sensor's own colours, 1 = just clipping. */
        void at(double x, double y, float[] rgb);
    }

    private static final Scene TEXTURED = (x, y, c) -> {
        double v = 0.16 + 0.07 * Math.sin(x * 0.05) * Math.cos(y * 0.04)
                + 0.05 * Math.sin(x * 0.31 + y * 0.11) + 0.04 * Math.sin(y * 0.27 - x * 0.08);
        double tint = 0.12 * Math.sin(x * 0.012 + 1);
        c[0] = (float) (v * (0.5 + tint));
        c[1] = (float) v;
        c[2] = (float) (v * (0.6 - tint));
    };

    private static RawInfo info(int pattern) {
        RawInfo i = new RawInfo();
        i.width = W;
        i.height = H;
        i.cfa = RawInfo.pattern(pattern);
        i.black = new float[] {64, 64, 64, 64};
        i.white = 1023;
        i.gains = new float[] {2f, 1f, 1.667f};
        return i;
    }

    private static RawFrame shoot(RawInfo info, Scene scene, double dx, double dy, float exposure,
            double shot, double read, double claimed, long seed) {
        final char[] d = new char[W * H];
        Random random = new Random(seed);
        float[] c = new float[3];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                scene.at(x - dx, y - dy, c);
                int cell = (y & 1) * 2 + (x & 1);
                double v = c[info.cfa[cell]] * exposure;
                if (info.shading != null) {
                    v /= info.shading[cell + 4 * ((y * 2 / H) * 2 + x * 2 / W)];
                }
                v += random.nextGaussian() * Math.sqrt(shot * Math.max(0, v) + read);
                d[y * W + x] = (char) Math.max(0, Math.min(1023, Math.round(64 + v * 959)));
            }
        }
        return new RawFrame((y, n, out) -> System.arraycopy(d, y * W, out, 0, n * W), exposure,
                (float) (shot * claimed), (float) (read * claimed));
    }

    private static RawFrame[] burst(RawInfo info, Scene scene, int n, double noise, double claimed) {
        RawFrame[] f = new RawFrame[n];
        Random shake = new Random(3);
        for (int k = 0; k < n; k++) {
            double dx = k == 0 ? 0 : shake.nextGaussian() * 3;
            double dy = k == 0 ? 0 : shake.nextGaussian() * 3;
            f[k] = shoot(info, scene, dx, dy, 1f, 4e-4 * noise, 2e-6 * noise, claimed, 100 + k);
        }
        return f;
    }

    /** Average error against the scene, in display steps, after matching overall brightness. */
    private static double error(RawInfo info, RawMerger.Outcome o, Scene scene, int x0, int y0,
            int x1, int y1) {
        float[] c = new float[3];
        double sum = 0;
        int n = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                scene.at(x, y, c);
                double[] want = {c[0] * info.gains[0], c[1], c[2] * info.gains[2]};
                float[] got = pixel(o.merged, x, y);
                for (int k = 0; k < 3; k++) {
                    double e = 255 * Curves.encodeExact(want[k] * o.gain) - got[k];
                    sum += e * e;
                }
                n += 3;
            }
        }
        return Math.sqrt(sum / n);
    }

    private static float[] pixel(Merged m, int x, int y) {
        float l = m.y[y * m.width + x] / 64f;
        float cb = m.cb[y / 2 * (m.width / 2) + x / 2] / 64f;
        float cr = m.cr[y / 2 * (m.width / 2) + x / 2] / 64f;
        return new float[] {l + 1.402f * cr, l - 0.344136f * cb - 0.714136f * cr, l + 1.772f * cb};
    }

    @Test
    public void moreFramesComeCloserToTheScene() throws Exception {
        RawInfo info = info(0);
        RawFrame[] f = burst(info, TEXTURED, 9, 4, 1);
        double one = error(info, RawMerger.merge(info, new RawFrame[] {f[0]}, 0,
                RawView.whole(info), ROWS), TEXTURED, 16, 16, W - 16, H - 16);
        RawMerger.Outcome o = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS);
        double nine = error(info, o, TEXTURED, 16, 16, W - 16, H - 16);
        assertTrue("agreement " + o.agreement, o.agreement > 0.95f);
        assertTrue(one + " -> " + nine, nine < one * 0.72 && nine < 2.6);
    }

    @Test
    public void everyColourLayoutGivesTheSamePicture() throws Exception {
        for (int pattern = 0; pattern < 4; pattern++) {
            RawInfo info = info(pattern);
            double e = error(info, RawMerger.merge(info, burst(info, TEXTURED, 5, 1, 1), 0,
                    RawView.whole(info), ROWS), TEXTURED, 16, 16, W - 16, H - 16);
            assertTrue("pattern " + pattern + ": " + e, e < 2.4);
        }
    }

    @Test
    public void wrongNoiseDataIsCorrected() throws Exception {
        for (double claimed : new double[] {0.02, 30}) {
            RawInfo info = info(0);
            RawMerger.Outcome o = RawMerger.merge(info, burst(info, TEXTURED, 7, 4, claimed), 0,
                    RawView.whole(info), ROWS);
            assertTrue("agreement " + o.agreement, o.agreement > 0.9f);
            assertEquals(1, o.noiseCorrection * claimed, 0.45);
        }
    }

    @Test
    public void somethingThatMovesLeavesNoGhost() throws Exception {
        RawInfo info = info(0);
        RawFrame[] f = new RawFrame[8];
        for (int k = 0; k < f.length; k++) {
            final int at = 200 + 22 * k;
            f[k] = shoot(info, (x, y, c) -> {
                TEXTURED.at(x, y, c);
                if (x >= at && x < at + 60 && y >= 200 && y < 260) {
                    c[0] = 0.40f;
                    c[1] = 0.05f;
                    c[2] = 0.04f;
                }
            }, 0.4 * k, -0.3 * k, 1f, 4e-4, 2e-6, 1, 50 + k);
        }
        RawMerger.Outcome o = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS);
        // Where it passed later, the scene must look untouched.
        double e = error(info, o, TEXTURED, 280, 205, 420, 255);
        assertTrue("ghost " + e, e < 4);
        // And it must still be there, in its first place.
        float[] red = pixel(o.merged, 230, 230);
        assertTrue(red[0] > red[1] * 1.8f);
    }

    @Test
    public void shortFramesBringBackHighlights() throws Exception {
        Scene window = (x, y, c) -> {
            TEXTURED.at(x, y, c);
            if (x > 300) {
                float v = (float) (2.6 + 0.8 * Math.sin(x * 0.1));
                c[0] = 0.45f * v;
                c[1] = v;
                c[2] = 0.7f * v;
            }
        };
        RawInfo info = info(0);
        RawFrame[] f = burst(info, window, 7, 1, 1);
        for (int k = 5; k < 7; k++) {
            f[k] = shoot(info, window, 1.3, -0.7, 0.125f, 4e-4, 2e-6, 1, 900 + k);
        }
        RawMerger.Outcome o = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS);
        assertEquals(2, o.merged.darkFrames);
        double e = error(info, o, window, 330, 16, W - 16, H - 16);
        assertTrue("highlights " + e, e < 9);
    }

    /** Flat fields with hard edges give the motion search little to go by, and the sky is lost. */
    private static final Scene BLOCKS = (x, y, c) -> {
        float[] v;
        if (y < 140 || x < 120 && y < 300) {
            v = new float[] {0.75f, 1.45f, 0.85f};
        } else if (y < 220) {
            v = new float[] {0.08f, 0.08f, 0.03f};
        } else if (x < 260) {
            v = new float[] {0.2f, 0.5f, 0.11f};
        } else if (y > 400) {
            v = new float[] {0.02f, 0.07f, 0.02f};
        } else {
            v = x > 330 && x < 380 && y > 270 && y < 330 ? new float[3]
                    : new float[] {0.02f, 0.25f, 0.05f};
        }
        System.arraycopy(v, 0, c, 0, 3);
    };

    @Test
    public void flatShapesKeepCleanEdgesWhenTheCameraMoves() throws Exception {
        RawInfo info = info(0);
        float[] exposure = {1, 1, 1, 0.125f, 0.125f, 4, 4};
        double[][] move = {{0, 0}, {5, 12}, {13, -18}, {-8, 8}, {-16, 21}, {-22, -14}, {17, 24}};
        RawFrame[] f = new RawFrame[exposure.length];
        for (int k = 0; k < f.length; k++) {
            f[k] = shoot(info, BLOCKS, move[k][0], move[k][1], exposure[k], 2.5e-5, 1e-7, 10, 40 + k);
        }
        RawMerger.Outcome o = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS);
        float[] c = new float[3];
        int off = 0;
        for (int y = 24; y < H - 24; y++) {
            for (int x = 24; x < W - 24; x++) {
                // Between the darkest and the brightest thing nearby.
                float low = Float.MAX_VALUE;
                float high = 0f;
                for (int d = -6; d <= 6; d += 3) {
                    BLOCKS.at(x + d, y, c);
                    low = Math.min(low, c[1]);
                    high = Math.max(high, c[1]);
                    BLOCKS.at(x, y + d, c);
                    low = Math.min(low, c[1]);
                    high = Math.max(high, c[1]);
                }
                float got = pixel(o.merged, x, y)[1];
                if (got < 255 * Curves.encodeExact(low * o.gain) - 22
                        || got > 255 * Curves.encodeExact(high * o.gain) + 22) {
                    off++;
                }
            }
        }
        assertTrue(off + " wrong pixels", off < 45);
    }

    @Test
    public void aLongFrameHelpsTheShadows() throws Exception {
        Scene dark = (x, y, c) -> {
            TEXTURED.at(x, y, c);
            for (int k = 0; k < 3; k++) {
                c[k] *= 0.03f;
            }
        };
        RawInfo info = info(0);
        RawFrame[] f = burst(info, dark, 5, 2, 1);
        double plain = error(info, RawMerger.merge(info, f, 0, RawView.whole(info), ROWS), dark,
                16, 16, W - 16, H - 16);
        f[4] = shoot(info, dark, 1.2, 0.8, 4f, 8e-4, 4e-6, 1, 77);
        double helped = error(info, RawMerger.merge(info, f, 0, RawView.whole(info), ROWS), dark,
                16, 16, W - 16, H - 16);
        assertTrue(plain + " -> " + helped, helped < plain * 0.8);
    }

    @Test
    public void blownHighlightsWithoutShortFramesTurnWhiteNotPink() throws Exception {
        RawInfo info = info(0);
        RawFrame[] f = burst(info, (x, y, c) -> {
            c[0] = x > 200 ? 0.9f : 0.10f;
            c[1] = x > 200 ? 2.0f : 0.20f;
            c[2] = x > 200 ? 1.2f : 0.12f;
        }, 3, 1, 1);
        Merged m = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS).merged;
        float[] p = pixel(m, 400, 240);
        assertEquals(p[1], p[0], 2f);
        assertEquals(p[1], p[2], 2f);
    }

    /** A white lamp far beyond even the short frames, and a white wall just past the normal ones. */
    @Test
    public void lampsAndWindowsAreWhiteNotPink() throws Exception {
        RawInfo info = info(0);
        Scene lamp = (x, y, c) -> {
            double d = Math.hypot(x - 420, y - 240);
            float v = d < 60 ? 40f : (x < 200 && (x % 24) > 3 && (y % 40) > 3 ? 1.4f : 0.03f);
            c[0] = v / 2f;
            c[1] = v;
            c[2] = v / 1.667f;
        };
        RawFrame[] f = new RawFrame[8];
        Random shake = new Random(9);
        for (int k = 0; k < f.length; k++) {
            f[k] = shoot(info, lamp, k == 0 ? 0 : shake.nextGaussian() * 3,
                    k == 0 ? 0 : shake.nextGaussian() * 3, k < 6 ? 1f : 0.125f, 1.5e-3, 6e-5, 1, 70 + k);
        }
        RawMerger.Outcome o = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS);
        int pink = 0;
        for (int y = 24; y < H - 24; y++) {
            for (int x = 24; x < W - 24; x++) {
                float[] p = pixel(o.merged, x, y);
                boolean bright = Math.max(p[0], p[2]) > 200;
                pink += bright && Math.min(p[0], p[2]) - p[1] > 25 ? 1 : 0;
            }
        }
        assertTrue(pink + " pink pixels", pink < 150);
    }

    @Test
    public void lensShadingIsUndone() throws Exception {
        RawInfo info = info(0);
        info.shadingCols = 2;
        info.shadingRows = 2;
        info.shading = new float[16];
        java.util.Arrays.fill(info.shading, 2f);
        RawFrame[] f = burst(info, TEXTURED, 3, 0.5, 1);
        info.shading = info.shading.clone();
        double e = error(info, RawMerger.merge(info, f, 0, RawView.whole(info), ROWS),
                (x, y, c) -> {
                    TEXTURED.at(x, y, c);
                }, 16, 16, W - 16, H - 16);
        assertTrue("shading " + e, e < 3);
    }

    @Test
    public void zoomShowsTheMiddleLarger() throws Exception {
        RawInfo info = info(0);
        RawView v = RawView.crop(info, 0.25, 0.25, 0.75, 0.75, 0);
        assertEquals(W, v.width);
        assertEquals(H, v.height);
        Merged m = RawMerger.merge(info, burst(info, TEXTURED, 5, 1, 1), 0, v, ROWS).merged;
        float[] at = new float[2];
        v.map(320, 240, at);
        assertEquals(320, at[0], 0.6f);
        float[] c = new float[3];
        TEXTURED.at(at[0], at[1], c);
        float[] got = pixel(m, 320, 240);
        assertEquals(c[0] * 2 / c[1], Curves.linear(got[0]) / Curves.linear(got[1]), 0.12);
    }

    @Test
    public void straighteningKeepsTheCentreInPlace() {
        RawInfo info = info(0);
        RawView v = RawView.whole(info).straightened(new float[] {-0.2f, 0.05f, 0, 0, 0}, 500, 500,
                320, 240);
        float[] at = new float[2];
        v.map(320, 240, at);
        assertEquals(320, at[0], 0.01f);
        assertEquals(240, at[1], 0.01f);
        v.map(620, 240, at);
        assertTrue(at[0] < 620 && at[0] > 560);
    }

    @Test
    public void manyThreadsGiveTheSamePictureAsOne() throws Exception {
        RawInfo info = info(0);
        RawFrame[] f = burst(info, TEXTURED, 4, 1, 1);
        Merged one = RawMerger.merge(info, f, 0, RawView.whole(info), ROWS).merged;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            Merged many = RawMerger.merge(info, f, 0, RawView.whole(info), new Rows(pool, 4)).merged;
            assertTrue(java.util.Arrays.equals(one.y, many.y));
            assertTrue(java.util.Arrays.equals(one.cb, many.cb));
        } finally {
            pool.shutdown();
        }
    }
}
