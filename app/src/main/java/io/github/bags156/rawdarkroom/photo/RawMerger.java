package io.github.bags156.rawdarkroom.photo;

import java.util.Arrays;

/**
 * Turns a burst of RAW frames into one clean picture in linear light.
 *
 * <p>The frames are never turned into pictures one by one. First, the four colour planes of the
 * sensor are averaged over all frames at half size: clean colour, without fine detail. Then every
 * single sensor reading of every frame is compared with that colour at its own spot. The ratio
 * says how much brighter or darker the spot is than its surroundings, whatever its colour filter,
 * so all readings together give detail at full size. Hand shake puts the readings of different
 * frames in different places, which fills the gaps between the sensor's colour filters.
 *
 * <p>Each reading counts by how little noise it has, which lets short frames (for highlights),
 * normal ones and long ones (for shadows) be mixed freely. Readings that disagree with the
 * reference frame by more than noise explains belong to something that moved, and are left out.
 *
 * <p>The ideas are from published research: burst merging with a noise model (Hasinoff et al.,
 * 2016) and merging readings directly instead of colour pictures (Wronski et al., 2019). The code
 * is this project's own.
 */
public final class RawMerger {

    private static final int BAND = 64;
    private static final int NODE = 8;
    /** Kernel widths, from flat areas to fine detail, in sensor pixels. */
    private static final int WIDTHS = 8;
    private static final int STEPS = 64;
    /** Kernel weights by width, then position between two pixels, then neighbour. */
    private final float[][] kernel = new float[WIDTHS][(STEPS + 1) * 3];
    private final RawInfo info;
    private final RawFrame[] frames;
    private final RawFrame ref;
    private final int own;
    private final RawView view;
    private final Rows rows;
    private final int w;
    private final int h;
    private final int cw;
    private final int ch;
    private final RawFlow[] flows;
    private final int[] plane = new int[4];
    /** Offset of each plane's pixel within its 2x2 cell. */
    private final int[] offX = new int[4];
    private final int[] offY = new int[4];
    /** Exposure of the darkest frame, which sets how bright a highlight can be told apart. */
    private float shortest = 1f;
    /** White balance of the four planes. */
    private final float[] balance = new float[4];
    private float floor;
    /** How evenly the colours share in fine detail: 0 for equal parts, large for by weight. */
    private final float share;
    /** The same in each plane, so that grey is grey there too before white balance. */
    private final float[] low = new float[4];
    private float gain = 1f;
    private float corrected = 1f;
    /** Noise of each frame at the reference's scale: see {@link RawFrame}. */
    private final float[] shots;
    private final float[] reads;
    private double agreed;
    private double agreedOf;

    private RawMerger(RawInfo info, RawFrame[] frames, int reference, RawView view, Rows rows) {
        this.info = info;
        this.frames = frames;
        this.ref = frames[reference];
        this.view = view;
        this.rows = rows;
        w = info.width & ~1;
        h = info.height & ~1;
        cw = w / 2;
        ch = h / 2;
        flows = new RawFlow[frames.length];
        shots = new float[frames.length];
        reads = new float[frames.length];
        for (int k = 0; k < frames.length; k++) {
            shots[k] = frames[k].shot / frames[k].exposure;
            reads[k] = frames[k].read / (frames[k].exposure * frames[k].exposure);
        }
        own = reference;
        share = 0.12f + 0.6f * (float) Math.max(0, Math.min(1, 2 - view.scale()));
        // More frames mean readings in more places, so each may keep more to its own spot.
        int usual = 0;
        for (RawFrame f : frames) {
            usual += f.exposure > 0.6f ? 1 : 0;
        }
        double many = Math.min(1, (usual - 1) / 9.0);
        double finest = 0.42 - 0.13 * many;
        double widest = 0.90 - 0.18 * many;
        for (int s = 0; s < WIDTHS; s++) {
            double sigma = widest + (finest - widest) * s / (WIDTHS - 1);
            for (int i = 0; i <= STEPS; i++) {
                double at = i / (double) STEPS - 0.5;
                for (int k = -1; k <= 1; k++) {
                    double d = k - at;
                    kernel[s][i * 3 + k + 1] = (float) Math.exp(-d * d / (2 * sigma * sigma));
                }
            }
        }
        int[] p = info.planes();
        for (int k = 0; k < 4; k++) {
            plane[p[k]] = k;
            offX[k] = p[k] & 1;
            offY[k] = p[k] >> 1;
        }
        for (RawFrame f : frames) {
            shortest = Math.min(shortest, f.exposure);
        }
        for (int c = 0; c < 4; c++) {
            balance[c] = info.gains[info.cfa[info.planes()[c]]];
        }
    }

    /** What became of the burst, for reports. */
    public static final class Outcome {
        public Merged merged;
        /** Average share of the other frames that agreed with the reference, 0..1. */
        public float agreement;
        public float gain;
        /** How far off the sensor's noise figures were, 1 if they were right. */
        public float noiseCorrection;
        /** How bright darker and longer frames were next to what was reported; 1 if right. */
        public float darkMatch = 1f;
        public float longMatch = 1f;
    }

    /**
     * @param reference index of the frame that decides what the picture shows; it should have the
     *                  normal exposure of 1
     */
    public static Outcome merge(RawInfo info, RawFrame[] frames, int reference, RawView view,
            Rows rows) throws InterruptedException {
        RawFrame[] measured = FrameMatch.apply(info, frames, reference, rows);
        RawMerger m = new RawMerger(info, measured, reference, view, rows);
        m.align();
        m.checkNoise();
        m.floor = 2f * (float) Math.sqrt(m.reads[reference]) + 1e-4f;
        for (int c = 0; c < 4; c++) {
            m.low[c] = m.floor / Math.max(0.3f, m.balance[c]);
        }
        Outcome o = new Outcome();
        o.merged = m.develop();
        o.agreement = m.agreedOf <= 0 ? 0f : (float) (m.agreed / m.agreedOf);
        o.gain = m.gain;
        o.noiseCorrection = m.corrected;
        for (int k = 0; k < frames.length; k++) {
            if (frames[k].isShort()) {
                o.darkMatch = measured[k].exposure / frames[k].exposure;
            } else if (frames[k].isLong()) {
                o.longMatch = measured[k].exposure / frames[k].exposure;
            }
        }
        return o;
    }

    /** Which of these frames is sharpest; blur from a shaky hand varies a lot within a burst. */
    public static int sharpest(RawInfo info, RawFrame[] frames) {
        int best = 0;
        double most = -1;
        int count = 4;
        char[] row = new char[info.width * count];
        for (int k = 0; k < frames.length; k++) {
            if (frames[k].exposure < 0.9f || frames[k].exposure > 1.1f) {
                continue;
            }
            double s = 0;
            for (int y = info.height / 8 & ~1; y + count < info.height; y += info.height / 48 & ~1) {
                frames[k].data.read(y, count, row);
                for (int x = 0; x + 2 < info.width; x += 2) {
                    int a = row[x] + row[x + 1] + row[x + info.width] + row[x + info.width + 1];
                    int b = row[x + 2] + (x + 3 < info.width ? row[x + 3] : row[x + 2])
                            + row[x + info.width + 2]
                            + (x + 3 < info.width ? row[x + info.width + 3] : row[x + info.width + 2]);
                    s += (double) (a - b) * (a - b);
                }
            }
            // An early frame is closest to the moment the shutter was pressed.
            s *= 1.0 - 0.015 * k;
            if (s > most) {
                most = s;
                best = k;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------------------ Alignment

    private void align() throws InterruptedException {
        final float[] small = new float[(cw / 8) * (ch / 8)];
        final byte[] none = new byte[0];
        // How bright the picture is, to spread its tones over the 8-bit pictures used here.
        rows.each(ch / 8, 8, (from, to) -> {
            char[] in = new char[info.width * 2];
            for (int r = from; r < to; r++) {
                ref.data.read(r * 16, 2, in);
                for (int x = 0; x < cw / 8; x++) {
                    float s = 0f;
                    for (int k = 0; k < 4; k++) {
                        int i = (k >> 1) * info.width + x * 16 + (k & 1);
                        s += (in[i] - info.black[k]) / (info.white - info.black[k])
                                * info.gains[info.cfa[k]] * shade(k, x * 16, r * 16);
                    }
                    small[r * (cw / 8) + x] = s * 0.25f;
                }
            }
        });
        float[] sorted = small.clone();
        Arrays.sort(sorted);
        float median = Math.max(1e-4f, sorted[sorted.length / 2]);
        // The finisher expects the middle of a picture at about this level.
        gain = Math.max(0.05f, Math.min(64f, 0.12f / median));
        float spread = 0.16f / median;

        byte[] g0 = guide(ref, spread, none);
        Aligner.Pyramid p0 = new Aligner.Pyramid(g0, cw, ch, rows);
        byte[] g1 = none;
        for (int k = 0; k < frames.length; k++) {
            if (frames[k] == ref) {
                continue;
            }
            g1 = guide(frames[k], spread, g1);
            flows[k] = RawFlow.find(p0, g0, g1, cw, ch, rows);
        }
    }

    /** Half-size brightness, square-root spaced, 0..255, as if exposed like the reference. */
    private byte[] guide(final RawFrame f, final float spread, byte[] reuse)
            throws InterruptedException {
        final byte[] out = reuse.length == cw * ch ? reuse : new byte[cw * ch];
        final float black = 0.25f * (info.black[0] + info.black[1] + info.black[2] + info.black[3]);
        final float scale = spread / (4f * (info.white - black) * f.exposure);
        // Where a normal frame is blown out it shows nothing to line up with, so a darker frame
        // must not show anything there either, and white must be the same white in all of them.
        final int most = (int) (black + 0.9f * (info.white - black) * Math.min(1f, f.exposure));
        rows.each(ch, 32, (from, to) -> {
            char[] in = new char[info.width * 2];
            for (int r = from; r < to; r++) {
                f.data.read(2 * r, 2, in);
                for (int x = 0; x < cw; x++) {
                    int i = 2 * x;
                    int j = i + info.width;
                    int sum = Math.min(most, in[i]) + Math.min(most, in[i + 1])
                            + Math.min(most, in[j]) + Math.min(most, in[j + 1]);
                    float v = (sum - 4f * black) * scale;
                    out[r * cw + x] = v <= 0f ? 0
                            : (byte) Math.min(255, (int) (255f * (float) Math.sqrt(v) + 0.5f));
                }
            }
        });
        return out;
    }

    /**
     * Checks the sensor's own noise figures against the frames, and corrects them if they are
     * off: too low, and every frame would look like movement; too high, and movement would pass
     * for noise. Judged from the calmest part of the differences, which movement does not reach.
     */
    private void checkNoise() {
        final int bins = 12;
        final int cells = 1024;
        int[][] hist = new int[bins][cells];
        double[] levels = new double[bins];
        long[] counts = new long[bins];
        float[][] a = null;
        int done = 0;
        for (int k = 0; k < frames.length && done < 3; k++) {
            if (k == own || Math.abs(frames[k].exposure - 1f) > 0.02f) {
                continue;
            }
            done++;
            for (int part = 1; part <= 10; part++) {
                int h0 = clamp(ch * part / 11, 4, ch - 12);
                int h1 = h0 + 6;
                float[] range = new float[2];
                flows[k].rangeY(2 * h0, 2 * h1, range);
                int most = 2 * (h1 - h0) + (int) (range[1] - range[0]) + 12;
                char[] raw = new char[most * info.width];
                a = new float[4][(h1 - h0) * cw];
                float[][] b = new float[4][(h1 - h0) * cw];
                Strip s = strip(own, null, h0, h1, raw, new float[most * w], new float[2]);
                planes(s, null, h0, h1, a);
                s = strip(k, flows[k], h0, h1, raw, new float[most * w], range);
                planes(s, flows[k], h0, h1, b);
                for (int c = 0; c < 4; c++) {
                    for (int i = 0; i < a[c].length; i += 2) {
                        float mean = 0.5f * (a[c][i] + b[c][i]);
                        if (mean > 0.8f) {
                            continue;
                        }
                        int bin = mean <= 0.002f ? 0 : clamp((int) (1.4 * (Math.log(mean / 0.002)
                                / Math.log(2))) + 1, 0, bins - 1);
                        // The square root spreads small and large differences evenly.
                        int d = (int) (cells * Math.sqrt(Math.abs(a[c][i] - b[c][i]) * 2f));
                        hist[bin][Math.min(cells - 1, d)]++;
                        levels[bin] += Math.max(0f, mean);
                        counts[bin]++;
                    }
                }
            }
        }
        if (done == 0) {
            return;
        }
        // Least squares for variance = shot * level + read, every level counting alike.
        double sxx = 0;
        double sx = 0;
        double s1 = 0;
        double sxy = 0;
        double sy = 0;
        double ratio = 0;
        int used = 0;
        for (int b = 0; b < bins; b++) {
            if (counts[b] < 1500) {
                continue;
            }
            long seen = 0;
            int d = 0;
            while (d < cells && seen < counts[b] * 0.36) {
                seen += hist[b][d++];
            }
            double diff = (double) d / cells * d / cells / 2;
            double sigma = diff / 0.4677; // 36% of a bell curve lies within this many sigmas.
            double var = sigma * sigma / 0.835; // The planes are interpolated, which calms them.
            double x = levels[b] / counts[b];
            double expected = shots[own] * x + reads[own];
            ratio += Math.log(Math.max(1e-12, var) / expected);
            double weight = 1 / (var * var);
            sxx += weight * x * x;
            sx += weight * x;
            s1 += weight;
            sxy += weight * x * var;
            sy += weight * var;
            used++;
        }
        if (used < 2) {
            return;
        }
        ratio = Math.exp(ratio / used);
        if (ratio > 0.6 && ratio < 1.6) {
            return;
        }
        double det = sxx * s1 - sx * sx;
        double shot = det <= 0 ? 0 : (sxy * s1 - sx * sy) / det;
        double read = det <= 0 ? 0 : (sxx * sy - sx * sxy) / det;
        if (shot <= 0 || read <= 0) {
            shot = shots[own] * ratio;
            read = reads[own] * ratio;
        }
        float byShot = (float) (shot / shots[own]);
        float byRead = (float) (read / reads[own]);
        for (int k = 0; k < frames.length; k++) {
            shots[k] *= byShot;
            reads[k] *= byRead;
        }
        corrected = (float) ratio;
    }

    // -------------------------------------------------------------------------------- Merging

    /** Sensor rows of one frame, scaled so that 1 is white at the normal exposure. */
    private final class Strip {
        final int index;
        final RawFrame frame;
        final int top;
        final int count;
        final float[] v;

        Strip(int index, int top, int bottom, char[] raw, float[] store) {
            this.index = index;
            frame = frames[index];
            this.top = top;
            count = bottom - top;
            v = store;
            frame.data.read(top, count, raw);
            float e = frame.exposure;
            for (int r = 0; r < count; r++) {
                int cell = ((top + r) & 1) << 1;
                float b0 = info.black[cell] + frame.zero[cell];
                float b1 = info.black[cell + 1] + frame.zero[cell + 1];
                float k0 = frame.match[cell] / ((info.white - info.black[cell]) * e);
                float k1 = frame.match[cell + 1] / ((info.white - info.black[cell + 1]) * e);
                int s = r * info.width;
                int o = r * w;
                for (int x = 0; x < w; x += 2) {
                    v[o + x] = (raw[s + x] - b0) * k0;
                    v[o + x + 1] = (raw[s + x + 1] - b1) * k1;
                }
            }
            // Pull in pixels that stick out from all their neighbours of the same colour by more
            // than noise: sensor faults, which would otherwise leave coloured dots.
            float shot = 30f * shots[index];
            float read = 30f * reads[index];
            for (int r = 2; r < count - 2; r++) {
                int o = r * w;
                for (int x = 2; x < w - 2; x++) {
                    float c = v[o + x];
                    float a = v[o + x - 2];
                    float b = v[o + x + 2];
                    float hi = a > b ? a : b;
                    if (c <= hi) {
                        continue;
                    }
                    float u = v[o + x - 2 * w];
                    float d = v[o + x + 2 * w];
                    hi = Math.max(hi, Math.max(u, d));
                    float over = c - hi;
                    if (over > 0f && over * over > shot * Math.max(0f, hi) + read
                            && over > 0.35f * hi) {
                        v[o + x] = hi;
                    }
                }
            }
        }
    }

    private Merged develop() throws InterruptedException {
        final int ow = view.width;
        final int oh = view.height;
        final Merged m = new Merged(ow, oh, new char[ow * oh], new short[(ow / 2) * (oh / 2)],
                new short[(ow / 2) * (oh / 2)]);
        final double[] sums = new double[4];
        final long fast = hand();
        try {
            rows.each((oh + BAND - 1) / BAND, 1, (from, to) -> {
                for (int b = from; b < to; b++) {
                    double[] s = band(m, b * BAND, Math.min(oh, (b + 1) * BAND), fast);
                    synchronized (sums) {
                        for (int i = 0; i < 4; i++) {
                            sums[i] += s[i];
                        }
                    }
                }
            });
        } finally {
            if (fast != 0) {
                Native.freeBurst(fast);
            }
        }
        agreed = sums[0];
        agreedOf = sums[1];
        m.headroom = Math.min(Curves.MAX_LINEAR, gain / shortest);
        m.sensorWhite = gain;
        for (RawFrame f : frames) {
            if (f != ref && f.exposure < 0.6f) {
                m.darkFrames++;
            }
        }
        m.frames = frames.length - m.darkFrames;
        expectNoise(m, sums[3] <= 0 ? 1 : Math.max(1, sums[2] / sums[3]));
        return m;
    }

    /** Hands everything to the machine code, if it is there; 0 if Java has to do it. */
    private long hand() {
        if (!Native.ready()) {
            return 0;
        }
        java.nio.ByteBuffer[] memory = new java.nio.ByteBuffer[frames.length];
        float[][] moves = new float[2 * frames.length][];
        int cols = 1;
        int lines = 1;
        for (int k = 0; k < frames.length; k++) {
            memory[k] = frames[k].memory;
            if (memory[k] == null) {
                return 0;
            }
            if (flows[k] != null) {
                moves[2 * k] = flows[k].dx;
                moves[2 * k + 1] = flows[k].dy;
                cols = flows[k].cols;
                lines = flows[k].rows;
            }
        }
        int[] ints = new int[9 + 16];
        int n = 0;
        for (int v : new int[] {frames.length, own, info.width, info.height, view.width, cols, lines,
                info.shadingCols, info.shadingRows}) {
            ints[n++] = v;
        }
        int[] cellOf = info.planes();
        for (int k = 0; k < 4; k++) {
            ints[n++] = plane[k];
            ints[n++] = offX[k];
            ints[n++] = offY[k];
            ints[n++] = cellOf[k];
        }
        java.nio.FloatBuffer f = java.nio.FloatBuffer.allocate(31 + 11 * frames.length);
        f.put(info.black, 0, 4).put(info.white).put(balance).put(low).put(info.gains, 0, 3);
        f.put(info.matrix, 0, 9).put(shortest).put(floor).put(share).put(gain);
        f.put(Curves.encodedStep()).put(Curves.MAX_ENCODED);
        for (int k = 0; k < frames.length; k++) {
            f.put(frames[k].exposure).put(shots[k]).put(reads[k]);
            f.put(frames[k].match).put(frames[k].zero);
        }
        float[] flat = new float[WIDTHS * (STEPS + 1) * 3];
        for (int s = 0; s < WIDTHS; s++) {
            System.arraycopy(kernel[s], 0, flat, s * (STEPS + 1) * 3, (STEPS + 1) * 3);
        }
        return Native.burst(ints, f.array(), memory, moves, flat, info.shading,
                Curves.encodedTable());
    }

    /** Tells the finisher how much noise to expect at most, from the sensor's own noise data. */
    private void expectNoise(Merged m, double effective) {
        m.noisePixel = new float[256];
        m.noiseCell = new float[256];
        m.noiseColour = new float[256];
        double balance = (info.gains[0] + 2 * info.gains[1] + info.gains[2]) / 4;
        for (int i = 0; i < 256; i++) {
            double light = Curves.decodeExact(Math.max(1, i) / 255.0);
            double level = light / (gain * balance);
            double sigma = Math.sqrt((shots[own] * level + reads[own]) / effective) * gain * balance;
            double step = 255 * (Curves.encodeExact(light + 1e-4) - Curves.encodeExact(light)) / 1e-4;
            float s = (float) Math.min(40, Math.max(0.35, sigma * step));
            m.noisePixel[i] = 1.2f * s;
            m.noiseCell[i] = 0.7f * s;
            m.noiseColour[i] = 1.4f * s;
        }
    }

    private double[] band(Merged m, int from, int to, long fast) {
        final int ow = view.width;
        final int count = to - from;
        final int nodes = ow / NODE + 2;
        final int nodeRows = count / NODE + 2;
        // Where on the sensor each part of this band comes from.
        final float[] mapX = new float[nodes * nodeRows];
        final float[] mapY = new float[nodes * nodeRows];
        float lowY = Float.MAX_VALUE;
        float highY = -Float.MAX_VALUE;
        float[] at = new float[2];
        for (int r = 0; r < nodeRows; r++) {
            for (int c = 0; c < nodes; c++) {
                view.map(c * NODE, from + r * NODE, at);
                mapX[r * nodes + c] = at[0];
                mapY[r * nodes + c] = at[1];
                lowY = Math.min(lowY, at[1]);
                highY = Math.max(highY, at[1]);
            }
        }
        final int h0 = clamp((int) Math.floor(lowY / 2) - 4, 0, ch - 1);
        final int h1 = clamp((int) Math.ceil(highY / 2) + 5, h0 + 1, ch);
        final int hn = h1 - h0;
        final int size = hn * cw;
        if (fast != 0) {
            double[] stats = new double[4];
            Native.band(fast, from, to, mapX, mapY, h0, h1, m.y, m.cb, m.cr, stats);
            return stats;
        }

        // The most rows any frame can need, so buffers are made once.
        float[] range = new float[2];
        int tallest = 0;
        for (RawFlow f : flows) {
            if (f != null) {
                f.rangeY(2 * h0, 2 * h1, range);
                tallest = Math.max(tallest, (int) (range[1] - range[0]));
            }
        }
        char[] raw = new char[(2 * hn + tallest + 16) * info.width];
        float[] store = new float[(2 * hn + tallest + 16) * w];

        // 1. Clean colour at half size.
        final float[][] base = new float[4][size];
        final float[][] other = new float[4][size];
        final float[][] num = new float[4][size];
        final float[][] den = new float[4][size];
        final byte[][] blown = new byte[4][size];
        final byte[][] trust = new byte[frames.length][];
        double[] stats = new double[4];
        Strip s = strip(own, null, h0, h1, raw, store, range);
        planes(s, null, h0, h1, base);
        final float[] level = new float[size];
        final float[] rough = new float[size];
        survey(base, level, rough, hn);
        final float[][] steady = new float[4][size];
        for (int c = 0; c < 4; c++) {
            calm(base[c], steady[c], hn);
        }
        for (int k = 0; k < frames.length; k++) {
            RawFrame f = frames[k];
            float[][] p = base;
            byte[] t = null;
            if (f != ref) {
                s = strip(k, flows[k], h0, h1, raw, store, range);
                planes(s, flows[k], h0, h1, other);
                p = other;
                t = compare(base, other, level, rough, k, hn, stats);
                trust[k] = t;
            }
            float e = f.exposure;
            float shot = shots[k];
            float read = reads[k];
            float full = 0.93f / e;
            boolean darkest = e <= shortest * 1.01f;
            for (int c = 0; c < 4; c++) {
                float[] in = p[c];
                float[] n = num[c];
                float[] d = den[c];
                byte[] lost = blown[c];
                float[] calm = steady[c];
                for (int i = 0; i < size; i++) {
                    float v = in[i];
                    float wt = t == null ? 1f : t[i] * (1f / 100f);
                    // Whether a spot is blown out is judged without its noise: leaving out only
                    // the readings that noise pushed up would make what remains too dark. Only a
                    // reading at the very end of the scale speaks for itself.
                    float near = calm[i];
                    if (v > near && (v * e > 0.97f || (e < 0.9f && near > 0.85f))) {
                        near = v;
                    }
                    if (near >= full) {
                        if (darkest && wt > 0f) {
                            lost[i] = 1;
                        }
                        continue;
                    }
                    if (wt <= 0f) {
                        continue;
                    }
                    // Fade out just below clipping, so the change of frames never shows.
                    float left = (full - near) * e * 12f;
                    if (left < 1f) {
                        wt *= left;
                    }
                    float l = in == base[c] ? v : level[i];
                    wt /= shot * (l > 0f ? l : 0f) + read;
                    n[i] += wt * v;
                    d[i] += wt;
                }
            }
        }
        float top = 0.95f / shortest;
        boolean guessed = false;
        for (int c = 0; c < 4; c++) {
            int unknown = 0;
            for (int i = 0; i < size; i++) {
                if (den[c][i] > 0f) {
                    base[c][i] = num[c][i] / den[c][i];
                } else if (blown[c][i] != 0) {
                    base[c][i] = top;
                } else {
                    base[c][i] = -1f;
                    unknown++;
                }
            }
            if (unknown > 0) {
                guess(base[c], den[c], blown[c], hn);
                guessed = true;
            }
        }
        if (guessed) {
            whiten(base, den, blown);
        }
        defringe(base, level, rough, hn);
        for (int i = 0; i < size; i += 7) {
            stats[2] += den[1][i] * (shots[own] * Math.max(0f, level[i]) + reads[own]);
            stats[3]++;
        }
        final byte[] width = widths(base, den, hn);

        // 2. Full-size detail, relative to that colour.
        final float[] sum = new float[ow * count * 4];
        final float[] weight = new float[ow * count * 4];
        float[] value = new float[store.length];
        float[] worth = new float[store.length];
        for (int k = 0; k < frames.length; k++) {
            RawFrame f = frames[k];
            RawFlow flow = flows[k];
            s = strip(k, flow, h0, h1, raw, store, range);
            relate(s, flow, base, trust[k], h0, h1, value, worth);
            gather(s, flow, trust[k], mapX, mapY, nodes, from, count, width, h0, h1, value, worth,
                    sum, weight);
        }

        // 3. Together, in proper colour.
        render(m, from, count, mapX, mapY, nodes, base, h0, h1, sum, weight);
        return stats;
    }

    /**
     * Fills spots that are blown out in the reference and moved in the darker frames: as bright
     * as the bright spots around them, or just white if there are none.
     */
    private void guess(float[] v, float[] den, byte[] blown, int hn) {
        int size = hn * cw;
        float[] sum = new float[size];
        float[] n = new float[size];
        for (int i = 0; i < size; i++) {
            if (v[i] >= 0.8f && (den[i] > 0f || blown[i] != 0)) {
                sum[i] = v[i];
                n[i] = 1f;
            }
        }
        for (int radius = 3; radius <= 12; radius += 9) {
            float[] a = boxed(sum, hn, radius);
            float[] b = boxed(n, hn, radius);
            boolean more = false;
            for (int i = 0; i < size; i++) {
                if (v[i] < 0f && den[i] <= 0f && blown[i] == 0) {
                    if (b[i] > 0.5f) {
                        v[i] = a[i] / b[i];
                    } else if (radius == 12) {
                        v[i] = 1f;
                    } else {
                        more = true;
                    }
                }
            }
            if (!more) {
                return;
            }
        }
    }

    /** Where a colour had to be guessed it must not tint: raise it to the strongest of the cell. */
    private void whiten(float[][] base, float[][] den, byte[][] blown) {
        for (int i = 0; i < base[0].length; i++) {
            float most = 0f;
            boolean any = false;
            for (int c = 0; c < 4; c++) {
                any |= den[c][i] <= 0f && blown[c][i] == 0;
                most = Math.max(most, base[c][i] * balance[c]);
            }
            for (int c = 0; any && c < 4; c++) {
                if (den[c][i] <= 0f && blown[c][i] == 0) {
                    base[c][i] = Math.max(base[c][i], most / balance[c]);
                }
            }
        }
    }

    /**
     * Takes false colours off fine detail. Red, green and blue are read in different places, so
     * an edge finer than a cell can look coloured; true colours reach over more than one cell.
     */
    private void defringe(float[][] base, float[] level, float[] rough, int hn) {
        int size = hn * cw;
        float[] green = new float[size];
        for (int i = 0; i < size; i++) {
            green[i] = Math.max(0f, 0.5f * (base[1][i] + base[2][i])) + floor;
        }
        float[] near = new float[9];
        for (int c = 0; c < 4; c += 3) {
            float[] p = base[c];
            float[] share = new float[size];
            for (int i = 0; i < size; i++) {
                share[i] = (Math.max(0f, p[i]) + low[c]) / green[i];
            }
            for (int r = 1; r < hn - 1; r++) {
                for (int x = 1; x < cw - 1; x++) {
                    int o = r * cw + x;
                    float l = level[o] + 4f * floor;
                    float busy = rough[o] / (0.004f * l * l) - 0.5f;
                    if (busy <= 0f) {
                        continue;
                    }
                    int n = 0;
                    for (int j = o - cw; j <= o + cw; j += cw) {
                        near[n++] = share[j - 1];
                        near[n++] = share[j];
                        near[n++] = share[j + 1];
                    }
                    float want = median(near) * green[o] - low[c];
                    p[o] += (want - p[o]) * Math.min(1f, busy);
                }
            }
        }
    }

    /** The middle one of nine, which are shuffled on the way. */
    private static float median(float[] v) {
        for (int i = 0; i < 5; i++) {
            int least = i;
            for (int j = i + 1; j < 9; j++) {
                if (v[j] < v[least]) {
                    least = j;
                }
            }
            float t = v[i];
            v[i] = v[least];
            v[least] = t;
        }
        return v[4];
    }

    /** Sums over a square around each cell. */
    private float[] boxed(float[] in, int hn, int radius) {
        float[] tmp = new float[in.length];
        float[] out = new float[in.length];
        for (int r = 0; r < hn; r++) {
            float s = 0f;
            for (int x = -radius; x < cw; x++) {
                if (x + radius < cw) {
                    s += in[r * cw + x + radius];
                }
                if (x - radius - 1 >= 0) {
                    s -= in[r * cw + x - radius - 1];
                }
                if (x >= 0) {
                    tmp[r * cw + x] = s;
                }
            }
        }
        for (int r = 0; r < hn; r++) {
            int o = r * cw;
            for (int k = Math.max(0, r - radius); k <= Math.min(hn - 1, r + radius); k++) {
                int q = k * cw;
                for (int x = 0; x < cw; x++) {
                    out[o + x] += tmp[q + x];
                }
            }
        }
        return out;
    }

    private Strip strip(int f, RawFlow flow, int h0, int h1, char[] raw, float[] store,
            float[] range) {
        range[0] = 0f;
        range[1] = 0f;
        if (flow != null) {
            flow.rangeY(2 * h0, 2 * h1, range);
        }
        int top = clamp((int) Math.floor(2 * h0 + range[0]) - 3, 0, h - 2);
        int bottom = clamp((int) Math.ceil(2 * h1 + range[1]) + 4, top + 1, h);
        return new Strip(f, top, bottom, raw, store);
    }

    /** The four colours at the middle of every 2x2 cell of the reference, from any frame. */
    private void planes(Strip s, RawFlow flow, int h0, int h1, float[][] out) {
        float[] a = new float[2];
        float[] b = new float[2];
        int lastX = w / 2 - 1;
        for (int r = h0; r < h1; r++) {
            float y = 2 * r + 0.5f;
            for (int start = 0; start < cw; start += NODE) {
                int end = Math.min(cw, start + NODE);
                segment(flow, 2 * start + 0.5f, 2 * (start + NODE) + 0.5f, y, a, b);
                for (int x = start; x < end; x++) {
                    float t = (x - start) * (1f / NODE);
                    float px = 2 * x + 0.5f + a[0] + (b[0] - a[0]) * t;
                    float py = y + a[1] + (b[1] - a[1]) * t;
                    int o = (r - h0) * cw + x;
                    for (int c = 0; c < 4; c++) {
                        float u = (px - offX[c]) * 0.5f;
                        float v = (py - offY[c]) * 0.5f;
                        int iu = (int) (u + 4f) - 4;
                        int iv = (int) (v + 4f) - 4;
                        float fu = u - iu;
                        float fv = v - iv;
                        int x0 = 2 * (iu < 0 ? 0 : (iu > lastX ? lastX : iu)) + offX[c];
                        int x1 = 2 * (iu + 1 < 0 ? 0 : (iu + 1 > lastX ? lastX : iu + 1)) + offX[c];
                        int y0 = rowOf(s, 2 * iv + offY[c], offY[c]) * w;
                        int y1 = rowOf(s, 2 * iv + 2 + offY[c], offY[c]) * w;
                        float p = s.v[y0 + x0];
                        float q = s.v[y0 + x1];
                        float g = s.v[y1 + x0];
                        float z = s.v[y1 + x1];
                        out[c][o] = (p + (q - p) * fu) * (1f - fv) + (g + (z - g) * fu) * fv;
                    }
                }
            }
        }
    }

    /** Row within a strip, moved to the nearest one of the same colour if outside. */
    private static int rowOf(Strip s, int y, int parity) {
        int r = y - s.top;
        if (r < 0) {
            r = ((s.top & 1) == parity) ? 0 : 1;
        } else if (r >= s.count) {
            r = s.count - 1;
            if (((s.top + r) & 1) != parity) {
                r--;
            }
        }
        return r < 0 ? 0 : r;
    }

    /** Movement at both ends of a short run; constant where the two ends do not agree. */
    private static void segment(RawFlow flow, float x0, float x1, float y, float[] a, float[] b) {
        if (flow == null) {
            a[0] = 0f;
            a[1] = 0f;
            b[0] = 0f;
            b[1] = 0f;
            return;
        }
        flow.at(x0, y, a);
        flow.at(x1, y, b);
        if (Math.abs(a[0] - b[0]) > 2f || Math.abs(a[1] - b[1]) > 2f) {
            b[0] = a[0];
            b[1] = a[1];
        }
    }

    /** Average over 3x3 cells. */
    private void calm(float[] p, float[] out, int hn) {
        for (int r = 0; r < hn; r++) {
            int u = (r > 0 ? r - 1 : r) * cw;
            int o = r * cw;
            int d = (r < hn - 1 ? r + 1 : r) * cw;
            for (int x = 0; x < cw; x++) {
                int l = x > 0 ? x - 1 : x;
                int q = x < cw - 1 ? x + 1 : x;
                out[o + x] = (p[u + l] + p[u + x] + p[u + q] + p[o + l] + p[o + x] + p[o + q]
                        + p[d + l] + p[d + x] + p[d + q]) * (1f / 9f);
            }
        }
    }

    /** Brightness of the reference and how much it varies from cell to cell. */
    private void survey(float[][] p, float[] level, float[] rough, int hn) {
        float[] g = new float[level.length];
        for (int i = 0; i < g.length; i++) {
            g[i] = 0.5f * (p[1][i] + p[2][i]);
        }
        for (int r = 0; r < hn; r++) {
            int u = (r > 0 ? r - 1 : r) * cw;
            int o = r * cw;
            int d = (r < hn - 1 ? r + 1 : r) * cw;
            for (int x = 0; x < cw; x++) {
                int l = x > 0 ? x - 1 : x;
                int q = x < cw - 1 ? x + 1 : x;
                level[o + x] = (g[u + l] + g[u + x] + g[u + q] + g[o + l] + g[o + x] + g[o + q]
                        + g[d + l] + g[d + x] + g[d + q]) * (1f / 9f);
                float gx = (g[u + q] + 2f * g[o + q] + g[d + q]) - (g[u + l] + 2f * g[o + l] + g[d + l]);
                float gy = (g[d + l] + 2f * g[d + x] + g[d + q]) - (g[u + l] + 2f * g[u + x] + g[u + q]);
                rough[o + x] = (gx * gx + gy * gy) * (1f / 64f);
            }
        }
    }

    /** How far each cell can be trusted to show the same thing as the reference, 0..100. */
    private byte[] compare(float[][] a, float[][] b, float[] level, float[] rough, int f,
            int hn, double[] stats) {
        int size = hn * cw;
        float[] err = new float[size];
        float e = frames[f].exposure;
        // Interpolated planes carry a bit less than half the noise of single readings.
        float shot = 0.50f * (shots[own] + shots[f]);
        float read = 0.50f * (reads[own] + reads[f]);
        float fullA = 0.93f;
        float fullB = 0.93f / e;
        for (int i = 0; i < size; i++) {
            float l = level[i] > 0f ? level[i] : 0f;
            float s = 0f;
            for (int c = 0; c < 4; c++) {
                float x = a[c][i];
                float y = b[c][i];
                float d;
                if (y >= fullB) {
                    // Blown out here: fine as long as the reference is bright as well.
                    d = x >= fullA ? 0f : Math.min(0f, x - 0.75f * fullB);
                } else if (x >= fullA) {
                    d = Math.min(0f, y - 0.80f * fullA);
                } else {
                    d = x - y;
                }
                float own = x > l ? x : l;
                s += d * d / (shot * own + read + 0.10f * rough[i] + 0.0006f * own * own);
            }
            err[i] = s * 0.25f;
        }
        float[] smooth = new float[size];
        for (int r = 0; r < hn; r++) {
            int u = (r > 0 ? r - 1 : r) * cw;
            int o = r * cw;
            int d = (r < hn - 1 ? r + 1 : r) * cw;
            for (int x = 0; x < cw; x++) {
                int l = x > 0 ? x - 1 : x;
                int q = x < cw - 1 ? x + 1 : x;
                smooth[o + x] = (err[u + l] + err[u + x] + err[u + q] + err[o + l] + err[o + x]
                        + err[o + q] + err[d + l] + err[d + x] + err[d + q]) * (1f / 9f);
            }
        }
        byte[] t = new byte[size];
        long sum = 0;
        for (int r = 0; r < hn; r++) {
            int u = (r > 0 ? r - 1 : r) * cw;
            int o = r * cw;
            int d = (r < hn - 1 ? r + 1 : r) * cw;
            for (int x = 0; x < cw; x++) {
                int l = x > 0 ? x - 1 : x;
                int q = x < cw - 1 ? x + 1 : x;
                // The worst of the neighbourhood, so the rim of a moving thing goes as well.
                float m = Math.max(smooth[o + x], Math.max(Math.max(smooth[u + l], smooth[u + q]),
                        Math.max(smooth[d + l], smooth[d + q])));
                float ok = m <= 2.4f ? 1f : (m >= 5.5f ? 0f : (5.5f - m) * (1f / 3.1f));
                t[o + x] = (byte) (100f * ok);
                sum += t[o + x];
            }
        }
        stats[0] += sum * 0.01;
        stats[1] += size;
        return t;
    }

    /** Which kernel each cell needs: narrow on detail, wide where there is only noise. */
    private byte[] widths(float[][] p, float[][] den, int hn) {
        byte[] out = new byte[hn * cw];
        for (int r = 0; r < hn; r++) {
            int u = (r > 0 ? r - 1 : r) * cw;
            int o = r * cw;
            int d = (r < hn - 1 ? r + 1 : r) * cw;
            for (int x = 0; x < cw; x++) {
                int l = x > 0 ? x - 1 : x;
                int q = x < cw - 1 ? x + 1 : x;
                float g = 0f;
                for (int c = 1; c <= 2; c++) {
                    float gx = p[c][o + q] - p[c][o + l];
                    float gy = p[c][d + x] - p[c][u + x];
                    float g2 = 2f * p[c][o + x] - p[c][o + l] - p[c][o + q];
                    float g3 = 2f * p[c][o + x] - p[c][u + x] - p[c][d + x];
                    g += gx * gx + gy * gy + 0.5f * (g2 * g2 + g3 * g3);
                }
                float noise = 5f / Math.max(1e-6f, den[1][o + x]);
                float t = g / (g + 2.5f * noise + 1e-9f);
                out[o + x] = (byte) Math.round((WIDTHS - 1) * t);
            }
        }
        return out;
    }

    /** Each reading of a frame as a ratio to the clean colour at its spot, with its worth. */
    private void relate(Strip s, RawFlow flow, float[][] base, byte[] trust, int h0, int h1,
            float[] value, float[] worth) {
        RawFrame f = s.frame;
        float e = f.exposure;
        float shot = shots[s.index];
        float read = reads[s.index];
        float full = 0.93f / e;
        int hn = h1 - h0;
        float[] a = new float[2];
        float[] b = new float[2];
        for (int r = 0; r < s.count; r++) {
            int y = s.top + r;
            int cell = (y & 1) << 1;
            float[] even = base[plane[cell]];
            float[] odd = base[plane[cell + 1]];
            float lowEven = low[plane[cell]];
            float lowOdd = low[plane[cell + 1]];
            int o = r * w;
            for (int start = 0; start < w; start += 2 * NODE) {
                int end = Math.min(w, start + 2 * NODE);
                // The movement at the matching spot of the reference, found in two steps. Where
                // they disagree, neighbours move differently and nothing fits together.
                segment(flow, start, start + 2 * NODE, y, a, b);
                if (flow != null) {
                    float ux = a[0];
                    float uy = a[1];
                    segment(flow, start - ux, start + 2 * NODE - ux, y - uy, a, b);
                    if (Math.abs(a[0] - ux) > 1f || Math.abs(a[1] - uy) > 1f) {
                        Arrays.fill(worth, o + start, o + end, 0f);
                        Arrays.fill(value, o + start, o + end, 0f);
                        continue;
                    }
                }
                for (int x = start; x < end; x++) {
                    float v = s.v[o + x];
                    float t = (x - start) * (0.5f / NODE);
                    float gx = (x - a[0] - (b[0] - a[0]) * t - 0.5f) * 0.5f;
                    float gy = (y - a[1] - (b[1] - a[1]) * t - 0.5f) * 0.5f - h0;
                    gx = gx < 0f ? 0f : (gx > cw - 1 ? cw - 1 : gx);
                    gy = gy < 0f ? 0f : (gy > hn - 1 ? hn - 1 : gy);
                    int x0 = (int) gx;
                    int y0 = (int) gy;
                    int x1 = x0 < cw - 1 ? 1 : 0;
                    int i = y0 * cw + x0;
                    int j = y0 < hn - 1 ? i + cw : i;
                    float fx = gx - x0;
                    float fy = gy - y0;
                    float wt = 1f;
                    if (trust != null) {
                        wt = trust[(fy < 0.5f ? i : j) + (fx < 0.5f ? 0 : x1)] * (1f / 100f);
                        if (wt <= 0f) {
                            worth[o + x] = 0f;
                            value[o + x] = 0f;
                            continue;
                        }
                    }
                    float[] p = (x & 1) == 0 ? even : odd;
                    float c = (p[i] + (p[i + x1] - p[i]) * fx) * (1f - fy)
                            + (p[j] + (p[j + x1] - p[j]) * fx) * fy;
                    c = c > 0f ? c : 0f;
                    // Again judged by the clean colour, not by the reading's own noise.
                    float left = (full - c) * e * 12f;
                    if (left <= 0f || v * e > 0.985f) {
                        worth[o + x] = 0f;
                        value[o + x] = 0f;
                        continue;
                    }
                    if (left < 1f) {
                        wt *= left;
                    }
                    float lo = (x & 1) == 0 ? lowEven : lowOdd;
                    wt *= (c + lo) / (shot * c + read);
                    value[o + x] = wt * (v + lo);
                    worth[o + x] = wt * (c + lo);
                }
            }
        }
    }

    /** Collects the readings around every pixel of the photo. */
    private void gather(Strip s, RawFlow flow, byte[] trust, float[] mapX, float[] mapY, int nodes, int from,
            int count, byte[] width, int h0, int h1, float[] value, float[] worth, float[] sum,
            float[] weight) {
        final int ow = view.width;
        final int hn = h1 - h0;
        float[] m = new float[2];
        boolean still = flow == null;
        for (int r = 0; r < count; r++) {
            int nr = r / NODE;
            float ty = (r - nr * NODE) * (1f / NODE);
            for (int start = 0; start < ow; start += NODE) {
                int end = Math.min(ow, start + NODE);
                int n = nr * nodes + start / NODE;
                float ax = mapX[n] + (mapX[n + nodes] - mapX[n]) * ty;
                float ay = mapY[n] + (mapY[n + nodes] - mapY[n]) * ty;
                float bx = mapX[n + 1] + (mapX[n + 1 + nodes] - mapX[n + 1]) * ty;
                float by = mapY[n + 1] + (mapY[n + 1 + nodes] - mapY[n + 1]) * ty;
                // One kernel per run of pixels on the photo's side, read off at its middle.
                float dx = (bx - ax) * (1f / NODE);
                float dy = (by - ay) * (1f / NODE);
                float px = ax;
                float py = ay;
                if (!still) {
                    flow.at(ax, ay, m);
                    float mx = m[0];
                    float my = m[1];
                    flow.at(bx, by, m);
                    px += mx;
                    py += my;
                    if (Math.abs(m[0] - mx) <= 2f && Math.abs(m[1] - my) <= 2f) {
                        dx += (m[0] - mx) * (1f / NODE);
                        dy += (m[1] - my) * (1f / NODE);
                    }
                }
                float rx = (bx - ax) * (1f / NODE);
                float ry = (by - ay) * (1f / NODE);
                for (int x = start; x < end; x++) {
                    int t = x - start;
                    float sx = px + dx * t;
                    float sy = py + dy * t - s.top;
                    if (still) {
                        // The reference covers everything: repeat its edge where needed.
                        sx = sx < 1f ? 1f : (sx > w - 2 ? w - 2 : sx);
                        sy = sy < 1f ? 1f : (sy > s.count - 2 ? s.count - 2 : sy);
                    }
                    int ix = (int) (sx + 0.5f);
                    int iy = (int) (sy + 0.5f);
                    if (ix < 1 || iy < 1 || ix > w - 2 || iy > s.count - 2) {
                        continue;
                    }
                    int cx = (int) ((ax + rx * t) * 0.5f);
                    int cy = (int) ((ay + ry * t) * 0.5f) - h0;
                    cx = cx < 0 ? 0 : (cx > cw - 1 ? cw - 1 : cx);
                    cy = cy < 0 ? 0 : (cy > hn - 1 ? hn - 1 : cy);
                    if (trust != null && trust[cy * cw + cx] == 0) {
                        continue;
                    }
                    float[] k = kernel[width[cy * cw + cx]];
                    int kx = (int) ((sx - ix + 0.5f) * STEPS + 0.5f) * 3;
                    int ky = (int) ((sy - iy + 0.5f) * STEPS + 0.5f) * 3;
                    float k0 = k[kx];
                    float k1 = k[kx + 1];
                    float k2 = k[kx + 2];
                    int i = (iy - 1) * w + ix;
                    float up = k[ky];
                    float on = k[ky + 1];
                    float down = k[ky + 2];
                    int u = i;
                    int c = i + w;
                    int d = c + w;
                    // The four places of a 2x2 cell see different colours; keep them apart.
                    int own = (r * ow + x) * 4;
                    int cell = ((iy + s.top) & 1) << 1 | (ix & 1);
                    sum[own + cell] += on * k1 * value[c];
                    weight[own + cell] += on * k1 * worth[c];
                    sum[own + (cell ^ 1)] += on * (k0 * value[c - 1] + k2 * value[c + 1]);
                    weight[own + (cell ^ 1)] += on * (k0 * worth[c - 1] + k2 * worth[c + 1]);
                    sum[own + (cell ^ 2)] += k1 * (up * value[u] + down * value[d]);
                    weight[own + (cell ^ 2)] += k1 * (up * worth[u] + down * worth[d]);
                    sum[own + (cell ^ 3)] += up * (k0 * value[u - 1] + k2 * value[u + 1])
                            + down * (k0 * value[d - 1] + k2 * value[d + 1]);
                    weight[own + (cell ^ 3)] += up * (k0 * worth[u - 1] + k2 * worth[u + 1])
                            + down * (k0 * worth[d - 1] + k2 * worth[d + 1]);
                }
            }
        }
    }

    /** White balance, lens shading, colour matrix and exposure; then stores the rows. */
    private void render(Merged m, int from, int count, float[] mapX, float[] mapY, int nodes,
            float[][] base, int h0, int h1, float[] sum, float[] weight) {
        final int ow = view.width;
        final int hn = h1 - h0;
        float[] line = new float[ow * 6];
        float[] c = new float[4];
        int[] cellOf = info.planes();
        float[] mat = info.matrix;
        float top = 1f / shortest;
        float[] near = new float[4];
        float[] far = new float[4];
        for (int r = 0; r < count; r++) {
            int nr = r / NODE;
            float ty = (r - nr * NODE) * (1f / NODE);
            int out = (r & 1) * ow * 3;
            for (int start = 0; start < ow; start += NODE) {
                int end = Math.min(ow, start + NODE);
                int n = nr * nodes + start / NODE;
                float ax = mapX[n] + (mapX[n + nodes] - mapX[n]) * ty;
                float ay = mapY[n] + (mapY[n + nodes] - mapY[n]) * ty;
                float bx = mapX[n + 1] + (mapX[n + 1 + nodes] - mapX[n + 1]) * ty;
                float by = mapY[n + 1] + (mapY[n + 1 + nodes] - mapY[n + 1]) * ty;
                for (int p = 0; p < 4; p++) {
                    near[p] = shade(cellOf[p], ax, ay);
                    far[p] = shade(cellOf[p], bx, by);
                }
                for (int x = start; x < end; x++) {
                    float t = (x - start) * (1f / NODE);
                    float gx = (ax + (bx - ax) * t - 0.5f) * 0.5f;
                    float gy = (ay + (by - ay) * t - 0.5f) * 0.5f - h0;
                    gx = gx < 0f ? 0f : (gx > cw - 1 ? cw - 1 : gx);
                    gy = gy < 0f ? 0f : (gy > hn - 1 ? hn - 1 : gy);
                    int x0 = (int) gx;
                    int y0 = (int) gy;
                    int x1 = x0 < cw - 1 ? 1 : 0;
                    int i = y0 * cw + x0;
                    int j = y0 < hn - 1 ? i + cw : i;
                    float fx = gx - x0;
                    float fy = gy - y0;
                    int o = r * ow + x;
                    // Each colour has its own idea of the detail at a coloured edge. If the nearest
                    // reading decided alone, that edge would look like a zip fastener.
                    float all = weight[4 * o] + weight[4 * o + 1] + weight[4 * o + 2]
                            + weight[4 * o + 3];
                    float ratio = 1f;
                    if (all > 0f) {
                        float up = 0f;
                        float down = 0f;
                        float some = share * all;
                        for (int p = 0; p < 4; p++) {
                            float g = weight[4 * o + p];
                            if (g > 0f) {
                                float say = g / (g + some);
                                up += say * sum[4 * o + p] / g;
                                down += say;
                            }
                        }
                        ratio = up / down;
                    }
                    ratio = ratio < 0f ? 0f : (ratio > 12f ? 12f : ratio);
                    float peak = 0f;
                    float filling = 0f;
                    for (int p = 0; p < 4; p++) {
                        float[] q = base[p];
                        float v = (q[i] + (q[i + x1] - q[i]) * fx) * (1f - fy)
                                + (q[j] + (q[j + x1] - q[j]) * fx) * fy;
                        peak = v > peak ? v : peak;
                        filling += p == 1 || p == 2 ? 0.5f * v : 0f;
                        c[p] = ((v + low[p]) * ratio - low[p]) * (near[p] + (far[p] - near[p]) * t);
                    }
                    float red = c[0] * info.gains[0];
                    float green = 0.5f * (c[1] + c[2]) * info.gains[1];
                    float blue = c[3] * info.gains[2];
                    // Green fills up first. Where it just did, a pink tint is green light lost
                    // at an edge, not a colour that was there.
                    float missing = Math.min(red, blue) - green;
                    if (missing > 0f && filling > 0.75f && filling < 1.5f) {
                        green += missing * Math.min(1f, Math.min((filling - 0.75f) * 8f,
                                (1.5f - filling) * 5f));
                    }
                    // Too bright even for the darkest frame: its colour is unknown, so white.
                    float lost = (peak / top - 0.86f) * 12f;
                    if (lost > 0f) {
                        lost = lost > 1f ? 1f : lost;
                        float max = Math.max(red, Math.max(green, blue));
                        red += (max - red) * lost;
                        green += (max - green) * lost;
                        blue += (max - blue) * lost;
                    }
                    int k = out + x * 3;
                    line[k] = gain * (mat[0] * red + mat[1] * green + mat[2] * blue);
                    line[k + 1] = gain * (mat[3] * red + mat[4] * green + mat[5] * blue);
                    line[k + 2] = gain * (mat[6] * red + mat[7] * green + mat[8] * blue);
                }
            }
            if ((r & 1) == 1) {
                m.putPair((from + r) / 2, line);
            }
        }
    }

    /** Lens shading for one pixel of the 2x2 cell at a sensor position. */
    private float shade(int cell, float x, float y) {
        if (info.shading == null) {
            return 1f;
        }
        int cols = info.shadingCols;
        int rowsN = info.shadingRows;
        float gx = x / (info.width - 1) * (cols - 1);
        float gy = y / (info.height - 1) * (rowsN - 1);
        gx = gx < 0f ? 0f : Math.min(cols - 1, gx);
        gy = gy < 0f ? 0f : Math.min(rowsN - 1, gy);
        int x0 = (int) gx;
        int y0 = (int) gy;
        int x1 = Math.min(cols - 1, x0 + 1);
        int y1 = Math.min(rowsN - 1, y0 + 1);
        float fx = gx - x0;
        float fy = gy - y0;
        float[] g = info.shading;
        float a = g[(y0 * cols + x0) * 4 + cell] * (1 - fx) + g[(y0 * cols + x1) * 4 + cell] * fx;
        float b = g[(y1 * cols + x0) * 4 + cell] * (1 - fx) + g[(y1 * cols + x1) * 4 + cell] * fx;
        return a * (1 - fy) + b * fy;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
