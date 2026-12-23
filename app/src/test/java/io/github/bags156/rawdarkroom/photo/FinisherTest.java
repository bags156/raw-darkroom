package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.Test;

/** The improvement as a whole, on made-up photos where the right answer is known. */
public class FinisherTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    /** A photo: display values 0..255 for each spot. */
    private interface Photo {
        void at(int x, int y, double[] rgb);
    }

    private static int[] shoot(Photo photo, double noise, long seed) {
        Random random = new Random(seed);
        int[] px = new int[W * H];
        double[] c = new double[3];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                photo.at(x, y, c);
                int p = 0xFF;
                for (double v : c) {
                    p = p << 8 | (int) Math.round(Math.max(0, Math.min(255,
                            v + noise * random.nextGaussian())));
                }
                px[y * W + x] = p;
            }
        }
        return px;
    }

    private static int[] improve(int[] px, int w, int h, Style style, Rows rows) throws Exception {
        Planes m = Planes.from((y, n, out) -> System.arraycopy(px, y * w, out, 0, n * w), w, h, rows);
        int[] out = new int[w * h];
        Finisher.finish(m, style, rows, (argb, y, n) -> {
            for (int r = 0; r < n && y + r < h; r++) {
                System.arraycopy(argb, r * m.width, out, (y + r) * w, w);
            }
        });
        return out;
    }

    private static int[] improve(int[] px) throws Exception {
        return improve(px, W, H, Style.forPhoto(W, 0f, null), ROWS);
    }

    private static Photo plain(double r, double g, double b) {
        return (x, y, c) -> {
            c[0] = r;
            c[1] = g;
            c[2] = b;
        };
    }

    /** Shapes and texture in muted colours, darker towards one side. */
    private static final Photo STREET = (x, y, c) -> {
        double v = 95 + 45 * Math.sin(x * 0.021) * Math.cos(y * 0.017) + 14 * Math.sin(x * 0.31 + y * 0.07)
                + ((x / 37 + y / 41) % 2 == 0 ? 18 : 0) - x * 0.06;
        c[0] = v * 1.12;
        c[1] = v;
        c[2] = v * 0.86;
    };

    @Test
    public void greysStayGreyAndInOrder() throws Exception {
        // Steps of grey, wide enough to be areas rather than edges.
        int[] px = improve(shoot((x, y, c) -> c[0] = c[1] = c[2] = (x / 40) * 17, 0, 0));
        double previous = -1;
        for (int s = 0; s < 16; s++) {
            double[] c = mean(px, s * 40 + 14, 230, 12);
            assertTrue("grey " + s + " is tinted " + c[0] + " " + c[1] + " " + c[2],
                    Math.abs(c[0] - c[1]) < 7 && Math.abs(c[2] - c[1]) < 7);
            assertTrue("grey " + s + ": " + previous + ", " + c[1], c[1] > previous - 0.5);
            previous = c[1];
        }
        assertTrue("black must be black", mean(px, 14, 230, 12)[1] < 6);
        assertTrue("white must stay white, not " + previous, previous > 250);
    }

    @Test
    public void aBlueSkyDoesNotGetPaler() throws Exception {
        // Ground in shade below a blue sky: lifting the one must not wash out the other.
        for (int[] sky : new int[][] {{80, 130, 200}, {143, 200, 249}, {60, 110, 190}, {120, 175, 235}}) {
            int[] before = shoot((x, y, c) -> {
                if (y < 200) {
                    c[0] = sky[0];
                    c[1] = sky[1];
                    c[2] = sky[2];
                } else {
                    STREET.at(x, y, c);
                    for (int k = 0; k < 3; k++) {
                        c[k] *= 0.45;
                    }
                }
            }, 0.5, 1);
            int[] after = improve(before);
            double[] a = mean(before, 300, 80, 40);
            double[] b = mean(after, 300, 80, 40);
            assertTrue("blue faded: " + spread(a) + " -> " + spread(b), spread(b) > spread(a) * 0.98);
            assertTrue("sky got lighter: " + a[1] + " -> " + b[1], b[1] < a[1] + 1);
            double turn = Math.abs(hue(a) - hue(b));
            assertTrue("hue turned by " + turn, turn < 4);
            assertTrue("the ground should get lighter",
                    mean(after, 300, 340, 100)[1] > mean(before, 300, 340, 100)[1] + 5);
        }
    }

    @Test
    public void aSunsetKeepsItsDepth() throws Exception {
        int[] before = shoot((x, y, c) -> {
            c[0] = y < 260 ? 240 : 30;
            c[1] = y < 260 ? 150 : 28;
            c[2] = y < 260 ? 80 : 30;
        }, 0.5, 1);
        int[] after = improve(before);
        double[] a = mean(before, 300, 100, 40);
        double[] b = mean(after, 300, 100, 40);
        assertTrue("sunset paler: " + a[1] + ", " + a[2] + " -> " + b[1] + ", " + b[2], b[1] < a[1] + 6 && b[2] < a[2] + 12);
    }

    @Test
    public void whitePaperStaysWhite() throws Exception {
        int[] px = improve(shoot((x, y, c) -> {
            boolean corner = y > 340 && x > 360;
            c[0] = corner ? 42 : 244;
            c[1] = corner ? 90 : 243;
            c[2] = corner ? 52 : 238;
        }, 0, 0));
        double paper = mean(px, 180, 120, 20)[1];
        double beside = mean(px, 500, 318, 6)[1];
        assertTrue("white came out at " + paper, paper >= 232);
        assertTrue("glow: " + paper + " and " + beside, Math.abs(paper - beside) <= 8);
    }

    @Test
    public void aDimRoomGetsLighterAndANightStreetStaysDark() throws Exception {
        Photo room = (x, y, c) -> {
            double v = 45 + 14 * Math.sin(x * 0.02) + 8 * Math.sin(y * 0.03) + 5 * Math.sin(x * 0.4);
            c[0] = v * 1.15;
            c[1] = v;
            c[2] = v * 0.8;
        };
        Photo street = (x, y, c) -> {
            boolean lit = x > 460 && y < 200;
            double v = lit ? 190 : 22 + 6 * Math.sin(x * 0.02) + 3 * Math.sin(y * 0.4);
            c[0] = v * 1.1;
            c[1] = v;
            c[2] = v * 0.8;
        };
        Style night = Style.forPhoto(W, 1f, null);
        double before = mean(shoot(room, 0, 0), 200, 200, 100)[1];
        double after = mean(improve(shoot(room, 0, 0), W, H, night, ROWS), 200, 200, 100)[1];
        assertTrue("room " + before + " -> " + after, after > before * 1.25);
        before = mean(shoot(street, 0, 0), 200, 200, 100)[1];
        after = mean(improve(shoot(street, 0, 0), W, H, night, ROWS), 200, 200, 100)[1];
        assertTrue("street " + before + " -> " + after, after < before + 14);
    }

    @Test
    public void aFaceInTheShadeGetsMoreLight() throws Exception {
        Photo portrait = (x, y, c) -> {
            boolean face = Math.hypot(x - 320, y - 240) < 90;
            c[0] = face ? 62 : 190;
            c[1] = face ? 44 : 185;
            c[2] = face ? 36 : 175;
        };
        float[][] faces = {{230 / 640f, 150 / 480f, 410 / 640f, 330 / 480f}};
        double without = mean(improve(shoot(portrait, 0, 0)), 300, 220, 40)[1];
        double with = mean(improve(shoot(portrait, 0, 0), W, H, Style.forPhoto(W, 0f, faces), ROWS),
                300, 220, 40)[1];
        assertTrue(without + " -> " + with, with > without + 5);
    }

    @Test
    public void realColourIsNeverTakenForNoise() throws Exception {
        final int[][] paints = {
            {193, 101, 63}, {177, 149, 124}, {89, 137, 79}, {79, 108, 173}, {202, 173, 79},
            {153, 84, 144},
        };
        Photo quilt = (x, y, c) -> {
            int i = (x / 14 * 7 + y / 14 * 5) % 6;
            double shade = 0.93 + 0.07 * Math.sin(x * 0.9) * Math.sin(y * 0.8);
            for (int k = 0; k < 3; k++) {
                c[k] = paints[i][k] * shade;
            }
        };
        int[] before = shoot(quilt, 0.8, 1);
        int[] after = improve(before);
        for (int ty = 6; ty < 26; ty += 3) {
            for (int tx = 6; tx < 38; tx += 3) {
                double[] in = mean(before, tx * 14 + 5, ty * 14 + 5, 4);
                double[] out = mean(after, tx * 14 + 5, ty * 14 + 5, 4);
                assertTrue("colour drained at " + tx + "," + ty + ": " + spread(in) / max(in) + " -> "
                        + spread(out) / max(out), spread(out) / max(out) > spread(in) / max(in) * 0.80);
                double turn = Math.abs(hue(out) - hue(in));
                turn = Math.min(turn, 360 - turn);
                assertTrue("hue turned by " + turn + " at " + tx + "," + ty, turn < 14);
            }
        }
    }

    @Test
    public void grainIsNotMadeStronger() throws Exception {
        int[] before = shoot(plain(128, 126, 122), 1.6, 5);
        int[] after = improve(before);
        assertTrue("grain " + texture(before) + " -> " + texture(after),
                texture(after) < texture(before) * 1.1);
    }

    @Test
    public void aFlatPhotoGetsRicher() throws Exception {
        int[] before = shoot((x, y, c) -> {
            double v = 105 + 18 * Math.sin(x * 0.012) + 5 * Math.sin(x * 0.8) * Math.sin(y * 0.7);
            c[0] = v * 1.1;
            c[1] = v;
            c[2] = v * 0.92;
        }, 0.3, 1);
        int[] after = improve(before);
        assertTrue("detail " + texture(before) + " -> " + texture(after),
                texture(after) > texture(before) * 1.12);
    }

    @Test
    public void smallAndOddShapesWork() throws Exception {
        int[][] sizes = {{1, 1}, {2, 2}, {3, 5}, {17, 34}, {64, 47}, {201, 6}, {131, 259}};
        for (int[] s : sizes) {
            int[] px = new int[s[0] * s[1]];
            Random random = new Random(1);
            for (int i = 0; i < px.length; i++) {
                px[i] = 0xFF000000 | random.nextInt(1 << 24);
            }
            int[] out = improve(px, s[0], s[1], Style.forPhoto(Math.max(s[0], s[1]), 0f, null), ROWS);
            for (int c : out) {
                assertEquals("every pixel is written", 0xFF, c >>> 24);
            }
        }
    }

    @Test
    public void manyThreadsGiveTheSamePictureAsOne() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            int[] px = shoot(STREET, 2, 1);
            int[] one = improve(px);
            int[] many = improve(px, W, H, Style.forPhoto(W, 0f, null), new Rows(pool, 4));
            for (int i = 0; i < one.length; i++) {
                assertEquals("pixel " + i, one[i], many[i]);
            }
        } finally {
            pool.shutdownNow();
        }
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
        double h = Math.toDegrees(Math.atan2(Math.sqrt(3) * (c[1] - c[2]), 2 * c[0] - c[1] - c[2]));
        return (h + 360) % 360;
    }
}
