package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WhiteTest {

    private static final int N = 1000;

    /** A picture half of walls with this tint, half of wood. */
    private static float[][] room(float a, float b) {
        float[][] lab = new float[3][N];
        for (int i = 0; i < N; i++) {
            boolean wall = i % 2 == 0;
            lab[0][i] = wall ? 60 + i % 30 : 40;
            lab[1][i] = wall ? a : 18;
            lab[2][i] = wall ? b : 40;
        }
        return lab;
    }

    private static float[][] areas(int what) {
        float[][] areas = new float[Eye.AREAS][N];
        java.util.Arrays.fill(areas[what], 1f);
        return areas;
    }

    /** What becomes of a light grey with this tint. */
    private static float[] after(float[] white, float a, float b) {
        double y = (70 + 16) / 116.0;
        double x = Math.cbrt(white[0]) * (y + a / 500);
        double z = Math.cbrt(white[1]) * (y - b / 200);
        return new float[] {(float) (500 * (x - y)), (float) (200 * (y - z))};
    }

    @Test
    public void yellowAndGreenLampsLeaveLessOfATint() {
        int solid = Eye.AREAS - 1;
        float[] white = White.balance(room(-3f, 18f), areas(solid));
        float[] is = after(white, -3f, 18f);
        assertTrue("green " + is[0], is[0] > -1.5f && is[0] < 1.5f);
        assertTrue("yellow " + is[1], is[1] > 4f && is[1] < 11f);
    }

    @Test
    public void daylightAndNeutralRoomsStay() {
        assertNull(White.balance(room(1f, 4f), areas(Eye.AREAS - 1)));
        assertNull("an evening sky", White.balance(room(4f, 18f), areas(Edit.SKY)));
        assertNull("greenery", White.balance(room(-6f, 18f), areas(Edit.PLANTS)));
    }
}
