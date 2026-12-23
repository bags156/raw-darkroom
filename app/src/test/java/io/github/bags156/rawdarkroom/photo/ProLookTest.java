package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.core.Lut3D;

import org.junit.Test;

/** The look that a network chooses for each photo. */
public class ProLookTest {

    private static final int N = ProLook.SEEN;
    private final ProLook pro = ProLook.get();

    /** A made-up picture with soft shapes in several colours. */
    private static float[][] picture(double light) {
        float[][] x = new float[3][N * N];
        for (int r = 0; r < N; r++) {
            for (int c = 0; c < N; c++) {
                for (int k = 0; k < 3; k++) {
                    double v = 0.5 + 0.3 * Math.sin(c / 19.0 + k) * Math.cos(r / 31.0 - k * 0.7)
                            + 0.15 * Math.sin((c + r) / 7.0);
                    x[k][r * N + c] = (float) Math.max(0, Math.min(1, v * light));
                }
            }
        }
        return x;
    }

    private static float[] sample(Lut3D t, double r, double g, double b) {
        float[] c = {(float) (255 * r), (float) (255 * g), (float) (255 * b)};
        t.sample(c);
        return c;
    }

    @Test
    public void itSeesWhatTheOriginalNetworkSees() {
        assertNotNull(pro);
        // From the published network in PyTorch, on the same picture.
        assertArrayEquals(new float[] {1.4415f, 0.9544f, -1.3853f}, pro.weigh(picture(1)), 0.01f);
        assertArrayEquals(new float[] {2.2368f, -1.8235f, -0.4781f}, pro.weigh(picture(0.45)), 0.01f);
    }

    @Test
    public void greysRiseSteadilyAndStayGrey() {
        for (double light : new double[] {0.45, 1}) {
            Lut3D t = pro.table(pro.weigh(picture(light)), 1f);
            float last = -1f;
            for (int i = 0; i <= 64; i++) {
                float[] c = sample(t, i / 64.0, i / 64.0, i / 64.0);
                assertTrue("step at " + i, c[1] >= last - 0.3f);
                assertEquals("red at " + i, c[1], c[0], 7f);
                assertEquals("blue at " + i, c[1], c[2], 7f);
                last = c[1];
            }
            assertEquals(0f, sample(t, 0, 0, 0)[1], 2f);
            assertEquals(255f, last, 1.5f);
        }
    }

    @Test
    public void noStrengthIsNoChange() {
        float[] c = sample(pro.table(pro.weigh(picture(1)), 0f), 0.8, 0.4, 0.2);
        assertArrayEquals(new float[] {204, 102, 51}, c, 1.5f);
    }

    @Test
    public void orangeStaysOrange() {
        float[] c = sample(pro.table(new float[] {1.55f, -0.10f, -1.15f}, 1f), 0.82, 0.41, 0.24);
        double was = hue(0.82 * 255, 0.41 * 255, 0.24 * 255);
        assertEquals(was, hue(c[0], c[1], c[2]), 5);
    }

    private static double hue(double r, double g, double b) {
        return Math.toDegrees(Math.atan2(Math.sqrt(3) * (g - b), 2 * r - g - b));
    }

    @Test
    public void skiesKeepTheirBlueAndFacesAreNotPainted() {
        for (float[] mix : new float[][] {{1.55f, -0.10f, -1.15f}, {1.29f, 0.77f, -1.25f}}) {
            Lut3D t = pro.table(mix, ProLook.ON_FINISHED);
            for (int[] sky : new int[][] {{143, 200, 249}, {147, 211, 252}, {110, 165, 225}}) {
                float[] c = sample(t, sky[0] / 255.0, sky[1] / 255.0, sky[2] / 255.0);
                double was = (sky[2] - sky[0]) / 255.0;
                double is = c[2] - c[0];
                assertTrue("sky faded from " + was + " to " + is, is >= 0.93 * was);
            }
            float[] face = sample(t, 124 / 255.0, 87 / 255.0, 76 / 255.0);
            double was = 1 - 76.0 / 124;
            double is = 1 - face[2] / face[0];
            assertTrue("face went from " + was + " to " + is, is <= 1.12 * was);
        }
    }
}
