package io.github.bags156.rawdarkroom.photo;

/**
 * One look, worked out for one photo: how to get from the way this photo is toned to the way
 * photographers tone photos like it in this style. The same look is a different edit for every
 * photo, because it depends on where the photo is now.
 */
public final class Look {

    /** Shares of the picture at which its lightness is measured. */
    static final double[] SHARES = {0.01, 0.05, 0.15, 0.3, 0.5, 0.7, 0.85, 0.95, 0.99};
    /** Families of colours, by their hue in degrees: red, orange, yellow, green, blue, purple. */
    static final float[] HUES = {25, 60, 100, 145, 245, 320};
    private static final int BLUE = 4;
    /** The place of the middle in {@link #SHARES}. */
    private static final int MIDDLE = 4;
    /** Tone, tint (two numbers for each of three zones), and colourfulness and hue of the families. */
    static final int SIZE = 27;
    static final int TINT = 9;
    static final int COLOUR = 15;
    static final int HUE = 21;

    /** Looks are averages of many photos, which makes them tame. This brings them back. */
    private static final float GAIN = 1.5f;
    /**
     * How dark the darkest parts of a photo may get at each of {@link #SHARES}, up to the middle.
     * What is darker than that already is not darkened further. Otherwise trees at dusk turn into
     * black shapes.
     */
    private static final float[] DARKEST = {2.5f, 6f, 11f, 18f, 27f};
    /** What an evening photo is lifted towards at the same shares, a part of the way. */
    private static final float[] EVENING = {0f, 5f, 13f, 22f, 33f};
    /** How light the lightest parts may get from the middle up. White walls keep their texture. */
    private static final float[] LIGHTEST = {78f, 87f, 91.5f, 95.5f, 98f};
    /** A white background may only get this much darker, as a part of what it is from {@link #WHITE}. */
    private static final float WHITER = 0.45f;
    private static final float WHITE = 98f;
    /** Steps of lightness and of hue in the tables. */
    static final float FINE = 8f;
    static final int TURN = 360;

    public final String name;
    /** Its place in the library, the same for every photo. */
    final int number;
    final boolean mono;
    /** How much more a place stands out from what is around it: depth without darker shadows. */
    float depth;
    /** By lightness: the new lightness, and tints towards red and yellow. */
    final float[] tone = new float[(int) (100 * FINE) + 2];
    final float[] red = new float[tone.length];
    final float[] yellow = new float[tone.length];
    /** By hue in degrees: a factor for colourfulness, and a turn in radians. */
    final float[] colour = new float[TURN + 1];
    final float[] turn = new float[TURN + 1];

    /** Black and white. */
    Look(String name, int number) {
        this.name = name;
        this.number = number;
        mono = true;
    }

    /**
     * @param goal  what the look is, see {@link #SIZE}
     * @param light how light the photo is at each of {@link #SHARES}
     * @param own   how the photo differs already from what its content explains, like {@code goal}
     * @param natural whether to keep the dark parts of the photo readable; a style may be dark
     */
    Look(String name, int number, float[] goal, float[] light, float[] own, boolean natural) {
        this.name = name;
        this.number = number;
        mono = false;
        tone(goal, light, own, natural);

        float[] shift = new float[6];
        final float[] weight = {1f, 0.9f, 0.55f};
        for (int i = 0; i < 6; i++) {
            float v = 0.8f * GAIN * goal[TINT + i] - 0.35f * own[TINT + i];
            shift[i] = clamp(v, -5f, 5f) * weight[i / 2];
        }
        for (int i = 0; i < tone.length; i++) {
            float n = i / FINE;
            float dark = clamp(1f - n / 45f, 0f, 1f);
            float mid = 1f - Math.min(1f, Math.abs((n - 50f) / 40f));
            float bright = clamp((n - 55f) / 40f, 0f, 1f);
            float k = clamp(n / 10f, 0f, 1f) * clamp((102f - n) / 8f, 0f, 1f)
                    / (dark + mid + bright + 1e-6f);
            red[i] = k * (dark * shift[0] + mid * shift[2] + bright * shift[4]);
            yellow[i] = k * (dark * shift[1] + mid * shift[3] + bright * shift[5]);
        }

        float[] more = new float[HUES.length];
        float[] turned = new float[HUES.length];
        for (int h = 0; h < HUES.length; h++) {
            // Pale colours get help on the way. Strong ones are what the photo is about, and stay,
            // unless the look itself is a pale one.
            more[h] = (float) Math.exp(clamp(2.4f * goal[COLOUR + h] * GAIN / 1.25f
                    - 0.35f * clamp(own[COLOUR + h], -1f, 0.15f), -0.6f, 0.4f));
            // A blue sky may turn towards teal, but not towards purple.
            turned[h] = clamp(GAIN * goal[HUE + h] - 0.3f * own[HUE + h], -10f, h == BLUE ? 1f : 10f);
        }
        for (int i = 0; i <= TURN; i++) {
            for (int h = 0; h < HUES.length; h++) {
                float w = belongs(i, h);
                colour[i] += w * more[h];
                turn[i] += w * (float) Math.toRadians(turned[h]);
            }
        }
    }

    private void tone(float[] goal, float[] light, float[] own, boolean natural) {
        float[] steps = new float[SHARES.length];
        for (int p = 0; p < steps.length; p++) {
            steps[p] = clamp(GAIN * goal[p] - 0.55f * own[p], -16f, 16f);
            if (p < DARKEST.length) {
                float least = Math.min(0f, (natural ? 1f : 0.6f) * DARKEST[p] - light[p]);
                steps[p] = Math.max(steps[p], least);
                if (natural) {
                    steps[p] = Math.max(steps[p], clamp(0.6f * (EVENING[p] - light[p]), least, 8f));
                }
            }
            int up = p - (SHARES.length - LIGHTEST.length);
            if (natural && up >= 0) {
                steps[p] = Math.min(steps[p], Math.max(0f, LIGHTEST[up] - light[p]));
                steps[p] = Math.max(steps[p], Math.min(0f, WHITER * (light[p] - WHITE)));
            }
        }
        // In a picture that is nearly all black, more light would only show blotches.
        float black = clamp(light[MIDDLE] / 8f, 0f, 1f);
        float[] y = new float[101];
        float most = Float.NEGATIVE_INFINITY;
        for (int x = 0; x <= 100; x++) {
            double sum = 0;
            double all = 0;
            for (int p = 0; p < SHARES.length; p++) {
                double far = (x - light[p]) / 11;
                double w = Math.exp(-0.5 * far * far) + 1e-9;
                sum += w * steps[p];
                all += w;
            }
            double change = sum / all * Math.pow(clamp((100 - x) / 12f, 0f, 1f), 0.7);
            if (x < 12) {
                change *= 0.55 + 0.45 * x / 12;
            }
            if (natural && x < 9 && change > 0) {
                change *= black * (0.25 + 0.75 * x / 9); // Black stays black.
            }
            if (x < 10 && change < 0) {
                change *= x / 10.0;
            }
            // Never flatter than this, so that nothing is lost.
            most = Math.max(most, (float) (x + change) - 0.35f * x);
            y[x] = clamp(most + 0.35f * x, 0f, 100f);
        }
        for (int i = 0; i < tone.length; i++) {
            float p = Math.min(100f, i / FINE);
            int k = Math.min(99, (int) p);
            tone[i] = y[k] + (y[k + 1] - y[k]) * (p - k);
        }
    }

    /** Takes a tint towards red out of what is neither black nor white. */
    void lessRed(float steps) {
        for (int i = 0; i < red.length; i++) {
            float n = i / FINE;
            red[i] -= steps * clamp(n / 20f, 0f, 1f) * clamp((101f - n) / 10f, 0f, 1f);
        }
    }

    /** How much a hue belongs to a family: all at its centre, nothing at its neighbours'. */
    static float belongs(float hue, int family) {
        float before = family == 0 ? HUES[HUES.length - 1] - 360f : HUES[family - 1];
        float after = family == HUES.length - 1 ? HUES[0] + 360f : HUES[family + 1];
        float h = (hue - HUES[0]) % 360f;
        h = (h < 0f ? h + 360f : h) + HUES[0];
        float d = h - HUES[family];
        if (d > 180f) {
            d -= 360f;
        }
        return clamp(d < 0f ? 1f + d / (HUES[family] - before) : 1f - d / (after - HUES[family]),
                0f, 1f);
    }

    /** The hue of a colour in degrees, 0 to 360, to about a tenth of a degree. */
    static float hue(float a, float b) {
        float x = Math.abs(a);
        float y = Math.abs(b);
        float t = Math.min(x, y) / (Math.max(x, y) + 1e-9f);
        float s = t * t;
        float r = (((-0.0464964749f * s + 0.15931422f) * s - 0.327622764f) * s + 1f) * t * 57.29578f;
        if (y > x) {
            r = 90f - r;
        }
        if (a < 0f) {
            r = 180f - r;
        }
        return b < 0f ? 360f - r : r;
    }

    private static float clamp(float v, float from, float to) {
        return Math.max(from, Math.min(to, v));
    }
}
