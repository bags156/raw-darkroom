package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Merges a burst into one clean photo. Usage: construct with the sharpest normally exposed frame,
 * {@link #add} the other normal frames, {@link #addDark} any underexposed ones, then
 * {@link #finish}.
 *
 * <p>Every frame is aligned to the reference and averaged in, pixel by pixel, only where it
 * agrees with the reference to within the noise. The noise is measured from the burst itself, so
 * it adapts to the light and to whatever the phone's own processing did. Anything that moved
 * keeps the reference frame's version, so there is no ghosting. Frames are handled one at a
 * time, which keeps memory use flat however long the burst is.
 *
 * <p>Underexposed frames supply the highlights the normal exposure clipped.
 */
public final class BurstMerger {

    /** The weight of a frame that agrees fully. */
    private static final int FULL = 16;
    private static final int BLOCK = 16;
    private static final int BINS = 16;
    /** The share of differences the noise estimate looks at, and where it falls on a bell curve. */
    private static final float QUANTILE = 0.36f;
    private static final float QUANTILE_SIGMAS = 0.4677f;

    private final int w;
    private final int h;
    private final int cw;
    private final int ch;
    private final Rows rows;
    private final Frame ref;
    private final Aligner.Pyramid refPyramid;

    private final char[] sumY;
    private final byte[] weightY;
    private final char[] sumCb;
    private final char[] sumCr;
    private final byte[] weightC;
    private int frames = 1;

    /** Measured spread of the difference between two frames, by brightness: pixel, 2x2, colour. */
    private float[] sigmaPixel;
    private float[] sigmaCell;
    private float[] sigmaColour;

    // Highlights from darker frames, allocated when the first one arrives.
    private char[] darkY;
    private short[] darkCb;
    private short[] darkCr;
    private byte[] darkWeight;
    private byte[] darkWant;
    private float headroom = 1f;
    private int darkFrames;

    public BurstMerger(Frame reference, Rows rows) throws InterruptedException {
        this.ref = reference;
        this.rows = rows;
        w = reference.width;
        h = reference.height;
        cw = w / 2;
        ch = h / 2;
        refPyramid = new Aligner.Pyramid(reference.y, w, h, rows);
        sumY = new char[w * h];
        weightY = new byte[w * h];
        sumCb = new char[cw * ch];
        sumCr = new char[cw * ch];
        weightC = new byte[cw * ch];
        for (int i = 0; i < sumY.length; i++) {
            sumY[i] = (char) ((ref.y[i] & 0xFF) * FULL);
        }
        for (int i = 0; i < sumCb.length; i++) {
            sumCb[i] = (char) ((ref.cb[i] & 0xFF) * FULL);
            sumCr[i] = (char) ((ref.cr[i] & 0xFF) * FULL);
        }
        Arrays.fill(weightY, (byte) FULL);
        Arrays.fill(weightC, (byte) FULL);
    }

    // ------------------------------------------------------------------ Normally exposed frames

    /** Averages in another frame of the same exposure. At most 14 in total fit the counters. */
    public void add(final Frame alt) throws InterruptedException {
        check(alt);
        if (frames >= 15) {
            return;
        }
        Aligner.Pyramid pyramid = new Aligner.Pyramid(alt.y, w, h, rows);
        final Blocks blocks = Blocks.from(Aligner.align(refPyramid, pyramid, rows), ref.y, alt.y,
                w, h, rows);
        if (sigmaPixel == null) {
            measureNoise(alt, blocks);
            removeStrayPixels();
        }
        final float[] vPixel = squares(sigmaPixel);
        final float[] vCell = inverseSquares(sigmaCell);
        final float[] vColour = inverseSquares(sigmaColour);

        rows.each(ch, 32, (from, to) -> {
            int top = Math.max(0, from - 1);
            int bottom = Math.min(ch, to + 1);
            int n = bottom - top;
            byte[] wy = new byte[w * 2 * n];
            byte[] wb = new byte[cw * n];
            byte[] wr = new byte[cw * n];
            blocks.warp(alt, w, h, top, bottom, wy, wb, wr);

            // How far each 2x2 cell is from the reference, in units of the expected noise.
            float[] err = new float[cw * n];
            for (int r = 0; r < n; r++) {
                int ry = (top + r) * 2 * w;
                int ay = r * 2 * w;
                int rc = (top + r) * cw;
                int ac = r * cw;
                for (int x = 0; x < cw; x++) {
                    int i = ry + 2 * x;
                    int j = ay + 2 * x;
                    int sr = (ref.y[i] & 0xFF) + (ref.y[i + 1] & 0xFF)
                            + (ref.y[i + w] & 0xFF) + (ref.y[i + w + 1] & 0xFF);
                    int sa = (wy[j] & 0xFF) + (wy[j + 1] & 0xFF)
                            + (wy[j + w] & 0xFF) + (wy[j + w + 1] & 0xFF);
                    float d = (sr - sa) * 0.25f;
                    int db = (ref.cb[rc + x] & 0xFF) - (wb[ac + x] & 0xFF);
                    int dr = (ref.cr[rc + x] & 0xFF) - (wr[ac + x] & 0xFF);
                    int level = sr >> 2;
                    float ey = d * d * vCell[level];
                    float ec = (db * db + dr * dr) * 0.5f * vColour[level];
                    err[ac + x] = ey > ec ? ey : ec;
                }
            }
            for (int r = from; r < to; r++) {
                int k = r - top;
                int up = (k > 0 ? k - 1 : k) * cw;
                int mid = k * cw;
                int down = (k < n - 1 ? k + 1 : k) * cw;
                int ry = r * 2 * w;
                int ay = k * 2 * w;
                for (int x = 0; x < cw; x++) {
                    int l = x > 0 ? x - 1 : x;
                    int rr = x < cw - 1 ? x + 1 : x;
                    float e = (err[up + l] + err[up + x] + err[up + rr]
                            + err[mid + l] + err[mid + x] + err[mid + rr]
                            + err[down + l] + err[down + x] + err[down + rr]) * (1f / 9f);
                    // Fully trusted up to about twice the expected difference, ignored past 5x.
                    float agree = e <= 2.2f ? 1f : (e >= 5.5f ? 0f : (5.5f - e) * (1f / 3.3f));
                    if (agree <= 0.02f) {
                        continue;
                    }
                    int wc = (int) (FULL * agree + 0.5f);
                    int ci = r * cw + x;
                    sumCb[ci] += (char) (wc * (wb[mid + x] & 0xFF));
                    sumCr[ci] += (char) (wc * (wr[mid + x] & 0xFF));
                    weightC[ci] += (byte) wc;
                    for (int p = 0; p < 4; p++) {
                        int i = ry + 2 * x + (p & 1) + (p >> 1) * w;
                        int a = wy[ay + 2 * x + (p & 1) + (p >> 1) * w] & 0xFF;
                        int b = ref.y[i] & 0xFF;
                        int d = a - b;
                        // Single pixels that differ by more than noise explains (an edge caught
                        // half a pixel off) count for less, which keeps edges crisp. They never
                        // count for nothing, or a bad pixel in the reference would survive.
                        float limit = 9f * vPixel[b];
                        float d2 = d * d;
                        int wp = d2 <= limit ? wc
                                : (int) (wc * Math.max(0.45f, limit / d2) + 0.5f);
                        sumY[i] += (char) (wp * a);
                        weightY[i] += (byte) wp;
                    }
                }
            }
        });
        frames++;
    }

    /**
     * Measures how much two aligned frames differ from noise alone, by brightness. Only the
     * better-matching pixels are used, so parts that moved or did not line up have no say.
     */
    private void measureNoise(final Frame alt, final Blocks blocks) {
        int[][] pixel = new int[BINS][256];
        int[][] cell = new int[BINS][1024];
        int[][] colour = new int[BINS][512];
        byte[] wy = new byte[w * 2 * 8];
        byte[] wb = new byte[cw * 8];
        byte[] wr = new byte[cw * 8];
        int step = Math.max(8, ch / 48 / 8 * 8);
        for (int top = 0; top + 8 <= ch; top += step) {
            blocks.warp(alt, w, h, top, top + 8, wy, wb, wr);
            for (int r = 0; r < 8; r += 2) {
                int ry = (top + r) * 2 * w;
                int ay = r * 2 * w;
                for (int x = 4; x < cw - 4; x += 3) {
                    int i = ry + 2 * x;
                    int j = ay + 2 * x;
                    int sr = (ref.y[i] & 0xFF) + (ref.y[i + 1] & 0xFF)
                            + (ref.y[i + w] & 0xFF) + (ref.y[i + w + 1] & 0xFF);
                    int sa = (wy[j] & 0xFF) + (wy[j + 1] & 0xFF)
                            + (wy[j + w] & 0xFF) + (wy[j + w + 1] & 0xFF);
                    int bin = sr >> 6;
                    if (sr < 12 || sr > 1000) {
                        continue; // Black and white are clipped: no noise to see.
                    }
                    pixel[bin][Math.abs((ref.y[i] & 0xFF) - (wy[j] & 0xFF))]++;
                    cell[bin][Math.abs(sr - sa)]++;
                    int c = (top + r) * cw + x;
                    colour[bin][Math.abs((ref.cb[c] & 0xFF) - (wb[r * cw + x] & 0xFF))]++;
                    colour[bin][Math.abs((ref.cr[c] & 0xFF) - (wr[r * cw + x] & 0xFF))]++;
                }
            }
        }
        sigmaPixel = curve(pixel, 1f, 0.9f);
        sigmaCell = curve(cell, 0.25f, 0.55f);
        sigmaColour = curve(colour, 1f, 0.6f);
    }

    /**
     * Pulls in reference pixels that stick out from all eight neighbours by more than noise can:
     * sensor faults, which the merge would otherwise keep because no other frame agrees.
     */
    private void removeStrayPixels() throws InterruptedException {
        rows.each(h, 64, (from, to) -> {
            for (int r = Math.max(1, from); r < Math.min(h - 1, to); r++) {
                for (int x = 1; x < w - 1; x++) {
                    int i = r * w + x;
                    int v = ref.y[i] & 0xFF;
                    int l = ref.y[i - 1] & 0xFF;
                    int rr = ref.y[i + 1] & 0xFF;
                    if (v >= Math.min(l, rr) && v <= Math.max(l, rr)) {
                        continue;
                    }
                    int lo = Math.min(l, rr);
                    int hi = Math.max(l, rr);
                    for (int d = -1; d <= 1; d++) {
                        int u = ref.y[i - w + d] & 0xFF;
                        int b = ref.y[i + w + d] & 0xFF;
                        lo = Math.min(lo, Math.min(u, b));
                        hi = Math.max(hi, Math.max(u, b));
                    }
                    float slack = 1.6f * sigmaPixel[v];
                    if (v > hi + slack) {
                        sumY[i] = (char) (hi * FULL);
                    } else if (v < lo - slack) {
                        sumY[i] = (char) (lo * FULL);
                    }
                }
            }
        });
    }

    /** Turns difference histograms into a smooth spread for each of the 256 levels. */
    private static float[] curve(int[][] hist, float unit, float floor) {
        float[] bins = new float[BINS];
        for (int b = 0; b < BINS; b++) {
            long total = 0;
            for (int c : hist[b]) {
                total += c;
            }
            bins[b] = -1f;
            if (total < 200) {
                continue;
            }
            // A low quantile rather than the middle one, so that up to half the pixels may have
            // moved without disturbing it. Interpolated, because values are whole numbers.
            long target = Math.round(total * QUANTILE);
            long seen = 0;
            for (int v = 0; v < hist[b].length; v++) {
                if (seen + hist[b][v] >= target) {
                    float inside = (target - seen) / (float) Math.max(1, hist[b][v]);
                    float q = v == 0 ? 0.5f * inside : v - 0.5f + inside;
                    bins[b] = Math.max(floor, q * unit / QUANTILE_SIGMAS);
                    break;
                }
                seen += hist[b][v];
            }
        }
        // A brightness found only on something that moved reads as wildly noisy, so no level may
        // stray far from what most of the picture shows. Deep shadows are left out of that
        // judgement: phones often crush or smooth them until they look perfectly clean, which
        // says nothing about the rest.
        float usual = typical(hist, bins, 2);
        if (usual < 0f) {
            usual = typical(hist, bins, 0);
        }
        if (usual >= 0f) {
            for (int b = 0; b < BINS; b++) {
                bins[b] = Math.min(bins[b], usual * (b < 2 ? 3.5f : 1.6f));
            }
        }
        // Fill the gaps from the nearest measured level.
        float[] filled = new float[BINS];
        for (int b = 0; b < BINS; b++) {
            float v = -1f;
            for (int d = 0; d < BINS && v < 0f; d++) {
                if (b - d >= 0 && bins[b - d] >= 0f) {
                    v = bins[b - d];
                } else if (b + d < BINS && bins[b + d] >= 0f) {
                    v = bins[b + d];
                }
            }
            filled[b] = v < 0f ? floor * 2f : v;
        }
        float[] out = new float[256];
        for (int i = 0; i < 256; i++) {
            float p = (i - 7.5f) / 16f;
            int b0 = Aligner.clamp((int) Math.floor(p), 0, BINS - 1);
            int b1 = Math.min(BINS - 1, b0 + 1);
            float t = Math.max(0f, Math.min(1f, p - b0));
            out[i] = filled[b0] * (1f - t) + filled[b1] * t;
        }
        return out;
    }

    /** The spread that half the measured pixels stay below, from bin {@code first} up. */
    private static float typical(int[][] hist, float[] bins, int first) {
        long[] count = new long[BINS];
        long total = 0;
        long everything = 0;
        for (int b = 0; b < BINS; b++) {
            for (int c : hist[b]) {
                count[b] += c;
            }
            everything += count[b];
            if (b >= first && bins[b] >= 0f) {
                total += count[b];
            } else {
                count[b] = 0;
            }
        }
        if (total == 0 || total < everything / 20) {
            return -1f;
        }
        long seen = 0;
        float level = 0f;
        while (seen < (total + 1) / 2) {
            // The next calmest bin; there are only sixteen.
            int next = -1;
            for (int b = 0; b < BINS; b++) {
                if (count[b] > 0 && (next < 0 || bins[b] < bins[next])) {
                    next = b;
                }
            }
            level = bins[next];
            seen += count[next];
            count[next] = 0;
        }
        return level;
    }

    // ------------------------------------------------------------------------- Darker frames

    /**
     * Recovers highlights from an underexposed frame. How much darker it is gets measured from
     * the pictures, not taken from the camera's word.
     *
     * @return false if the frame was no use (nothing clipped, or it is not really darker)
     */
    public boolean addDark(final Frame alt) throws InterruptedException {
        check(alt);
        if (darkFrames >= 4) {
            return false; // The sums are sized for four.
        }
        if (darkWant == null) {
            findHighlights();
        }
        if (darkY == null) {
            return false;
        }
        // Bring it to the reference's brightness so the two can be lined up.
        final byte[] map = matchLevels(alt);
        final byte[] bright = new byte[w * h];
        rows.each(h, 64, (from, to) -> {
            for (int i = from * w; i < to * w; i++) {
                bright[i] = map[alt.y[i] & 0xFF];
            }
        });
        Aligner.Flow flow = Aligner.align(refPyramid, new Aligner.Pyramid(bright, w, h, rows), rows);
        final Blocks blocks = Blocks.from(flow, ref.y, bright, w, h, rows);

        final float gain = measureGain(alt, blocks);
        if (gain < 1.6f) {
            return false;
        }
        rows.each(ch, 32, (from, to) -> {
            byte[] wy = new byte[w * 2 * (to - from)];
            byte[] wb = new byte[cw * (to - from)];
            byte[] wr = new byte[cw * (to - from)];
            blocks.warp(alt, w, h, from, to, wy, wb, wr);
            float[] ext = new float[3];
            for (int r = from; r < to; r++) {
                int k = r - from;
                for (int x = 0; x < cw; x++) {
                    int ci = r * cw + x;
                    if (darkWant[ci] == 0) {
                        continue;
                    }
                    int i = r * 2 * w + 2 * x;
                    int j = k * 2 * w + 2 * x;
                    float yRef = ((ref.y[i] & 0xFF) + (ref.y[i + 1] & 0xFF)
                            + (ref.y[i + w] & 0xFF) + (ref.y[i + w + 1] & 0xFF)) * 0.25f;
                    float yAlt = ((wy[j] & 0xFF) + (wy[j + 1] & 0xFF)
                            + (wy[j + w] & 0xFF) + (wy[j + w + 1] & 0xFF)) * 0.25f;
                    // Where the reference is blown out, the darker frame must be bright too.
                    // If it is not, something moved: keep the reference.
                    float ratio = Curves.linear(yAlt) * gain / Curves.linear(yRef);
                    float ok = (ratio - 0.55f) * 4f;
                    if (ok <= 0f) {
                        continue;
                    }
                    int weight = Math.max(1, Math.round(Math.min(1f, ok) * 16f));
                    float cb = (wb[k * cw + x] & 0xFF) - 128f;
                    float cr = (wr[k * cw + x] & 0xFF) - 128f;
                    float cbSum = 0f;
                    float crSum = 0f;
                    for (int p = 0; p < 4; p++) {
                        int o = (p & 1) + (p >> 1) * w;
                        brighten(wy[j + o] & 0xFF, cb, cr, gain, ext);
                        darkY[i + o] += (char) (weight * ext[0] + 0.5f);
                        cbSum += ext[1];
                        crSum += ext[2];
                    }
                    darkCb[ci] += (short) Math.round(weight * cbSum * 0.25f);
                    darkCr[ci] += (short) Math.round(weight * crSum * 0.25f);
                    darkWeight[ci] += (byte) weight;
                }
            }
        });
        headroom = Math.max(headroom, gain);
        darkFrames++;
        return true;
    }

    /** Raises a dark frame's pixel by {@code gain} in linear light; the curve runs past 255. */
    private static void brighten(float y, float cb, float cr, float gain, float[] out) {
        float r = Curves.extend(y + 1.402f * cr, gain);
        float g = Curves.extend(y - 0.344136f * cb - 0.714136f * cr, gain);
        float b = Curves.extend(y + 1.772f * cb, gain);
        out[0] = 0.299f * r + 0.587f * g + 0.114f * b;
        out[1] = -0.168736f * r - 0.331264f * g + 0.5f * b;
        out[2] = 0.5f * r - 0.418688f * g - 0.081312f * b;
    }

    /** Marks where the reference is near clipping in any channel, with soft edges. */
    private void findHighlights() throws InterruptedException {
        final byte[] raw = new byte[cw * ch];
        final int[] counts = new int[ch];
        rows.each(ch, 32, (from, to) -> {
            for (int r = from; r < to; r++) {
                int n = 0;
                for (int x = 0; x < cw; x++) {
                    int i = r * 2 * w + 2 * x;
                    int y = Math.max(Math.max(ref.y[i] & 0xFF, ref.y[i + 1] & 0xFF),
                            Math.max(ref.y[i + w] & 0xFF, ref.y[i + w + 1] & 0xFF));
                    float cb = (ref.cb[r * cw + x] & 0xFF) - 128f;
                    float cr = (ref.cr[r * cw + x] & 0xFF) - 128f;
                    float max = Math.max(y + 1.402f * cr, Math.max(
                            y - 0.344136f * cb - 0.714136f * cr, y + 1.772f * cb));
                    // Only near clipping: below that, the many normal frames are far cleaner.
                    float t = (max - 224f) / 24f;
                    t = t <= 0f ? 0f : Math.min(1f, t);
                    raw[r * cw + x] = (byte) Math.round(200f * t * t * (3f - 2f * t));
                    if (t >= 0.8f) {
                        n++;
                    }
                }
                counts[r] = n;
            }
        });
        long clipped = 0;
        for (int c : counts) {
            clipped += c;
        }
        darkWant = new byte[cw * ch];
        if (clipped < cw * (long) ch / 2500) {
            return; // Nothing worth recovering.
        }
        // A small blur, so recovered areas join the rest without a visible line.
        rows.each(ch, 32, (from, to) -> {
            for (int r = from; r < to; r++) {
                for (int x = 0; x < cw; x++) {
                    int s = 0;
                    int n = 0;
                    for (int j = Math.max(0, r - 2); j <= Math.min(ch - 1, r + 2); j++) {
                        for (int i = Math.max(0, x - 2); i <= Math.min(cw - 1, x + 2); i++) {
                            s += raw[j * cw + i] & 0xFF;
                            n++;
                        }
                    }
                    darkWant[r * cw + x] = (byte) (s / n);
                }
            }
        });
        darkY = new char[w * h];
        darkCb = new short[cw * ch];
        darkCr = new short[cw * ch];
        darkWeight = new byte[cw * ch];
    }

    /** A lookup that gives the dark frame the reference's spread of levels. */
    private byte[] matchLevels(Frame alt) {
        long[] a = histogram(ref.y);
        long[] b = histogram(alt.y);
        byte[] map = new byte[256];
        long total = 0;
        for (long v : a) {
            total += v;
        }
        long seenB = 0;
        long seenA = 0;
        int level = 0;
        for (int v = 0; v < 256; v++) {
            long middle = seenB + b[v] / 2;
            while (level < 255 && seenA + a[level] <= middle && seenA < total) {
                seenA += a[level];
                level++;
            }
            map[v] = (byte) level;
            seenB += b[v];
        }
        return map;
    }

    private long[] histogram(byte[] y) {
        long[] n = new long[256];
        for (int i = 0; i < y.length; i += 7) {
            n[y[i] & 0xFF]++;
        }
        return n;
    }

    /**
     * How much brighter the reference is, in linear light, judged where both frames are well
     * exposed and as close to the highlights as possible, which is where they will be joined.
     */
    private float measureGain(Frame alt, Blocks blocks) {
        int[] hist = new int[1200];
        int total = 0;
        byte[] wy = new byte[w * 2 * 8];
        byte[] wb = new byte[cw * 8];
        byte[] wr = new byte[cw * 8];
        for (int pass = 0; pass < 2 && total < 400; pass++) {
            int lo = pass == 0 ? 150 : 60;
            for (int top = 0; top + 8 <= ch; top += 16) {
                blocks.warp(alt, w, h, top, top + 8, wy, wb, wr);
                for (int r = 0; r < 8; r++) {
                    int ry = (top + r) * 2 * w;
                    int ay = r * 2 * w;
                    for (int x = 2; x < cw - 2; x += 2) {
                        int i = ry + 2 * x;
                        int j = ay + 2 * x;
                        int sr = ((ref.y[i] & 0xFF) + (ref.y[i + 1] & 0xFF)
                                + (ref.y[i + w] & 0xFF) + (ref.y[i + w + 1] & 0xFF)) >> 2;
                        int sa = (wy[j] & 0xFF) + (wy[j + 1] & 0xFF)
                                + (wy[j + w] & 0xFF) + (wy[j + w + 1] & 0xFF);
                        if (sr < lo || sr > 225 || sa < 24) {
                            continue;
                        }
                        double stops = Math.log(Curves.linear(sr) / Curves.linear(sa * 0.25f))
                                / Math.log(2);
                        int bin = (int) ((stops + 2) * 150);
                        if (bin >= 0 && bin < hist.length) {
                            hist[bin]++;
                            total++;
                        }
                    }
                }
            }
        }
        if (total < 60) {
            return 0f;
        }
        int seen = 0;
        for (int b = 0; b < hist.length; b++) {
            seen += hist[b];
            if (seen >= total / 2) {
                return (float) Math.pow(2, (b + 0.5) / 150.0 - 2);
            }
        }
        return 0f;
    }

    // -------------------------------------------------------------------------------- Result

    /** The merged photo. The merger cannot be used afterwards. */
    public Merged finish() throws InterruptedException {
        final short[] cb = new short[cw * ch];
        final short[] cr = new short[cw * ch];
        final boolean dark = darkY != null;
        rows.each(ch, 32, (from, to) -> {
            for (int r = from; r < to; r++) {
                for (int x = 0; x < cw; x++) {
                    int ci = r * cw + x;
                    float inv = (float) Merged.SCALE / (weightC[ci] & 0xFF);
                    float b = sumCb[ci] * inv - 128f * Merged.SCALE;
                    float d = sumCr[ci] * inv - 128f * Merged.SCALE;
                    float t = 0f;
                    float dw = 0f;
                    if (dark && darkWeight[ci] != 0) {
                        dw = Merged.SCALE / (float) (darkWeight[ci] & 0xFF);
                        // One doubtful frame should not carry the highlight alone.
                        t = (darkWant[ci] & 0xFF) / 200f * Math.min(1f, (darkWeight[ci] & 0xFF) / 12f);
                        b += t * (darkCb[ci] * dw - b);
                        d += t * (darkCr[ci] * dw - d);
                    }
                    cb[ci] = (short) Math.max(-32767, Math.min(32767, Math.round(b)));
                    cr[ci] = (short) Math.max(-32767, Math.min(32767, Math.round(d)));
                    for (int p = 0; p < 4; p++) {
                        int i = r * 2 * w + 2 * x + (p & 1) + (p >> 1) * w;
                        float y = sumY[i] * (float) Merged.SCALE / (weightY[i] & 0xFF);
                        if (t > 0f) {
                            y += t * (darkY[i] * dw - y);
                        }
                        sumY[i] = (char) Math.max(0, Math.min(65535, Math.round(y)));
                    }
                }
            }
        });
        Merged m = new Merged(w, h, sumY, cb, cr);
        m.headroom = headroom;
        m.frames = frames;
        m.darkFrames = darkFrames;
        if (sigmaPixel != null) {
            // Spread of one frame's noise (a difference holds two frames' worth), averaged down.
            float k = (float) (1.0 / Math.sqrt(2.0 * frames));
            m.noisePixel = scaled(sigmaPixel, k);
            m.noiseCell = scaled(sigmaCell, k);
            m.noiseColour = scaled(sigmaColour, k);
        }
        darkY = null;
        darkCb = null;
        darkCr = null;
        return m;
    }

    private void check(Frame f) {
        if (f.width != w || f.height != h) {
            throw new IllegalArgumentException("frames differ in size");
        }
    }

    private static float[] scaled(float[] v, float k) {
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = v[i] * k;
        }
        return out;
    }

    private static float[] squares(float[] v) {
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = v[i] * v[i];
        }
        return out;
    }

    private static float[] inverseSquares(float[] v) {
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = 1f / (v[i] * v[i]);
        }
        return out;
    }

    // -------------------------------------------------------------------------------- Blocks

    /** The displacement of every 16x16 block, chosen from the tiles around it. */
    static final class Blocks {
        private final int cols;
        private final int rowsN;
        private final short[] dx;
        private final short[] dy;

        private Blocks(int cols, int rowsN) {
            this.cols = cols;
            this.rowsN = rowsN;
            dx = new short[cols * rowsN];
            dy = new short[cols * rowsN];
        }

        static Blocks from(final Aligner.Flow f, final byte[] ref, final byte[] alt, final int w,
                final int h, Rows rows) throws InterruptedException {
            final Blocks b = new Blocks((w + BLOCK - 1) / BLOCK, (h + BLOCK - 1) / BLOCK);
            rows.each(b.rowsN, 4, (from, to) -> {
                for (int by = from; by < to; by++) {
                    for (int bx = 0; bx < b.cols; bx++) {
                        float fx = (bx + 0.5f) * BLOCK / f.tile - 0.5f;
                        float fy = (by + 0.5f) * BLOCK / f.tile - 0.5f;
                        int x0 = Aligner.clamp((int) Math.floor(fx), 0, f.cols - 1);
                        int y0 = Aligner.clamp((int) Math.floor(fy), 0, f.rows - 1);
                        int x1 = Math.min(f.cols - 1, x0 + 1);
                        int y1 = Math.min(f.rows - 1, y0 + 1);
                        float ax = Math.max(0f, Math.min(1f, fx - x0));
                        float ay = Math.max(0f, Math.min(1f, fy - y0));
                        int i00 = y0 * f.cols + x0;
                        int i01 = y0 * f.cols + x1;
                        int i10 = y1 * f.cols + x0;
                        int i11 = y1 * f.cols + x1;
                        // First choice: blend the four tiles around the block. Next: each tile's
                        // own movement, for blocks at the edge of something moving.
                        int bestX = Math.round((f.dx[i00] * (1 - ax) + f.dx[i01] * ax) * (1 - ay)
                                + (f.dx[i10] * (1 - ax) + f.dx[i11] * ax) * ay);
                        int bestY = Math.round((f.dy[i00] * (1 - ax) + f.dy[i01] * ax) * (1 - ay)
                                + (f.dy[i10] * (1 - ax) + f.dy[i11] * ax) * ay);
                        int px = Math.min(w - BLOCK, bx * BLOCK);
                        int py = Math.min(h - BLOCK, by * BLOCK);
                        if (px >= 0 && py >= 0) {
                            double best = Aligner.cost(ref, w, h, alt, px, py, BLOCK, BLOCK,
                                    bestX, bestY, 1, Double.MAX_VALUE) * 0.96;
                            for (int k = 0; k < 4; k++) {
                                int i = k == 0 ? i00 : (k == 1 ? i01 : (k == 2 ? i10 : i11));
                                if (f.dx[i] == bestX && f.dy[i] == bestY) {
                                    continue;
                                }
                                double c = Aligner.cost(ref, w, h, alt, px, py, BLOCK, BLOCK,
                                        f.dx[i], f.dy[i], 1, best);
                                if (c < best) {
                                    best = c;
                                    bestX = f.dx[i];
                                    bestY = f.dy[i];
                                }
                            }
                        }
                        b.dx[by * b.cols + bx] = (short) bestX;
                        b.dy[by * b.cols + bx] = (short) bestY;
                    }
                }
            });
            return b;
        }

        int dxAt(int x, int y) {
            return dx[(y / BLOCK) * cols + x / BLOCK];
        }

        int dyAt(int x, int y) {
            return dy[(y / BLOCK) * cols + x / BLOCK];
        }

        /**
         * Copies the other frame into place over half-size rows {@code top..bottom}: brightness
         * for twice as many full rows, colour for those rows. Past the frame's edge the nearest
         * pixel repeats.
         */
        void warp(Frame alt, int w, int h, int top, int bottom, byte[] outY, byte[] outCb,
                byte[] outCr) {
            int cw = w / 2;
            int ch = h / 2;
            for (int r = 2 * top; r < 2 * bottom; r++) {
                int o = (r - 2 * top) * w;
                int row = (r / BLOCK) * cols;
                for (int bx = 0; bx < cols; bx++) {
                    int mx = dx[row + bx];
                    int sy = Aligner.clamp(r + dy[row + bx], 0, h - 1) * w;
                    int x0 = bx * BLOCK;
                    int x1 = Math.min(w, x0 + BLOCK);
                    if (x0 + mx >= 0 && x1 + mx <= w) {
                        System.arraycopy(alt.y, sy + x0 + mx, outY, o + x0, x1 - x0);
                    } else {
                        for (int x = x0; x < x1; x++) {
                            outY[o + x] = alt.y[sy + Aligner.clamp(x + mx, 0, w - 1)];
                        }
                    }
                }
            }
            int half = BLOCK / 2;
            for (int r = top; r < bottom; r++) {
                int o = (r - top) * cw;
                int row = (r / half) * cols;
                for (int bx = 0; bx < cols; bx++) {
                    int mx = dx[row + bx];
                    int my = dy[row + bx];
                    // Colour moves by half as much; odd distances land between two samples.
                    int ix = mx >> 1;
                    int iy = my >> 1;
                    int s0 = Aligner.clamp(r + iy, 0, ch - 1) * cw;
                    int s1 = Aligner.clamp(r + iy + (my & 1), 0, ch - 1) * cw;
                    int x0 = bx * half;
                    int x1 = Math.min(cw, x0 + half);
                    boolean whole = (mx & 1) == 0 && (my & 1) == 0;
                    for (int x = x0; x < x1; x++) {
                        int a = Aligner.clamp(x + ix, 0, cw - 1);
                        if (whole) {
                            outCb[o + x] = alt.cb[s0 + a];
                            outCr[o + x] = alt.cr[s0 + a];
                        } else {
                            int b = Aligner.clamp(x + ix + (mx & 1), 0, cw - 1);
                            outCb[o + x] = (byte) (((alt.cb[s0 + a] & 0xFF) + (alt.cb[s0 + b] & 0xFF)
                                    + (alt.cb[s1 + a] & 0xFF) + (alt.cb[s1 + b] & 0xFF) + 2) >> 2);
                            outCr[o + x] = (byte) (((alt.cr[s0 + a] & 0xFF) + (alt.cr[s0 + b] & 0xFF)
                                    + (alt.cr[s1 + a] & 0xFF) + (alt.cr[s1 + b] & 0xFF) + 2) >> 2);
                        }
                    }
                }
            }
        }
    }
}
