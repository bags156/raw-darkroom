package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.core.NaturalColour;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.Test;

/** The burst merge and the finishing, on synthetic scenes where the right answer is known. */
public class PhotoEngineTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    /** A scene in linear light: shading, stripes, blobs and colour; 1 = white. */
    private interface Scene {
        void at(double x, double y, double[] rgb);
    }

    private static final Scene TEXTURED = (x, y, rgb) -> {
        double v = 0.12 + 0.10 * Math.sin(x * 0.021) * Math.cos(y * 0.017)
                + 0.06 * Math.sin(x * 0.31 + y * 0.07) + 0.05 * Math.sin(y * 0.23 - x * 0.05)
                + (((int) Math.floor(x / 37) + (int) Math.floor(y / 41)) % 2 == 0 ? 0.07 : 0);
        v = Math.max(0.01, v);
        rgb[0] = v * 1.15;
        rgb[1] = v;
        rgb[2] = v * 0.8;
    };

    private static Frame shoot(Scene scene, double dx, double dy, double exposure, double noise,
            long seed) {
        Frame f = new Frame(W, H);
        Random random = new Random(seed);
        double[] rgb = new double[3];
        double[] cb = new double[W * H / 4];
        double[] cr = new double[W * H / 4];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                // alt(x + dx, y + dy) shows what the reference shows at (x, y).
                scene.at(x - dx, y - dy, rgb);
                double[] e = new double[3];
                for (int k = 0; k < 3; k++) {
                    e[k] = 255 * Curves.encodeExact(Math.min(1.0, rgb[k] * exposure))
                            + noise * random.nextGaussian();
                    e[k] = Math.max(0, Math.min(255, e[k]));
                }
                double luma = 0.299 * e[0] + 0.587 * e[1] + 0.114 * e[2];
                f.y[y * W + x] = (byte) Math.round(luma);
                int c = (y / 2) * (W / 2) + x / 2;
                cb[c] += (-0.168736 * e[0] - 0.331264 * e[1] + 0.5 * e[2]) / 4;
                cr[c] += (0.5 * e[0] - 0.418688 * e[1] - 0.081312 * e[2]) / 4;
            }
        }
        for (int i = 0; i < cb.length; i++) {
            f.cb[i] = (byte) Math.round(Math.max(0, Math.min(255, cb[i] + 128)));
            f.cr[i] = (byte) Math.round(Math.max(0, Math.min(255, cr[i] + 128)));
        }
        return f;
    }

    private static double rms(Merged m, Frame clean, int border) {
        double s = 0;
        int n = 0;
        for (int y = border; y < H - border; y++) {
            for (int x = border; x < W - border; x++) {
                double d = m.y[y * W + x] / (double) Merged.SCALE - (clean.y[y * W + x] & 0xFF);
                s += d * d;
                n++;
            }
        }
        return Math.sqrt(s / n);
    }

    private static int[] render(Merged m, Style style) throws InterruptedException {
        final int w = m.width;
        final int[] px = new int[w * m.height];
        Finisher.finish(m, style, ROWS, (argb, y, count) ->
                System.arraycopy(argb, 0, px, y * w, count * w));
        return px;
    }

    private static Style natural() {
        Style s = new Style();
        s.look = NaturalColour.buildForCamera(1f);
        return s;
    }

    @Test
    public void mergingAShakyBurstRemovesMostOfTheNoise() throws Exception {
        Frame clean = shoot(TEXTURED, 0, 0, 1, 0, 0);
        BurstMerger merger = new BurstMerger(shoot(TEXTURED, 0, 0, 1, 9, 1), ROWS);
        Merged single = new BurstMerger(shoot(TEXTURED, 0, 0, 1, 9, 1), ROWS).finish();
        int[][] shake = {{3, -2}, {-5, 4}, {11, 7}, {-14, -9}, {22, 3}, {6, -18}, {-1, 1}};
        for (int i = 0; i < shake.length; i++) {
            merger.add(shoot(TEXTURED, shake[i][0], shake[i][1], 1, 9, 10 + i));
        }
        Merged merged = merger.finish();
        assertEquals(8, merged.frames);
        double before = rms(single, clean, 32);
        double after = rms(merged, clean, 32);
        // Eight frames can at best cut noise to 35%.
        assertTrue("noise " + before + " -> " + after, after < before * 0.48);
    }

    @Test
    public void somethingThatMovesLeavesNoGhost() throws Exception {
        // A bright box is at x=200 in the reference and somewhere else in every other frame.
        Frame reference = shoot(box(200), 0, 0, 1, 2, 1);
        BurstMerger merger = new BurstMerger(reference, ROWS);
        for (int i = 0; i < 6; i++) {
            merger.add(shoot(box(290 + 25 * i), 2, 1, 1, 2, 20 + i));
        }
        Merged merged = merger.finish();
        Frame clean = shoot(box(200), 0, 0, 1, 0, 0);
        double worst = 0;
        String where = "";
        for (int y = 40; y < H - 40; y += 4) {
            for (int x = 40; x < W - 40; x += 4) {
                // Average 4x4 blocks: a ghost is broad, noise is not.
                double d = 0;
                for (int j = 0; j < 4; j++) {
                    for (int i = 0; i < 4; i++) {
                        d += merged.y[(y + j) * W + x + i] / (double) Merged.SCALE
                                - (clean.y[(y + j) * W + x + i] & 0xFF);
                    }
                }
                if (Math.abs(d / 16) > worst) {
                    worst = Math.abs(d / 16);
                    where = x + "," + y;
                }
            }
        }
        assertTrue("largest leftover " + worst + " at " + where, worst < 9);
    }

    private static Scene box(final int left) {
        return (x, y, rgb) -> {
            TEXTURED.at(x, y, rgb);
            if (x >= left && x < left + 70 && y >= 180 && y < 260) {
                rgb[0] = 0.75;
                rgb[1] = 0.7;
                rgb[2] = 0.6;
            }
        };
    }

    /** The lower half ordinary, the upper half up to four times brighter than white. */
    private static final Scene BRIGHT_SKY = (x, y, rgb) -> {
        TEXTURED.at(x, y, rgb);
        if (y < 200) {
            double v = 1.2 + 2.6 * x / W + 0.15 * Math.sin(x * 0.11) * Math.sin(y * 0.09);
            rgb[0] = v * 0.8;
            rgb[1] = v * 0.95;
            rgb[2] = v;
        }
    };

    @Test
    public void darkFramesBringBackClippedHighlights() throws Exception {
        BurstMerger merger = new BurstMerger(shoot(BRIGHT_SKY, 0, 0, 1, 1.5, 1), ROWS);
        merger.add(shoot(BRIGHT_SKY, 3, -2, 1, 1.5, 2));
        assertTrue(merger.addDark(shoot(BRIGHT_SKY, -4, 5, 1 / 6.0, 1.5, 3)));
        assertTrue(merger.addDark(shoot(BRIGHT_SKY, 2, 1, 1 / 6.0, 1.5, 4)));
        Merged m = merger.finish();
        assertEquals("measured darkness", 6.0, m.headroom, 0.7);
        double[] rgb = new double[3];
        for (int x = 60; x < W - 60; x += 40) {
            BRIGHT_SKY.at(x, 100, rgb);
            double got = 0;
            for (int j = -4; j <= 4; j++) {
                for (int i = -4; i <= 4; i++) {
                    got += Curves.linear(m.y[(100 + j) * W + x + i] / (float) Merged.SCALE) / 81;
                }
            }
            double want = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2];
            assertEquals("brightness at " + x, 1.0, got / want, 0.2);
        }
    }

    @Test
    public void aFrameThatIsNotReallyDarkerIsRefused() throws Exception {
        BurstMerger merger = new BurstMerger(shoot(BRIGHT_SKY, 0, 0, 1, 1.5, 1), ROWS);
        assertTrue(!merger.addDark(shoot(BRIGHT_SKY, 1, 1, 1, 1.5, 2)));
        // And a scene with nothing blown out has no use for one.
        BurstMerger calm = new BurstMerger(shoot(TEXTURED, 0, 0, 1, 1.5, 1), ROWS);
        assertTrue(!calm.addDark(shoot(TEXTURED, 1, 1, 1 / 6.0, 1.5, 2)));
        assertEquals(1f, calm.finish().headroom, 0f);
    }

    @Test
    public void recoveredHighlightsShowDetailInTheFinishedPhoto() throws Exception {
        BurstMerger merger = new BurstMerger(shoot(BRIGHT_SKY, 0, 0, 1, 1, 1), ROWS);
        merger.addDark(shoot(BRIGHT_SKY, 0, 0, 1 / 6.0, 1, 3));
        merger.addDark(shoot(BRIGHT_SKY, 1, 0, 1 / 6.0, 1, 4));
        final int[] px = new int[W * H];
        Finisher.Result r = Finisher.finish(merger.finish(), natural(), ROWS,
                (argb, y, count) -> System.arraycopy(argb, 0, px, y * W, count * W));
        int left = (px[100 * W + 60] >> 8) & 0xFF;
        int right = (px[100 * W + W - 60] >> 8) & 0xFF;
        assertTrue("sky should get brighter: " + left + " -> " + right, right > left + 8);
        assertTrue("sky must not be blown out on the left", left < 246);
        assertTrue("an HDR gain map is expected", r.gainMap != null);
        assertEquals(W / 4 * (H / 4), r.gainMap.length);
        int sky = r.gainMap[25 * (W / 4) + W / 4 - 15] & 0xFF;
        int ground = r.gainMap[100 * (W / 4) + 60] & 0xFF;
        assertTrue("sky should glow: " + sky, sky > 60);
        assertEquals("ordinary tones must not", 0, ground);
    }

    @Test
    public void greysStayGreyAndInOrder() throws Exception {
        // Steps of grey, wide enough to be areas rather than edges.
        final Scene steps = (x, y, rgb) -> {
            double v = Curves.decodeExact(Math.floor(x / 40) * 16 / 255.0);
            rgb[0] = v;
            rgb[1] = v;
            rgb[2] = v;
        };
        int[] px = render(new BurstMerger(shoot(steps, 0, 0, 1, 0, 0), ROWS).finish(), new Style());
        double previous = -1;
        for (int s = 0; s < 16; s++) {
            double[] c = mean(px, s * 40 + 14, 230, 12);
            assertTrue("grey " + s + " is tinted", Math.abs(c[0] - c[1]) < 2 && Math.abs(c[2] - c[1]) < 2);
            assertTrue("grey " + s + " out of order: " + previous + ", " + c[1], c[1] > previous - 0.5);
            previous = c[1];
        }
        assertTrue("black must be black", mean(px, 14, 230, 12)[1] < 6);
        assertTrue("near-white must stay bright", previous > 232);
    }

    @Test
    public void realColourIsNeverTakenForNoise() throws Exception {
        // Fine, busy colour everywhere, and a single frame: nothing to measure noise against.
        final double[][] paints = {
            {0.55, 0.13, 0.05}, {0.45, 0.30, 0.20}, {0.10, 0.25, 0.08}, {0.08, 0.15, 0.42},
            {0.60, 0.42, 0.08}, {0.32, 0.09, 0.28},
        };
        final Scene quilt = (x, y, rgb) -> {
            int i = ((int) Math.floor(x / 14) * 7 + (int) Math.floor(y / 14) * 5) % 6;
            i = (i + 6) % 6;
            double shade = 0.85 + 0.15 * Math.sin(x * 0.9) * Math.sin(y * 0.8);
            for (int k = 0; k < 3; k++) {
                rgb[k] = paints[i][k] * shade;
            }
        };
        Frame f = shoot(quilt, 0, 0, 1, 0.8, 1);
        int[] px = render(new BurstMerger(f, ROWS).finish(), new Style());
        double[] rgb = new double[3];
        for (int ty = 6; ty < 26; ty += 3) {
            for (int tx = 6; tx < 38; tx += 3) {
                quilt.at(tx * 14 + 7, ty * 14 + 7, rgb);
                double[] in = {255 * Curves.encodeExact(rgb[0]), 255 * Curves.encodeExact(rgb[1]),
                        255 * Curves.encodeExact(rgb[2])};
                double[] out = mean(px, tx * 14 + 5, ty * 14 + 5, 4);
                double satIn = spread(in) / max(in);
                double satOut = spread(out) / max(out);
                assertTrue("colour drained at " + tx + "," + ty + ": " + satIn + " -> " + satOut,
                        satOut > satIn * 0.85);
                double turn = Math.abs(hue(out) - hue(in));
                turn = Math.min(turn, 360 - turn);
                assertTrue("hue turned by " + turn + " at " + tx + "," + ty, turn < 9);
            }
        }
    }

    /** Phones often smooth or crush shadows until they look perfectly clean. */
    @Test
    public void cleanShadowsDoNotHideNoiseElsewhere() throws Exception {
        BurstMerger merger = null;
        for (int k = 0; k < 6; k++) {
            Frame f = new Frame(W, H);
            Random random = new Random(500 + k);
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    double v = x < W / 3 ? 36 + random.nextGaussian() * 0.6
                            : 150 + random.nextGaussian() * 7;
                    f.y[y * W + x] = (byte) Math.round(Math.max(0, Math.min(255, v)));
                }
            }
            java.util.Arrays.fill(f.cb, (byte) 128);
            java.util.Arrays.fill(f.cr, (byte) 128);
            if (merger == null) {
                merger = new BurstMerger(f, ROWS);
            } else {
                merger.add(f);
            }
        }
        final int[] px = new int[W * H];
        Finisher.finish(merger.finish(), new Style(), ROWS,
                (argb, y, n) -> System.arraycopy(argb, 0, px, y * W, n * W));
        double sum = 0;
        double squares = 0;
        int n = 0;
        for (int y = 40; y < H - 40; y++) {
            for (int x = W / 2; x < W - 40; x++) {
                int g = (px[y * W + x] >> 8) & 0xFF;
                sum += g;
                squares += g * g;
                n++;
            }
        }
        double grain = Math.sqrt(squares / n - (sum / n) * (sum / n));
        assertTrue("grain left on the wall: " + grain, grain < 1.5);
    }

    @Test
    public void processingAddsContrastDetailAndColour() throws Exception {
        // What the app is for: a flat single frame must come out visibly richer.
        final Scene flat = (x, y, rgb) -> {
            double v = 0.16 + 0.05 * Math.sin(x * 0.012) + 0.012 * Math.sin(x * 0.8) * Math.sin(y * 0.7);
            rgb[0] = v * 1.2;
            rgb[1] = v;
            rgb[2] = v * 0.85;
        };
        Frame f = shoot(flat, 0, 0, 1, 0.3, 1);
        final int[] before = new int[W * H];
        Plain.render(f, null, ROWS, (argb, y, n) -> System.arraycopy(argb, 0, before, y * W, n * W));
        int[] after = render(new BurstMerger(f, ROWS).finish(), natural());
        assertTrue("fine detail " + texture(before) + " -> " + texture(after),
                texture(after) > texture(before) * 1.35);
        double[] a = mean(before, 300, 200, 40);
        double[] b = mean(after, 300, 200, 40);
        assertTrue("colour", spread(b) / max(b) > spread(a) / max(a) * 1.05);
    }

    @Test
    public void smallAndOddShapesWork() throws Exception {
        int[][] sizes = {{2, 2}, {18, 34}, {64, 48}, {200, 6}, {130, 258}};
        for (int[] s : sizes) {
            Frame a = new Frame(s[0], s[1]);
            Frame b = new Frame(s[0], s[1]);
            new Random(1).nextBytes(a.y);
            new Random(2).nextBytes(b.y);
            BurstMerger merger = new BurstMerger(a, ROWS);
            merger.add(b);
            merger.addDark(b);
            assertEquals(s[0] * s[1], render(merger.finish(), natural()).length);
        }
    }

    @Test
    public void manyThreadsGiveTheSamePictureAsOne() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final int[][] out = new int[2][W * H];
            for (int k = 0; k < 2; k++) {
                Rows rows = k == 0 ? ROWS : new Rows(pool, 4);
                BurstMerger merger = new BurstMerger(shoot(BRIGHT_SKY, 0, 0, 1, 4, 1), rows);
                merger.add(shoot(BRIGHT_SKY, 5, 2, 1, 4, 2));
                merger.addDark(shoot(BRIGHT_SKY, -3, 2, 1 / 5.0, 2, 3));
                final int[] px = out[k];
                Finisher.finish(merger.finish(), natural(), rows, (argb, y, n) ->
                        System.arraycopy(argb, 0, px, y * W, n * W));
            }
            for (int i = 0; i < W * H; i++) {
                assertEquals("pixel " + i, out[0][i], out[1][i]);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void theViewfinderTableKeepsBlackWhiteAndGrey() {
        Lut3D lut = PreviewLook.build(natural());
        int[] px = {0xFF000000, 0xFFFFFFFF, 0xFF808080};
        lut.apply(px, 0, 3);
        assertEquals(0xFF000000, px[0]);
        assertTrue((px[1] & 0xFF) > 250);
        int r = (px[2] >> 16) & 0xFF;
        int b = px[2] & 0xFF;
        assertTrue("grey " + Integer.toHexString(px[2]), Math.abs(r - b) < 9 && Math.abs(r - 128) < 14);
    }

    // ------------------------------------------------------------------------------ Helpers

    private static double[] mean(int[] px, int x0, int y0, int size) {
        double[] s = new double[3];
        for (int y = y0; y < y0 + size; y++) {
            for (int x = x0; x < x0 + size; x++) {
                int c = px[y * W + x];
                s[0] += (c >> 16) & 0xFF;
                s[1] += (c >> 8) & 0xFF;
                s[2] += c & 0xFF;
            }
        }
        for (int k = 0; k < 3; k++) {
            s[k] /= size * size;
        }
        return s;
    }

    private static double texture(int[] px) {
        double s = 0;
        for (int y = 40; y < H - 40; y++) {
            for (int x = 40; x < W - 40; x++) {
                int a = (px[y * W + x] >> 8) & 0xFF;
                int b = (px[y * W + x + 2] >> 8) & 0xFF;
                s += (a - b) * (a - b);
            }
        }
        return Math.sqrt(s / ((H - 80) * (W - 80)));
    }

    private static double max(double[] c) {
        return Math.max(c[0], Math.max(c[1], c[2]));
    }

    private static double spread(double[] c) {
        return max(c) - Math.min(c[0], Math.min(c[1], c[2]));
    }

    private static double hue(double[] c) {
        double max = max(c);
        double d = spread(c);
        double h;
        if (max == c[0]) {
            h = (c[1] - c[2]) / d;
        } else if (max == c[1]) {
            h = 2 + (c[2] - c[0]) / d;
        } else {
            h = 4 + (c[0] - c[1]) / d;
        }
        return (h * 60 + 360) % 360;
    }
}
