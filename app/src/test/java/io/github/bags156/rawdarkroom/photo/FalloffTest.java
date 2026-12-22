package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** Finding how dark a lens makes the corners when the phone does not say. */
public class FalloffTest {

    private static final int W = 1280;
    private static final int H = 960;
    private static final Rows ROWS = new Rows(null, 1);

    /** @param corner how many times darker the corners are on the sensor */
    private static double found(double corner, boolean sky) throws Exception {
        Random random = new Random(8);
        double[][] field = new double[20][27];
        for (double[] line : field) {
            for (int i = 0; i < line.length; i++) {
                line[i] = 0.03 * Math.pow(18, random.nextDouble());
            }
        }
        RawInfo info = new RawInfo();
        info.width = W;
        info.height = H;
        info.black = new float[] {64, 64, 64, 64};
        info.white = 1023;
        char[] raw = new char[W * H];
        int[] shown = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double v = field[y / 50][x / 50];
                if (sky && y < 400) {
                    v = 0.6 + 0.2 * y / 400;
                }
                // The phone's picture: corrected, with a curve of its own.
                double p = 255 * Math.min(1, 1.15 * Math.pow(v, 0.5) / (0.25 + Math.pow(v, 0.5)));
                shown[y * W + x] = 0xFF000000 | (int) p * 0x010101;
                double u = (x - W / 2.0) / W;
                double t = (y - H / 2.0) / W;
                double d = (u * u + t * t) * 4 / (1 + 0.75 * 0.75);
                double light = v * Math.exp(-Math.log(corner) * d)
                        / info.gains[info.cfa[(y & 1) * 2 + (x & 1)]];
                raw[y * W + x] = (char) (64 + 959 * Math.min(1, light + random.nextGaussian() * 0.004));
            }
        }
        RawFrame f = new RawFrame((y, n, out) -> System.arraycopy(raw, y * W, out, 0, n * W), 1f,
                1e-4f, 1e-6f);
        return Falloff.fit(info, new RawStamp(info, f, 1),
                new SameScene.Stamp(Merged.fromArgb(shown, W, H, ROWS)));
    }

    @Test
    public void darkCornersAreFound() throws Exception {
        assertEquals(2.4, found(2.4, false), 0.25);
        assertEquals(1.5, found(1.5, true), 0.2);
    }

    @Test
    public void goodCornersAreLeftAlone() throws Exception {
        double g = found(1.0, true);
        assertTrue("gain " + g, g < 1.08);
    }
}
