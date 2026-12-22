package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Measures how bright each darker or longer RAW frame really is next to the reference. Phones do
 * not always expose by exactly what they report. A few per cent are enough to leave pink streaks
 * where green comes from a dark frame and red and blue from a normal one, as on white trim that
 * almost fills the sensor.
 */
final class FrameMatch {

    /** Sensor pixels per side of the areas that are compared; movement hardly matters to them. */
    private static final int AREA = 32;
    /** Areas needed to judge by. */
    private static final int ENOUGH = 60;
    /** Beyond this, relative to what was reported, something else is wrong. */
    private static final double MOST = 1.6;

    private FrameMatch() {
    }

    /** The same frames, those of other exposures with their measured brightness. */
    static RawFrame[] apply(RawInfo info, RawFrame[] frames, int reference, Rows rows)
            throws InterruptedException {
        RawFrame[] out = frames.clone();
        float[][] ref = null;
        for (int k = 0; k < frames.length; k++) {
            if (k == reference || (!frames[k].isShort() && !frames[k].isLong())) {
                continue;
            }
            if (ref == null) {
                ref = averages(info, frames[reference], rows);
            }
            out[k] = matched(info, frames[k], frames[reference], averages(info, frames[k], rows), ref);
        }
        return out;
    }

    private static RawFrame matched(RawInfo info, RawFrame f, RawFrame reference, float[][] mine,
            float[][] ref) {
        double[] gain = new double[4];
        double[] offset = new double[4];
        double mean = 0;
        for (int c = 0; c < 4; c++) {
            double unit = info.white - info.black[c];
            double[] fit = line(ref[c], mine[c], f.exposure, f, reference, 1.5 / unit);
            if (fit == null || fit[0] > MOST || fit[0] < 1 / MOST) {
                return f;
            }
            gain[c] = fit[0];
            offset[c] = fit[1] * unit;
            mean += 0.25 * fit[0];
        }
        float[] match = new float[4];
        float[] zero = new float[4];
        for (int c = 0; c < 4; c++) {
            match[c] = (float) (mean / gain[c]);
            zero[c] = (float) offset[c];
        }
        return new RawFrame(f, (float) (f.exposure * mean), match, zero);
    }

    /**
     * Fits mine = exposure * gain * ref + offset, going by areas that agree and leaving out those
     * where something moved. Without enough light and shade to tell, gain stays near 1 and the
     * offset near 0.
     *
     * @return gain and offset, or null if too little can be compared
     */
    private static double[] line(float[] ref, float[] mine, double exposure, RawFrame f,
            RawFrame reference, double offsetSpread) {
        int n = 0;
        double[] x = new double[ref.length];
        double[] y = new double[ref.length];
        double[] w = new double[ref.length];
        for (int i = 0; i < ref.length; i++) {
            if (ref[i] > 0.004f && mine[i] > -1f && ref[i] < 0.85f && mine[i] < 0.85f) {
                x[n] = exposure * ref[i];
                y[n] = mine[i];
                // Noise of an average, and a little for texture that moved.
                double noise = (f.shot * Math.max(0, mine[i]) + f.read) / SAMPLES
                        + exposure * exposure * (reference.shot * ref[i] + reference.read) / SAMPLES;
                w[n++] = 1 / (noise + 1e-4 * x[n - 1] * x[n - 1] + 1e-10);
            }
        }
        if (n < ENOUGH) {
            return null;
        }
        double g = 1;
        double o = 0;
        double[] off = new double[n];
        for (int round = 0; round < 12; round++) {
            for (int i = 0; i < n; i++) {
                off[i] = Math.abs(y[i] - g * x[i] - o) * Math.sqrt(w[i]);
            }
            double[] sorted = off.clone();
            Arrays.sort(sorted);
            // The usual deviation; the first rounds are generous, as the gain may be far off.
            double usual = Math.max(1, 1.5 * sorted[n / 2]);
            double sxx = 0;
            double sx = 0;
            double s = 0;
            double sxy = 0;
            double sy = 0;
            for (int i = 0; i < n; i++) {
                double d = off[i] / (2.5 * usual);
                double k = w[i] / (usual * usual) / ((1 + d * d) * (1 + d * d));
                sxx += k * x[i] * x[i];
                sx += k * x[i];
                s += k;
                sxy += k * x[i] * y[i];
                sy += k * y[i];
            }
            // What is likely before looking.
            sxx += 1 / (0.2 * 0.2);
            sxy += 1 / (0.2 * 0.2);
            s += 1 / (offsetSpread * offsetSpread);
            double det = sxx * s - sx * sx;
            double ng = (sxy * s - sx * sy) / det;
            double no = (sxx * sy - sx * sxy) / det;
            boolean settled = Math.abs(ng - g) < 1e-5 && Math.abs(no - o) < 1e-7;
            g = ng;
            o = no;
            if (settled) {
                break;
            }
        }
        return new double[] {g, o};
    }

    private static final int PARTS = 4;
    private static final int SAMPLES = PARTS * AREA / 2;

    /** Average of each colour's pixels in each area, 0..1; at least 1 if any of them is near full. */
    private static float[][] averages(final RawInfo info, final RawFrame f, Rows rows)
            throws InterruptedException {
        final int cols = info.width / AREA;
        final int lines = info.height / AREA;
        final float[][] out = new float[4][cols * lines];
        rows.each(lines, 4, (from, to) -> {
            char[] in = new char[info.width * 2];
            for (int r = from; r < to; r++) {
                float[] sum = new float[4 * cols];
                boolean[] full = new boolean[cols];
                for (int part = 0; part < PARTS; part++) {
                    f.data.read(r * AREA + part * (AREA / PARTS), 2, in);
                    for (int c = 0; c < cols; c++) {
                        for (int x = c * AREA; x < (c + 1) * AREA; x += 2) {
                            for (int k = 0; k < 4; k++) {
                                float v = (in[(k >> 1) * info.width + x + (k & 1)] - info.black[k])
                                        / (info.white - info.black[k]);
                                sum[4 * c + k] += v;
                                full[c] |= v > 0.92f;
                            }
                        }
                    }
                }
                for (int c = 0; c < cols; c++) {
                    for (int k = 0; k < 4; k++) {
                        out[k][r * cols + c] = full[c] ? 1f : sum[4 * c + k] / SAMPLES;
                    }
                }
            }
        });
        return out;
    }
}
