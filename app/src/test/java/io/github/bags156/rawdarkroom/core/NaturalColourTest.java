package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.core.NaturalColour.Gamut;

import java.util.Random;

import org.junit.Test;

public class NaturalColourTest {

    private static final Lut3D SRGB = NaturalColour.build(Gamut.SRGB, 1f);
    private static final Lut3D P3 = NaturalColour.build(Gamut.DISPLAY_P3, 1f);

    /** Oklab of an 8-bit sRGB colour. */
    private static double[] lab(int r, int g, int b) {
        double[] lab = new double[3];
        NaturalColour.linearSrgbToOklab(NaturalColour.decode(r / 255.0),
                NaturalColour.decode(g / 255.0), NaturalColour.decode(b / 255.0), lab);
        return lab;
    }

    private static double[] lab(int argb) {
        return lab((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF);
    }

    private static int apply(Lut3D lut, int r, int g, int b) {
        int[] px = {0xFF000000 | (r << 16) | (g << 8) | b};
        lut.apply(px, 0, 1);
        return px[0];
    }

    private static double chroma(double[] lab) {
        return Math.hypot(lab[1], lab[2]);
    }

    private static double hue(double[] lab) {
        double h = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        return h < 0 ? h + 360 : h;
    }

    @Test
    public void zeroStrengthIsTheIdentity() {
        for (Gamut gamut : Gamut.values()) {
            Lut3D lut = NaturalColour.build(gamut, 0f);
            Random random = new Random(3);
            for (int i = 0; i < 20_000; i++) {
                int c = 0xFF000000 | random.nextInt(0x1000000);
                int[] px = {c};
                lut.apply(px, 0, 1);
                assertEquals(c, px[0]);
            }
        }
    }

    @Test
    public void blackStaysBlackAndWhiteStaysWhite() {
        for (Lut3D lut : new Lut3D[] {SRGB, P3}) {
            assertEquals(0xFF000000, apply(lut, 0, 0, 0));
            int white = apply(lut, 255, 255, 255);
            assertTrue(((white >> 16) & 0xFF) >= 254);
            assertTrue(((white >> 8) & 0xFF) >= 254);
            assertTrue((white & 0xFF) >= 254);
        }
    }

    @Test
    public void greysStayNeutralAndInOrder() {
        for (Lut3D lut : new Lut3D[] {SRGB, P3}) {
            double previous = -1;
            for (int v = 0; v <= 255; v++) {
                double[] out = lab(apply(lut, v, v, v));
                // Only the slight mid-tone warmth (well under a just-noticeable difference) and
                // 8-bit rounding may tint a grey.
                assertTrue("grey " + v + " chroma " + chroma(out), chroma(out) < 0.009);
                assertTrue("grey ramp must not reverse at " + v, out[0] >= previous - 1e-3);
                previous = out[0];
            }
        }
    }

    @Test
    public void vividColoursAreCalmed() {
        int[][] vivid = {{40, 200, 40}, {230, 30, 40}, {200, 40, 190}, {30, 190, 220}};
        for (int[] c : vivid) {
            double before = chroma(lab(c[0], c[1], c[2]));
            double after = chroma(lab(apply(SRGB, c[0], c[1], c[2])));
            assertTrue("chroma should drop for " + c[0] + "," + c[1] + "," + c[2],
                    after < before * 0.97);
        }
    }

    @Test
    public void skinTonesChangeOnlySlightly() {
        int[][] skin = {{224, 172, 138}, {198, 134, 96}, {141, 85, 56}, {236, 188, 160}};
        for (int[] c : skin) {
            double[] before = lab(c[0], c[1], c[2]);
            double[] after = lab(apply(SRGB, c[0], c[1], c[2]));
            double dE = Math.sqrt(Math.pow(after[0] - before[0], 2)
                    + Math.pow(after[1] - before[1], 2) + Math.pow(after[2] - before[2], 2));
            assertTrue("skin moved too far: " + dE, dE < 0.035);
            assertTrue(Math.abs(NaturalColour.hueDelta(hue(after), hue(before))) < 6);
        }
    }

    @Test
    public void huesNeverFoldOverEachOther() {
        // Walk round the hue circle at a moderate colour and lightness: the output must walk
        // round in the same order, or smooth gradients would band.
        double[] lab = new double[3];
        double[] rgb = new double[3];
        double previous = Double.NaN;
        double travelled = 0;
        for (int i = 0; i <= 720; i++) {
            double h = Math.toRadians(i * 0.5);
            NaturalColour.oklabToLinearSrgb(0.68, 0.08 * Math.cos(h), 0.08 * Math.sin(h), rgb);
            for (int k = 0; k < 3; k++) {
                rgb[k] = NaturalColour.encode(rgb[k]);
            }
            NaturalColour.transform(rgb, Gamut.SRGB, 1.0);
            NaturalColour.linearSrgbToOklab(NaturalColour.decode(rgb[0]),
                    NaturalColour.decode(rgb[1]), NaturalColour.decode(rgb[2]), lab);
            double out = hue(lab);
            if (!Double.isNaN(previous)) {
                double step = NaturalColour.hueDelta(out, previous);
                assertTrue("hue went backwards at " + (i * 0.5) + "°", step > 0);
                travelled += step;
            }
            previous = out;
        }
        assertEquals(360, travelled, 1.0);
    }

    @Test
    public void halfStrengthLandsBetween() {
        Lut3D half = NaturalColour.build(Gamut.SRGB, 0.5f);
        double before = chroma(lab(40, 200, 40));
        double full = chroma(lab(apply(SRGB, 40, 200, 40)));
        double mid = chroma(lab(apply(half, 40, 200, 40)));
        assertTrue(mid < before && mid > full);
    }

    @Test
    public void p3TableTreatsP3ColoursAsP3() {
        // The same numbers mean a more saturated colour in P3, so the P3 table must not simply
        // copy the sRGB one.
        boolean differs = false;
        Random random = new Random(4);
        for (int i = 0; i < 2000 && !differs; i++) {
            int r = random.nextInt(256);
            int g = random.nextInt(256);
            int b = random.nextInt(256);
            differs = apply(SRGB, r, g, b) != apply(P3, r, g, b);
        }
        assertTrue(differs);
    }

    /** Hue in Oklab degrees of an sRGB colour given as 0..255. */
    private static double hue(float[] rgb) {
        double[] lab = new double[3];
        NaturalColour.linearSrgbToOklab(NaturalColour.decode(rgb[0] / 255.0),
                NaturalColour.decode(rgb[1] / 255.0), NaturalColour.decode(rgb[2] / 255.0), lab);
        return Math.toDegrees(Math.atan2(lab[2], lab[1]));
    }

    @Test
    public void theCameraLookDoesNotYellowSkinOrLips() {
        Lut3D look = NaturalColour.buildForCamera(1f);
        float[][] colours = {
            {222, 184, 166}, {196, 150, 128}, {141, 98, 76}, {92, 62, 50}, // skin, light to dark
            {190, 128, 122}, {205, 150, 146}, // lips and cheeks
        };
        for (float[] c : colours) {
            double before = hue(c);
            float[] out = c.clone();
            look.sample(out);
            double shift = hue(out) - before;
            assertTrue("hue moved " + shift + " from " + before, Math.abs(shift) < 4.0);
        }
    }
}
