package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Finds how each part of one frame moved relative to a reference frame, coarse to fine: the
 * whole frame first (hand shake), then tiles at 1/8, 1/2 and full size (rotation, parallax,
 * moving subjects). Displacements are whole pixels at full size.
 */
final class Aligner {

    /** Full-size pixels per tile in the final field. */
    static final int TILE = 64;

    /** Brightness at 1/2, 1/8 and 1/32 size. */
    static final class Pyramid {
        final int w0, h0, w1, h1, w2, h2, w3, h3;
        final byte[] l0;
        final byte[] l1;
        final byte[] l2;
        final byte[] l3;

        Pyramid(final byte[] y, final int w, final int h, Rows rows) throws InterruptedException {
            w0 = w;
            h0 = h;
            l0 = y;
            w1 = w / 2;
            h1 = h / 2;
            l1 = new byte[w1 * h1];
            rows.each(h1, 64, (from, to) -> {
                for (int r = from; r < to; r++) {
                    int a = 2 * r * w;
                    int b = a + w;
                    int o = r * w1;
                    for (int x = 0; x < w1; x++, a += 2, b += 2) {
                        l1[o + x] = (byte) (((y[a] & 0xFF) + (y[a + 1] & 0xFF)
                                + (y[b] & 0xFF) + (y[b + 1] & 0xFF) + 2) >> 2);
                    }
                }
            });
            w2 = Math.max(1, w1 / 4);
            h2 = Math.max(1, h1 / 4);
            l2 = quarter(l1, w1, h1, w2, h2, rows);
            w3 = Math.max(1, w2 / 4);
            h3 = Math.max(1, h2 / 4);
            l3 = quarter(l2, w2, h2, w3, h3, rows);
        }

        private static byte[] quarter(final byte[] in, final int w, final int h, final int ow,
                final int oh, Rows rows) throws InterruptedException {
            final byte[] out = new byte[ow * oh];
            rows.each(oh, 32, (from, to) -> {
                for (int r = from; r < to; r++) {
                    for (int x = 0; x < ow; x++) {
                        int s = 0;
                        int n = 0;
                        for (int j = 4 * r; j < Math.min(h, 4 * r + 4); j++) {
                            for (int i = 4 * x; i < Math.min(w, 4 * x + 4); i++) {
                                s += in[j * w + i] & 0xFF;
                                n++;
                            }
                        }
                        out[r * ow + x] = (byte) ((s + n / 2) / n);
                    }
                }
            });
            return out;
        }
    }

    /** Displacements per tile, in full-size pixels: alt(x + dx, y + dy) shows ref(x, y). */
    static final class Flow {
        final int cols;
        final int rows;
        /** Tile size in the pixels of the level it was found at. */
        final int tile;
        final int[] dx;
        final int[] dy;

        Flow(int cols, int rows, int tile) {
            this.cols = cols;
            this.rows = rows;
            this.tile = tile;
            dx = new int[cols * rows];
            dy = new int[cols * rows];
        }
    }

    private Aligner() {
    }

    static Flow align(final Pyramid ref, final Pyramid alt, Rows rows) throws InterruptedException {
        // The whole frame at 1/32 size: up to 8 cells, about 256 pixels of shake.
        int bestX = 0;
        int bestY = 0;
        double best = Double.MAX_VALUE;
        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -8; dx <= 8; dx++) {
                double c = cost(ref.l3, ref.w3, ref.h3, alt.l3, 0, 0, ref.w3, ref.h3, dx, dy, 1,
                        Double.MAX_VALUE);
                // Prefer less movement, so a featureless frame stays put, and one full of
                // repeats (a facade, a fence) does not lock on to the wrong one.
                c = c * (1.0 + 0.004 * (Math.abs(dx) + Math.abs(dy)))
                        + 0.3 * ref.w3 * ref.h3 * (Math.abs(dx) + Math.abs(dy));
                if (c < best) {
                    best = c;
                    bestX = dx;
                    bestY = dy;
                }
            }
        }
        Flow coarse = new Flow(1, 1, Integer.MAX_VALUE);
        coarse.dx[0] = bestX;
        coarse.dy[0] = bestY;

        // 1/8 size, 32-pixel tiles (256 px of the photo); the start is off by up to 4 cells.
        Flow f2 = refine(ref.l2, ref.w2, ref.h2, alt.l2, coarse, 4, 32, 5, 1, rows);
        median(f2);
        // 1/2 size, 32-pixel tiles (64 px of the photo).
        Flow f1 = refine(ref.l1, ref.w1, ref.h1, alt.l1, f2, 4, 32, 4, 2, rows);
        median(f1);
        // Full size, 64-pixel tiles, final whole-pixel position.
        return refine(ref.l0, ref.w0, ref.h0, alt.l0, f1, 2, TILE, 2, 3, rows);
    }

    /**
     * @param scale  how much bigger this level is than the one {@code start} was found at
     * @param radius search distance around the starting guess
     * @param skip   compare every {@code skip}th row
     */
    private static Flow refine(final byte[] ref, final int w, final int h, final byte[] alt,
            final Flow start, final int scale, final int tile, final int radius, final int skip,
            Rows rows) throws InterruptedException {
        final int cols = Math.max(1, (w + tile - 1) / tile);
        final int rowsN = Math.max(1, (h + tile - 1) / tile);
        final Flow out = new Flow(cols, rowsN, tile);
        rows.each(rowsN, 1, (from, to) -> {
            for (int ty = from; ty < to; ty++) {
                for (int tx = 0; tx < cols; tx++) {
                    int x0 = Math.max(0, Math.min(w - tile, tx * tile));
                    int y0 = Math.max(0, Math.min(h - tile, ty * tile));
                    int tw = Math.min(tile, w);
                    int th = Math.min(tile, h);
                    // Starting guesses: the coarser tile here and its neighbours on this side.
                    float cx = (x0 + tw * 0.5f) / scale / start.tile - 0.5f;
                    float cy = (y0 + th * 0.5f) / scale / start.tile - 0.5f;
                    int sx = start.cols == 1 ? 0 : clamp((int) Math.floor(cx), 0, start.cols - 1);
                    int sy = start.rows == 1 ? 0 : clamp((int) Math.floor(cy), 0, start.rows - 1);
                    int sx1 = Math.min(start.cols - 1, sx + 1);
                    int sy1 = Math.min(start.rows - 1, sy + 1);
                    int gx = 0;
                    int gy = 0;
                    double best = Double.MAX_VALUE;
                    for (int k = 0; k < 4; k++) {
                        int s = ((k & 2) == 0 ? sy : sy1) * start.cols + ((k & 1) == 0 ? sx : sx1);
                        int dx = start.dx[s] * scale;
                        int dy = start.dy[s] * scale;
                        if (k > 0 && dx == gx && dy == gy) {
                            continue;
                        }
                        double c = cost(ref, w, h, alt, x0, y0, tw, th, dx, dy, skip, best);
                        if (c < best) {
                            best = c;
                            gx = dx;
                            gy = dy;
                        }
                    }
                    int bx = gx;
                    int by = gy;
                    // Moving away from the guess must pay for itself, so noise in flat areas
                    // does not scatter the field.
                    double step = 0.015 * tw * ((th + skip - 1) / skip);
                    for (int dy = -radius; dy <= radius; dy++) {
                        for (int dx = -radius; dx <= radius; dx++) {
                            if (dx == 0 && dy == 0) {
                                continue;
                            }
                            double penalty = step * (Math.abs(dx) + Math.abs(dy));
                            double c = cost(ref, w, h, alt, x0, y0, tw, th, gx + dx, gy + dy,
                                    skip, best - penalty) + penalty;
                            if (c < best) {
                                best = c;
                                bx = gx + dx;
                                by = gy + dy;
                            }
                        }
                    }
                    out.dx[ty * cols + tx] = bx;
                    out.dy[ty * cols + tx] = by;
                }
            }
        });
        return out;
    }

    /**
     * Sum of absolute differences over a tile, scaled up for the part that falls outside the
     * other frame. Gives up once it passes {@code limit}.
     */
    static double cost(byte[] ref, int w, int h, byte[] alt, int x0, int y0, int tw, int th,
            int dx, int dy, int skip, double limit) {
        int xa = Math.max(x0, -dx);
        int xb = Math.min(x0 + tw, w - dx);
        int ya = Math.max(y0, -dy);
        int yb = Math.min(y0 + th, h - dy);
        if (xb - xa < tw / 2 || yb - ya < th / 2) {
            return Double.MAX_VALUE;
        }
        double scale = (tw * (double) th) / ((xb - xa) * (double) (yb - ya));
        long stop = limit >= 1e15 ? Long.MAX_VALUE : (long) (limit / scale) + 1;
        long sum = 0;
        for (int y = ya; y < yb; y += skip) {
            int a = y * w + xa;
            int b = (y + dy) * w + xa + dx;
            int rowSum = 0;
            for (int n = xb - xa; n > 0; n--) {
                int d = (ref[a++] & 0xFF) - (alt[b++] & 0xFF);
                rowSum += d < 0 ? -d : d;
            }
            sum += rowSum;
            if (sum > stop) {
                return Double.MAX_VALUE;
            }
        }
        return sum * scale;
    }

    /** Replaces each displacement by the median of its 3x3 neighbourhood. */
    private static void median(Flow f) {
        if (f.cols < 3 || f.rows < 3) {
            return;
        }
        int[] ox = f.dx.clone();
        int[] oy = f.dy.clone();
        int[] a = new int[9];
        int[] b = new int[9];
        for (int y = 0; y < f.rows; y++) {
            for (int x = 0; x < f.cols; x++) {
                int n = 0;
                for (int j = Math.max(0, y - 1); j <= Math.min(f.rows - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(f.cols - 1, x + 1); i++) {
                        a[n] = ox[j * f.cols + i];
                        b[n] = oy[j * f.cols + i];
                        n++;
                    }
                }
                Arrays.sort(a, 0, n);
                Arrays.sort(b, 0, n);
                f.dx[y * f.cols + x] = a[n / 2];
                f.dy[y * f.cols + x] = b[n / 2];
            }
        }
    }

    static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
