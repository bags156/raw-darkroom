package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Finds out which pixels of a sensor are red, green and blue by comparing a RAW frame with the
 * phone's own picture of the same moment. Phones state this too, but some state it wrongly for
 * some of their lenses, and then red and blue change places. What is reddish in the phone's
 * picture must be reddish in the RAW frame.
 */
public final class FilterPattern {

    /** The arrangement that fits best, as in {@link RawInfo#cfa}. */
    public final int[] cfa;
    /** How well it fits: 1 perfectly, 0 not at all, below 0 the wrong way round. */
    public final double fit;
    /** How well the stated arrangement fits. */
    public final double statedFit;
    /** There was enough colour and light in view to tell; otherwise nothing is proven. */
    public final boolean sure;

    private static final int[][] ALL = {{0, 1, 1, 2}, {1, 0, 2, 1}, {1, 2, 0, 1}, {2, 1, 1, 0}};
    /** Spread of colour needed to judge by, about that of a beige wall next to a white one. */
    private static final double COLOUR = 0.10;
    private static final int CELLS = 100;
    /** The right arrangement fits at least this well, and better than any other by the margin. */
    private static final double GOOD = 0.35;
    private static final double MARGIN = 0.25;

    private FilterPattern(int[] cfa, double fit, double statedFit, boolean sure) {
        this.cfa = cfa;
        this.fit = fit;
        this.statedFit = statedFit;
        this.sure = sure;
    }

    public static FilterPattern find(int[] stated, RawStamp raw, SameScene.Stamp phone) {
        int cells = raw.far.length;
        int[] use = new int[cells];
        double[] weight = new double[cells];
        double[][] want = new double[2][cells];
        int n = 0;
        for (int i = 0; i < cells; i++) {
            float y = phone.v[0][i];
            if (raw.lost[i] || y < 20 || y > 238 || raw.least(i) < 1e-4f) {
                continue;
            }
            float cb = phone.v[1][i];
            float cr = phone.v[2][i];
            double g = Math.log(LightColour.linear(y - 0.344136 * cb - 0.714136 * cr));
            want[0][n] = Math.log(LightColour.linear(y + 1.402 * cr)) - g;
            want[1][n] = Math.log(LightColour.linear(y + 1.772 * cb)) - g;
            // Dark places are mostly noise; they have less of a say.
            weight[n] = 1 / (1 + raw.doubt(i) / 0.01);
            use[n++] = i;
        }
        double total = 0;
        for (int k = 0; k < n; k++) {
            total += weight[k];
        }
        if (n < CELLS || total < 0.05 * n) {
            return new FilterPattern(stated.clone(), 0, 0, false);
        }
        for (int k = 0; k < n; k++) {
            weight[k] /= total;
        }
        double spread = centre(want[0], weight, n) + centre(want[1], weight, n);
        double best = -2;
        double second = -2;
        double mine = -2;
        int[] found = stated;
        double[][] have = new double[2][n];
        for (int[] cfa : ALL) {
            for (int k = 0; k < n; k++) {
                double g = Math.log(raw.average(cfa, 1, use[k]));
                have[0][k] = Math.log(raw.average(cfa, 0, use[k])) - g;
                have[1][k] = Math.log(raw.average(cfa, 2, use[k])) - g;
            }
            double own = centre(have[0], weight, n) + centre(have[1], weight, n);
            double both = 0;
            for (int c = 0; c < 2; c++) {
                for (int k = 0; k < n; k++) {
                    both += have[c][k] * want[c][k] * weight[k];
                }
            }
            double fit = both / Math.sqrt(own * spread + 1e-12);
            if (fit > best) {
                second = best;
                best = fit;
                found = cfa;
            } else {
                second = Math.max(second, fit);
            }
            if (Arrays.equals(cfa, stated)) {
                mine = fit;
            }
        }
        return new FilterPattern(found.clone(), best, mine,
                Math.sqrt(spread) > COLOUR && best > GOOD && best - second > MARGIN);
    }

    public static String name(int[] cfa) {
        StringBuilder sb = new StringBuilder();
        for (int c : cfa) {
            sb.append("RGB".charAt(c));
        }
        return sb.toString();
    }

    /** The other way round, or null if it is not an arrangement. */
    public static int[] parse(String name) {
        for (int[] cfa : ALL) {
            if (name(cfa).equals(name)) {
                return cfa.clone();
            }
        }
        return null;
    }

    /** Takes the middle value away, reins in outliers, and returns the variance left. */
    private static double centre(double[] v, double[] weight, int n) {
        double[] s = Arrays.copyOf(v, n);
        Arrays.sort(s);
        double middle = s[n / 2];
        double mean = 0;
        for (int i = 0; i < n; i++) {
            v[i] = Math.max(-1.2, Math.min(1.2, v[i] - middle));
            mean += v[i] * weight[i];
        }
        double var = 0;
        for (int i = 0; i < n; i++) {
            v[i] -= mean;
            var += v[i] * v[i] * weight[i];
        }
        return var;
    }
}
