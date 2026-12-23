package io.github.bags156.rawdarkroom.photo;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Removes noise from merged night bursts with a small neural network, trained for this app on
 * what {@link RawMerger} makes of dim scenes (see tools/night). It looks at a wide area at three
 * sizes, so it can tell texture from noise better than any rule about single pixels.
 *
 * <p>Plain Java on all cores: a photo is cut into overlapping tiles, and each tile runs through
 * the network by itself.
 */
public final class NightCleaner {

    /** Tile size in 2x2 cells of the photo, and how much of it only serves as surroundings. */
    private static final int TW = 384;
    private static final int TH = 192;
    private static final int HALO = 24;
    private static final int A = 16;
    private static final int B = 32;
    private static final int C = 48;
    private static final int IN = 6;
    private static final float UNIT = 1f / (255f * Merged.SCALE);
    /** Brighter than this is highlight, which has no visible noise. */
    private static final float MOST = 1.2f;
    /** A trace of grain looks more natural than none. */
    private static final float MOST_REMOVED = 0.94f;

    private static NightCleaner loaded;
    /** The same network in machine code, or 0. */
    private long fast;

    /** Kernels as [output][input][tap], and one bias per output. */
    private static final class Layer {
        final float[][][] k;
        final float[] bias;

        Layer(int out, int in, int taps) {
            k = new float[out][in][taps];
            bias = new float[out];
        }
    }

    private final Layer e1 = new Layer(A, IN, 9);
    private final Layer e2 = new Layer(A, A, 9);
    private final Layer d1 = new Layer(B, A, 4);
    private final Layer e3 = new Layer(B, B, 9);
    private final Layer e4 = new Layer(B, B, 9);
    private final Layer d2 = new Layer(C, B, 4);
    private final Layer m1 = new Layer(C, C, 9);
    private final Layer m2 = new Layer(C, C, 9);
    private final Layer m3 = new Layer(C, C, 9);
    private final Layer u2 = new Layer(B, C, 1);
    private final Layer f2 = new Layer(B, B, 9);
    private final Layer u1 = new Layer(A, B, 1);
    private final Layer f1 = new Layer(A, A, 9);
    private final Layer out = new Layer(IN, A, 9);

    private NightCleaner(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(in);
        java.nio.FloatBuffer flat = java.nio.FloatBuffer.allocate(1 << 17);
        for (Layer l : new Layer[] {e1, e2, d1, e3, e4, d2, m1, m2, m3, u2, f2, u1, f1, out}) {
            for (float[][] o : l.k) {
                for (float[] i : o) {
                    for (int t = 0; t < i.length; t++) {
                        i[t] = half(d.readUnsignedShort());
                        flat.put(i[t]);
                    }
                }
            }
            for (int o = 0; o < l.bias.length; o++) {
                l.bias[o] = half(d.readUnsignedShort());
                flat.put(l.bias[o]);
            }
        }
        if (d.read() != -1) {
            throw new IOException("unexpected data after the network");
        }
        if (Native.ready()) {
            fast = Native.net(java.util.Arrays.copyOf(flat.array(), flat.position()));
        }
    }

    /** The network that ships with the app. */
    public static synchronized NightCleaner get() throws IOException {
        if (loaded == null) {
            try (InputStream in = NightCleaner.class.getResourceAsStream("night.bin")) {
                if (in == null) {
                    throw new IOException("the night network is missing");
                }
                loaded = new NightCleaner(new java.io.BufferedInputStream(in, 1 << 16));
            }
        }
        return loaded;
    }

    /** Half-precision number, which keeps the file small. */
    static float half(int h) {
        int e = (h >> 10) & 31;
        int m = h & 1023;
        float v = e == 0 ? m * 0x1p-24f : Float.intBitsToFloat((e + 112) << 23 | m << 13);
        return (h & 0x8000) != 0 ? -v : v;
    }

    /** How much cleaning a merged burst needs: 0 for none to 1. */
    public static float need(Merged m) {
        if (m.noisePixel == null) {
            return 0f;
        }
        float noise = m.noisePixel[100];
        return Math.max(0f, Math.min(1f, (noise - 1.5f) / 2f));
    }

    /** Cleans {@code m} in place. */
    public void clean(final Merged m, final float strength, Rows rows) throws InterruptedException {
        final int cw = m.width / 2;
        final int ch = m.height / 2;
        final boolean quick = fast != 0 && Native.ready();
        final int coreW = quick ? Native.tileWidth() : TW - 2 * HALO;
        final int coreH = quick ? Native.tileHeight() : TH - 2 * HALO;
        final int cols = (cw + coreW - 1) / coreW;
        final int lines = (ch + coreH - 1) / coreH;
        final char[] y = new char[m.y.length];
        final short[] cb = new short[m.cb.length];
        final short[] cr = new short[m.cr.length];
        final float amount = MOST_REMOVED * strength;
        if (quick) {
            final ConcurrentLinkedQueue<Long> tiles = new ConcurrentLinkedQueue<>();
            try {
                rows.each(cols * lines, 1, (from, to) -> {
                    Long kept = tiles.poll();
                    long t = kept != null ? kept : Native.tile();
                    for (int i = from; i < to; i++) {
                        int x0 = (i % cols) * coreW;
                        int y0 = (i / cols) * coreH;
                        Native.clean(fast, t, m.y, m.cb, m.cr, y, cb, cr, m.width, m.height, x0, y0,
                                Math.min(cw, x0 + coreW), Math.min(ch, y0 + coreH), amount);
                    }
                    tiles.add(t);
                });
            } finally {
                for (Long t : tiles) {
                    Native.freeTile(t);
                }
            }
            take(m, y, cb, cr, strength, rows);
            return;
        }
        // One tile's memory per core, about 20 MB, used again and again.
        final ConcurrentLinkedQueue<Tile> spare = new ConcurrentLinkedQueue<>();
        rows.each(cols * lines, 2, (from, to) -> {
            Tile kept = spare.poll();
            Tile t = kept != null ? kept : new Tile();
            for (int i = from; i < to; i++) {
                int x0 = (i % cols) * coreW;
                int y0 = (i / cols) * coreH;
                t.load(m, x0 - HALO, y0 - HALO, cw, ch);
                t.run();
                t.store(m, y, cb, cr, x0, y0, Math.min(cw, x0 + coreW), Math.min(ch, y0 + coreH),
                        cw, amount);
            }
            spare.add(t);
        });
        take(m, y, cb, cr, strength, rows);
    }

    private static void take(Merged m, char[] y, short[] cb, short[] cr, float strength, Rows rows)
            throws InterruptedException {
        if (strength > 0.5f) {
            Leftovers.sweep(m, y, cb, cr, rows);
        }
        System.arraycopy(y, 0, m.y, 0, y.length);
        System.arraycopy(cb, 0, m.cb, 0, cb.length);
        System.arraycopy(cr, 0, m.cr, 0, cr.length);
        // What is left is mostly grain finer than the finisher looks for.
        float left = 1f - 0.8f * strength;
        for (float[] n : new float[][] {m.noisePixel, m.noiseCell, m.noiseColour}) {
            for (int i = 0; n != null && i < n.length; i++) {
                n[i] = Math.max(0.35f, n[i] * left);
            }
        }
    }

    /** One tile's worth of working memory, and the network's steps through it. */
    private final class Tile {
        private static final int N = TW * TH;
        private final float[][] in = new float[IN][N];
        private final float[][] res = new float[IN][N];
        private final float[][] a = new float[A][N];
        private final float[][] a2 = new float[A][N];
        private final float[][] b = new float[B][N / 4];
        private final float[][] b2 = new float[B][N / 4];
        private final float[][] c = new float[C][N / 16];
        private final float[][] c2 = new float[C][N / 16];

        void load(Merged m, int left, int top, int cw, int ch) {
            int w = m.width;
            for (int r = 0; r < TH; r++) {
                int sy = Math.max(0, Math.min(ch - 1, top + r));
                int o = r * TW;
                for (int x = 0; x < TW; x++) {
                    int sx = Math.max(0, Math.min(cw - 1, left + x));
                    int p = 2 * sy * w + 2 * sx;
                    in[0][o + x] = Math.min(MOST, m.y[p] * UNIT);
                    in[1][o + x] = Math.min(MOST, m.y[p + 1] * UNIT);
                    in[2][o + x] = Math.min(MOST, m.y[p + w] * UNIT);
                    in[3][o + x] = Math.min(MOST, m.y[p + w + 1] * UNIT);
                    in[4][o + x] = m.cb[sy * cw + sx] * UNIT;
                    in[5][o + x] = m.cr[sy * cw + sx] * UNIT;
                }
            }
        }

        void run() {
            conv(e1, in, a2, TW, TH, true);
            conv(e2, a2, a, TW, TH, true);
            halve(d1, a, b2, TW, TH);
            conv(e3, b2, b, TW / 2, TH / 2, true);
            conv(e4, b, b2, TW / 2, TH / 2, true);
            halve(d2, b2, c, TW / 2, TH / 2);
            conv(m1, c, c2, TW / 4, TH / 4, true);
            conv(m2, c2, c, TW / 4, TH / 4, true);
            conv(m3, c, c2, TW / 4, TH / 4, true);
            addDoubled(u2, c2, b2, TW / 4, TH / 4);
            conv(f2, b2, b, TW / 2, TH / 2, true);
            addDoubled(u1, b, a, TW / 2, TH / 2);
            conv(f1, a, a2, TW, TH, true);
            conv(out, a2, res, TW, TH, false);
        }

        void store(Merged m, char[] y, short[] cb, short[] cr, int x0, int y0, int x1, int y1,
                int cw, float amount) {
            int w = m.width;
            for (int r = y0; r < y1; r++) {
                int o = (r - y0 + HALO) * TW + HALO - x0;
                for (int x = x0; x < x1; x++) {
                    int p = 2 * r * w + 2 * x;
                    // Leave highlights as they are.
                    float top = Math.max(Math.max(m.y[p], m.y[p + 1]), Math.max(m.y[p + w],
                            m.y[p + w + 1])) * UNIT;
                    float k = amount / UNIT;
                    if (top > 0.95f) {
                        k *= Math.max(0f, 1f - (top - 0.95f) * 8f);
                    }
                    y[p] = tone(m.y[p] - k * res[0][o + x]);
                    y[p + 1] = tone(m.y[p + 1] - k * res[1][o + x]);
                    y[p + w] = tone(m.y[p + w] - k * res[2][o + x]);
                    y[p + w + 1] = tone(m.y[p + w + 1] - k * res[3][o + x]);
                    int q = r * cw + x;
                    cb[q] = (short) Math.max(-32768, Math.min(32767, m.cb[q] - k * res[4][o + x]));
                    cr[q] = (short) Math.max(-32768, Math.min(32767, m.cr[q] - k * res[5][o + x]));
                }
            }
        }
    }

    private static char tone(float v) {
        return (char) (v <= 0f ? 0 : (v >= 65535f ? 65535 : (int) (v + 0.5f)));
    }

    /** 3x3 convolution, then negatives to zero if {@code rectify}. Outside a tile is zero. */
    private static void conv(Layer l, float[][] in, float[][] out, int w, int h, boolean rectify) {
        for (int o = 0; o < l.bias.length; o++) {
            float[] to = out[o];
            float[][] ko = l.k[o];
            float bias = l.bias[o];
            for (int r = 0; r < h; r++) {
                int p = r * w;
                for (int x = p; x < p + w; x++) {
                    to[x] = bias;
                }
                for (int i = 0; i < in.length; i++) {
                    if (r == 0 || r == h - 1) {
                        edgeRow(in[i], to, ko[i], r, w, h);
                    } else {
                        row(in[i], to, ko[i], p, w);
                    }
                }
                if (rectify) {
                    for (int x = p; x < p + w; x++) {
                        to[x] = Math.max(0f, to[x]);
                    }
                }
            }
        }
    }

    /** The hot loop: one row of one input times one kernel, simple enough to run four at a time. */
    private static void row(float[] in, float[] to, float[] k, int p, int w) {
        final float k0 = k[0];
        final float k1 = k[1];
        final float k2 = k[2];
        final float k3 = k[3];
        final float k4 = k[4];
        final float k5 = k[5];
        final float k6 = k[6];
        final float k7 = k[7];
        final float k8 = k[8];
        final int u = p - w;
        final int d = p + w;
        for (int x = 1; x < w - 1; x++) {
            to[p + x] += k0 * in[u + x - 1] + k1 * in[u + x] + k2 * in[u + x + 1]
                    + k3 * in[p + x - 1] + k4 * in[p + x] + k5 * in[p + x + 1]
                    + k6 * in[d + x - 1] + k7 * in[d + x] + k8 * in[d + x + 1];
        }
        to[p] += k1 * in[u] + k2 * in[u + 1] + k4 * in[p] + k5 * in[p + 1] + k7 * in[d]
                + k8 * in[d + 1];
        int e = w - 1;
        to[p + e] += k0 * in[u + e - 1] + k1 * in[u + e] + k3 * in[p + e - 1] + k4 * in[p + e]
                + k6 * in[d + e - 1] + k7 * in[d + e];
    }

    private static void edgeRow(float[] in, float[] to, float[] k, int r, int w, int h) {
        for (int x = 0; x < w; x++) {
            float s = 0f;
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    if (r + j >= 0 && r + j < h && x + i >= 0 && x + i < w) {
                        s += k[(j + 1) * 3 + i + 1] * in[(r + j) * w + x + i];
                    }
                }
            }
            to[r * w + x] += s;
        }
    }

    /** Every 2x2 block becomes one value per output; negatives to zero. */
    private static void halve(Layer l, float[][] in, float[][] out, int w, int h) {
        int hw = w / 2;
        for (int o = 0; o < l.bias.length; o++) {
            float[] to = out[o];
            java.util.Arrays.fill(to, l.bias[o]);
            for (int i = 0; i < in.length; i++) {
                float[] from = in[i];
                float[] k = l.k[o][i];
                for (int r = 0; r < h / 2; r++) {
                    int p = 2 * r * w;
                    int q = r * hw;
                    for (int x = 0; x < hw; x++) {
                        to[q + x] += k[0] * from[p + 2 * x] + k[1] * from[p + 2 * x + 1]
                                + k[2] * from[p + w + 2 * x] + k[3] * from[p + w + 2 * x + 1];
                    }
                }
            }
            for (int x = 0; x < hw * (h / 2); x++) {
                to[x] = Math.max(0f, to[x]);
            }
        }
    }

    /** Mixes channels, doubles the size, and adds the result to {@code sum}. */
    private static void addDoubled(Layer l, float[][] in, float[][] sum, int w, int h) {
        float[] line = new float[w];
        for (int o = 0; o < l.bias.length; o++) {
            float[] to = sum[o];
            for (int r = 0; r < h; r++) {
                java.util.Arrays.fill(line, l.bias[o]);
                for (int i = 0; i < in.length; i++) {
                    float k = l.k[o][i][0];
                    float[] from = in[i];
                    int p = r * w;
                    for (int x = 0; x < w; x++) {
                        line[x] += k * from[p + x];
                    }
                }
                for (int t = 0; t < 2; t++) {
                    int q = (2 * r + t) * 2 * w;
                    for (int x = 0; x < w; x++) {
                        to[q + 2 * x] += line[x];
                        to[q + 2 * x + 1] += line[x];
                    }
                }
            }
        }
    }
}
