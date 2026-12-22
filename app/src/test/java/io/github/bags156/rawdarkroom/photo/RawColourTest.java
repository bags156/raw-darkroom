package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Colour calibration, with a made-up sensor whose right answer is known. */
public class RawColourTest {

    private static final int DAYLIGHT = 21;
    private static final int LAMP = 17;
    /** What our sensor's colours are made of: sRGB in daylight to sensor colours. */
    private static final double[] MIX = {0.42, 0.16, 0.03, 0.12, 0.80, 0.08, 0.02, 0.20, 0.48};
    private static final double[] SRGB_TO_XYZ = {
        0.4124564, 0.3575761, 0.1804375,
        0.2126729, 0.7151522, 0.0721750,
        0.0193339, 0.1191920, 0.9503041};
    private static final double[] SRGB_TO_D50 = {
        0.4360747, 0.3850649, 0.1430804,
        0.2225045, 0.7168786, 0.0606169,
        0.0139322, 0.0971045, 0.7141733};
    private static final double[] SENSOR = RawColour.times(MIX, RawColour.inverse(SRGB_TO_XYZ));
    private static final double[][] NONE = {null, null};
    private static final int[] LIGHTS = {DAYLIGHT, LAMP};

    private static float[] daylight() {
        double r = MIX[0] + MIX[1] + MIX[2];
        double g = MIX[3] + MIX[4] + MIX[5];
        double b = MIX[6] + MIX[7] + MIX[8];
        return new float[] {(float) (g / r), 1f, (float) (g / b)};
    }

    /** A strong red, seen by the sensor, white balanced and brought back. */
    private static void assertRight(RawColour c, float[] gains) {
        double[] red = {0.6, 0.1, 0.05};
        double[] seen = new double[3];
        for (int i = 0; i < 9; i++) {
            seen[i / 3] += MIX[i] * red[i % 3];
        }
        double[] out = new double[3];
        for (int i = 0; i < 9; i++) {
            out[i / 3] += c.matrix[i] * seen[i % 3] * gains[i % 3];
        }
        double k = red[0] / out[0]; // Overall brightness is not the matrix's business.
        for (int i = 0; i < 3; i++) {
            assertEquals(red[i], out[i] * k, 0.02);
        }
        for (int r = 0; r < 3; r++) {
            assertEquals(1, c.matrix[3 * r] + c.matrix[3 * r + 1] + c.matrix[3 * r + 2], 1e-9);
        }
    }

    @Test
    public void theColourMatrixGivesTheRightColours() {
        RawColour c = RawColour.find(new double[][] {SENSOR, null}, NONE, LIGHTS, null, daylight());
        assertRight(c, daylight());
    }

    @Test
    public void aStandInForwardMatrixIsNotBelieved() {
        // Some OnePlus phones give the plain screen matrix here, which would leave colours pale.
        RawColour c = RawColour.find(new double[][] {SENSOR, SENSOR},
                new double[][] {SRGB_TO_D50, SRGB_TO_D50}, LIGHTS, null, daylight());
        assertEquals("colour matrix", c.source);
        assertTrue(c.matrix[0] > 1.2);
    }

    @Test
    public void lampLightUsesTheLampMeasurement() {
        double[] lampSensor = SENSOR.clone();
        lampSensor[0] *= 1.3;
        lampSensor[8] *= 1.2;
        double[][] both = {SENSOR, lampSensor};
        double[] neutral = new double[3];
        double[] lamp = {1.0985, 1, 0.35585};
        for (int i = 0; i < 9; i++) {
            neutral[i / 3] += lampSensor[i] * lamp[i % 3];
        }
        float[] gains = {(float) (neutral[1] / neutral[0]), 1f, (float) (neutral[1] / neutral[2])};
        double[] mixed = RawColour.find(both, NONE, LIGHTS, null, gains).matrix;
        double[] alone = RawColour.find(new double[][] {null, lampSensor}, NONE, LIGHTS, null,
                gains).matrix;
        for (int i = 0; i < 9; i++) {
            assertEquals(alone[i], mixed[i], 0.01);
        }
    }

    @Test
    public void thePhonesOwnTransformIsTheLastResort() {
        double[] used = {1.7, -0.6, -0.1, -0.2, 1.5, -0.3, 0, -0.6, 1.6};
        double[] plain = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        assertEquals("phone's transform", RawColour.find(NONE, NONE, LIGHTS, used, daylight()).source);
        assertTrue(RawColour.find(NONE, NONE, LIGHTS, plain, daylight()) == null);
        assertTrue(RawColour.find(NONE, NONE, LIGHTS, null, daylight()) == null);
    }
}
