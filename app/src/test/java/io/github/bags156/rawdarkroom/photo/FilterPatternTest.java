package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** Which pixels are red and blue. A phone got this wrong once, and brown wood came out blue. */
public class FilterPatternTest {

    private static final int W = 1280;
    private static final int H = 960;
    private static final Rows ROWS = new Rows(null, 1);
    private static final int[][] ALL = {{0, 1, 1, 2}, {1, 0, 2, 1}, {1, 2, 0, 1}, {2, 1, 1, 0}};
    /** An office: beige walls, a brown floor, wood, a grey door, white paper, an orange chair. */
    private static final double[][] OFFICE = {{.55, .51, .43}, {.57, .53, .46}, {.09, .06, .045},
        {.33, .24, .12}, {.32, .27, .20}, {.66, .65, .67}, {.02, .02, .02}, {.36, .08, .02}};
    private static final double[][] GREY = {{.5, .5, .5}, {.2, .2, .2}, {.08, .08, .08},
        {.35, .35, .35}, {.6, .6, .6}, {.3, .3, .3}, {.05, .05, .05}, {.15, .15, .15}};

    private RawInfo info;
    private RawFrame frame;
    private SameScene.Stamp phone;

    private void shoot(double[][] paint, int[] truth, int[] stated) {
        Random random = new Random(6);
        int[] field = new int[20 * 26];
        for (int i = 0; i < field.length; i++) {
            field[i] = random.nextInt(10) < 5 ? random.nextInt(2) : 2 + random.nextInt(6);
        }
        info = new RawInfo();
        info.width = W;
        info.height = H;
        info.black = new float[] {64, 64, 64, 64};
        info.white = 1023;
        info.gains = new float[] {1.5f, 1f, 2.2f};
        info.matrix = new float[] {1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f};
        info.cfa = stated.clone();
        double[] back = RawColour.inverse(new double[] {1.6, -0.5, -0.1, -0.2, 1.5, -0.3, 0, -0.6, 1.6});
        char[] raw = new char[W * H];
        int[] shown = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double[] f = paint[field[y / 50 * 26 + x / 50]];
                double mean = (f[0] + f[1] + f[2]) / 3;
                int argb = 255;
                for (int c = 0; c < 3; c++) {
                    double v = mean + (f[c] - mean) * 1.2;
                    argb = argb << 8 | (int) (255 * Math.pow(Math.max(0, Math.min(1, v * 1.3)), 1 / 2.2));
                }
                shown[y * W + x] = argb;
                int c = truth[(y & 1) * 2 + (x & 1)];
                double s = 0;
                for (int k = 0; k < 3; k++) {
                    s += back[3 * c + k] * f[k];
                }
                s = s / info.gains[c] + random.nextGaussian() * 0.01;
                raw[y * W + x] = (char) (64 + 959 * Math.max(0, Math.min(1, s)));
            }
        }
        frame = new RawFrame((y, n, out) -> System.arraycopy(raw, y * W, out, 0, n * W), 1f,
                1e-4f, 1e-4f);
        try {
            phone = new SameScene.Stamp(Merged.fromArgb(shown, W, H, ROWS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private FilterPattern find() {
        return FilterPattern.find(info.cfa, new RawStamp(info, frame, 1), phone);
    }

    private Merged develop() throws InterruptedException {
        return RawMerger.merge(info, new RawFrame[] {frame}, 0, RawView.whole(info), ROWS).merged;
    }

    @Test
    public void theRightArrangementIsFoundWhateverThePhoneSays() {
        for (int[] truth : ALL) {
            for (int[] stated : ALL) {
                shoot(OFFICE, truth, stated);
                FilterPattern f = find();
                assertTrue("fit " + f.fit, f.sure);
                assertArrayEquals(truth, f.cfa);
            }
        }
    }

    @Test
    public void aGreyRoomDecidesNothing() {
        shoot(GREY, ALL[0], ALL[3]);
        assertFalse(find().sure);
    }

    @Test
    public void namesCanBeReadBack() {
        assertEquals("BGGR", FilterPattern.name(ALL[3]));
        for (int[] cfa : ALL) {
            assertArrayEquals(cfa, FilterPattern.parse(FilterPattern.name(cfa)));
        }
        assertTrue(FilterPattern.parse("") == null);
    }

    /** The photo that slipped through: white balance made the greys right, and only them. */
    @Test
    public void swappedRedAndBlueDoNotPassTheFinalCheck() throws Exception {
        shoot(OFFICE, ALL[3], ALL[0]);
        LightColour.match(info, new RawStamp(info, frame, 1), phone);
        Merged wrong = develop();
        assertTrue(SameScene.mismatch(wrong, phone) != null);
        assertFalse(SameScene.provesRedAndBlue(wrong, phone));

        shoot(OFFICE, ALL[3], ALL[3]);
        LightColour.match(info, new RawStamp(info, frame, 1), phone);
        Merged right = develop();
        String why = SameScene.mismatch(right, phone);
        assertTrue(why, why == null);
        assertTrue(SameScene.provesRedAndBlue(right, phone));
    }
}
