package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Agrees with the phone on what is white. The white balance a phone reports with its RAW frames is
 * not always all it does to its own pictures, and then lamp light comes out too yellow. What is
 * grey in the phone's picture of the same moment, as in the viewfinder, should be grey in ours.
 */
public final class LightColour {

    /** Largest correction, as a natural logarithm: about 1.5 times. */
    private static final double MOST = 0.4;
    /** Cells needed to judge by, out of 768. */
    private static final int ENOUGH = 25;

    private LightColour() {
    }

    /**
     * Corrects {@code info.gains}.
     *
     * @return the factors applied to red and blue, 1 for none
     */
    public static float[] match(RawInfo info, RawStamp raw, SameScene.Stamp phone) {
        int cells = raw.far.length;
        double[][] off = new double[2][cells];
        int n = 0;
        float[] m = info.matrix;
        for (int i = 0; i < cells; i++) {
            float y = phone.v[0][i];
            if (raw.lost[i] || raw.far[i] > 0.6 || y < 35 || y > 235) {
                continue;
            }
            float cb = phone.v[1][i];
            float cr = phone.v[2][i];
            if (Math.hypot(cb, cr) > 0.09 * y) {
                continue; // Coloured, by its own colour or the light's: no help.
            }
            double[] p = {linear(y + 1.402 * cr), linear(y - 0.344136 * cb - 0.714136 * cr),
                    linear(y + 1.772 * cb)};
            double[] o = new double[3];
            for (int k = 0; k < 9; k++) {
                o[k / 3] += m[k] * raw.colour[k % 3][i] * info.gains[k % 3];
            }
            if (Math.min(o[0], Math.min(o[1], o[2])) < 1e-4) {
                continue;
            }
            off[0][n] = Math.log(p[0] / p[1]) - Math.log(o[0] / o[1]);
            off[1][n++] = Math.log(p[2] / p[1]) - Math.log(o[2] / o[1]);
        }
        if (n < ENOUGH) {
            return new float[] {1f, 1f};
        }
        double red = middle(off[0], n);
        double blue = middle(off[1], n);
        // What red and blue on the sensor must change by, given how the matrix mixes them.
        double a = m[0] - m[3];
        double b = m[2] - m[5];
        double c = m[6] - m[3];
        double d = m[8] - m[5];
        double det = a * d - b * c;
        if (Math.abs(det) < 0.2) {
            return new float[] {1f, 1f};
        }
        double r = limit((red * d - b * blue) / det);
        double s = limit((a * blue - c * red) / det);
        float[] by = {(float) Math.exp(r), (float) Math.exp(s)};
        info.gains[0] *= by[0];
        info.gains[2] *= by[1];
        return by;
    }

    private static double middle(double[] v, int n) {
        double[] s = Arrays.copyOf(v, n);
        Arrays.sort(s);
        return s[n / 2];
    }

    private static double limit(double v) {
        return Math.max(-MOST, Math.min(MOST, v));
    }

    private static double linear(double v) {
        double s = Math.max(1, Math.min(255, v)) / 255;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
