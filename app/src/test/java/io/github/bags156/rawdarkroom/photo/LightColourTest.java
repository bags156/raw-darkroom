package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;

import java.util.Random;

import org.junit.Test;

/** Agreeing with the phone on what is white. */
public class LightColourTest {

    private static final int W = 1280;
    private static final int H = 960;
    private static final Rows ROWS = new Rows(null, 1);

    /**
     * A room with grey and coloured things; the phone shows greys as grey and colours stronger.
     *
     * @param red  how far off the reported balance is, likewise {@code blue}
     * @param grey share of the room that is grey
     */
    private static float[] match(double red, double blue, double grey) throws Exception {
        Random random = new Random(4);
        double[][] field = new double[20 * 26][3];
        for (double[] f : field) {
            double v = 0.04 * Math.pow(12, random.nextDouble());
            boolean plain = random.nextDouble() < grey;
            double[] tint = {1.7, 1, 0.3};
            for (int c = 0; c < 3; c++) {
                f[c] = plain ? v : v * (grey == 0 ? tint[c] : 0.35 + 1.3 * random.nextDouble());
            }
        }
        RawInfo info = new RawInfo();
        info.width = W;
        info.height = H;
        info.black = new float[] {64, 64, 64, 64};
        info.white = 1023;
        float[] right = {1.6f, 1f, 2.1f};
        info.matrix = new float[] {1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f};
        double[] back = RawColour.inverse(new double[] {1.6, -0.5, -0.1, -0.2, 1.5, -0.3, 0, -0.6, 1.6});
        char[] raw = new char[W * H];
        int[] shown = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double[] f = field[y / 50 * 26 + x / 50];
                double mean = (f[0] + f[1] + f[2]) / 3;
                int argb = 255;
                for (int c = 0; c < 3; c++) {
                    double v = mean + (f[c] - mean) * 1.25;
                    argb = argb << 8 | (int) (255 * Math.pow(Math.max(0, Math.min(1, v * 1.4)), 1 / 2.2));
                }
                shown[y * W + x] = argb;
                int c = info.cfa[(y & 1) * 2 + (x & 1)];
                double s = 0;
                for (int k = 0; k < 3; k++) {
                    s += back[3 * c + k] * f[k];
                }
                raw[y * W + x] = (char) (64 + 959 * Math.max(0, Math.min(1, s / right[c])));
            }
        }
        info.gains = new float[] {(float) (right[0] / red), 1f, (float) (right[2] / blue)};
        RawFrame f = new RawFrame((y, n, out) -> System.arraycopy(raw, y * W, out, 0, n * W), 1f,
                1e-4f, 1e-6f);
        return LightColour.match(info, new RawStamp(info, f, 1),
                new SameScene.Stamp(Merged.fromArgb(shown, W, H, ROWS)));
    }

    @Test
    public void aYellowBalanceIsPutRight() throws Exception {
        float[] by = match(0.85, 1.35, 0.4);
        assertEquals(0.85, by[0], 0.04);
        assertEquals(1.35, by[1], 0.06);
    }

    @Test
    public void aRightBalanceStays() throws Exception {
        float[] by = match(1, 1, 0.4);
        assertEquals(1, by[0], 0.03);
        assertEquals(1, by[1], 0.03);
    }

    @Test
    public void withoutAnythingGreyNothingChanges() throws Exception {
        float[] by = match(0.85, 1.35, 0);
        assertEquals(1, by[0], 0);
        assertEquals(1, by[1], 0);
    }
}
