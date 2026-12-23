package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class OklabTest {

    @Test
    public void thereAndBackAgain() {
        double[] lab = new double[3];
        double[] rgb = new double[3];
        for (int i = 0; i < 125; i++) {
            double r = Oklab.decode(i % 5 / 4.0);
            double g = Oklab.decode(i / 5 % 5 / 4.0);
            double b = Oklab.decode(i / 25 / 4.0);
            Oklab.linearSrgbToOklab(r, g, b, lab);
            Oklab.oklabToLinearSrgb(lab[0], lab[1], lab[2], rgb);
            assertEquals(r, rgb[0], 1e-4);
            assertEquals(g, rgb[1], 1e-4);
            assertEquals(b, rgb[2], 1e-4);
        }
    }

    @Test
    public void whiteHasNoColour() {
        double[] lab = new double[3];
        Oklab.linearSrgbToOklab(1, 1, 1, lab);
        assertEquals(1, lab[0], 1e-3);
        assertEquals(0, lab[1], 1e-3);
        assertEquals(0, lab[2], 1e-3);
    }
}
