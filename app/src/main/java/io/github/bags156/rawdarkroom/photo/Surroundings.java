package io.github.bags156.rawdarkroom.photo;

/**
 * How light the surroundings of each place are, for telling contrast from light. Only what is
 * about as light as the place itself counts: a dark head in front of the sky says nothing about
 * how light the sky is there, and would get a glow around it.
 *
 * <p>Every place adds its lightness to a small plane for its range of tones. The planes are
 * blurred, and answer for any place and tone in between.
 */
final class Surroundings {

    /** Longest side of the planes. */
    private static final int SIDE = 160;
    /** From one range of tones to the next, in lightness. */
    static final float STEP = 10f;
    static final int RANGES = (int) (100 / STEP) + 1;
    /** Tones this far apart count about half. */
    private static final double ALIKE = 22;
    /** Places this far away count about half, as a share of the longest side. */
    private static final double NEAR = 0.028;

    final int width;
    final int height;
    /** For each range: lightness times weight, and weight. */
    private final float[][] planes = new float[2 * RANGES][];

    /** @param light lightness of {@code w} x {@code h} places */
    Surroundings(float[] light, int w, int h, final Rows rows) throws InterruptedException {
        double k = Math.min(1, SIDE / (double) Math.max(w, h));
        width = Math.max(1, (int) Math.round(w * k));
        height = Math.max(1, (int) Math.round(h * k));
        float[][] own = new float[2 * RANGES][width * height];
        for (int y = 0; y < h; y++) {
            int o = y * height / h * width;
            for (int x = 0; x < w; x++) {
                int i = o + x * width / w;
                float v = light[y * w + x];
                float p = v / STEP;
                int r = Math.max(0, Math.min(RANGES - 2, (int) p));
                float t = p - r;
                own[2 * r][i] += (1 - t) * v;
                own[2 * r + 1][i] += 1 - t;
                own[2 * r + 2][i] += t * v;
                own[2 * r + 3][i] += t;
            }
        }
        final double sigma = NEAR * Math.max(width, height);
        for (int r = 0; r < 2 * RANGES; r++) {
            float[] sum = new float[width * height];
            for (int s = r & 1; s < 2 * RANGES; s += 2) {
                double apart = (r - s) / 2 * STEP / ALIKE;
                float weight = (float) Math.exp(-0.5 * apart * apart);
                for (int i = 0; i < sum.length; i++) {
                    sum[i] += weight * own[s][i];
                }
            }
            planes[r] = Grid.blur(sum, width, height, sigma, rows);
        }
    }

    /**
     * One row for the picture, blended between the nearest rows of the planes: for each range, for
     * each column and one more, lightness times weight, and weight.
     *
     * @param at the row, from 0 to {@code height - 1}
     */
    void row(float at, float[] line) {
        int y0 = Math.min(height - 1, (int) at);
        int y1 = Math.min(height - 1, y0 + 1);
        float t = at - y0;
        for (int r = 0, n = 0; r < RANGES; r++) {
            float[] a = planes[2 * r];
            float[] b = planes[2 * r + 1];
            for (int x = 0; x <= width; x++) {
                int c = Math.min(width - 1, x);
                line[n++] = a[y0 * width + c] + (a[y1 * width + c] - a[y0 * width + c]) * t;
                line[n++] = b[y0 * width + c] + (b[y1 * width + c] - b[y0 * width + c]) * t;
            }
        }
    }

    /** Numbers in a {@link #row}. */
    int rowLength() {
        return 2 * RANGES * (width + 1);
    }

    /**
     * How light the surroundings are of a place with lightness {@code n}.
     *
     * @param line   from {@link #row}
     * @param stride numbers per range in it
     * @param i      column left of the place
     * @param u      how far it is to the next one, 0..1
     */
    static float at(float[] line, int stride, int i, float u, float n) {
        float p = n * (1f / STEP);
        int r = (int) p;
        if (r > RANGES - 2) {
            r = RANGES - 2;
        }
        float t = p - r;
        int o = r * stride + 2 * i;
        int q = o + stride;
        float a = line[o] + (line[o + 2] - line[o]) * u;
        float b = line[q] + (line[q + 2] - line[q]) * u;
        float wa = line[o + 1] + (line[o + 3] - line[o + 1]) * u;
        float wb = line[q + 1] + (line[q + 3] - line[q + 1]) * u;
        return (a + (b - a) * t) / (wa + (wb - wa) * t + 1e-6f);
    }
}
