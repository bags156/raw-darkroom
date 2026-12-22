package io.github.bags156.rawdarkroom.photo;

/**
 * How one RAW frame moved relative to the reference, to a fraction of a pixel, on a grid of small
 * blocks. Found on half-size brightness pictures, given in sensor pixels.
 */
final class RawFlow {

    /** Block size in half-size pixels. */
    static final int BLOCK = 16;
    private static final int WINDOW = 24;

    final int cols;
    final int rows;
    /** The other frame at (x + dx, y + dy) shows what the reference shows at (x, y). */
    final float[] dx;
    final float[] dy;

    private RawFlow(int cols, int rows) {
        this.cols = cols;
        this.rows = rows;
        dx = new float[cols * rows];
        dy = new float[cols * rows];
    }

    static RawFlow none(int w, int h) {
        return new RawFlow((w + BLOCK - 1) / BLOCK, (h + BLOCK - 1) / BLOCK);
    }

    /** @param ref the reference's half-size brightness, 0..255; {@code alt} likewise */
    static RawFlow find(final Aligner.Pyramid refPyramid, final byte[] ref, final byte[] alt,
            final int w, final int h, Rows rows) throws InterruptedException {
        Aligner.Flow whole = Aligner.align(refPyramid, new Aligner.Pyramid(alt, w, h, rows), rows);
        final BurstMerger.Blocks blocks = BurstMerger.Blocks.from(whole, ref, alt, w, h, rows);
        final RawFlow f = none(w, h);
        rows.each(f.rows, 4, (from, to) -> {
            float[] start = new float[2];
            boolean fast = Native.ready();
            for (int by = from; by < to; by++) {
                for (int bx = 0; bx < f.cols; bx++) {
                    int px = Math.min(w - 1, bx * BLOCK + BLOCK / 2);
                    int py = Math.min(h - 1, by * BLOCK + BLOCK / 2);
                    start[0] = blocks.dxAt(px, py);
                    start[1] = blocks.dyAt(px, py);
                    if (fast) {
                        f.dx[by * f.cols + bx] = start[0];
                        f.dy[by * f.cols + bx] = start[1];
                        continue;
                    }
                    refine(ref, alt, w, h, px - WINDOW / 2, py - WINDOW / 2, start);
                    f.dx[by * f.cols + bx] = 2f * start[0];
                    f.dy[by * f.cols + bx] = 2f * start[1];
                }
            }
            if (fast) {
                Native.refine(ref, alt, w, h, f.cols, from, to, f.dx, f.dy);
            }
        });
        return f;
    }

    /** Two Lucas-Kanade steps from a whole-pixel start. */
    private static void refine(byte[] ref, byte[] alt, int w, int h, int x0, int y0, float[] d) {
        float ox = d[0];
        float oy = d[1];
        for (int pass = 0; pass < 2; pass++) {
            int ix = (int) Math.floor(d[0]);
            int iy = (int) Math.floor(d[1]);
            float fx = d[0] - ix;
            float fy = d[1] - iy;
            int l = Math.max(1, Math.max(x0, -ix));
            int t = Math.max(1, Math.max(y0, -iy));
            int r = Math.min(w - 2, Math.min(x0 + WINDOW, w - 2 - ix));
            int b = Math.min(h - 2, Math.min(y0 + WINDOW, h - 2 - iy));
            if (r - l < 8 || b - t < 8) {
                return;
            }
            float w00 = (1 - fx) * (1 - fy);
            float w01 = fx * (1 - fy);
            float w10 = (1 - fx) * fy;
            float w11 = fx * fy;
            float gxx = 0;
            float gxy = 0;
            float gyy = 0;
            float ex = 0;
            float ey = 0;
            for (int y = t; y < b; y++) {
                int i = y * w;
                int j = (y + iy) * w + ix;
                for (int x = l; x < r; x++) {
                    float gx = ((ref[i + x + 1] & 0xFF) - (ref[i + x - 1] & 0xFF)) * 0.5f;
                    float gy = ((ref[i + x + w] & 0xFF) - (ref[i + x - w] & 0xFF)) * 0.5f;
                    float a = w00 * (alt[j + x] & 0xFF) + w01 * (alt[j + x + 1] & 0xFF)
                            + w10 * (alt[j + x + w] & 0xFF) + w11 * (alt[j + x + w + 1] & 0xFF);
                    float e = (ref[i + x] & 0xFF) - a;
                    // Things that moved on their own must not drag the block along.
                    float trust = 1f / (1f + e * e * 0.004f);
                    float tx = gx * trust;
                    float ty = gy * trust;
                    gxx += gx * tx;
                    gxy += gx * ty;
                    gyy += gy * ty;
                    ex += tx * e;
                    ey += ty * e;
                }
            }
            float damp = 40f;
            float a = gxx + damp;
            float c = gyy + damp;
            float det = a * c - gxy * gxy;
            if (!(det > 1f)) {
                return;
            }
            float sx = (c * ex - gxy * ey) / det;
            float sy = (a * ey - gxy * ex) / det;
            float nx = d[0] + Math.max(-0.8f, Math.min(0.8f, sx));
            float ny = d[1] + Math.max(-0.8f, Math.min(0.8f, sy));
            if (Math.abs(nx - ox) > 1.3f || Math.abs(ny - oy) > 1.3f) {
                return;
            }
            d[0] = nx;
            d[1] = ny;
        }
    }

    /** Movement at sensor position (x, y), blended between blocks unless they disagree. */
    void at(float x, float y, float[] out) {
        float gx = x * (0.5f / BLOCK) - 0.5f;
        float gy = y * (0.5f / BLOCK) - 0.5f;
        gx = gx < 0f ? 0f : Math.min(cols - 1, gx);
        gy = gy < 0f ? 0f : Math.min(rows - 1, gy);
        int x0 = (int) gx;
        int y0 = (int) gy;
        int x1 = Math.min(cols - 1, x0 + 1);
        int y1 = Math.min(rows - 1, y0 + 1);
        float fx = gx - x0;
        float fy = gy - y0;
        int i00 = y0 * cols + x0;
        int i01 = y0 * cols + x1;
        int i10 = y1 * cols + x0;
        int i11 = y1 * cols + x1;
        if (far(i00, i01) || far(i00, i10) || far(i11, i01) || far(i11, i10)) {
            int i = (fy < 0.5f ? y0 : y1) * cols + (fx < 0.5f ? x0 : x1);
            out[0] = dx[i];
            out[1] = dy[i];
            return;
        }
        float a = (1 - fx) * (1 - fy);
        float b = fx * (1 - fy);
        float c = (1 - fx) * fy;
        float d = fx * fy;
        out[0] = a * dx[i00] + b * dx[i01] + c * dx[i10] + d * dx[i11];
        out[1] = a * dy[i00] + b * dy[i01] + c * dy[i10] + d * dy[i11];
    }

    private boolean far(int i, int j) {
        return Math.abs(dx[i] - dx[j]) > 3f || Math.abs(dy[i] - dy[j]) > 3f;
    }

    /** Smallest and largest vertical movement for sensor rows {@code from..to}. */
    void rangeY(float from, float to, float[] out) {
        int r0 = Math.max(0, Math.min(rows - 1, (int) (from * (0.5f / BLOCK) - 0.5f)));
        int r1 = Math.max(0, Math.min(rows - 1, (int) (to * (0.5f / BLOCK) - 0.5f) + 1));
        float lo = Float.MAX_VALUE;
        float hi = -Float.MAX_VALUE;
        for (int i = r0 * cols; i < (r1 + 1) * cols; i++) {
            lo = Math.min(lo, dy[i]);
            hi = Math.max(hi, dy[i]);
        }
        out[0] = lo;
        out[1] = hi;
    }
}
