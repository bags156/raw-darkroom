package io.github.bags156.rawdarkroom.photo;

/**
 * The colour space of a photo, and the way from there to CIE Lab and back. Lab describes a colour
 * by its lightness (0..100) and by how red and how yellow it is, the way people see it.
 */
public enum Space {

    SRGB(0.412453, 0.357580, 0.180423, 0.212671, 0.715160, 0.072169, 0.019334, 0.119193, 0.950227),
    DISPLAY_P3(0.486571, 0.265668, 0.198217, 0.228975, 0.691739, 0.079287, 0.0, 0.045113, 1.043944);

    private static final int N = 4096;
    /** Display value 0..255 to light. */
    static final float[] LIGHT = new float[256];
    /** Light 0..1 to the scale Lab is built on, which follows the eye. */
    private static final float[] SEEN = new float[N + 2];
    /** Light 0..1, by its square root, to a display value 0..255. */
    private static final float[] SHOWN = new float[N + 2];

    static {
        for (int i = 0; i < 256; i++) {
            double v = i / 255.0;
            LIGHT[i] = (float) (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
        }
        for (int i = 0; i < N + 2; i++) {
            double t = i / (double) N;
            SEEN[i] = (float) (t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116);
            double v = t * t;
            SHOWN[i] = (float) (255 * (v <= 0.0031308 ? 12.92 * v
                    : 1.055 * Math.pow(v, 1 / 2.4) - 0.055));
        }
    }

    /** Red, green, blue light to X, Y, Z, where white is 1, 1, 1. Row by row. */
    final float[] toXyz = new float[9];
    final float[] fromXyz = new float[9];

    Space(double... m) {
        double[] a = new double[9];
        for (int r = 0; r < 3; r++) {
            double sum = m[3 * r] + m[3 * r + 1] + m[3 * r + 2];
            for (int c = 0; c < 3; c++) {
                a[3 * r + c] = m[3 * r + c] / sum;
            }
        }
        double det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6])
                + a[2] * (a[3] * a[7] - a[4] * a[6]);
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                int r1 = (c + 1) % 3;
                int r2 = (c + 2) % 3;
                int c1 = (r + 1) % 3;
                int c2 = (r + 2) % 3;
                toXyz[3 * r + c] = (float) a[3 * r + c];
                fromXyz[3 * r + c] = (float) ((a[3 * r1 + c1] * a[3 * r2 + c2]
                        - a[3 * r1 + c2] * a[3 * r2 + c1]) / det);
            }
        }
    }

    /** @param light 0..1 */
    static float seen(float light) {
        float p = light * N;
        int i = (int) p;
        return i >= N ? 1f : SEEN[i] + (SEEN[i + 1] - SEEN[i]) * (p - i);
    }

    /** Undoes {@link #seen}. */
    static float light(float seen) {
        return seen > 0.206893f ? seen * seen * seen : (seen - 16f / 116f) * (1f / 7.787f);
    }

    /** Light to a display value; both ends are cut off at 0 and 255. */
    static float shown(float light) {
        if (!(light > 0f)) {
            return 0f;
        }
        if (light >= 1f) {
            return 255f;
        }
        float p = (float) Math.sqrt(light) * N;
        int i = (int) p;
        return SHOWN[i] + (SHOWN[i + 1] - SHOWN[i]) * (p - i);
    }

    /** Display value 0..255, not necessarily whole, to light. */
    static float lightOf(float shown) {
        if (shown <= 0f) {
            return 0f;
        }
        if (shown >= 255f) {
            return 1f;
        }
        int i = (int) shown;
        return LIGHT[i] + (LIGHT[i + 1] - LIGHT[i]) * (shown - i);
    }

    /** Rewrites planes of red, green and blue display values as sRGB, without what does not fit. */
    void toSrgb(float[][] rgb) {
        if (this == SRGB) {
            return;
        }
        float[] m = toXyz;
        float[] n = SRGB.fromXyz;
        for (int i = 0; i < rgb[0].length; i++) {
            float r = lightOf(rgb[0][i]);
            float g = lightOf(rgb[1][i]);
            float b = lightOf(rgb[2][i]);
            float x = m[0] * r + m[1] * g + m[2] * b;
            float y = m[3] * r + m[4] * g + m[5] * b;
            float z = m[6] * r + m[7] * g + m[8] * b;
            for (int k = 0; k < 3; k++) {
                rgb[k][i] = shown(n[3 * k] * x + n[3 * k + 1] * y + n[3 * k + 2] * z);
            }
        }
    }

    /** Planes of sRGB display values 0..255 as planes of L, a and b. */
    static float[][] lab(float[][] rgb) {
        int size = rgb[0].length;
        float[][] lab = new float[3][size];
        float[] m = SRGB.toXyz;
        for (int i = 0; i < size; i++) {
            float r = lightOf(rgb[0][i]);
            float g = lightOf(rgb[1][i]);
            float b = lightOf(rgb[2][i]);
            float x = seen(m[0] * r + m[1] * g + m[2] * b);
            float y = seen(m[3] * r + m[4] * g + m[5] * b);
            float z = seen(m[6] * r + m[7] * g + m[8] * b);
            lab[0][i] = 116f * y - 16f;
            lab[1][i] = 500f * (x - y);
            lab[2][i] = 200f * (y - z);
        }
        return lab;
    }
}
