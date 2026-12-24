package io.github.bags156.rawdarkroom.photo;

/** What the hand adds to a look: each number is 0 for nothing, and goes from -1 to 1. */
public final class Tune {

    public static final Tune NONE = new Tune(0f, 0f, 0f, 0f);

    final float light;
    final float contrast;
    final float warmth;
    final float colour;

    public Tune(float light, float contrast, float warmth, float colour) {
        this.light = limit(light);
        this.contrast = limit(contrast);
        this.warmth = limit(warmth);
        this.colour = limit(colour);
    }

    private static float limit(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    public boolean isNone() {
        return light == 0f && contrast == 0f && warmth == 0f && colour == 0f;
    }

    /**
     * A table of new lightness by old. Black and white stay where they are and the order of tones
     * is kept, so that nothing is cut off.
     */
    float[] tones(int steps, float fine) {
        float[] t = new float[steps];
        for (int i = 0; i < steps; i++) {
            float x = i / fine / 100f;
            float n = x + 0.88f * light * x * (1f - x);
            // Around the middle, an S or its opposite.
            float s = n * (1f - n) * (n - 0.5f);
            t[i] = 100f * Math.max(0f, Math.min(1f, n + (contrast > 0f ? 1.6f : 1.7f) * contrast * s));
        }
        return t;
    }

    @Override
    public String toString() {
        return isNone() ? "" : String.format(java.util.Locale.US,
                " tuned light %+.2f contrast %+.2f warmth %+.2f colour %+.2f",
                light, contrast, warmth, colour);
    }
}
