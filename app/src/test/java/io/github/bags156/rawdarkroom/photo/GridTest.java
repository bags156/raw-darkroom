package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GridTest {

    private static final Rows ROWS = new Rows(null, 1);

    @Test
    public void makingSmallerKeepsTheMean() throws Exception {
        Scenes.Drawn in = Scenes.meadow(701, 499);
        float[][] small = Grid.small(in, 37, 29, ROWS);
        for (int k = 0; k < 3; k++) {
            double sum = 0;
            for (float v : small[k]) {
                sum += v;
            }
            assertEquals(in.mean(16 - 8 * k, 0, 0, 256, 256), sum / small[k].length, 0.05);
        }
        float[] again = Grid.shrink(small[0], 37, 29, 10, 11);
        double was = 0;
        double is = 0;
        for (float v : small[0]) {
            was += v / small[0].length;
        }
        for (float v : again) {
            is += v / again.length;
        }
        assertEquals(was, is, 0.01);
    }

    @Test
    public void softeningKeepsAnEvenPlaneEven() throws Exception {
        float[] even = new float[23 * 9];
        java.util.Arrays.fill(even, 0.4f);
        for (float v : Grid.box(even, 23, 9, 24)) {
            assertEquals(0.4f, v, 1e-6f);
        }
        for (float v : Grid.blur(even, 23, 9, 14.3, ROWS)) {
            assertEquals(0.4f, v, 1e-5f);
        }
        for (float v : Grid.enlarge(even, 23, 9, 100, 50)) {
            assertEquals(0.4f, v, 1e-5f);
        }
    }

    /** A rough map of what is left and right snaps to an edge in the picture nearby. */
    @Test
    public void mapsFollowEdges() throws Exception {
        int w = 96;
        int h = 64;
        float[][] rgb = new float[3][w * h];
        float[][] maps = new float[2][w * h];
        for (int i = 0; i < w * h; i++) {
            int x = i % w;
            for (int k = 0; k < 3; k++) {
                rgb[k][i] = x < 40 ? 200 : 50;
            }
            maps[0][i] = Math.max(0f, Math.min(1f, (60 - x) / 24f));
            maps[1][i] = 1 - maps[0][i];
        }
        float[][] fit = Grid.fit(rgb, maps, w, h, 30, 1e-3, 0, ROWS);
        int row = 32 * w;
        assertTrue("the rough map is unsure here", maps[0][row + 48] > 0.4f);
        assertTrue(fit[0][row + 38] - fit[0][row + 41] > 0.4f);
        for (int i = 0; i < w * h; i++) {
            assertEquals(1f, fit[0][i] + fit[1][i], 1e-4f);
        }
    }

    @Test
    public void coloursSurviveTheWayThere() {
        for (Space s : Space.values()) {
            for (int c = 0; c < 256; c += 5) {
                float light = Space.LIGHT[c];
                assertEquals(light, Space.light(Space.seen(light)), 1e-4f);
                assertEquals(c, Space.shown(light), 0.02f);
            }
            float white = s.toXyz[3] + s.toXyz[4] + s.toXyz[5];
            assertEquals(1f, white, 1e-5f);
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    float sum = 0f;
                    for (int k = 0; k < 3; k++) {
                        sum += s.toXyz[3 * r + k] * s.fromXyz[3 * k + c];
                    }
                    assertEquals(r == c ? 1f : 0f, sum, 1e-5f);
                }
            }
        }
    }
}
