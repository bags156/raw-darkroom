package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;
import java.util.Locale;

/** Checks that two pictures of the same moment show the same thing. */
public final class SameScene {

    static final int COLS = 32;
    static final int ROWS = 24;

    private SameScene() {
    }

    /** What a picture looks like at the size of a stamp, to compare others with. */
    public static final class Stamp {
        /** Brightness 0..255 and the two colour values of each cell. */
        final float[][] v;
        /** Middle brightness, 0..255. */
        public final float middle;

        public Stamp(Merged m) {
            v = stamp(m, COLS, ROWS);
            middle = m.middle();
        }
    }

    /**
     * Compares the developed RAW with the phone's own picture of the same moment, at the size of
     * a stamp. Different brightness and contrast are expected; a different view or wrong colours
     * mean something about this camera was misunderstood.
     *
     * @return null if they match, or what does not
     */
    public static String mismatch(Merged ours, Stamp phone) {
        final int cols = COLS;
        final int rows = ROWS;
        float[][] a = stamp(ours, cols, rows);
        float[][] b = phone.v;
        double like = correlation(rank(a[0]), rank(b[0]));
        double colour = 0;
        double vivid = 0;
        double wanted = 0;
        int n = 0;
        for (int i = 0; i < cols * rows; i++) {
            if (b[0][i] < 25 || b[0][i] > 240 || a[0][i] < 4) {
                continue;
            }
            // Colour relative to brightness, which a different exposure does not change much.
            double x = a[1][i] / a[0][i] - b[1][i] / b[0][i];
            double y = a[2][i] / a[0][i] - b[2][i] / b[0][i];
            colour += Math.sqrt(x * x + y * y);
            // How far our colour goes in the direction of the phone's.
            vivid += (a[1][i] * b[1][i] + a[2][i] * b[2][i]) / (a[0][i] * b[0][i]);
            wanted += (b[1][i] * b[1][i] + b[2][i] * b[2][i]) / (b[0][i] * b[0][i]);
            n++;
        }
        colour = n < 40 ? 0 : colour / n;
        // A plain wall has nothing to compare, so noise decides; let it pass.
        boolean plain = spread(b[0]) < 5;
        if (!plain && like < 0.80) {
            return String.format(Locale.US, "a different view (match %.2f)", like);
        }
        if (colour > 0.22) {
            return String.format(Locale.US, "different colours (off by %.2f)", colour);
        }
        // Only a picture with some colour in it can tell pale from right.
        if (n >= 40 && wanted / n > 0.01 && vivid < 0.5 * wanted) {
            return String.format(Locale.US, "pale colours (%.0f%% of the phone's)",
                    100 * vivid / wanted);
        }
        return null;
    }

    private static float[][] stamp(Merged m, int cols, int rows) {
        float[][] out = new float[3][cols * rows];
        int cw = m.width / 2;
        int ch = m.height / 2;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double y = 0;
                double u = 0;
                double v = 0;
                int n = 0;
                for (int j = ch * r / rows; j < ch * (r + 1) / rows; j += 3) {
                    for (int i = cw * c / cols; i < cw * (c + 1) / cols; i += 3) {
                        y += m.y[2 * j * m.width + 2 * i];
                        u += m.cb[j * cw + i];
                        v += m.cr[j * cw + i];
                        n++;
                    }
                }
                int k = r * cols + c;
                double s = 1.0 / (Math.max(1, n) * Merged.SCALE);
                out[0][k] = (float) (y * s);
                out[1][k] = (float) (u * s);
                out[2][k] = (float) (v * s);
            }
        }
        return out;
    }

    /** Position in brightness order, which any change of contrast leaves alone. */
    private static float[] rank(float[] v) {
        Integer[] order = new Integer[v.length];
        for (int i = 0; i < v.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (i, j) -> Float.compare(v[i], v[j]));
        float[] r = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            r[order[i]] = i;
        }
        return r;
    }

    private static double spread(float[] v) {
        double m = 0;
        double s = 0;
        for (float x : v) {
            m += x / v.length;
        }
        for (float x : v) {
            s += (x - m) * (x - m) / v.length;
        }
        return Math.sqrt(s);
    }

    private static double correlation(float[] a, float[] b) {
        double ma = 0;
        double mb = 0;
        for (int i = 0; i < a.length; i++) {
            ma += a[i] / a.length;
            mb += b[i] / b.length;
        }
        double ab = 0;
        double aa = 1e-9;
        double bb = 1e-9;
        for (int i = 0; i < a.length; i++) {
            ab += (a[i] - ma) * (b[i] - mb);
            aa += (a[i] - ma) * (a[i] - ma);
            bb += (b[i] - mb) * (b[i] - mb);
        }
        return ab / Math.sqrt(aa * bb);
    }
}
