package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The calm rendering for lamp light must keep away from dim rooms with daylight in them. */
public class LampLightTest {

    private static final int W = 640;
    private static final int H = 480;

    /** A white wall above, wood below, under light of the given colour. */
    private static float lamp(double red, double blue, float dim, float whiteBalance)
            throws Exception {
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double v = 0.75 + 0.1 * Math.sin(x / 9.0) * Math.sin(y / 7.0);
                boolean wood = y > H / 2;
                double r = (wood ? 0.42 : 0.80) * v * red;
                double g = (wood ? 0.26 : 0.80) * v;
                double b = (wood ? 0.14 : 0.80) * v * blue;
                px[y * W + x] = 0xFF000000 | code(r) << 16 | code(g) << 8 | code(b);
            }
        }
        Rows rows = new Rows(null, 1);
        Style style = Style.camera(NaturalLook.Source.RAW, true, 1f);
        style.dim = dim;
        style.whiteBalance = whiteBalance;
        return Finisher.finish(Merged.fromArgb(px, W, H, rows), style, rows, (a, y, n) -> { })
                .lampLight;
    }

    private static int code(double linear) {
        return (int) Math.round(255 * Math.pow(Math.min(1, linear), 1 / 2.2));
    }

    @Test
    public void daylightInADimRoomIsNotLampLight() throws Exception {
        assertEquals(0, lamp(1, 1, 1, 0), 0.01);
        assertEquals(0, lamp(1, 1, 1, 1.1f), 0.01);
    }

    @Test
    public void lampLightIsRecognised() throws Exception {
        assertTrue(lamp(1.15, 0.6, 1, 0) > 0.9);
        assertTrue(lamp(1.15, 0.6, 1, 0.45f) > 0.9);
    }

    @Test
    public void theCameraMayKnowBetter() throws Exception {
        assertEquals(0, lamp(1.15, 0.6, 1, 1.1f), 0.01);
        assertEquals(0, lamp(1.15, 0.6, 0, 0.45f), 0.01);
    }
}
