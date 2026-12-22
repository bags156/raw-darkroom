package io.github.bags156.rawdarkroom.photo;

/** The sRGB curve on a 0..255 scale, continued smoothly past white, with fast tables. */
final class Curves {

    /** Brightest value handled: 16x white, or about 850 on the 0..255 scale. */
    static final float MAX_LINEAR = 16f;
    private static final int N = 8192;
    static final float MAX_ENCODED = (float) (255.0 * encodeExact(MAX_LINEAR));

    private static final float[] TO_LINEAR = new float[N + 2];
    /** log2 of the linear value, floored near black. */
    private static final float[] TO_STOPS = new float[N + 2];
    /** Indexed by the square root, which spreads precision like the eye does. */
    private static final float[] TO_ENCODED = new float[N + 2];
    private static final float LINEAR_STEP = N / MAX_ENCODED;
    private static final float ENCODED_STEP = N / (float) Math.sqrt(MAX_LINEAR);

    static {
        for (int i = 0; i <= N + 1; i++) {
            TO_LINEAR[i] = (float) decodeExact(i / (double) LINEAR_STEP / 255.0);
            TO_STOPS[i] = (float) (Math.log(Math.max(5e-4, TO_LINEAR[i])) / Math.log(2));
            double r = i / (double) ENCODED_STEP;
            TO_ENCODED[i] = (float) (255.0 * encodeExact(r * r));
        }
    }

    /** The table behind {@link #encoded}, its steps per square root of light, and its end. */
    static float[] encodedTable() {
        return TO_ENCODED;
    }

    static float encodedStep() {
        return ENCODED_STEP;
    }

    private Curves() {
    }

    static double decodeExact(double v) {
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    static double encodeExact(double v) {
        return v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055;
    }

    /** 0..255 (and beyond) to linear light, 1 = white. */
    static float linear(float encoded) {
        float p = encoded * LINEAR_STEP;
        if (!(p > 0f)) {
            return 0f;
        }
        if (p >= N) {
            return MAX_LINEAR;
        }
        int i = (int) p;
        return TO_LINEAR[i] + (TO_LINEAR[i + 1] - TO_LINEAR[i]) * (p - i);
    }

    /** 0..255 (and beyond) to stops relative to white; about -11 for black. */
    static float stops(float encoded) {
        float p = encoded * LINEAR_STEP;
        if (!(p > 0f)) {
            return TO_STOPS[0];
        }
        if (p >= N) {
            return TO_STOPS[N];
        }
        int i = (int) p;
        return TO_STOPS[i] + (TO_STOPS[i + 1] - TO_STOPS[i]) * (p - i);
    }

    /** Linear light to 0..255 (and beyond). */
    static float encoded(float linear) {
        if (!(linear > 0f)) {
            return 0f;
        }
        float p = (float) Math.sqrt(linear) * ENCODED_STEP;
        if (p >= N) {
            return MAX_ENCODED;
        }
        int i = (int) p;
        return TO_ENCODED[i] + (TO_ENCODED[i + 1] - TO_ENCODED[i]) * (p - i);
    }

    /** An encoded value after multiplying its light by {@code gain}. */
    static float extend(float encoded, float gain) {
        return encoded(linear(encoded) * gain);
    }
}
