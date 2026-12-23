package io.github.bags156.rawdarkroom.photo;

/** Small planes of numbers laid over a picture: made smaller, larger, softer, or fitted to it. */
final class Grid {

    private Grid() {
    }

    /** A picture at another size, as planes of red, green and blue display values 0..255. */
    static float[][] small(final Picture in, final int width, final int height, Rows rows)
            throws InterruptedException {
        final int w = in.width();
        final int h = in.height();
        final float[][] out = new float[3][width * height];
        rows.each(height, 4, (from, to) -> {
            float[][] line = new float[3][w];
            int[] px = new int[0];
            for (int r = from; r < to; r++) {
                double top = r * (double) h / height;
                double bottom = (r + 1) * (double) h / height;
                int y0 = (int) top;
                int y1 = Math.min(h, (int) Math.ceil(bottom - 1e-9));
                if (px.length < w * (y1 - y0)) {
                    px = new int[w * (y1 - y0)];
                }
                in.read(y0, y1 - y0, px);
                for (float[] l : line) {
                    java.util.Arrays.fill(l, 0f);
                }
                for (int y = y0; y < y1; y++) {
                    float k = (float) ((Math.min(bottom, y + 1) - Math.max(top, y)) / (bottom - top));
                    int o = (y - y0) * w;
                    for (int x = 0; x < w; x++) {
                        int c = px[o + x];
                        line[0][x] += k * (c >> 16 & 255);
                        line[1][x] += k * (c >> 8 & 255);
                        line[2][x] += k * (c & 255);
                    }
                }
                for (int k = 0; k < 3; k++) {
                    shrinkLine(line[k], 0, w, out[k], r * width, width);
                }
            }
        });
        return out;
    }

    /** Averages one line of {@code w} numbers into {@code width}. */
    private static void shrinkLine(float[] in, int o, int w, float[] out, int p, int width) {
        for (int c = 0; c < width; c++) {
            double left = c * (double) w / width;
            double right = (c + 1) * (double) w / width;
            int x1 = Math.min(w, (int) Math.ceil(right - 1e-9));
            double sum = 0;
            for (int x = (int) left; x < x1; x++) {
                sum += (Math.min(right, x + 1) - Math.max(left, x)) * in[o + x];
            }
            out[p + c] = (float) (sum / (right - left));
        }
    }

    /** One plane, averaged to a smaller size. */
    static float[] shrink(float[] in, int w, int h, int width, int height) {
        float[] narrow = new float[width * h];
        for (int y = 0; y < h; y++) {
            shrinkLine(in, y * w, w, narrow, y * width, width);
        }
        return turn(shrunk(turn(narrow, width, h), h, width, height), height, width);
    }

    private static float[] shrunk(float[] in, int w, int h, int width) {
        float[] out = new float[width * h];
        for (int y = 0; y < h; y++) {
            shrinkLine(in, y * w, w, out, y * width, width);
        }
        return out;
    }

    /** Swaps rows and columns. */
    private static float[] turn(float[] in, int w, int h) {
        float[] out = new float[in.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out[x * h + y] = in[y * w + x];
            }
        }
        return out;
    }

    /** One plane, enlarged smoothly. */
    static float[] enlarge(float[] in, int w, int h, int width, int height) {
        return turn(enlargeLines(turn(enlargeLines(in, w, h, width), width, h), h, width, height),
                height, width);
    }

    /** Cubic interpolation along the lines. */
    private static float[] enlargeLines(float[] in, int w, int h, int width) {
        final float a = -0.75f;
        float[] out = new float[width * h];
        for (int c = 0; c < width; c++) {
            double at = (c + 0.5) * w / width - 0.5;
            int x = (int) Math.floor(at);
            float t = (float) (at - x);
            float u = 1 - t;
            float k0 = ((a * (t + 1) - 5 * a) * (t + 1) + 8 * a) * (t + 1) - 4 * a;
            float k1 = ((a + 2) * t - (a + 3)) * t * t + 1;
            float k2 = ((a + 2) * u - (a + 3)) * u * u + 1;
            float k3 = 1 - k0 - k1 - k2;
            int x0 = Math.max(0, Math.min(w - 1, x - 1));
            int x1 = Math.max(0, Math.min(w - 1, x));
            int x2 = Math.max(0, Math.min(w - 1, x + 1));
            int x3 = Math.max(0, Math.min(w - 1, x + 2));
            for (int y = 0; y < h; y++) {
                int o = y * w;
                out[y * width + c] = k0 * in[o + x0] + k1 * in[o + x1] + k2 * in[o + x2]
                        + k3 * in[o + x3];
            }
        }
        return out;
    }

    /** The mean over a square of 2 * radius + 1; outside, the picture is mirrored. */
    static float[] box(float[] in, int w, int h, int radius) {
        return turn(boxLines(turn(boxLines(in, w, h, radius), w, h), h, w, radius), h, w);
    }

    private static float[] boxLines(float[] in, int w, int h, int radius) {
        float[] out = new float[in.length];
        int n = 2 * radius + 1;
        for (int y = 0; y < h; y++) {
            int o = y * w;
            double sum = 0;
            for (int x = -radius; x <= radius; x++) {
                sum += in[o + mirror(x, w)];
            }
            for (int x = 0; x < w; x++) {
                out[o + x] = (float) (sum / n);
                sum += in[o + mirror(x + radius + 1, w)] - in[o + mirror(x - radius, w)];
            }
        }
        return out;
    }

    private static int mirror(int x, int w) {
        while (x < 0 || x >= w) {
            x = x < 0 ? -1 - x : 2 * w - 1 - x;
        }
        return x;
    }

    /** A soft blur; outside, the edge goes on. */
    static float[] blur(float[] in, int w, int h, double sigma, Rows rows)
            throws InterruptedException {
        float[] across = blurLines(in, w, h, sigma, rows);
        return turn(blurLines(turn(across, w, h), h, w, sigma, rows), h, w);
    }

    private static float[] blurLines(final float[] in, final int w, int h, double sigma, Rows rows)
            throws InterruptedException {
        final int r = Math.max(1, (int) Math.ceil(2.5 * sigma));
        final float[] k = new float[2 * r + 1];
        double sum = 0;
        for (int i = -r; i <= r; i++) {
            sum += Math.exp(-i * i / (2 * sigma * sigma));
        }
        for (int i = -r; i <= r; i++) {
            k[i + r] = (float) (Math.exp(-i * i / (2 * sigma * sigma)) / sum);
        }
        final float[] out = new float[in.length];
        rows.each(h, 16, (from, to) -> {
            float[] line = new float[w + 2 * r];
            for (int y = from; y < to; y++) {
                int o = y * w;
                for (int x = 0; x < line.length; x++) {
                    line[x] = in[o + Math.max(0, Math.min(w - 1, x - r))];
                }
                for (int x = 0; x < w; x++) {
                    float s = 0f;
                    for (int i = 0; i < k.length; i++) {
                        s += k[i] * line[x + i];
                    }
                    out[o + x] = s;
                }
            }
        });
        return out;
    }

    /**
     * Fits rough maps to the edges of a picture: a guided filter with the picture in colour as its
     * guide. Afterwards the maps add up to 1 everywhere.
     *
     * @param rgb  planes of red, green and blue, 0..255
     * @param maps planes of the same size
     * @param eps  how strong an edge must be to count, as the square of a step in 0..1
     * @param even where the colours vary less than this, maps stay soft; 0 to follow every edge
     */
    static float[][] fit(float[][] rgb, final float[][] maps, final int w, final int h,
            final int radius, double eps, double even, Rows rows)
            throws InterruptedException {
        final int size = w * h;
        final float[][] g = new float[3][size];
        for (int k = 0; k < 3; k++) {
            for (int i = 0; i < size; i++) {
                g[k][i] = rgb[k][i] * (1f / 255f);
            }
        }
        // Means of the guide, and how its colours vary together.
        final int[][] pairs = {{0, 0}, {0, 1}, {0, 2}, {1, 1}, {1, 2}, {2, 2}};
        final float[][] mean = new float[3][];
        final float[][] var = new float[6][];
        rows.each(9, 1, (from, to) -> {
            for (int k = from; k < to; k++) {
                if (k < 3) {
                    mean[k] = box(g[k], w, h, radius);
                } else {
                    var[k - 3] = box(product(g[pairs[k - 3][0]], g[pairs[k - 3][1]]), w, h, radius);
                }
            }
        });
        final float[][] inverse = new float[6][size];
        for (int i = 0; i < size; i++) {
            double r = mean[0][i];
            double gr = mean[1][i];
            double b = mean[2][i];
            double rr = var[0][i] - r * r + eps;
            double rg = var[1][i] - r * gr;
            double rb = var[2][i] - r * b;
            double gg = var[3][i] - gr * gr + eps;
            double gb = var[4][i] - gr * b;
            double bb = var[5][i] - b * b + eps;
            double c0 = gg * bb - gb * gb;
            double c1 = gb * rb - rg * bb;
            double c2 = rg * gb - gg * rb;
            double det = rr * c0 + rg * c1 + rb * c2;
            double k = det < even ? 0 : 1 / det;
            inverse[0][i] = (float) (c0 * k);
            inverse[1][i] = (float) (c1 * k);
            inverse[2][i] = (float) (c2 * k);
            inverse[3][i] = (float) ((rr * bb - rb * rb) * k);
            inverse[4][i] = (float) ((rg * rb - rr * gb) * k);
            inverse[5][i] = (float) ((rr * gg - rg * rg) * k);
        }
        final float[][] out = new float[maps.length][];
        rows.each(maps.length, 1, (from, to) -> {
            for (int m = from; m < to; m++) {
                float[] p = maps[m];
                float[] own = box(p, w, h, radius);
                float[][] with = new float[3][];
                for (int k = 0; k < 3; k++) {
                    with[k] = box(product(g[k], p), w, h, radius);
                }
                float[][] slope = new float[3][size];
                for (int i = 0; i < size; i++) {
                    float x = with[0][i] - mean[0][i] * own[i];
                    float y = with[1][i] - mean[1][i] * own[i];
                    float z = with[2][i] - mean[2][i] * own[i];
                    float a = inverse[0][i] * x + inverse[1][i] * y + inverse[2][i] * z;
                    float b = inverse[1][i] * x + inverse[3][i] * y + inverse[4][i] * z;
                    float c = inverse[2][i] * x + inverse[4][i] * y + inverse[5][i] * z;
                    slope[0][i] = a;
                    slope[1][i] = b;
                    slope[2][i] = c;
                    own[i] -= a * mean[0][i] + b * mean[1][i] + c * mean[2][i];
                }
                float[] fit = box(own, w, h, radius);
                for (int k = 0; k < 3; k++) {
                    float[] s = box(slope[k], w, h, radius);
                    for (int i = 0; i < size; i++) {
                        fit[i] += s[i] * g[k][i];
                    }
                }
                out[m] = fit;
            }
        });
        for (int i = 0; i < size; i++) {
            float sum = 0f;
            for (float[] m : out) {
                m[i] = Math.max(0f, Math.min(1f, m[i]));
                sum += m[i];
            }
            for (float[] m : out) {
                m[i] /= Math.max(sum, 1e-4f);
            }
        }
        return out;
    }

    private static float[] product(float[] a, float[] b) {
        float[] out = new float[a.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = a[i] * b[i];
        }
        return out;
    }
}
