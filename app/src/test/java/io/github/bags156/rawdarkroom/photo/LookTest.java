package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class LookTest {

    private static final float[] LIGHT = {4, 10, 20, 32, 48, 63, 75, 88, 95};

    @Test
    public void everyHueBelongsSomewhereExactlyOnce() {
        for (int h = -180; h <= 720; h++) {
            float sum = 0f;
            for (int k = 0; k < Look.HUES.length; k++) {
                sum += Look.belongs(h, k);
            }
            assertEquals("hue " + h, 1f, sum, 1e-4f);
        }
        assertEquals(1f, Look.belongs(100, 2), 1e-6f);
    }

    @Test
    public void huesAreMeasuredWell() {
        for (int h = 0; h < 360; h++) {
            double r = Math.toRadians(h);
            float is = Look.hue((float) (30 * Math.cos(r)), (float) (30 * Math.sin(r)));
            float off = Math.abs(is - h);
            assertTrue(h + " became " + is, Math.min(off, 360 - off) < 0.4f);
        }
    }

    /** A look that a photo already has leaves it nearly alone, even turned up. */
    @Test
    public void whatIsThereAlreadyIsNotAddedAgain() {
        float[] goal = new float[Look.SIZE];
        for (int i = 0; i < Look.TINT; i++) {
            goal[i] = -10f;
        }
        Look fresh = new Look("dark", 0, goal, LIGHT, new float[Look.SIZE], false);
        float[] own = goal.clone();
        Look again = new Look("dark", 0, goal, LIGHT, own, false);
        int middle = (int) (48 * Look.FINE);
        float first = 48 - fresh.tone[middle];
        float second = 48 - again.tone[middle];
        assertTrue(first + " then " + second, first > 10 && second < 0.85f * first);
    }

    @Test
    public void anyGoalGivesAUsableLook() {
        Random random = new Random(5);
        for (int n = 0; n < 200; n++) {
            float[] goal = new float[Look.SIZE];
            float[] own = new float[Look.SIZE];
            for (int i = 0; i < Look.SIZE; i++) {
                goal[i] = (float) random.nextGaussian() * 20;
                own[i] = (float) random.nextGaussian() * 20;
            }
            Look l = new Look("wild", 0, goal, LIGHT, own, false);
            float before = -1f;
            for (float t : l.tone) {
                assertTrue(t >= before && t >= 0f && t <= 100f);
                before = t;
            }
            for (int h = 0; h <= Look.TURN; h++) {
                assertTrue(l.colour[h] > 0.5f && l.colour[h] < 1.6f);
                assertTrue(Math.abs(l.turn[h]) < 0.2f);
            }
        }
    }

    /** Darker, greyer and more tinted are all fine to choose, but not to suggest first. */
    @Test
    public void whatTakesFromThePhotoIsNotSuggestedFirst() {
        float[][] room = new float[3][1000];
        Random random = new Random(3);
        for (int i = 0; i < 1000; i++) {
            room[0][i] = 10 + 70 * random.nextFloat();
            room[1][i] = 4 + 8 * (random.nextFloat() - 0.5f);
            room[2][i] = 12 + 10 * (random.nextFloat() - 0.5f);
        }
        float[] none = new float[Look.SIZE];
        assertEquals(0f, Library.dull(new Look("same", 0, none, LIGHT, none, false), room, 0f, 0f), 0.05f);
        for (int kind = 0; kind < 3; kind++) {
            float[] goal = new float[Look.SIZE];
            for (int i = 0; i < Look.SIZE; i++) {
                if (kind == 0 && i < Look.TINT) {
                    goal[i] = -6f;
                } else if (kind == 1 && i >= Look.COLOUR && i < Look.HUE) {
                    goal[i] = -0.12f;
                } else if (kind == 2 && i >= Look.TINT && i < Look.COLOUR && (i - Look.TINT) % 2 == 1) {
                    goal[i] = 3f;
                }
            }
            float is = Library.dull(new Look("less", 0, goal, LIGHT, none, false), room, 0f, 0f);
            assertTrue("kind " + kind + ": " + is, is > 0.4f);
        }
    }

    /** Trees at dusk must not turn into black shapes. */
    @Test
    public void naturalLooksKeepTheShadows() {
        float[] dusk = {1f, 5f, 9f, 14f, 24f, 60f, 75f, 82f, 86f};
        float[] goal = new float[Look.SIZE];
        java.util.Arrays.fill(goal, 0, 5, -8f);
        Look style = new Look("style", 0, goal, dusk, new float[Look.SIZE], false);
        Look natural = new Look("natural", 0, goal, dusk, new float[Look.SIZE], true);
        for (int x = 5; x <= 24; x++) {
            float y = natural.tone[(int) (x * Look.FINE)];
            assertTrue(x + " became " + y, y > x - 1f);
            assertTrue(style.tone[(int) (x * Look.FINE)] < y);
        }
        assertEquals("black stays black", 0f, natural.tone[0], 1.5f);
    }

    @Test
    public void naturalLooksKeepTheWhites() {
        float[] goal = new float[Look.SIZE];
        java.util.Arrays.fill(goal, 0, Look.SHARES.length, 10f);
        float[] wall = {5f, 10f, 20f, 32f, 50f, 79f, 83f, 86f, 92f};
        Look bright = new Look("bright", 0, goal, wall, new float[Look.SIZE], true);
        assertTrue(tone(bright, 50) > 55f);
        assertTrue("a white wall burns out: " + tone(bright, 84), tone(bright, 84) < 94f);

        java.util.Arrays.fill(goal, 0, Look.SHARES.length, -10f);
        float[] snow = {20f, 32f, 50f, 76f, 93f, 95f, 96f, 96f, 97f};
        Look rich = new Look("rich", 0, goal, snow, new float[Look.SIZE], true);
        assertTrue(tone(rich, 50) < 45f);
        assertTrue("snow turns grey: " + tone(rich, 95), tone(rich, 95) > 92f);
    }

    @Test
    public void aBlackPictureStaysBlack() {
        float[] goal = new float[Look.SIZE];
        java.util.Arrays.fill(goal, 0, Look.SHARES.length, 8f);
        float[] stage = {0f, 0f, 0f, 0f, 1f, 1f, 2f, 18f, 36f};
        Look look = new Look("bright", 0, goal, stage, new float[Look.SIZE], true);
        assertEquals(2f, tone(look, 2), 1.5f);
    }

    private static float tone(Look look, int lightness) {
        return look.tone[(int) (lightness * Look.FINE)];
    }
}
