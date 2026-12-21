package io.github.bags156.rawdarkroom.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

public class Lut3DTest {

    @Test
    public void identityTableLeavesEveryPixelUnchanged() {
        Lut3D lut = Lut3D.identity(33);
        Random random = new Random(1);
        int[] px = new int[200_000];
        for (int i = 0; i < px.length; i++) {
            px[i] = random.nextInt();
        }
        int[] copy = px.clone();
        lut.apply(px, 0, px.length);
        for (int i = 0; i < px.length; i++) {
            assertEquals("pixel " + i, copy[i], px[i]);
        }
    }

    @Test
    public void alphaIsPreserved() {
        Lut3D lut = Lut3D.build(17, rgb -> {
            rgb[0] = 1.0 - rgb[0];
            rgb[1] = 1.0 - rgb[1];
            rgb[2] = 1.0 - rgb[2];
        });
        int[] px = {0x12345678, 0x80FF0000, 0x00000000};
        lut.apply(px, 0, px.length);
        assertEquals(0x12, (px[0] >>> 24));
        assertEquals(0x80, (px[1] >>> 24));
        assertEquals(0x00, (px[2] >>> 24));
        // Inversion is linear, so tetrahedral interpolation reproduces it exactly.
        assertEquals(0x00FFFF, px[1] & 0xFFFFFF);
    }

    @Test
    public void linearTransformsAreReproducedExactlyBetweenNodes() {
        // Any affine map is reproduced exactly by tetrahedral interpolation.
        Lut3D lut = Lut3D.build(9, rgb -> {
            double r = rgb[0];
            double g = rgb[1];
            double b = rgb[2];
            rgb[0] = 0.7 * r + 0.2 * g + 0.1 * b;
            rgb[1] = 0.1 * r + 0.8 * g + 0.1 * b;
            rgb[2] = 0.05 * r + 0.15 * g + 0.8 * b;
        });
        Random random = new Random(2);
        for (int n = 0; n < 50_000; n++) {
            int r = random.nextInt(256);
            int g = random.nextInt(256);
            int b = random.nextInt(256);
            int[] px = {0xFF000000 | (r << 16) | (g << 8) | b};
            lut.apply(px, 0, 1);
            int er = (int) Math.round(0.7 * r + 0.2 * g + 0.1 * b);
            int eg = (int) Math.round(0.1 * r + 0.8 * g + 0.1 * b);
            int eb = (int) Math.round(0.05 * r + 0.15 * g + 0.8 * b);
            assertTrue(Math.abs(((px[0] >> 16) & 0xFF) - er) <= 1);
            assertTrue(Math.abs(((px[0] >> 8) & 0xFF) - eg) <= 1);
            assertTrue(Math.abs((px[0] & 0xFF) - eb) <= 1);
        }
    }

    @Test
    public void appliesOnlyToTheRequestedRange() {
        Lut3D lut = Lut3D.build(5, rgb -> {
            rgb[0] = 0;
            rgb[1] = 0;
            rgb[2] = 0;
        });
        int[] px = {0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF};
        lut.apply(px, 1, 2);
        assertEquals(0xFFFFFFFF, px[0]);
        assertEquals(0xFF000000, px[1]);
        assertEquals(0xFF000000, px[2]);
        assertEquals(0xFFFFFFFF, px[3]);
    }

    @Test
    public void rgbaLayoutGivesTheSameColoursAsArgb() {
        Lut3D lut = NaturalColour.build(NaturalColour.Gamut.SRGB, 1f);
        Random random = new Random(5);
        for (int n = 0; n < 20_000; n++) {
            int r = random.nextInt(256);
            int g = random.nextInt(256);
            int b = random.nextInt(256);
            int[] argb = {0xFF000000 | (r << 16) | (g << 8) | b};
            int[] rgba = {0xFF000000 | (b << 16) | (g << 8) | r};
            lut.apply(argb, 0, 1);
            lut.applyRgba(rgba, 0, 1);
            int c = argb[0];
            int swapped = (c & 0xFF00FF00) | ((c >> 16) & 0xFF) | ((c & 0xFF) << 16);
            assertEquals(swapped, rgba[0]);
        }
    }

    @Test
    public void rgb8ExportFollowsTheTextureLayout() {
        Lut3D lut = Lut3D.identity(5);
        byte[] rgb = lut.toRgb8();
        assertEquals(5 * 5 * 5 * 3, rgb.length);
        // Texel (x=r=1, y=g=2, z=b=3) of an identity table holds (1, 2, 3) / 4.
        int i = ((3 * 5 + 2) * 5 + 1) * 3;
        assertEquals(Math.round(255 / 4f), rgb[i] & 0xFF);
        assertEquals(Math.round(2 * 255 / 4f), rgb[i + 1] & 0xFF);
        assertEquals(Math.round(3 * 255 / 4f), rgb[i + 2] & 0xFF);
    }
}
