package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Lenses darken towards the corners, and phones normally say by how much. When one does not, this
 * works it out by comparing a RAW frame with the phone's own picture of the same moment, where
 * the corners have been corrected: things that look equally bright there should be equally bright
 * in the RAW frame, wherever they are in the picture.
 */
public final class Falloff {

    private static final int KNOTS = 9;
    /** Unknowns: the phone's tone curve at each knot, then two for the falloff. */
    private static final int N = KNOTS + 2;
    /** No phone lens loses more than this in the corners (natural log of the gain). */
    private static final double MOST = Math.log(4);
    private static final int GRID_X = 17;
    private static final int GRID_Y = 13;

    private Falloff() {
    }

    /**
     * Fills in {@code info.shading}.
     *
     * @param shown share of the sensor's width that the phone's picture shows, 0..1
     * @return the gain found for the corners, 1 for none
     */
    public static double fit(RawInfo info, RawFrame frame, SameScene.Stamp phone, double shown) {
        int cols = SameScene.COLS;
        int rows = SameScene.ROWS;
        double[] tone = new double[cols * rows];
        double[] seen = new double[cols * rows];
        double[] far = new double[cols * rows];
        int n = 0;
        int count = 4;
        char[] px = new char[info.width * count];
        for (int r = 0; r < rows; r++) {
            double[] sum = new double[cols];
            int[] of = new int[cols];
            boolean[] lost = new boolean[cols];
            double v = 0.5 + ((r + 0.5) / rows - 0.5) * shown;
            int tall = (int) (info.height * shown / rows);
            for (int part = 0; part < 6; part++) {
                int y = (int) (info.height * v + tall * ((part + 0.5) / 6 - 0.5)) & ~1;
                y = Math.max(0, Math.min((info.height & ~1) - count, y));
                frame.data.read(y, count, px);
                for (int c = 0; c < cols; c++) {
                    int from = (int) (info.width * (0.5 + ((double) c / cols - 0.5) * shown)) & ~1;
                    int to = (int) (info.width * (0.5 + ((c + 1.0) / cols - 0.5) * shown));
                    for (int x = Math.max(0, from); x + 1 < Math.min(info.width, to); x += 6) {
                        for (int k = 0; k < 4; k++) {
                            float s = (px[(k >> 1) * info.width + x + (k & 1)] - info.black[k])
                                    / (info.white - info.black[k]);
                            lost[c] |= s > 0.9f;
                            sum[c] += s * info.gains[info.cfa[k]];
                            of[c]++;
                        }
                    }
                }
            }
            for (int c = 0; c < cols; c++) {
                double p = phone.v[0][r * cols + c];
                double q = of[c] == 0 ? 0 : sum[c] / of[c];
                if (lost[c] || p < 14 || p > 235 || q < 1e-4) {
                    continue;
                }
                double u = ((c + 0.5) / cols - 0.5) * shown;
                double w = ((r + 0.5) / rows - 0.5) * shown;
                double ratio = info.height / (double) info.width;
                tone[n] = Math.log(p);
                seen[n] = Math.log(q);
                // 1 in the corners of the sensor.
                far[n++] = (u * u + w * w * ratio * ratio) * 4 / (1 + ratio * ratio);
            }
        }
        double[] corner = n < 150 ? null : solve(tone, seen, far, n);
        double a = corner == null ? 0.5 : corner[0];
        double b = corner == null ? 0 : corner[1];
        info.shadingCols = GRID_X;
        info.shadingRows = GRID_Y;
        info.shading = new float[GRID_X * GRID_Y * 4];
        double ratio = info.height / (double) info.width;
        for (int y = 0; y < GRID_Y; y++) {
            for (int x = 0; x < GRID_X; x++) {
                double u = x / (GRID_X - 1.0) - 0.5;
                double w = y / (GRID_Y - 1.0) - 0.5;
                double d = (u * u + w * w * ratio * ratio) * 4 / (1 + ratio * ratio);
                float g = (float) Math.exp(Math.max(0, Math.min(MOST, a * d + b * d * d)));
                Arrays.fill(info.shading, (y * GRID_X + x) * 4, (y * GRID_X + x) * 4 + 4, g);
            }
        }
        return info.shading[0];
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
        return usual > 0.4 || a + b < -0.1 || a + b > MOST * 1.2 ? null : new double[] {a, b};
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
