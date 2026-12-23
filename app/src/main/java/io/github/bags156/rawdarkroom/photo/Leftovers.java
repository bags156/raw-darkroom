package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Sweeps up after {@link NightCleaner}. On a plain wall the network now and then takes noise for
 * texture and leaves a patch of specks. It has no way of knowing, but the picture has: where there
 * was no more variation before cleaning than noise alone explains, there is no texture, and
 * whatever is left can go.
 */
final class Leftovers {

    private static final int CELL = 8;
    /** Squares on each side that are judged together. */
    private static final int REACH = 2;
    /** Up to this many times the variation of plain noise is plain; from the second on it is not. */
    private static final float PLAIN = 1.15f;
    private static final float TEXTURE = 1.45f;
    /** Squares along the edge of the photo that are as plain as their neighbours further in. */
    private static final int RIM = 2;
    /** A trace of grain looks more natural than none. */
    private static final float MOST = 0.9f;

    private Leftovers() {
    }

    /**
     * Smooths what the network left on plain surfaces.
     *
     * @param before the picture as it was, with its expected noise
     * @param y      brightness as the network returned it, changed in place; likewise the colours
     * @return share of the picture that is plain
     */
    static float sweep(Merged before, char[] y, short[] cb, short[] cr, Rows rows)
            throws InterruptedException {
        final int w = before.width;
        final int gw = w / CELL;
        final int gh = before.height / CELL;
        if (before.noisePixel == null || gw < 3 * RIM + 4 || gh < 3 * RIM + 4) {
            return 0f;
        }
        final float[] was = new float[gw * gh];
        final float[] is = new float[gw * gh];
        final float[] tone = new float[gw * gh];
        rows.each(gh, 4, (from, to) -> {
            for (int g = from; g < to; g++) {
                for (int c = 0; c < gw; c++) {
                    // Against what is expected at this brightness, so that all can be compared.
                    int level = Math.min(255, before.y[(g * CELL + 4) * w + c * CELL + 4] / Merged.SCALE);
                    float n = before.noisePixel[level] * Merged.SCALE;
                    was[g * gw + c] = variation(before.y, w, before.height, c, g) / (n * n);
                    is[g * gw + c] = variation(y, w, before.height, c, g) / (n * n);
                    tone[g * gw + c] = tone(y, w, c, g) / n;
                }
            }
        });
        float[] all = pooled(was, gw, gh);
        float[] left = pooled(is, gw, gh);

        // How strong the noise really is shows where the network was sure of itself.
        float[] sure = new float[all.length];
        int n = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] > 1e-4f && left[i] < 0.04f * all[i]) {
                sure[n++] = all[i];
            }
        }
        if (n < Math.max(30, all.length / 200)) {
            return 0f;
        }
        Arrays.sort(sure, 0, n);
        final float noise = sure[n / 2];
        final float[] plain = new float[gw * gh];
        double sum = 0;
        for (int g = 0; g < gh; g++) {
            for (int c = 0; c < gw; c++) {
                // Fewer frames reach the very edge, so noise is stronger there.
                int inX = Math.max(RIM + REACH, Math.min(gw - 1 - RIM - REACH, c));
                int inY = Math.max(RIM + REACH, Math.min(gh - 1 - RIM - REACH, g));
                boolean rim = c < RIM || g < RIM || c >= gw - RIM || g >= gh - RIM;
                float v = all[(rim ? inY : g) * gw + (rim ? inX : c)] / noise;
                float limit = rim ? 4f : (inX != c || inY != g ? 1.5f : 1f);
                float own = was[g * gw + c] / noise;
                float p = 1f - NaturalLook.step(PLAIN * (rim ? 1f : limit), TEXTURE * (rim ? 1f : limit), v);
                // An edge or a thread through one square is not noise, whatever is around it.
                p *= 1f - NaturalLook.step(1.8f * limit, 2.8f * limit, own);
                // Nor is a faint line between two tones, such as where a wall meets the ceiling.
                p *= 1f - NaturalLook.step(2.0f, 3.0f, slope(tone, gw, gh,
                        rim ? inX : c, rim ? inY : g) / (float) Math.sqrt(noise));
                plain[g * gw + c] = MOST * p;
                sum += p;
            }
        }

        final char[] fromY = y.clone();
        final short[][] colours = {cb, cr};
        final short[][] fromC = {cb.clone(), cr.clone()};
        final int h = before.height;
        rows.each(gh, 2, (from, to) -> {
            for (int g = from; g < to; g++) {
                for (int c = 0; c < gw; c++) {
                    if (near(plain, gw, gh, c, g) <= 0f) {
                        continue;
                    }
                    for (int j = 0; j < CELL; j++) {
                        for (int i = 0; i < CELL; i++) {
                            int px = c * CELL + i;
                            int py = g * CELL + j;
                            float k = between(plain, gw, gh, px, py, CELL);
                            if (k > 0f) {
                                float v = fromY[py * w + px];
                                y[py * w + px] = (char) (v + k * (mean(fromY, w, h, px, py) - v) + 0.5f);
                            }
                        }
                    }
                    for (int j = 0; j < CELL / 2; j++) {
                        for (int i = 0; i < CELL / 2; i++) {
                            int px = c * CELL / 2 + i;
                            int py = g * CELL / 2 + j;
                            float k = between(plain, gw, gh, px, py, CELL / 2);
                            for (int q = 0; q < 2 && k > 0f; q++) {
                                float v = fromC[q][py * (w / 2) + px];
                                colours[q][py * (w / 2) + px] = (short) Math.round(
                                        v + k * (mean(fromC[q], w / 2, h / 2, px, py) - v));
                            }
                        }
                    }
                }
            }
        });
        return (float) (sum / plain.length);
    }

    /** Mean squared fine detail in one square: each pixel against the ring around it. */
    private static float variation(char[] y, int w, int h, int c, int g) {
        float sum = 0f;
        int n = 0;
        for (int j = 0; j < CELL; j++) {
            int r = Math.max(1, Math.min(h - 2, g * CELL + j)) * w;
            for (int i = 0; i < CELL; i++) {
                int p = r + Math.max(1, Math.min(w - 2, c * CELL + i));
                float d = y[p] - 0.125f * (y[p - 1] + y[p + 1] + y[p - w] + y[p + w]
                        + y[p - w - 1] + y[p - w + 1] + y[p + w - 1] + y[p + w + 1]);
                sum += d * d;
                n++;
            }
        }
        return sum / n;
    }

    private static float tone(char[] y, int w, int c, int g) {
        long sum = 0;
        for (int j = 0; j < CELL; j++) {
            for (int i = 0; i < CELL; i++) {
                sum += y[(g * CELL + j) * w + c * CELL + i];
            }
        }
        return sum / (float) (CELL * CELL);
    }

    /** Largest step in brightness across a square, from one neighbour to the opposite one. */
    private static float slope(float[] tone, int gw, int gh, int c, int g) {
        int l = Math.max(0, c - 1);
        int r = Math.min(gw - 1, c + 1);
        int u = Math.max(0, g - 1) * gw;
        int d = Math.min(gh - 1, g + 1) * gw;
        int m = g * gw;
        float a = Math.max(Math.abs(tone[m + l] - tone[m + r]), Math.abs(tone[u + c] - tone[d + c]));
        return Math.max(a, 0.8f * Math.max(Math.abs(tone[u + l] - tone[d + r]),
                Math.abs(tone[u + r] - tone[d + l])));
    }

    /** Averages over the squares around each. */
    private static float[] pooled(float[] v, int gw, int gh) {
        float[] out = new float[v.length];
        for (int g = 0; g < gh; g++) {
            for (int c = 0; c < gw; c++) {
                float sum = 0f;
                int n = 0;
                for (int j = Math.max(0, g - REACH); j <= Math.min(gh - 1, g + REACH); j++) {
                    for (int i = Math.max(0, c - REACH); i <= Math.min(gw - 1, c + REACH); i++) {
                        sum += v[j * gw + i];
                        n++;
                    }
                }
                out[g * gw + c] = sum / n;
            }
        }
        return out;
    }

    private static float near(float[] plain, int gw, int gh, int c, int g) {
        float most = 0f;
        for (int j = Math.max(0, g - 1); j <= Math.min(gh - 1, g + 1); j++) {
            for (int i = Math.max(0, c - 1); i <= Math.min(gw - 1, c + 1); i++) {
                most = Math.max(most, plain[j * gw + i]);
            }
        }
        return most;
    }

    /** The map at one pixel, without steps between squares. */
    private static float between(float[] plain, int gw, int gh, int px, int py, int cell) {
        float x = Math.max(0f, Math.min(gw - 1.001f, (px + 0.5f) / cell - 0.5f));
        float y = Math.max(0f, Math.min(gh - 1.001f, (py + 0.5f) / cell - 0.5f));
        int i = (int) y * gw + (int) x;
        float fx = x - (int) x;
        float fy = y - (int) y;
        return (plain[i] * (1f - fx) + plain[i + 1] * fx) * (1f - fy)
                + (plain[i + gw] * (1f - fx) + plain[i + gw + 1] * fx) * fy;
    }

    /** Weighted mean of 49 pixels, 13 across; outside, the edge repeats. */
    private static float mean(char[] v, int w, int h, int x, int y) {
        float sum = 0f;
        for (int j = -3; j <= 3; j++) {
            int r = Math.max(0, Math.min(h - 1, y + 2 * j)) * w;
            for (int i = -3; i <= 3; i++) {
                sum += BELL[j + 3] * BELL[i + 3] * v[r + Math.max(0, Math.min(w - 1, x + 2 * i))];
            }
        }
        return sum;
    }

    private static float mean(short[] v, int w, int h, int x, int y) {
        float sum = 0f;
        for (int j = -3; j <= 3; j++) {
            int r = Math.max(0, Math.min(h - 1, y + 2 * j)) * w;
            for (int i = -3; i <= 3; i++) {
                sum += BELL[j + 3] * BELL[i + 3] * v[r + Math.max(0, Math.min(w - 1, x + 2 * i))];
            }
        }
        return sum;
    }

    private static final float[] BELL = {0.06f, 0.125f, 0.2f, 0.23f, 0.2f, 0.125f, 0.06f};
}
