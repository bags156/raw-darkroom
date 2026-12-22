package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Lenses darken towards the corners, and tint them a little. Phones normally say by how much, but
 * not all of them do, and some are wrong: a OnePlus 15 left more than two stops uncorrected. So
 * whatever the phone says, a RAW frame is compared with the phone's own picture of the same
 * moment, where the corners have been corrected. Things that look equally bright there should be
 * equally bright in the RAW frame, wherever they are in the picture, and what is grey there should
 * be grey.
 */
public final class Falloff {

    private static final int KNOTS = 9;
    /** Unknowns: the phone's tone curve at each knot, then two for the falloff. */
    private static final int N = KNOTS + 2;
    /** No phone lens loses more than this in the corners (natural log of the gain). */
    private static final double MOST = Math.log(6);
    /** Nor is any tinted more than this there. */
    private static final double MOST_TINT = 0.35;
    /** Less than this is left alone if the phone gave figures of its own. */
    private static final double TRIFLE = 0.06;
    private static final int GRID_X = 17;
    private static final int GRID_Y = 13;

    /** Gain in the corners as the phone had it and as it turned out, 1 for none. */
    public final float stated;
    public final float found;
    /** Whether the picture showed it; otherwise it is the phone's word or a typical lens. */
    public final boolean measured;

    private Falloff(float stated, float found, boolean measured) {
        this.stated = stated;
        this.found = found;
        this.measured = measured;
    }

    /**
     * Completes {@code info.shading}, and applies it to {@code raw}.
     *
     * @param known false if the phone gave no figures at all
     */
    public static Falloff fit(RawInfo info, RawStamp raw, SameScene.Stamp phone, boolean known) {
        float stated = corner(info);
        raw.shade(info);
        double[] light = light(info, raw, phone);
        boolean measured = light != null;
        if (light == null) {
            light = known ? new double[2] : new double[] {0.5, 0};
        } else if (known && Math.abs(light[0] + light[1]) < TRIFLE
                && Math.abs(light[0] / 2 + light[1] / 4) < TRIFLE) {
            light = new double[2];
        }
        double[] tint = tint(info, raw, phone);
        if (info.shading == null) {
            info.shadingCols = GRID_X;
            info.shadingRows = GRID_Y;
            info.shading = new float[GRID_X * GRID_Y * 4];
            Arrays.fill(info.shading, 1f);
        }
        RawInfo rest = new RawInfo();
        rest.cfa = info.cfa;
        rest.shadingCols = info.shadingCols;
        rest.shadingRows = info.shadingRows;
        rest.shading = new float[info.shading.length];
        double ratio = info.height / (double) info.width;
        for (int y = 0; y < info.shadingRows; y++) {
            for (int x = 0; x < info.shadingCols; x++) {
                double u = x / (info.shadingCols - 1.0) - 0.5;
                double w = y / (info.shadingRows - 1.0) - 0.5;
                double d = (u * u + w * w * ratio * ratio) * 4 / (1 + ratio * ratio);
                double all = Math.max(-MOST, Math.min(MOST, light[0] * d + light[1] * d * d));
                for (int k = 0; k < 4; k++) {
                    int c = info.cfa[k];
                    int i = (y * info.shadingCols + x) * 4 + k;
                    double was = info.shading[i];
                    // Corners are never darkened below what the sensor saw.
                    double is = Math.max(1, Math.min(16, was * Math.exp(all)))
                            * Math.exp(c == 1 ? 0 : tint[c / 2] * d);
                    rest.shading[i] = (float) (is / was);
                    info.shading[i] = (float) is;
                }
            }
        }
        raw.shade(rest);
        return new Falloff(stated, corner(info), measured);
    }

    private static float corner(RawInfo info) {
        float g = 0f;
        for (int k = 0; k < 4; k++) {
            g += 0.0625f * (info.shade(k, 0, 0) + info.shade(k, 1, 0) + info.shade(k, 0, 1)
                    + info.shade(k, 1, 1));
        }
        return g;
    }

    /** What brightness still lacks: a * far + b * far^2, or null if it cannot be told. */
    private static double[] light(RawInfo info, RawStamp raw, SameScene.Stamp phone) {
        int cells = raw.far.length;
        double[] tone = new double[cells];
        double[] seen = new double[cells];
        double[] far = new double[cells];
        int n = 0;
        for (int i = 0; i < cells; i++) {
            double p = phone.v[0][i];
            double q = 0.25 * (raw.colour[0][i] * info.gains[0] + 2 * raw.colour[1][i] * info.gains[1]
                    + raw.colour[2][i] * info.gains[2]);
            if (raw.lost[i] || p < 14 || p > 235 || q < 1e-4) {
                continue;
            }
            tone[n] = Math.log(p);
            seen[n] = Math.log(q);
            far[n++] = raw.far[i];
        }
        return n < 150 ? null : solve(tone, seen, far, n);
    }

    /**
     * How much red and blue still change against green towards the corners, as a * far each. Goes
     * by things that are nearly grey in the phone's picture.
     */
    private static double[] tint(RawInfo info, RawStamp raw, SameScene.Stamp phone) {
        double[] m = new double[9];
        for (int i = 0; i < 9; i++) {
            m[i] = info.matrix[i];
        }
        double[] back = RawColour.inverse(m);
        int cells = raw.far.length;
        double[][] off = new double[2][cells];
        double[] far = new double[cells];
        int n = 0;
        for (int i = 0; i < cells && back != null; i++) {
            float y = phone.v[0][i];
            float cb = phone.v[1][i];
            float cr = phone.v[2][i];
            if (raw.lost[i] || y < 40 || y > 235 || Math.hypot(cb, cr) > 0.12 * y) {
                continue;
            }
            double[] p = {LightColour.linear(y + 1.402 * cr),
                    LightColour.linear(y - 0.344136 * cb - 0.714136 * cr),
                    LightColour.linear(y + 1.772 * cb)};
            double[] want = new double[3];
            for (int k = 0; k < 9; k++) {
                want[k / 3] += back[k] * p[k % 3];
            }
            double green = raw.colour[1][i] * info.gains[1];
            double red = raw.colour[0][i] * info.gains[0];
            double blue = raw.colour[2][i] * info.gains[2];
            if (Math.min(green, Math.min(red, blue)) < 1e-4
                    || Math.min(want[0], Math.min(want[1], want[2])) < 1e-4) {
                continue;
            }
            off[0][n] = Math.log(want[0] / want[1]) - Math.log(red / green);
            off[1][n] = Math.log(want[2] / want[1]) - Math.log(blue / green);
            far[n++] = raw.far[i];
        }
        double[] out = new double[2];
        for (int c = 0; c < 2 && n >= 80; c++) {
            out[c] = Math.max(-MOST_TINT, Math.min(MOST_TINT, slope(far, off[c], n)));
        }
        return out;
    }

    /** Slope of a straight line through the points, going by those that agree. */
    private static double slope(double[] x, double[] y, int n) {
        double a = 0;
        double[] sorted = Arrays.copyOf(y, n);
        Arrays.sort(sorted);
        double b = sorted[n / 2];
        double[] sizes = new double[n];
        for (int round = 0; round < 10; round++) {
            for (int i = 0; i < n; i++) {
                sizes[i] = Math.abs(y[i] - a * x[i] - b);
            }
            double[] order = sizes.clone();
            Arrays.sort(order);
            double usual = Math.max(0.01, 1.48 * order[n / 2]);
            double s = 0;
            double sx = 0;
            double sy = 0;
            double sxx = 0;
            double sxy = 0;
            for (int i = 0; i < n; i++) {
                double e = sizes[i] / (2 * usual);
                double w = 1 / ((1 + e * e) * (1 + e * e));
                s += w;
                sx += w * x[i];
                sy += w * y[i];
                sxx += w * x[i] * x[i];
                sxy += w * x[i] * y[i];
            }
            // Without a spread of distances there is no slope to be seen.
            double det = (sxx + 0.004 * n) * s - sx * sx;
            a = (sxy * s - sx * sy) / det;
            b = (sy - a * sx) / s;
        }
        return a;
    }

    /** Least squares for seen = curve(tone) - a * far - b * far^2, ignoring what does not fit. */
    private static double[] solve(double[] tone, double[] seen, double[] far, int n) {
        double low = Double.MAX_VALUE;
        double high = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            low = Math.min(low, tone[i]);
            high = Math.max(high, tone[i]);
        }
        double step = Math.max(0.05, (high - low) / (KNOTS - 1));
        double[] x = null;
        double[] off = new double[n];
        double usual = 1;
        for (int round = 0; round < 6; round++) {
            double[][] m = new double[N][N + 1];
            for (int i = 0; i < n; i++) {
                double[] row = row(tone[i], far[i], low, step);
                double w = 1;
                if (x != null) {
                    double e = off[i] / (2 * usual);
                    w = 1 / (1 + e * e * e * e);
                }
                for (int j = 0; j < N; j++) {
                    for (int k = 0; k < N; k++) {
                        m[j][k] += w * row[j] * row[k];
                    }
                    m[j][N] += w * row[j] * seen[i];
                }
            }
            // The curve bends gently, and the falloff is small unless the picture says otherwise.
            for (int k = 1; k < KNOTS - 1; k++) {
                double[] bend = new double[N];
                bend[k - 1] = 1;
                bend[k] = -2;
                bend[k + 1] = 1;
                for (int i = k - 1; i <= k + 1; i++) {
                    for (int j = k - 1; j <= k + 1; j++) {
                        m[i][j] += 0.02 * n * bend[i] * bend[j];
                    }
                }
            }
            m[KNOTS][KNOTS] += 1e-3 * n;
            m[KNOTS + 1][KNOTS + 1] += 4e-3 * n;
            x = eliminate(m);
            if (x == null) {
                return null;
            }
            double[] sizes = new double[n];
            for (int i = 0; i < n; i++) {
                double[] row = row(tone[i], far[i], low, step);
                double s = 0;
                for (int j = 0; j < N; j++) {
                    s += row[j] * x[j];
                }
                off[i] = seen[i] - s;
                sizes[i] = Math.abs(off[i]);
            }
            Arrays.sort(sizes);
            usual = Math.max(0.01, 1.48 * sizes[n / 2]);
        }
        double a = x[KNOTS];
        double b = x[KNOTS + 1];
        return usual > 0.4 || a + b < -0.5 || a + b > MOST * 1.2 ? null : new double[] {a, b};
    }

    private static double[] row(double tone, double far, double low, double step) {
        double[] r = new double[N];
        double at = Math.min(KNOTS - 1.001, (tone - low) / step);
        int k = (int) at;
        r[k] = 1 - (at - k);
        r[k + 1] = at - k;
        r[KNOTS] = -far;
        r[KNOTS + 1] = -far * far;
        return r;
    }

    private static double[] eliminate(double[][] m) {
        for (int c = 0; c < N; c++) {
            int best = c;
            for (int r = c + 1; r < N; r++) {
                best = Math.abs(m[r][c]) > Math.abs(m[best][c]) ? r : best;
            }
            double[] t = m[c];
            m[c] = m[best];
            m[best] = t;
            if (Math.abs(m[c][c]) < 1e-9) {
                return null;
            }
            for (int r = 0; r < N; r++) {
                double f = r == c ? 0 : m[r][c] / m[c][c];
                for (int k = c; f != 0 && k <= N; k++) {
                    m[r][k] -= f * m[c][k];
                }
            }
        }
        double[] x = new double[N];
        for (int i = 0; i < N; i++) {
            x[i] = m[i][N] / m[i][i];
        }
        return x;
    }
}
