package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.photo.Scenes.Drawn;

import org.junit.Test;

public class RetoucherTest {

    private static final Rows ROWS = new Rows(null, 1);

    private static Drawn edit(Retoucher.Plan plan, float strength, Drawn in, Space space)
            throws Exception {
        Drawn out = new Drawn(in.w, in.h);
        Retoucher.apply(plan, strength, in, space, ROWS, out);
        return out;
    }

    private static Drawn edit(Drawn in, float strength) throws Exception {
        return edit(Retoucher.get().study(in, Space.SRGB, ROWS), strength, in, Space.SRGB);
    }

    private static double change(Drawn a, Drawn b) {
        double sum = 0;
        for (int i = 0; i < a.px.length; i++) {
            for (int s = 0; s <= 16; s += 8) {
                sum += Math.abs((a.px[i] >> s & 255) - (b.px[i] >> s & 255));
            }
        }
        return sum / a.px.length / 3;
    }

    /** What the original of the networks, in Python, says about the same picture. */
    @Test
    public void decidesLikeTheOriginal() throws Exception {
        Drawn[] scenes = {Scenes.meadow(640, 480), Scenes.room(480, 640), Scenes.portrait(500, 500)};
        float[][] expected = REFERENCE;
        for (int k = 0; k < scenes.length; k++) {
            Retoucher.Plan plan = Retoucher.get().study(scenes[k], Space.SRGB, ROWS);
            assertArrayEquals("scene " + k, expected[k], plan.said, 0.06f);
        }
    }

    /** The point of it all: a photo gets its own edit, not one that suits every photo a little. */
    @Test
    public void everySceneGetsItsOwnEdit() throws Exception {
        Drawn[] scenes = {Scenes.meadow(300, 225), Scenes.room(225, 300), Scenes.portrait(256, 256)};
        Retoucher.Plan[] plans = new Retoucher.Plan[scenes.length];
        for (int i = 0; i < plans.length; i++) {
            plans[i] = Retoucher.get().study(scenes[i], Space.SRGB, ROWS);
        }
        for (int i = 0; i < plans.length; i++) {
            Drawn own = edit(plans[i], 1f, scenes[i], Space.SRGB);
            for (int j = 0; j < plans.length; j++) {
                // The numbers of another scene, for the areas of this one.
                Drawn other = edit(plans[i].with(plans[j].said), 1f, scenes[i], Space.SRGB);
                double apart = change(own, other) / change(scenes[i], own);
                assertTrue(i + " would do with the edit of " + j + ": " + apart,
                        i == j || apart > 0.2);
            }
        }
    }

    @Test
    public void strengthGrowsFromNothing() throws Exception {
        Drawn in = Scenes.meadow(320, 240);
        Retoucher.Plan plan = Retoucher.get().study(in, Space.SRGB, ROWS);
        double none = change(in, edit(plan, 0f, in, Space.SRGB));
        double half = change(in, edit(plan, 0.5f, in, Space.SRGB));
        double full = change(in, edit(plan, 1f, in, Space.SRGB));
        double more = change(in, edit(plan, 1.5f, in, Space.SRGB));
        assertTrue("nothing: " + none, none < 0.45);
        assertTrue(half + " then " + full + " then " + more,
                half > none + 0.5 && full > half + 0.5 && more > full + 0.5);
    }

    @Test
    public void facesNeverGetDarker() throws Exception {
        for (int shade = 0; shade < 3; shade++) {
            final int s = 40 * shade;
            Drawn p = Scenes.portrait(320, 320);
            Drawn in = Scenes.draw(320, 320, (x, y) -> {
                int c = p.px[(y * 320 / 256) * 320 + x * 320 / 256];
                return Scenes.rgb((c >> 16 & 255) - s, (c >> 8 & 255) - s * 7 / 10, (c & 255) - s / 2);
            });
            for (float strength : new float[] {0.5f, 1f, 1.5f}) {
                Drawn out = edit(in, strength);
                double was = in.light(112, 98, 144, 122);
                double is = out.light(112, 98, 144, 122);
                assertTrue("shade " + shade + " at " + strength + ": " + was + " became " + is,
                        is > was - 0.5);
            }
        }
    }

    /** A head in front of an even sky must not get a halo. */
    @Test
    public void noGlowAroundADarkShape() throws Exception {
        Drawn in = Scenes.portrait(500, 500);
        Drawn out = edit(in, 1f);
        // Along a line through the sky above the ears, up to the hair.
        double far = out.light(4, 100, 12, 104) - in.light(4, 100, 12, 104);
        double near = out.light(56, 100, 64, 104) - in.light(56, 100, 64, 104);
        assertTrue("next to the head " + near + ", further away " + far, Math.abs(near - far) < 7);
    }

    @Test
    public void strongColoursDoNotTurnNeon() throws Exception {
        Drawn scene = Scenes.meadow(300, 225);
        Drawn in = Scenes.draw(300, 225, (x, y) -> x > 200 && y > 190 ? Scenes.rgb(230, 30, 35)
                : scene.px[(y * 225 / 256) * 300 + x * 300 / 256]);
        Drawn out = edit(in, 1f);
        assertTrue("the red keeps some green and blue: " + out.mean(8, 220, 210, 250, 250),
                out.mean(8, 220, 210, 250, 250) > 8);
        assertTrue("and does not turn pink", out.mean(8, 220, 210, 250, 250) < 60);
    }

    /** The plan made on the screen is used for the full-size copy. */
    @Test
    public void onePlanSuitsEverySize() throws Exception {
        Drawn small = Scenes.portrait(256, 256);
        Drawn large = Scenes.portrait(1024, 1024);
        Retoucher.Plan plan = Retoucher.get().study(small, Space.SRGB, ROWS);
        Drawn a = edit(plan, 1f, small, Space.SRGB);
        Drawn b = edit(plan, 1f, large, Space.SRGB);
        for (int y = 0; y < 256; y += 32) {
            for (int x = 0; x < 256; x += 32) {
                assertEquals(a.light(x, y, x + 32, y + 32), b.light(x, y, x + 32, y + 32), 1.0);
            }
        }
    }

    @Test
    public void wideColoursAreEditedAlike() throws Exception {
        // The same colours, written down for a Display P3 screen.
        Drawn in = Scenes.meadow(320, 240);
        float[][] planes = new float[3][in.px.length];
        for (int i = 0; i < in.px.length; i++) {
            float r = Space.LIGHT[in.px[i] >> 16 & 255];
            float g = Space.LIGHT[in.px[i] >> 8 & 255];
            float b = Space.LIGHT[in.px[i] & 255];
            float[] m = Space.SRGB.toXyz;
            float[] n = Space.DISPLAY_P3.fromXyz;
            float x = m[0] * r + m[1] * g + m[2] * b;
            float y = m[3] * r + m[4] * g + m[5] * b;
            float z = m[6] * r + m[7] * g + m[8] * b;
            for (int k = 0; k < 3; k++) {
                planes[k][i] = Space.shown(n[3 * k] * x + n[3 * k + 1] * y + n[3 * k + 2] * z);
            }
        }
        Drawn wide = new Drawn(in.w, in.h);
        for (int i = 0; i < in.px.length; i++) {
            wide.px[i] = Scenes.rgb(Math.round(planes[0][i]), Math.round(planes[1][i]),
                    Math.round(planes[2][i]));
        }
        float[][] seen = Grid.small(in, 8, 8, ROWS);
        float[][] seenWide = Grid.small(wide, 8, 8, ROWS);
        Space.DISPLAY_P3.toSrgb(seenWide);
        for (int k = 0; k < 3; k++) {
            assertArrayEquals(seen[k], seenWide[k], 2f);
        }
        Retoucher.Plan plan = Retoucher.get().study(in, Space.SRGB, ROWS);
        Drawn a = edit(plan, 1f, in, Space.SRGB);
        Drawn b = edit(plan, 1f, wide, Space.DISPLAY_P3);
        // Compare what one sees: both as sRGB.
        for (int i = 0; i < in.px.length; i++) {
            for (int k = 0; k < 3; k++) {
                planes[k][i] = b.px[i] >> 16 - 8 * k & 255;
            }
        }
        Space.DISPLAY_P3.toSrgb(planes);
        double off = 0;
        for (int i = 0; i < in.px.length; i++) {
            for (int k = 0; k < 3; k++) {
                off += Math.abs(planes[k][i] - (a.px[i] >> 16 - 8 * k & 255));
            }
        }
        assertTrue("off by " + off / in.px.length / 3, off / in.px.length / 3 < 0.8);
    }

    @Test
    public void greysStayGreyAndTheEndsStay() throws Exception {
        Drawn in = Scenes.draw(256, 64, (x, y) -> Scenes.rgb(x, x, x));
        Retoucher.Plan plan = Retoucher.get().study(Scenes.meadow(320, 240), Space.SRGB, ROWS);
        Drawn out = edit(plan, 1.5f, in, Space.SRGB);
        double before = -1;
        for (int x = 0; x < 256; x += 8) {
            double light = out.light(x, 0, x + 8, 256);
            assertTrue("no tone is turned round at " + x, light > before - 2);
            before = light;
        }
        assertTrue(out.light(0, 0, 2, 256) < 4);
        assertTrue(out.light(254, 0, 256, 256) > 250);
    }

    @Test
    public void anyShapeWorks() throws Exception {
        int[][] sizes = {{1, 1}, {2, 3}, {5, 900}, {1300, 7}, {65, 63}, {701, 499}};
        for (int[] s : sizes) {
            Drawn out = edit(Scenes.meadow(s[0], s[1]), 1f);
            for (int c : out.px) {
                assertEquals(0xFF, c >>> 24);
            }
        }
    }

    @Test
    public void severalThreadsAgreeWithOne() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(3);
        try {
            Rows many = new Rows(pool, 3);
            Drawn in = Scenes.room(333, 257);
            Drawn one = edit(in, 1f);
            Drawn other = new Drawn(in.w, in.h);
            Retoucher.apply(Retoucher.get().study(in, Space.SRGB, many), 1f, in, Space.SRGB, many, other);
            assertArrayEquals(one.px, other.px);
        } finally {
            pool.shutdown();
        }
    }

    /** Meadow, room and portrait. */
    private static final float[][] REFERENCE = {
        {-0.607f, -0.625f, -0.170f, 0.404f, 0.476f, -0.505f, -0.138f, 0.382f, 0.053f,
            0.399f, -0.042f, -0.016f, 0.016f, 0.024f, 0.018f, 0.183f, -0.068f, 0.336f,
            -0.128f, 0.275f, -0.092f, 0.394f, 0.171f, 0.055f, -0.060f, 0.207f, 0.227f,
            -0.380f, -0.197f, -0.174f, -0.004f, -0.096f, 0.094f, 0.154f},
        {-0.514f, -0.323f, 0.167f, 0.469f, 0.525f, -0.226f, -0.308f, 0.370f, -0.011f,
            0.617f, -0.215f, -0.102f, -0.058f, -0.058f, -0.166f, 0.129f, 0.047f, -0.030f,
            -0.575f, -0.026f, -0.027f, 0.217f, -0.261f, 0.238f, -0.016f, 0.294f, 0.293f,
            0.064f, 0.344f, 0.220f, 0.345f, -0.051f, 0.187f, 0.153f},
        {-0.566f, -0.601f, -0.234f, 0.139f, 0.479f, -0.375f, -0.532f, 0.149f, -0.070f,
            0.333f, 0.008f, -0.040f, -0.125f, 0.054f, -0.078f, 0.155f, 0.071f, 0.087f,
            -0.378f, 0.162f, -0.051f, 0.059f, -0.322f, 0.112f, 0.043f, 0.267f, 0.339f,
            0.100f, 0.162f, -0.055f, 0.085f, -0.102f, 0.244f, 0.066f},
    };
}
