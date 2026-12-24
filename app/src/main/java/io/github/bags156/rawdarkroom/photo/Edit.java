package io.github.bags156.rawdarkroom.photo;

/**
 * One edit, as 34 numbers. In this order:
 *
 * <ul>
 *   <li>5: how much lighter tones of lightness 10, 30, 50, 70 and 90 become;
 *   <li>4 for each of sky, person, plants, water and everything solid: lightness, contrast,
 *       colourfulness and hue;
 *   <li>2 for skin: lightness and warmth;
 *   <li>6: a tint, towards red and towards yellow, for shadows, middle tones and highlights;
 *   <li>1: colourfulness of everything.
 * </ul>
 */
final class Edit {

    static final int SIZE = 34;
    static final int AREA = 5;
    static final int SKIN = 25;
    static final int TINT = 27;
    static final int COLOUR = 33;
    /** Person's place among the areas. */
    static final int SKY = 0;
    static final int PERSON = 1;
    static final int PLANTS = 2;
    static final int WATER = 3;

    /** What the network calls 1, in steps of lightness, shares or radians. */
    private static final float[] UNIT = new float[SIZE];
    /** An edit is held back from the first size on, and never gets past the second. */
    private static final float[] HOLD = new float[SIZE];
    private static final float[] MOST = new float[SIZE];

    static {
        set(0, 6f, 3f, 6f);
        set(1, 9f, 7f, 11f);
        set(2, 9f, 8f, 15f);
        set(3, 9f, 8f, 15f);
        set(4, 6f, 8f, 13f);
        for (int k = 0; k < Eye.AREAS; k++) {
            set(AREA + 4 * k, 10f, 9f, 15f);
            set(AREA + 4 * k + 1, 0.35f, 0.32f, 0.5f);
            set(AREA + 4 * k + 2, 0.35f, 0.3f, 0.5f);
            set(AREA + 4 * k + 3, 0.16f, 0.2f, 0.35f);
        }
        set(SKIN, 10f, 9f, 14f);
        set(SKIN + 1, 2.5f, 2f, 3.5f);
        for (int k = 0; k < 6; k++) {
            set(TINT + k, k % 2 == 0 ? 2.5f : 3.5f, 2.5f, 5f);
        }
        set(COLOUR, 0.3f, 0.25f, 0.45f);
    }

    private static void set(int i, float unit, float hold, float most) {
        UNIT[i] = unit;
        HOLD[i] = hold;
        MOST[i] = most;
    }

    /** At full strength a face gets at least this much lighter. */
    private static final float FACE = 1.5f;

    private Edit() {
    }

    /**
     * The edit in real sizes.
     *
     * @param said   what the network said
     * @param amount how much of it to do; more than 1 does more than it said
     * @param skin   how light the skin in the picture is, 0..100, or -1 if there is none
     * @param full   how much of what faces are promised to do, 0..1
     */
    static float[] of(float[] said, float amount, float skin, float full) {
        float[] v = new float[SIZE];
        for (int i = 0; i < SIZE; i++) {
            v[i] = hold(said[i] * amount * UNIT[i], HOLD[i], MOST[i]);
        }
        if (skin >= 0f) {
            // A face may get lighter, never darker, and keeps its own colour.
            float change = new Curve(v).at(skin) - skin + v[AREA + 4 * PERSON] + v[SKIN];
            v[SKIN] += Math.max(0f, FACE * full - change);
            v[SKIN + 1] = Math.max(-0.75f, Math.min(1.25f, v[SKIN + 1]));
        }
        return v;
    }

    private static float hold(float v, float hold, float most) {
        float a = Math.abs(v);
        return a <= hold ? v : Math.signum(v)
                * (hold + (most - hold) * (float) Math.tanh((a - hold) / (most - hold)));
    }

    /** A smooth curve for lightness that keeps black and white, and never turns back. */
    static final class Curve {

        private static final float[] KNOTS = {0f, 10f, 30f, 50f, 70f, 90f, 100f};
        private static final int STEPS = 1024;

        private final float[] table = new float[STEPS + 2];

        Curve(float[] edit) {
            int n = KNOTS.length;
            float[] y = new float[n];
            float most = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                float v = KNOTS[i] + (i == 0 || i == n - 1 ? 0f : edit[i - 1]);
                most = Math.max(most, v + 0.8f * i);
                y[i] = most - 0.8f * i;
            }
            float[] slope = new float[n - 1];
            for (int i = 0; i + 1 < n; i++) {
                slope[i] = (y[i + 1] - y[i]) / (KNOTS[i + 1] - KNOTS[i]);
            }
            for (int k = 0; k < table.length; k++) {
                float x = Math.min(100f, k * 100f / STEPS);
                int i = 0;
                while (i < n - 2 && x > KNOTS[i + 1]) {
                    i++;
                }
                float h = KNOTS[i + 1] - KNOTS[i];
                float t = (x - KNOTS[i]) / h;
                float d0 = h * between(slope[Math.max(0, i - 1)], slope[i]);
                float d1 = h * between(slope[i], slope[Math.min(n - 2, i + 1)]);
                float t2 = t * t;
                float t3 = t2 * t;
                float v = (2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * d0
                        + (3 * t2 - 2 * t3) * y[i + 1] + (t3 - t2) * d1;
                table[k] = Math.max(0f, Math.min(100f, v));
            }
        }

        /** The slope where two pieces meet: their mean, unless the curve would swing back. */
        private static float between(float a, float b) {
            return Math.min((a + b) / 2, 3 * Math.min(a, b));
        }

        float at(float lightness) {
            float p = lightness * (STEPS / 100f);
            if (!(p > 0f)) {
                return table[0];
            }
            int i = (int) p;
            return i >= STEPS ? table[STEPS] : table[i] + (table[i + 1] - table[i]) * (p - i);
        }
    }
}
