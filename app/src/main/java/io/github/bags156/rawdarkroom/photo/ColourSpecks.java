package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Takes coloured specks out of dim photos made from a phone's ordinary frames. Phones smooth such
 * frames where nothing is going on, but in wood grain or patterned wallpaper they leave the noise
 * of single pixels, blown up into yellow and purple dots. Measured on the calm areas there seems
 * to be no noise at all, so this step goes by the light instead.
 *
 * <p>Every spot takes the colour of those around it that are about as bright, counting less the
 * further their colour is from the usual one there. Brightness, and with it all detail, stays.
 */
final class ColourSpecks {

    /** Gaps between the neighbours looked at, one round each. */
    private static final int[] STEPS = {1, 2, 4, 7};
    /** Brightness difference, in 8-bit steps, at which a neighbour counts half. */
    private static final float ALIKE = 22f;

    private ColourSpecks() {
    }

    /**
     * @param strength 0 to 1; how dim it was
     * @return the cleaned cb and cr
     */
    static short[][] remove(final Merged m, float strength, Rows rows) throws InterruptedException {
        final int cw = m.width / 2;
        final int ch = m.height / 2;
        final float[] light = new float[cw * ch];
        rows.each(ch, 32, (from, to) -> {
            for (int r = from; r < to; r++) {
                for (int x = 0; x < cw; x++) {
                    int i = 2 * r * m.width + 2 * x;
                    light[r * cw + x] = (m.y[i] + m.y[i + 1] + m.y[i + m.width] + m.y[i + m.width + 1])
                            * (0.25f / Merged.SCALE);
                }
            }
        });
        // Specks are a few steps strong; real changes of colour are kept.
        final float speck = (3f + 6f * strength) * Merged.SCALE;
        short[][] in = {m.cb, m.cr};
        for (int step : STEPS) {
            short[][] out = {new short[cw * ch], new short[cw * ch]};
            round(in, out, light, cw, ch, step, speck, rows);
            in = out;
        }
        return in;
    }

    private static void round(final short[][] in, final short[][] out, final float[] light,
            final int cw, final int ch, final int step, float speck, Rows rows)
            throws InterruptedException {
        final float perLight = 1f / (ALIKE * ALIKE);
        final float perColour = 1f / (speck * speck);
        rows.each(ch, 16, (from, to) -> {
            int[] at = new int[9];
            int[] b = new int[9];
            int[] c = new int[9];
            for (int r = from; r < to; r++) {
                int up = Math.max(0, r - step) * cw;
                int mid = r * cw;
                int down = Math.min(ch - 1, r + step) * cw;
                for (int x = 0; x < cw; x++) {
                    int left = Math.max(0, x - step);
                    int right = Math.min(cw - 1, x + step);
                    at[0] = up + left;
                    at[1] = up + x;
                    at[2] = up + right;
                    at[3] = mid + left;
                    at[4] = mid + x;
                    at[5] = mid + right;
                    at[6] = down + left;
                    at[7] = down + x;
                    at[8] = down + right;
                    for (int k = 0; k < 9; k++) {
                        b[k] = in[0][at[k]];
                        c[k] = in[1][at[k]];
                    }
                    int usualB = middle(b);
                    int usualC = middle(c);
                    float own = light[at[4]];
                    float sumB = 0f;
                    float sumC = 0f;
                    float sum = 0f;
                    for (int k = 0; k < 9; k++) {
                        int vb = in[0][at[k]];
                        int vc = in[1][at[k]];
                        float d = light[at[k]] - own;
                        float eb = vb - usualB;
                        float ec = vc - usualC;
                        float w = 1f / (1f + d * d * perLight + (eb * eb + ec * ec) * perColour);
                        w *= w;
                        sumB += w * vb;
                        sumC += w * vc;
                        sum += w;
                    }
                    out[0][at[4]] = (short) Math.round(sumB / sum);
                    out[1][at[4]] = (short) Math.round(sumC / sum);
                }
            }
        });
    }

    /** The middle one of nine; sorts them on the way. */
    private static int middle(int[] v) {
        Arrays.sort(v);
        return v[4];
    }
}
