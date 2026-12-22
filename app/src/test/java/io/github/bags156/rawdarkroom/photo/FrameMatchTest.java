package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** Dark frames are not always exposed by what the phone reports; the picture shows by how much. */
public class FrameMatchTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    private static RawInfo info() {
        RawInfo info = new RawInfo();
        info.width = W;
        info.height = H;
        info.cfa = new int[] {0, 1, 1, 2};
        info.black = new float[] {64, 64, 64, 64};
        info.white = 1023;
        info.gains = new float[] {1.9f, 1f, 1.7f};
        return info;
    }

    /** A room with a bright strip that fills the sensor, and a chair that may move. */
    private static RawFrame shoot(RawInfo info, double real, float reported, double black, int moved) {
        char[] d = new char[W * H];
        Random random = new Random(7);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double s = 0.08 + 0.5 * x / W + 0.1 * Math.sin(y / 37.0);
                if (x > 560) {
                    s = 1.6;
                }
                if (Math.abs(x - 200 - moved) < 60 && y > 200) {
                    s = 0.03;
                }
                s *= new double[] {0.55, 1, 0.6}[info.cfa[(y & 1) * 2 + (x & 1)]] * real;
                s += random.nextGaussian() * Math.sqrt(8e-4 * s + 4e-6);
                d[y * W + x] = (char) Math.max(0, Math.min(1023, Math.round(64 + black + 959 * s)));
            }
        }
        return new RawFrame((y, n, out) -> System.arraycopy(d, y * W, out, 0, n * W), reported,
                8e-4f, 4e-6f);
    }

    private static double measured(double real, float reported, double black, int moved)
            throws Exception {
        RawInfo info = info();
        RawFrame[] f = {shoot(info, 1, 1, 0, 0), shoot(info, real, reported, black, moved)};
        return FrameMatch.apply(info, f, 0, ROWS)[1].exposure;
    }

    @Test
    public void findsWhatTheFramesReallyGot() throws Exception {
        assertEquals(0.115, measured(0.115, 0.125f, 0, 0), 0.0008);
        assertEquals(0.140, measured(0.140, 0.125f, 0, 40), 0.0014);
        assertEquals(3.3, measured(3.3, 3f, 0, 0), 0.03);
        assertEquals(0.125, measured(0.125, 0.125f, 0, 0), 0.0008);
    }

    @Test
    public void aBlackLevelThatIsOffDoesNotMislead() throws Exception {
        assertEquals(0.125, measured(0.125, 0.125f, 2, 0), 0.003);
    }

    @Test
    public void normalFramesAndHopelessOnesStayAsTheyAre() throws Exception {
        RawInfo info = info();
        RawFrame normal = shoot(info, 1, 1, 0, 30);
        RawFrame wrong = shoot(info, 0.9, 0.125f, 0, 0); // Not a dark frame at all.
        RawFrame[] f = FrameMatch.apply(info,
                new RawFrame[] {shoot(info, 1, 1, 0, 0), normal, wrong}, 0, ROWS);
        assertTrue(normal == f[1]);
        assertTrue(wrong == f[2]);
    }
}
