package io.github.bags156.rawdarkroom.photo;

/**
 * Finds the matrix that turns a sensor's white-balanced colours into screen colours, from what a
 * phone says about its sensor. Phones say this in up to three places, and some fill a few of them
 * with stand-ins that would leave colours pale, so each is checked before it is believed.
 */
public final class RawColour {

    /** Row by row, sensor to linear sRGB; every row adds up to 1, so grey stays grey. */
    public final double[] matrix;
    /** Where it came from, for reports. */
    public final String source;

    private RawColour(double[] matrix, String source) {
        this.matrix = matrix;
        this.source = source;
    }

    private static final double[] XYZ_TO_SRGB = {
        3.2404542, -1.5371385, -0.4985314,
        -0.9692660, 1.8760108, 0.0415560,
        0.0556434, -0.2040259, 1.0572252};
    private static final double[] D50_TO_SRGB = {
        3.1338561, -1.6168667, -0.4906146,
        -0.9787684, 1.9161415, 0.0334540,
        0.0719453, -0.2289914, 1.4052427};
    private static final double[] BRADFORD = {
        0.8951, 0.2664, -0.1614,
        -0.7502, 1.7135, 0.0367,
        0.0389, -0.0685, 1.0296};
    private static final double[] D65 = {0.95047, 1, 1.08883};

    /**
     * @param toSensor XYZ to sensor colours, measured in two kinds of light; entries may be null
     * @param forward  white-balanced sensor colours to XYZ (D50), likewise
     * @param lights   the two kinds of light, as Android and DNG number them
     * @param used     what the phone itself used for this picture, or null
     * @param gains    white balance of this picture: red, green, blue
     * @return null if nothing usable was given
     */
    public static RawColour find(double[][] toSensor, double[][] forward, int[] lights,
            double[] used, float[] gains) {
        double[] a = fromSensor(toSensor[0], white(lights[0]));
        double[] b = fromSensor(toSensor[1], white(lights[1]));
        double t = share(toSensor, lights, gains);
        double[] f = level(times(D50_TO_SRGB, blend(forward[0], forward[1], t)));
        double[] m = level(blend(a, b, t));
        double[] u = level(used);
        boolean plainF = isSane(f) && isStandIn(f);
        boolean plainM = isSane(m) && isStandIn(m);
        if (isSane(f) && !plainF) {
            return new RawColour(f, "forward matrix");
        }
        if (isSane(m) && !plainM) {
            return new RawColour(m, "colour matrix");
        }
        if (isSane(u) && !isStandIn(u)) {
            return new RawColour(u, "phone's transform");
        }
        // A sensor that really sees like a screen only exists in emulators, which say so twice.
        return plainF && plainM ? new RawColour(f, "screen-like sensor") : null;
    }

    /** From the direction XYZ to sensor: undone, with the light's white becoming white. */
    private static double[] fromSensor(double[] toSensor, double[] white) {
        double[] back = inverse(toSensor);
        if (back == null) {
            return null;
        }
        double[] neutral = apply(toSensor, white);
        double[] cone = apply(BRADFORD, white);
        double[] want = apply(BRADFORD, D65);
        double[] adapt = {want[0] / cone[0], 0, 0, 0, want[1] / cone[1], 0, 0, 0, want[2] / cone[2]};
        double[] toD65 = times(inverse(BRADFORD), times(adapt, BRADFORD));
        double[] balanced = {neutral[0], 0, 0, 0, neutral[1], 0, 0, 0, neutral[2]};
        return times(XYZ_TO_SRGB, times(toD65, times(back, balanced)));
    }

    /** How much the second light counts, judged by the white balance it would have needed. */
    private static double share(double[][] toSensor, int[] lights, float[] gains) {
        double now = Math.log(gains[2] / gains[0]);
        double first = isWarm(lights[0]) ? 0.75 : -0.35;
        double second = isWarm(lights[1]) ? 0.75 : -0.35;
        if (toSensor[0] != null && toSensor[1] != null) {
            double[] a = apply(toSensor[0], white(lights[0]));
            double[] b = apply(toSensor[1], white(lights[1]));
            if (a[0] > 0 && a[2] > 0 && b[0] > 0 && b[2] > 0) {
                first = Math.log(a[0] / a[2]);
                second = Math.log(b[0] / b[2]);
            }
        }
        return Math.abs(second - first) < 0.05 ? 0.5
                : Math.max(0, Math.min(1, (now - first) / (second - first)));
    }

    private static boolean isWarm(int light) {
        return light == 17 || light == 3 || light == 24;
    }

    private static double[] white(int light) {
        switch (light) {
            case 3:
            case 17:
            case 24:
                return new double[] {1.09850, 1, 0.35585}; // Lamp light.
            case 18:
                return new double[] {0.99072, 1, 0.85223};
            case 20:
                return new double[] {0.95682, 1, 0.92149};
            case 22:
                return new double[] {0.94972, 1, 1.22638};
            case 23:
                return new double[] {0.96422, 1, 0.82521};
            case 2:
            case 14:
                return new double[] {0.99186, 1, 0.67393}; // Fluorescent.
            default:
                return D65;
        }
    }

    /** No real sensor separates colours like a screen; such a matrix was never measured. */
    private static boolean isStandIn(double[] m) {
        double off = 0;
        for (int i = 0; i < 9; i++) {
            off += i % 4 == 0 ? 0 : Math.abs(m[i]);
        }
        return off < 0.25;
    }

    /** Every colour must mostly come from itself. */
    private static boolean isSane(double[] m) {
        if (m == null) {
            return false;
        }
        for (double v : m) {
            if (Double.isNaN(v) || Math.abs(v) > 4) {
                return false;
            }
        }
        return m[0] > 0.8 && m[4] > 0.8 && m[8] > 0.8;
    }

    private static double[] blend(double[] a, double[] b, double t) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        double[] m = new double[9];
        for (int i = 0; i < 9; i++) {
            m[i] = (1 - t) * a[i] + t * b[i];
        }
        return m;
    }

    private static double[] level(double[] m) {
        if (m == null) {
            return null;
        }
        double[] out = new double[9];
        for (int r = 0; r < 3; r++) {
            double s = m[3 * r] + m[3 * r + 1] + m[3 * r + 2];
            if (!(s > 0.3)) {
                return null;
            }
            for (int k = 0; k < 3; k++) {
                out[3 * r + k] = m[3 * r + k] / s;
            }
        }
        return out;
    }

    static double[] times(double[] a, double[] b) {
        if (a == null || b == null) {
            return null;
        }
        double[] m = new double[9];
        for (int i = 0; i < 9; i++) {
            for (int k = 0; k < 3; k++) {
                m[i] += a[i / 3 * 3 + k] * b[k * 3 + i % 3];
            }
        }
        return m;
    }

    private static double[] apply(double[] m, double[] v) {
        double[] out = new double[3];
        for (int i = 0; i < 9; i++) {
            out[i / 3] += m[i] * v[i % 3];
        }
        return out;
    }

    static double[] inverse(double[] m) {
        if (m == null) {
            return null;
        }
        double[] r = new double[9];
        for (int i = 0; i < 9; i++) {
            int a = (i % 3 + 1) % 3;
            int b = (i % 3 + 2) % 3;
            int c = (i / 3 + 1) % 3;
            int d = (i / 3 + 2) % 3;
            r[i] = m[a * 3 + c] * m[b * 3 + d] - m[a * 3 + d] * m[b * 3 + c];
        }
        double det = m[0] * r[0] + m[1] * r[3] + m[2] * r[6];
        if (Math.abs(det) < 1e-9) {
            return null;
        }
        for (int i = 0; i < 9; i++) {
            r[i] /= det;
        }
        return r;
    }
}
