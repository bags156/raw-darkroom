package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.bags156.rawdarkroom.photo.Scenes.Drawn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class RetoucherTest {

    private static final Rows ROWS = new Rows(null, 1);

    private static Retoucher.Plan study(Drawn in) throws Exception {
        return Retoucher.get().study(in, Space.SRGB, ROWS);
    }

    private static Look best(Retoucher.Plan plan) {
        return plan.looks(null).get(0);
    }

    private static List<Look> all(Retoucher.Plan plan) {
        List<Look> looks = new ArrayList<>(plan.looks(null));
        looks.add(plan.blackAndWhite());
        return looks;
    }

    private static Drawn edit(Retoucher.Plan plan, Look look, float strength, Drawn in, Space space)
            throws Exception {
        Drawn out = new Drawn(in.w, in.h);
        Retoucher.apply(plan, look, strength, in, space, ROWS, out);
        return out;
    }

    private static Drawn edit(Drawn in, float strength) throws Exception {
        Retoucher.Plan plan = study(in);
        return edit(plan, best(plan), strength, in, Space.SRGB);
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

    /** Notices when a change in one place moves the matches somewhere else. */
    @Test
    public void matchesStayWhatTheyWere() throws Exception {
        Drawn[] scenes = {Scenes.meadow(640, 480), Scenes.room(480, 640), Scenes.portrait(500, 500)};
        StringBuilder all = new StringBuilder();
        for (Drawn scene : scenes) {
            Retoucher.Plan plan = study(scene);
            all.append(plan.words()).append(' ').append(plan.photos());
            for (Look l : plan.looks(null).subList(0, 4)) {
                all.append(' ').append(l.name);
            }
            all.append('\n');
        }
        assertEquals(MATCHES, all.toString());
    }

    @Test
    public void noLookTurnsABlueSkyPurple() throws Exception {
        Drawn in = Scenes.meadow(300, 225);
        Retoucher.Plan plan = study(in);
        float before = skyHue(edit(plan, null, 1f, in, Space.SRGB));
        for (Look l : plan.looks(null)) {
            float after = skyHue(edit(plan, l, 1f, in, Space.SRGB));
            assertTrue(l.name + " turned " + before + " into " + after, after < before + 8f);
        }
    }

    /** The hue of the top of the picture, in degrees. */
    private static float skyHue(Drawn d) {
        double[] sum = new double[3];
        for (int i = 0; i < d.w * d.h / 6; i++) {
            for (int c = 0; c < 3; c++) {
                sum[c] += d.px[i] >> 16 - 8 * c & 255;
            }
        }
        float[][] one = new float[3][1];
        for (int c = 0; c < 3; c++) {
            one[c][0] = (float) (sum[c] / (d.w * d.h / 6));
        }
        float[][] lab = Space.lab(one);
        return Look.hue(lab[1][0], lab[2][0]);
    }

    /** What a colourful photo is about must not fade in the looks that are offered first. */
    @Test
    public void strongColoursStayStrong() throws Exception {
        final int red = Scenes.rgb(230, 30, 35);
        final int blue = Scenes.rgb(90, 140, 205);
        Drawn in = Scenes.draw(300, 225, (x, y) -> y < 100 ? blue : x > 225 && y > 160 ? red
                : Scenes.rgb(60 + x * 7 % 11, 75 + y * 5 % 9, 45 + (x + y) % 7));
        Retoucher.Plan plan = study(in);
        for (Look l : plan.looks(null).subList(0, 3)) {
            Drawn out = edit(plan, l, 1f, in, Space.SRGB);
            int r = out.px[200 * 300 + 265];
            int s = out.px[40 * 300 + 150];
            assertTrue(l.name + " red " + Integer.toHexString(r), (r >> 16 & 255) - (r >> 8 & 255) > 160);
            assertTrue(l.name + " sky " + Integer.toHexString(s), (s & 255) - (s >> 16 & 255) > 105);
        }
    }

    /** The point of it all: the looks on offer are really different from each other. */
    @Test
    public void theLooksOfferedDiffer() throws Exception {
        for (Drawn in : new Drawn[] {Scenes.meadow(300, 225), Scenes.room(225, 300),
                Scenes.portrait(256, 256)}) {
            Retoucher.Plan plan = study(in);
            List<Drawn> out = new ArrayList<>();
            List<Look> looks = plan.looks(null).subList(0, 6);
            for (Look l : looks) {
                Drawn d = edit(plan, l, 1f, in, Space.SRGB);
                assertTrue(l.name + " does nothing", change(in, d) > 3);
                for (int i = 0; i < out.size(); i++) {
                    double apart = change(out.get(i), d);
                    assertTrue(looks.get(i).name + " and " + l.name + " are alike: " + apart,
                            apart > 2.5);
                }
                out.add(d);
            }
        }
    }

    /** One look is a different edit for every photo: it starts from where the photo is. */
    @Test
    public void oneLookIsNotOneFilter() throws Exception {
        Drawn in = Scenes.room(225, 300);
        Drawn dark = Scenes.draw(225, 300, (x, y) -> {
            int c = in.px[(y * 300 / 256) * 225 + x * 225 / 256];
            return Scenes.rgb((c >> 16 & 255) * 2 / 3, (c >> 8 & 255) * 2 / 3, (c & 255) * 2 / 3);
        });
        Retoucher.Plan plan = study(in);
        Retoucher.Plan darkPlan = study(dark);
        double was = in.light(0, 0, 256, 256) - dark.light(0, 0, 256, 256);
        double is = 0;
        for (Look l : plan.looks(null)) {
            for (Look d : darkPlan.looks(null)) {
                if (d.number == l.number) {
                    is += (edit(plan, l, 1f, in, Space.SRGB).light(0, 0, 256, 256)
                            - edit(darkPlan, d, 1f, dark, Space.SRGB).light(0, 0, 256, 256))
                            / plan.looks(null).size();
                }
            }
        }
        assertTrue("a photo and its darker copy, apart by " + was + ", end up apart by " + is,
                is < 0.93 * was);
    }

    @Test
    public void looksThatWereChosenComeUpEarlier() throws Exception {
        Retoucher.Plan plan = study(Scenes.meadow(300, 225));
        List<Look> before = plan.looks(null);
        Look late = before.get(8);
        int[] liked = new int[Retoucher.get().looks()];
        liked[late.number] = 20;
        assertTrue(plan.looks(liked).indexOf(late) < 5);
        assertEquals(before.size(), plan.looks(liked).size());
        assertEquals(before, plan.looks(new int[0]));
    }

    @Test
    public void strengthGrowsFromNothing() throws Exception {
        Drawn in = Scenes.meadow(320, 240);
        Retoucher.Plan plan = study(in);
        for (Look look : all(plan)) {
            double none = change(in, edit(plan, look, 0f, in, Space.SRGB));
            double half = change(in, edit(plan, look, 0.5f, in, Space.SRGB));
            double full = change(in, edit(plan, look, 1f, in, Space.SRGB));
            assertEquals(0, none, 0);
            assertEquals(look.name, full / 2, half, 0.6);
        }
    }

    @Test
    public void facesHardlyGetDarker() throws Exception {
        for (int shade = 0; shade < 3; shade++) {
            final int s = 40 * shade;
            Drawn p = Scenes.portrait(320, 320);
            Drawn in = Scenes.draw(320, 320, (x, y) -> {
                int c = p.px[(y * 320 / 256) * 320 + x * 320 / 256];
                return Scenes.rgb((c >> 16 & 255) - s, (c >> 8 & 255) - s * 7 / 10, (c & 255) - s / 2);
            });
            Retoucher.Plan plan = study(in);
            for (Look look : all(plan)) {
                double was = in.light(112, 98, 144, 122);
                double is = edit(plan, look, 1f, in, Space.SRGB).light(112, 98, 144, 122);
                assertTrue("shade " + shade + ", " + look.name + ": " + was + " became " + is,
                        is > was - 9);
            }
        }
    }

    /** A head in front of an even sky must not get a halo. */
    @Test
    public void noGlowAroundADarkShape() throws Exception {
        Drawn in = Scenes.portrait(500, 500);
        Retoucher.Plan plan = study(in);
        for (Look look : all(plan)) {
            Drawn out = edit(plan, look, 1f, in, Space.SRGB);
            // Along a line through the sky above the ears, up to the hair.
            double far = out.light(4, 100, 12, 104) - in.light(4, 100, 12, 104);
            double near = out.light(56, 100, 64, 104) - in.light(56, 100, 64, 104);
            assertTrue(look.name + ": next to the head " + near + ", further away " + far,
                    Math.abs(near - far) < 7);
        }
    }

    @Test
    public void strongColoursDoNotTurnNeon() throws Exception {
        Drawn scene = Scenes.meadow(300, 225);
        Drawn in = Scenes.draw(300, 225, (x, y) -> x > 200 && y > 190 ? Scenes.rgb(225, 45, 48)
                : scene.px[(y * 225 / 256) * 300 + x * 300 / 256]);
        Retoucher.Plan plan = study(in);
        for (Look look : plan.looks(null)) {
            Drawn out = edit(plan, look, 1f, in, Space.SRGB);
            double green = out.mean(8, 220, 210, 250, 250);
            assertTrue(look.name + " keeps some green and blue in the red: " + green, green > 8);
        }
    }

    /** The plan made on the screen is used for the full-size copy. */
    @Test
    public void onePlanSuitsEverySize() throws Exception {
        Drawn small = Scenes.portrait(256, 256);
        Drawn large = Scenes.portrait(1024, 1024);
        Retoucher.Plan plan = study(small);
        for (Look look : all(plan)) {
            Drawn a = edit(plan, look, 1f, small, Space.SRGB);
            Drawn b = edit(plan, look, 1f, large, Space.SRGB);
            for (int y = 0; y < 256; y += 32) {
                for (int x = 0; x < 256; x += 32) {
                    assertEquals(look.name, a.light(x, y, x + 32, y + 32),
                            b.light(x, y, x + 32, y + 32), 1.5);
                }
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
        Retoucher.Plan plan = study(in);
        Drawn a = edit(plan, best(plan), 1f, in, Space.SRGB);
        Drawn b = edit(plan, best(plan), 1f, wide, Space.DISPLAY_P3);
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
        assertTrue("off by " + off / in.px.length / 3, off / in.px.length / 3 < 1.2);
    }

    @Test
    public void noToneIsTurnedRound() throws Exception {
        Drawn in = Scenes.draw(256, 64, (x, y) -> Scenes.rgb(x, x, x));
        Retoucher.Plan plan = study(Scenes.meadow(320, 240));
        for (Look look : all(plan)) {
            Drawn out = edit(plan, look, 1f, in, Space.SRGB);
            double before = -1;
            for (int x = 0; x < 256; x += 8) {
                double light = out.light(x, 0, x + 8, 256);
                assertTrue(look.name + " at " + x, light > before - 2);
                before = light;
            }
            assertTrue(look.name + " keeps black dark", out.light(0, 0, 2, 256) < 30);
            assertTrue(look.name + " keeps white bright", out.light(254, 0, 256, 256) > 225);
        }
    }

    @Test
    public void blackAndWhiteHasNoColour() throws Exception {
        Drawn in = Scenes.meadow(200, 150);
        Retoucher.Plan plan = study(in);
        Drawn out = edit(plan, plan.blackAndWhite(), 1f, in, Space.SRGB);
        for (int c : out.px) {
            assertTrue(Math.abs((c >> 16 & 255) - (c & 255)) < 9);
        }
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
            Retoucher.Plan plan = Retoucher.get().study(in, Space.SRGB, many);
            Retoucher.apply(plan, best(plan), 1f, in, Space.SRGB, many, other);
            assertArrayEquals(one.px, other.px);
        } finally {
            pool.shutdown();
        }
    }

    /** What is seen, with how many photos of such scenes; and the first four looks. */
    private static final String MATCHES = "[Field] 868 Warm Bold Vivid Cinema\n"
            + "[Desert, Sunset] 934 Bold Rich Cool Teal\n"
            + "[People] 902 Bold Bright Airy Moody\n";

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
