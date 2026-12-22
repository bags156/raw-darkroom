package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FilmLookTest {

    private static final Lut3D LOOK = FilmLook.build(new FilmLook.Settings());

    private static double[] lch(float[] rgb) {
        double[] lab = new double[3];
        NaturalColour.linearSrgbToOklab(NaturalColour.decode(rgb[0] / 255.0),
                NaturalColour.decode(rgb[1] / 255.0), NaturalColour.decode(rgb[2] / 255.0), lab);
        double h = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        return new double[] {lab[0], Math.hypot(lab[1], lab[2]), h < 0 ? h + 360 : h};
    }

    private static float[] look(float... rgb) {
        float[] c = rgb.clone();
        LOOK.sample(c);
        return c;
    }

    @Test
    public void greysStayExactlyGreyAndKeepTheirOrder() {
        float last = -1f;
        for (int v = 0; v <= 255; v++) {
            float[] c = look(v, v, v);
            assertEquals(c[1], c[0], 0.35f);
            assertEquals(c[1], c[2], 0.35f);
            assertTrue("level " + v, c[1] >= last - 0.01f);
            last = c[1];
        }
        assertEquals(0f, look(0, 0, 0)[1], 0.5f);
        assertEquals(255f, look(255, 255, 255)[1], 0.5f);
    }

    @Test
    public void shadowsDeepenWhileMiddleGreyStays() {
        assertEquals(118f, look(118, 118, 118)[1], 1.5f);
        assertTrue(look(60, 60, 60)[1] < 42f);
        assertTrue(look(162, 162, 162)[1] > 165f);
    }

    @Test
    public void greensStayGreenAndCalm() {
        float[][] greens = {{87, 108, 67}, {110, 140, 70}, {70, 148, 73}};
        for (float[] c : greens) {
            double[] before = lch(c);
            double[] after = lch(look(c));
            assertTrue("chroma", after[1] < before[1] * 1.30 && after[1] > before[1] * 0.9);
            assertEquals("hue", before[2], after[2], 5.0);
        }
    }

    @Test
    public void skinKeepsItsHue() {
        float[][] skin = {{222, 184, 166}, {194, 150, 130}, {170, 120, 96}, {115, 82, 68}, {92, 62, 50}};
        for (float[] c : skin) {
            double shift = lch(look(c))[2] - lch(c)[2];
            assertTrue("shift " + shift + " for " + c[0], Math.abs(shift) < 5.0);
        }
    }

    @Test
    public void theCurveCanBeUndone() {
        for (double v = 0.05; v < 1; v += 0.1) {
            assertEquals(v, FilmLook.curve(FilmLook.before(v, 0.55), 0.55), 0.002);
        }
    }

    @Test
    public void strengthZeroChangesNothing() {
        FilmLook.Settings s = new FilmLook.Settings();
        s.strength = 0;
        float[] c = {200, 90, 40};
        FilmLook.build(s).sample(c);
        assertEquals(200f, c[0], 0.2f);
        assertEquals(90f, c[1], 0.2f);
        assertEquals(40f, c[2], 0.2f);
    }
}
