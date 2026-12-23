package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

import java.util.Arrays;

/**
 * Makes a finished photo better:
 *
 * <ol>
 *   <li>measures the noise that is left, by brightness and by scale;
 *   <li>cleans colour noise, which is what makes dim photos look blotchy;
 *   <li>splits brightness into fine, medium and coarse detail, drops what is only noise and
 *       strengthens the rest, holding back at hard edges so they do not grow halos;
 *   <li>tone maps by region: dark areas are lifted and bright ones held back as a whole, while
 *       the contrast inside them is kept or increased;
 *   <li>applies the {@link ProLook} that a network mixes for this photo;
 *   <li>keeps skies and other bright colours at least as deep as they were.
 * </ol>
 */
public final class Finisher {

    /** Receives finished rows, packed ARGB, {@code count} rows from row {@code y}. Any thread. */
    public interface Sink {
        void rows(int[] argb, int y, int count);
    }

    /** What the finisher worked out, for logs and tests. */
    public static final class Result {
        public float exposureStops;
        public float shadowLift;
        public float white;
        public float black;
        public float noise;
        /** How the pro look mixed its three tables, or null without it. */
        public float[] mix;
    }

    private static final int CELL = 8;
    private static final int LUMA_LEVELS = 3;
    private static final int COLOUR_LEVELS = 5;
    private static final int LUMA_HALO = 2 * (1 + 2 + 4);
    private static final int COLOUR_HALO = 2 * (1 + 2 + 4 + 8 + 16);
    /** Noise is tracked by brightness. */
    private static final int LEVELS = 256;
    private static final int NOISE_BINS = 8;
    private static final int BIN = LEVELS / NOISE_BINS;

    /** Most noise expected in a photo that a phone has already cleaned, in 8-bit steps. */
    private static final float MOST_LUMA = 3f;
    private static final float MOST_COLOUR = 1.3f;

    // log2 tables.
    private static final float LOG_MIN = -14f;
    private static final float LOG_MAX = 4.5f;
    private static final int LOG_N = 4096;
    private static final float LOG_SCALE = LOG_N / (LOG_MAX - LOG_MIN);
    /** 2^x over a wide range, for gains. */
    private static final float[] EXP = new float[LOG_N + 2];
    private static final float EXP_MIN = -10f;
    private static final float EXP_MAX = 10f;
    private static final float EXP_SCALE = LOG_N / (EXP_MAX - EXP_MIN);

    static {
        for (int i = 0; i < EXP.length; i++) {
            EXP[i] = (float) Math.pow(2.0, EXP_MIN + i / (double) EXP_SCALE);
        }
    }

    // Where the middle and the dark parts of a picture should end up, as display values.
    private static final double MID_DAY = 108;
    private static final double MID_NIGHT = 58;
    private static final double LOW_DAY = 45;
    private static final double LOW_NIGHT = 16;
    /** The pro look may brighten the middle of a picture up to here, as a display value 0..1. */
    private static final float MOST_MIDDLE = 0.58f;
    /** How much darker and more colourful a deep blue sky gets. */
    private static final float SKY_DEPTH = 0.03f;
    private static final float SKY_COLOUR = 1.04f;
    /** Whites this bright need no help, 0..1. */
    private static final float WHITE_ENOUGH = 0.95f;

    /** The brightness, in stops below white, of a display value. */
    private static double stopsOf(double display) {
        return Math.log(Math.max(1e-6, Curves.decodeExact(display / 255))) / Math.log(2);
    }

    private final Planes m;
    private final Style style;
    private final Rows rows;
    private final int w;
    private final int h;
    private final int cw;
    private final int ch;
    private final Result result = new Result();

    private short[] cb;
    private short[] cr;
    /** Noise left at each detail level: [level][brightness 0..1023], 8-bit steps. */
    private final float[][] lumaNoise = new float[LUMA_LEVELS][];
    private final float[][] colourNoise = new float[COLOUR_LEVELS][];

    // Regional brightness, one value per 8x8 pixels: base = a * own + b, in stops.
    private int gw;
    private int gh;
    private float[] mapA;
    private float[] mapB;
    /** Output stops for a base brightness in stops. */
    private float[] tone;
    private float exposure = 1f;
    /** How much this is a street at night, 0..1. */
    private float night;
    /** The colour look for this scene, or null. */
    private Lut3D look;
    /** How much each 8x8 cell belongs to a face, 0..1; null without faces. */
    private float[] faceMap;

    private Finisher(Planes m, Style style, Rows rows) {
        this.m = m;
        this.style = style;
        this.rows = rows;
        w = m.width;
        h = m.height;
        cw = w / 2;
        ch = h / 2;
        cb = m.cb;
        cr = m.cr;
    }

    public static Result finish(Planes m, Style style, Rows rows, Sink sink)
            throws InterruptedException {
        Finisher f = new Finisher(m, style, rows);
        f.measureNoise();
        f.cleanColour();
        f.buildTone();
        f.render(sink);
        return f.result;
    }

    // -------------------------------------------------------------------------------- Noise

    /**
     * Estimates noise from the calmest small patches at each brightness: in a patch with no
     * detail, whatever is there is noise.
     */
    private void measureNoise() throws InterruptedException {
        final int patch = 16;
        final int size = 96;
        final int halo = LUMA_HALO;
        final int full = size + 2 * halo;
        final int stepX = Math.max(size, w / 14);
        final int stepY = Math.max(size, h / 11);
        final float[][][] luma = new float[LUMA_LEVELS][NOISE_BINS][];
        if (w < full + 2 || h < full + 2) {
            for (int l = 0; l < LUMA_LEVELS; l++) {
                lumaNoise[l] = new float[LEVELS];
            }
        } else {
            final int across = (w - full) / stepX + 1;
            final int down = (h - full) / stepY + 1;
            final float[][] found = new float[across * down][];
            rows.each(across * down, 1, (from, to) -> {
                float[] c0 = new float[full * full];
                float[] c1 = new float[full * full];
                float[] tmp = new float[full * full];
                for (int k = from; k < to; k++) {
                    int x0 = (k % across) * stepX;
                    int y0 = (k / across) * stepY;
                    for (int r = 0; r < full; r++) {
                        int o = (y0 + r) * w + x0;
                        for (int x = 0; x < full; x++) {
                            c0[r * full + x] = m.y[o + x] * (1f / Planes.SCALE);
                        }
                    }
                    int per = size / patch;
                    float[] out = new float[per * per * (1 + LUMA_LEVELS)];
                    float[] a = c0;
                    float[] b = c1;
                    for (int l = 0; l < LUMA_LEVELS; l++) {
                        smooth(a, b, tmp, full, full, 1 << l);
                        for (int py = 0; py < per; py++) {
                            for (int px = 0; px < per; px++) {
                                float s = 0f;
                                float mean = 0f;
                                for (int j = 0; j < patch; j++) {
                                    int o = (halo + py * patch + j) * full + halo + px * patch;
                                    for (int i = 0; i < patch; i++) {
                                        float d = a[o + i] - b[o + i];
                                        s += d * d;
                                        mean += b[o + i];
                                    }
                                }
                                int e = (py * per + px) * (1 + LUMA_LEVELS);
                                out[e] = mean / (patch * patch);
                                out[e + 1 + l] = (float) Math.sqrt(s / (patch * patch));
                            }
                        }
                        float[] t = a;
                        a = b;
                        b = t;
                    }
                    found[k] = out;
                }
            });
            for (int l = 0; l < LUMA_LEVELS; l++) {
                collect(found, 1 + LUMA_LEVELS, l + 1, luma[l]);
                lumaNoise[l] = spread(luma[l], l == 0 ? 1.10f : (l == 1 ? 1.18f : 1.32f));
                cap(lumaNoise[l], MOST_LUMA * (l == 0 ? 1f : (l == 1 ? 0.7f : 0.45f)));
            }
        }
        tellNoiseFromTexture();
        result.noise = lumaNoise[0][90];
        measureColourNoise();
    }

    /**
     * An all-over texture (grass, a carpet) could pass for noise. Noise is strongest at the finest
     * scale and fades quickly; texture does not, which gives it away.
     */
    private void tellNoiseFromTexture() {
        for (int i = 0; i < LEVELS; i++) {
            float fine = lumaNoise[0][i];
            float next = lumaNoise[1][i];
            if (next > 0.5f * fine && next > 0f) {
                float k = 0.5f * fine / next;
                lumaNoise[0][i] = fine * k * k;
            }
            lumaNoise[1][i] = Math.min(next, 0.5f * lumaNoise[0][i]);
            lumaNoise[2][i] = Math.min(lumaNoise[2][i], 0.5f * lumaNoise[1][i]);
        }
    }

    private void measureColourNoise() throws InterruptedException {
        final int patch = 16;
        final int size = 64;
        final int halo = COLOUR_HALO;
        final int full = size + 2 * halo;
        if (cw < full + 2 || ch < full + 2) {
            for (int l = 0; l < COLOUR_LEVELS; l++) {
                colourNoise[l] = new float[LEVELS];
            }
            return;
        }
        final int stepX = Math.max(size, (cw - full) / 10);
        final int stepY = Math.max(size, (ch - full) / 8);
        final int across = (cw - full) / stepX + 1;
        final int down = (ch - full) / stepY + 1;
        final float[][] found = new float[across * down][];
        rows.each(across * down, 1, (from, to) -> {
            float[] c0 = new float[full * full];
            float[] c1 = new float[full * full];
            float[] tmp = new float[full * full];
            int per = size / patch;
            for (int k = from; k < to; k++) {
                int x0 = (k % across) * stepX;
                int y0 = (k / across) * stepY;
                float[] out = new float[per * per * (1 + COLOUR_LEVELS)];
                for (int plane = 0; plane < 2; plane++) {
                    short[] in = plane == 0 ? m.cb : m.cr;
                    for (int r = 0; r < full; r++) {
                        int o = (y0 + r) * cw + x0;
                        for (int x = 0; x < full; x++) {
                            c0[r * full + x] = in[o + x] * (1f / Planes.SCALE);
                        }
                    }
                    float[] a = c0;
                    float[] b = c1;
                    for (int l = 0; l < COLOUR_LEVELS; l++) {
                        smooth(a, b, tmp, full, full, 1 << l);
                        for (int py = 0; py < per; py++) {
                            for (int px = 0; px < per; px++) {
                                float s = 0f;
                                for (int j = 0; j < patch; j++) {
                                    int o = (halo + py * patch + j) * full + halo + px * patch;
                                    for (int i = 0; i < patch; i++) {
                                        float d = a[o + i] - b[o + i];
                                        s += d * d;
                                    }
                                }
                                int e = (py * per + px) * (1 + COLOUR_LEVELS);
                                out[e + 1 + l] += (float) Math.sqrt(s / (patch * patch)) * 0.5f;
                            }
                        }
                        float[] t = a;
                        a = b;
                        b = t;
                    }
                }
                for (int py = 0; py < per; py++) {
                    for (int px = 0; px < per; px++) {
                        long s = 0;
                        for (int j = 0; j < patch; j += 2) {
                            int o = 2 * (y0 + halo + py * patch + j) * w + 2 * (x0 + halo + px * patch);
                            for (int i = 0; i < 2 * patch; i += 3) {
                                s += m.y[o + i];
                            }
                        }
                        out[(py * per + px) * (1 + COLOUR_LEVELS)] =
                                s / (float) (patch / 2 * ((2 * patch + 2) / 3) * Planes.SCALE);
                    }
                }
                found[k] = out;
            }
        });
        for (int l = 0; l < COLOUR_LEVELS; l++) {
            float[][] bins = new float[NOISE_BINS][];
            collect(found, 1 + COLOUR_LEVELS, l + 1, bins);
            final float[] correction = {1.12f, 1.2f, 1.35f, 1.55f, 1.8f};
            // Noise fades at coarser scales; real colour does not. These limits keep large
            // patches of true colour from ever being taken for noise.
            final float[] share = {1.0f, 0.7f, 0.42f, 0.25f, 0.15f};
            colourNoise[l] = spread(bins, correction[l]);
            cap(colourNoise[l], MOST_COLOUR * share[l]);
        }
    }

    /** Limits an estimate to what a phone's own processing plausibly leaves behind. */
    private static void cap(float[] noise, float most) {
        for (int i = 0; i < LEVELS; i++) {
            noise[i] = Math.min(noise[i], most);
        }
    }

    /** Sorts patch readings into brightness bins. */
    private static void collect(float[][] found, int stride, int column, float[][] bins) {
        int[] n = new int[NOISE_BINS];
        int total = 0;
        for (float[] f : found) {
            total += f.length / stride;
        }
        float[][] all = new float[NOISE_BINS][total];
        for (float[] f : found) {
            for (int e = 0; e < f.length; e += stride) {
                float level = f[e];
                if (level < 3f || level > 247f) {
                    continue; // Clipped to black or white: calm, but not because it is clean.
                }
                int b = Math.min(NOISE_BINS - 1, (int) (level / BIN));
                all[b][n[b]++] = f[e + column];
            }
        }
        for (int b = 0; b < NOISE_BINS; b++) {
            bins[b] = Arrays.copyOf(all[b], n[b]);
            Arrays.sort(bins[b]);
        }
    }

    /** The calm end of each bin, joined into a value for every brightness level. */
    private static float[] spread(float[][] bins, float correction) {
        float[] v = new float[NOISE_BINS];
        for (int b = 0; b < NOISE_BINS; b++) {
            v[b] = bins[b].length < 12 ? -1f : bins[b][bins[b].length * 6 / 100] * correction;
        }
        // Noise shrinks, if anything, as tones get brighter. A bright bin that reads noisier than
        // the mid-tones is really full of texture (foliage, clouds), which must be kept.
        float calm = Float.MAX_VALUE;
        for (int b = 0; b < NOISE_BINS; b++) {
            if (v[b] < 0f) {
                continue;
            }
            if (b >= 3 && calm < Float.MAX_VALUE) {
                v[b] = Math.min(v[b], calm * 1.2f);
            }
            if (b >= 1) {
                calm = Math.min(calm, v[b]);
            }
        }
        float[] filled = new float[NOISE_BINS];
        for (int b = 0; b < NOISE_BINS; b++) {
            float f = -1f;
            for (int d = 0; d < NOISE_BINS && f < 0f; d++) {
                if (b - d >= 0 && v[b - d] >= 0f) {
                    f = v[b - d];
                } else if (b + d < NOISE_BINS && v[b + d] >= 0f) {
                    f = v[b + d];
                }
            }
            filled[b] = Math.max(0f, f);
        }
        float[] out = new float[LEVELS];
        for (int i = 0; i < LEVELS; i++) {
            float p = (i + 0.5f) / BIN - 0.5f;
            int b0 = Math.max(0, Math.min(NOISE_BINS - 1, (int) Math.floor(p)));
            int b1 = Math.min(NOISE_BINS - 1, b0 + 1);
            float t = Math.max(0f, Math.min(1f, p - b0));
            out[i] = filled[b0] * (1f - t) + filled[b1] * t;
        }
        return out;
    }

    /** One step of the "à trous" transform: a 5x5 B-spline blur with gaps of {@code step}. */
    private static void smooth(float[] in, float[] out, float[] tmp, int width, int height,
            int step) {
        final float k0 = 0.375f;
        final float k1 = 0.25f;
        final float k2 = 0.0625f;
        int s2 = 2 * step;
        for (int y = 0; y < height; y++) {
            int o = y * width;
            int a = Math.min(width, s2);
            int b = Math.max(a, width - s2);
            for (int x = 0; x < a; x++) {
                tmp[o + x] = edge(in, o, x, width, step);
            }
            for (int i = o + a, end = o + b; i < end; i++) {
                tmp[i] = k0 * in[i] + k1 * (in[i - step] + in[i + step])
                        + k2 * (in[i - s2] + in[i + s2]);
            }
            for (int x = b; x < width; x++) {
                tmp[o + x] = edge(in, o, x, width, step);
            }
        }
        for (int y = 0; y < height; y++) {
            int o = y * width;
            int u1 = Math.max(0, y - step) * width;
            int u2 = Math.max(0, y - s2) * width;
            int d1 = Math.min(height - 1, y + step) * width;
            int d2 = Math.min(height - 1, y + s2) * width;
            for (int x = 0; x < width; x++) {
                out[o + x] = k0 * tmp[o + x] + k1 * (tmp[u1 + x] + tmp[d1 + x])
                        + k2 * (tmp[u2 + x] + tmp[d2 + x]);
            }
        }
    }

    private static float edge(float[] in, int o, int x, int width, int step) {
        int l1 = Math.max(0, x - step);
        int l2 = Math.max(0, x - 2 * step);
        int r1 = Math.min(width - 1, x + step);
        int r2 = Math.min(width - 1, x + 2 * step);
        return 0.375f * in[o + x] + 0.25f * (in[o + l1] + in[o + r1])
                + 0.0625f * (in[o + l2] + in[o + r2]);
    }

    /**
     * Mean squared detail over each pixel's 3x3 neighbourhood. Real detail comes in connected
     * edges and textures; noise that happens to be strong stands alone, and averaging over the
     * neighbours tells the two apart.
     *
     * @param d   detail, {@code n} rows
     * @param out energy for rows 1..n-2 of {@code d}
     */
    private static void energy(float[] d, float[] out, float[] line, int width, int n) {
        for (int r = 0; r < n; r++) {
            int o = r * width;
            // Three-wide sums of squares, one row at a time.
            float a = d[o] * d[o];
            float b = a;
            for (int x = 0; x < width; x++) {
                float c = x + 1 < width ? d[o + x + 1] * d[o + x + 1] : b;
                line[o + x] = a + b + c;
                a = b;
                b = c;
            }
        }
        for (int r = 1; r < n - 1; r++) {
            int o = r * width;
            for (int x = 0; x < width; x++) {
                out[o + x] = (line[o - width + x] + line[o + x] + line[o + width + x]) * (1f / 9f);
            }
        }
    }

    /** {@code a - b} for {@code out}'s rows, starting at row {@code first}; edges repeat. */
    private static void difference(float[] a, float[] b, float[] out, int width, int n, int first) {
        int count = out.length / width;
        for (int r = 0; r < count; r++) {
            int o = Math.max(0, Math.min(n - 1, first + r)) * width;
            int q = r * width;
            for (int x = 0; x < width; x++) {
                out[q + x] = a[o + x] - b[o + x];
            }
        }
    }

    /** Pulls in a value that towers over its neighbours: a stray pixel, not detail. */
    private static float tame(float d, float d2, float around, float noise2) {
        float rest = (around * 9f - d2) * 0.125f;
        float most = 5f * rest + 1.5f * noise2;
        if (d2 <= most) {
            return d;
        }
        float cap = (float) Math.sqrt(most);
        return d > 0f ? cap : -cap;
    }

    // ------------------------------------------------------------------------------- Colour

    /** Removes colour variation that is no stronger than the noise, at five scales. */
    private void cleanColour() throws InterruptedException {
        float worst = 0f;
        for (float[] n : colourNoise) {
            worst = Math.max(worst, n[40]);
        }
        if (style.denoiseColour <= 0f || worst < 0.05f) {
            return;
        }
        final short[] outCb = new short[cw * ch];
        final short[] outCr = new short[cw * ch];
        final float[][] limit = new float[COLOUR_LEVELS][LEVELS];
        for (int l = 0; l < COLOUR_LEVELS; l++) {
            for (int i = 0; i < LEVELS; i++) {
                float t = style.denoiseColour * colourNoise[l][i];
                limit[l][i] = 3.2f * t * t;
            }
        }
        rows.each(ch, 96, (from, to) -> {
            final int top = Math.max(0, from - COLOUR_HALO);
            final int bottom = Math.min(ch, to + COLOUR_HALO);
            final int n = bottom - top;
            final int count = to - from;
            float[] ab = new float[cw * n];
            float[] bb = new float[cw * n];
            float[] ar = new float[cw * n];
            float[] br = new float[cw * n];
            float[] tmp = new float[cw * Math.max(n, count + 2)];
            float[] sumB = new float[cw * count];
            float[] sumR = new float[cw * count];
            float[] db = new float[cw * (count + 2)];
            float[] dr = new float[cw * (count + 2)];
            float[] eb = new float[cw * (count + 2)];
            float[] er = new float[cw * (count + 2)];
            for (int i = 0; i < ab.length; i++) {
                ab[i] = m.cb[top * cw + i] * (1f / Planes.SCALE);
                ar[i] = m.cr[top * cw + i] * (1f / Planes.SCALE);
            }
            for (int l = 0; l < COLOUR_LEVELS; l++) {
                smooth(ab, bb, tmp, cw, n, 1 << l);
                smooth(ar, br, tmp, cw, n, 1 << l);
                difference(ab, bb, db, cw, n, from - top - 1);
                difference(ar, br, dr, cw, n, from - top - 1);
                energy(db, eb, tmp, cw, count + 2);
                energy(dr, er, tmp, cw, count + 2);
                float[] lim = limit[l];
                for (int r = from; r < to; r++) {
                    int s = (r - from) * cw;
                    int q = s + cw;
                    int yo = 2 * r * w;
                    for (int x = 0; x < cw; x++) {
                        int level = m.y[yo + 2 * x] >> 6;
                        float t = lim[level >= LEVELS ? LEVELS - 1 : level];
                        // Both colour axes are judged and cleaned together. Treating them apart
                        // would take more from one than the other, and shift the hue.
                        float near = 0.5f * (eb[q + x] + er[q + x]);
                        if (near > t) {
                            float ratio = t / near;
                            float keep = 1f - ratio * ratio;
                            float u = db[q + x];
                            float v = dr[q + x];
                            float own = 0.5f * (u * u + v * v);
                            float most = 5f * 0.125f * (near * 9f - own) + 1.5f * t;
                            if (own > most) {
                                keep *= (float) Math.sqrt(most / own);
                            }
                            sumB[s + x] += u * keep;
                            sumR[s + x] += v * keep;
                        }
                    }
                }
                float[] t = ab;
                ab = bb;
                bb = t;
                t = ar;
                ar = br;
                br = t;
            }
            for (int r = from; r < to; r++) {
                int o = (r - top) * cw;
                int s = (r - from) * cw;
                for (int x = 0; x < cw; x++) {
                    outCb[r * cw + x] = toShort(ab[o + x] + sumB[s + x]);
                    outCr[r * cw + x] = toShort(ar[o + x] + sumR[s + x]);
                }
            }
        });
        cb = outCb;
        cr = outCr;
    }

    private static short toShort(float v) {
        return (short) Math.max(-32767, Math.min(32767, Math.round(v * Planes.SCALE)));
    }

    // --------------------------------------------------------------------------------- Tone

    /** The brightness tone mapping works on: luminance, leaning towards the strongest channel. */
    static float brightness(float r, float g, float b) {
        float max = r > g ? (r > b ? r : b) : (g > b ? g : b);
        return 0.65f * (0.2126f * r + 0.7152f * g + 0.0722f * b) + 0.35f * max;
    }

    /** Builds the map of regional brightness and the curve that maps it to the screen. */
    private void buildTone() throws InterruptedException {
        gw = (w + CELL - 1) / CELL;
        gh = (h + CELL - 1) / CELL;
        final float[] cells = new float[gw * gh];
        rows.each(gh, 8, (from, to) -> {
            for (int gy = from; gy < to; gy++) {
                for (int gx = 0; gx < gw; gx++) {
                    float s = 0f;
                    int n = 0;
                    for (int r = gy * CELL / 2; r < Math.min(ch, (gy + 1) * CELL / 2); r++) {
                        for (int x = gx * CELL / 2; x < Math.min(cw, (gx + 1) * CELL / 2); x++) {
                            int i = 2 * r * w + 2 * x;
                            float y = (m.y[i] + m.y[i + 1] + m.y[i + w] + m.y[i + w + 1])
                                    * (0.25f / Planes.SCALE);
                            float b = cb[r * cw + x] * (1f / Planes.SCALE);
                            float d = cr[r * cw + x] * (1f / Planes.SCALE);
                            s += brightness(Curves.linear(y + 1.402f * d),
                                    Curves.linear(y - 0.344136f * b - 0.714136f * d),
                                    Curves.linear(y + 1.772f * b));
                            n++;
                        }
                    }
                    cells[gy * gw + gx] = log2(n == 0 ? 0f : s / n);
                }
            }
        });

        // Scene statistics, in stops relative to white.
        float[] sorted = cells.clone();
        Arrays.sort(sorted);
        double mean = 0;
        for (float v : sorted) {
            mean += Math.max(-9f, v);
        }
        mean /= sorted.length;
        float p02 = percentile(sorted, 0.004);
        float p10 = percentile(sorted, 0.10);
        float p50 = percentile(sorted, 0.50);
        float p997 = percentile(sorted, 0.997);

        final float faceShare = mapFaces();

        // Exposure: towards the brightness such a scene is expected to have. Daylight pictures
        // look right with their middle tone just below mid-grey; night should stay night, and
        // snow, paper or a white wall that the phone kept bright should stay bright.
        double centre = 0.35 * mean + 0.65 * p50;
        // A dim room is not a night street. In a street a few lit things stand out from the dark;
        // in a room the light reaches everything, and people expect to see it all. And a photo that
        // the phone itself left very dark was meant to be dark.
        float standsOut = step(1.6f, 2.4f, percentile(sorted, 0.90) - p50)
                * step(1.15f, 1.5f, percentile(sorted, 0.80) - p50);
        night = style.night * Math.max(standsOut, 1f - step(22f, 42f, m.middle()));
        double middle = MID_DAY + (MID_NIGHT - MID_DAY) * night;
        double ev = style.toneMatch * (stopsOf(middle) - centre);
        if (m.middle() > middle) {
            middle += 0.8 * (Math.min(225, m.middle()) - middle);
            ev = style.toneMatch * (stopsOf(middle) - centre);
        }
        // Phones rarely expose too brightly. A picture full of sky only seems to need less light, and
        // the ground would pay for it.
        ev = Math.max(0, Math.min(0.8, ev));
        if (faceShare > 0.002f) {
            ev += faceExposure(cells, ev) * Math.min(1f, faceShare * 40f);
        }
        exposure = (float) Math.pow(2, ev);
        double white = whiteFor(p997 + ev);
        double lift = liftFor(p10 + ev);
        result.exposureStops = (float) ev;
        result.shadowLift = (float) lift;
        result.white = (float) white;

        // Black point: haze and flare leave the darkest parts grey. Judged after the lift.
        double[] curve = new double[LOG_N + 2];
        double darkest = toneOf(Math.pow(2, p02) * exposure, lift, white, 0.0);
        double black = Math.max(0.0, Math.min(style.maxBlack, darkest * 0.8));
        result.black = (float) black;
        for (int i = 0; i < curve.length; i++) {
            double x = Math.pow(2, LOG_MIN + i / (double) LOG_SCALE) * exposure;
            curve[i] = toneOf(x, lift, white, black);
        }
        tone = new float[LOG_N + 2];
        for (int i = 0; i < tone.length; i++) {
            tone[i] = (float) (Math.log(Math.max(1e-6, curve[i])) / Math.log(2));
        }

        // Regional brightness that follows strong edges (a guided filter), so a dark subject in
        // front of a bright window gets no glow round it.
        int radius = Math.max(2, Math.max(gw, gh) / 34);
        final int size = gw * gh;
        float[] mean1 = new float[size];
        float[] mean2 = new float[size];
        float[] sq = new float[size];
        for (int i = 0; i < size; i++) {
            float v = Math.max(-11f, cells[i]);
            cells[i] = v;
            sq[i] = v * v;
        }
        box(cells, mean1, gw, gh, radius);
        box(sq, mean2, gw, gh, radius);
        float[] a = new float[size];
        float[] b = new float[size];
        final float eps = 0.55f;
        for (int i = 0; i < size; i++) {
            float var = Math.max(0f, mean2[i] - mean1[i] * mean1[i]);
            a[i] = var / (var + eps);
            b[i] = mean1[i] * (1f - a[i]);
        }
        mapA = new float[size];
        mapB = new float[size];
        box(a, mapA, gw, gh, radius);
        box(b, mapB, gw, gh, radius);

        ProLook pro = style.pro > 0f ? ProLook.get() : null;
        if (pro != null) {
            float[][] seen = seen();
            float[] mix = pro.weigh(seen);
            // The professional saw few night streets; there, dark should mostly stay dark.
            float strength = style.pro * (1f - 0.7f * night);
            // Much black in view can make it brighten the rest more than is good for it.
            float[] green = seen[1].clone();
            Arrays.sort(green);
            float usual = green[green.length / 2];
            float becomes = pro.grey(mix, usual);
            float most = Math.max(MOST_MIDDLE, usual + 0.05f);
            if (becomes > most) {
                strength *= (most - usual) / (becomes - usual);
            }
            look = pro.table(mix, strength);
            float is = brightest(seen, look);
            float want = Math.min(WHITE_ENOUGH, brightest() / 255f);
            if (is > 0.6f && want > is) {
                // Clouds, paper and white walls must not be greyer than they were.
                look = pro.table(mix, strength, is, Math.min(want, is * 1.2f));
            }
            result.mix = mix;
        }
    }

    /** How bright the brightest twentieth of the photo was, 0..255, detail aside. */
    private float brightest() {
        final int across = 32;
        final int down = 24;
        float[] cells = new float[across * down];
        for (int r = 0; r < down; r++) {
            int y0 = r * h / down;
            int y1 = Math.max(y0 + 1, (r + 1) * h / down);
            int stepY = Math.max(1, (y1 - y0) / 12);
            for (int c = 0; c < across; c++) {
                int x0 = c * w / across;
                int x1 = Math.max(x0 + 1, (c + 1) * w / across);
                int stepX = Math.max(1, (x1 - x0) / 12);
                long sum = 0;
                int n = 0;
                for (int y = y0; y < y1; y += stepY) {
                    for (int x = x0; x < x1; x += stepX) {
                        sum += m.y[y * w + x];
                        n++;
                    }
                }
                cells[r * across + c] = sum / (float) n / Planes.SCALE;
            }
        }
        Arrays.sort(cells);
        return cells[(int) (0.95f * (cells.length - 1))];
    }

    /** How bright a look makes the brightest twentieth of the picture, 0..1, detail aside. */
    private static float brightest(float[][] seen, Lut3D look) {
        final int n = ProLook.SEEN;
        final int cell = 8;
        final int across = n / cell;
        float[] cells = new float[across * across];
        float[] rgb = new float[3];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                for (int k = 0; k < 3; k++) {
                    rgb[k] = 255f * seen[k][y * n + x];
                }
                look.sample(rgb);
                cells[y / cell * across + x / cell] += (0.299f * rgb[0] + 0.587f * rgb[1]
                        + 0.114f * rgb[2]) / (255f * cell * cell);
            }
        }
        Arrays.sort(cells);
        return cells[(int) (0.95f * (cells.length - 1))];
    }

    /** The picture as the pro look gets to see it: small, with its tones but no detail. */
    private float[][] seen() throws InterruptedException {
        final int n = ProLook.SEEN;
        final float[][] out = new float[3][n * n];
        rows.each(n, 16, (from, to) -> {
            float[] rgb = new float[3];
            for (int r = from; r < to; r++) {
                for (int c = 0; c < n; c++) {
                    float[] sum = new float[3];
                    for (int s = 0; s < 9; s++) {
                        float u = (c + (s % 3 + 0.5f) / 3f) / n;
                        float t = (r + (s / 3 + 0.5f) / 3f) / n;
                        int x = Math.min(cw - 1, (int) (u * cw));
                        int y = Math.min(ch - 1, (int) (t * ch));
                        int i = 2 * y * w + 2 * x;
                        float v = (m.y[i] + m.y[i + 1] + m.y[i + w] + m.y[i + w + 1])
                                * (0.25f / Planes.SCALE);
                        float pb = cb[y * cw + x] * (1f / Planes.SCALE);
                        float pr = cr[y * cw + x] * (1f / Planes.SCALE);
                        float red = Curves.linear(v + 1.402f * pr);
                        float green = Curves.linear(v - 0.344136f * pb - 0.714136f * pr);
                        float blue = Curves.linear(v + 1.772f * pb);
                        float stops = log2(brightness(red, green, blue));
                        int cell = Math.min(gh - 1, 2 * y / CELL) * gw + Math.min(gw - 1, 2 * x / CELL);
                        float base = mapA[cell] * Math.max(-11f, stops) + mapB[cell];
                        float gain = exp2(toneAt(base) + (stops - base) * style.clarity - stops);
                        colour(style, red * gain, green * gain, blue * gain, rgb);
                        for (int k = 0; k < 3; k++) {
                            sum[k] += Math.min(255f, Curves.encoded(rgb[k]));
                        }
                    }
                    for (int k = 0; k < 3; k++) {
                        out[k][r * n + c] = sum[k] * (1f / (9f * 255f));
                    }
                }
            }
        });
        return out;
    }

    /** Marks faces softly on the cell grid. Returns their share of the picture. */
    private float mapFaces() {
        if (style.faces == null || style.faces.length == 0) {
            return 0f;
        }
        faceMap = new float[gw * gh];
        double sum = 0;
        for (float[] f : style.faces) {
            float cx = (f[0] + f[2]) * 0.5f * gw;
            float cy = (f[1] + f[3]) * 0.5f * gh;
            float rx = Math.max(1f, (f[2] - f[0]) * 0.62f * gw);
            float ry = Math.max(1f, (f[3] - f[1]) * 0.62f * gh);
            for (int y = Math.max(0, (int) (cy - ry)); y < Math.min(gh, cy + ry + 1); y++) {
                for (int x = Math.max(0, (int) (cx - rx)); x < Math.min(gw, cx + rx + 1); x++) {
                    float dx = (x + 0.5f - cx) / rx;
                    float dy = (y + 0.5f - cy) / ry;
                    float t = 1f - step(0.55f, 1f, (float) Math.sqrt(dx * dx + dy * dy));
                    int i = y * gw + x;
                    if (t > faceMap[i]) {
                        sum += t - faceMap[i];
                        faceMap[i] = t;
                    }
                }
            }
        }
        return (float) (sum / (gw * gh));
    }

    /** How much light to add for faces that are lost in shadow, in stops. */
    private double faceExposure(float[] cells, double ev) {
        double sum = 0;
        double weight = 0;
        for (int i = 0; i < cells.length; i++) {
            if (faceMap[i] > 0.5f) {
                sum += Math.max(-9f, cells[i]) * faceMap[i];
                weight += faceMap[i];
            }
        }
        double face = weight <= 0 ? 0 : sum / weight + ev;
        return Math.max(0, Math.min(0.7, 0.45 * (-2.3 - face)));
    }

    /**
     * The brightest part of the scene becomes white. Where nothing reaches it, the bright tones
     * are stretched part of the way, or paper and clouds would look grey.
     *
     * @param brightest in stops, after exposure
     */
    private double whiteFor(double brightest) {
        double white = Math.max(0.45, Math.min(Curves.MAX_LINEAR, Math.pow(2, brightest)));
        return white >= 1.0 ? white : 1.0 - (1.0 - white) * Math.min(1.0, 0.9 * style.toneMatch)
                * (1.0 - 0.7 * night);
    }

    /**
     * How far to open the shadows, in stops: as far as such a scene is expected to show them. This
     * acts on areas, not on pixels, so texture inside them keeps its contrast.
     *
     * @param low the darker parts, in stops, after exposure
     */
    private double liftFor(double low) {
        double dark = stopsOf(LOW_DAY + (LOW_NIGHT - LOW_DAY) * night) - low;
        return Math.max(0, Math.min(style.shadowLift, Math.min(1.0, 1.6 * style.toneMatch) * dark));
    }

    /** How much of the shadow lift a brightness gets: none from the mid-tones up or in true black. */
    private static double opening(double stops) {
        double t = clamp01((-1.4 - stops) / 3.2);
        return t * t * (3 - 2 * t) * clamp01((stops + 11) / 3.5);
    }

    /** Linear light in (after exposure), linear light out, 0..1. Rising throughout. */
    private static double toneOf(double x, double lift, double white, double black) {
        x *= Math.pow(2, lift * opening(Math.log(Math.max(1e-9, x)) / Math.log(2)));
        // Highlights: straight up to the knee, then a smooth roll-off that lands white on 1.
        final double knee = 0.42;
        if (white > 1.0 && x > knee) {
            double slope = (white - knee) / (1 - knee);
            double u = (x - knee) / (white - knee);
            x = knee + (1 - knee) * (slope * u) / (1 + (slope - 1) * u);
        }
        if (white < 1.0) {
            double u = clamp01(x / white);
            x *= 1 + (1 / white - 1) * u * u * (3 - 2 * u);
        }
        x = Math.min(1.0, x);
        return Math.max(0.0, (x - black) / (1.0 - black));
    }

    private static float step(float from, float to, float x) {
        float t = Math.max(0f, Math.min(1f, (x - from) / (to - from)));
        return t * t * (3f - 2f * t);
    }

    private static double clamp01(double v) {
        return v < 0 ? 0 : Math.min(1, v);
    }

    private static float percentile(float[] sorted, double p) {
        return sorted[(int) Math.max(0, Math.min(sorted.length - 1, p * sorted.length))];
    }

    /** Mean over a square, by running sums. */
    private static void box(float[] in, float[] out, int width, int height, int radius) {
        float[] tmp = new float[in.length];
        for (int y = 0; y < height; y++) {
            int o = y * width;
            double s = 0;
            int n = 0;
            for (int x = 0; x < Math.min(width, radius); x++) {
                s += in[o + x];
                n++;
            }
            for (int x = 0; x < width; x++) {
                if (x + radius < width) {
                    s += in[o + x + radius];
                    n++;
                }
                if (x - radius - 1 >= 0) {
                    s -= in[o + x - radius - 1];
                    n--;
                }
                tmp[o + x] = (float) (s / n);
            }
        }
        for (int x = 0; x < width; x++) {
            double s = 0;
            int n = 0;
            for (int y = 0; y < Math.min(height, radius); y++) {
                s += tmp[y * width + x];
                n++;
            }
            for (int y = 0; y < height; y++) {
                if (y + radius < height) {
                    s += tmp[(y + radius) * width + x];
                    n++;
                }
                if (y - radius - 1 >= 0) {
                    s -= tmp[(y - radius - 1) * width + x];
                    n--;
                }
                out[y * width + x] = (float) (s / n);
            }
        }
    }

    // ------------------------------------------------------------------------------- Render

    private void render(final Sink sink) throws InterruptedException {
        final float[][] limit = new float[LUMA_LEVELS][LEVELS];
        // Energy a 3x3 neighbourhood must exceed to count as detail, in units of the noise.
        final float[] k = {2.4f, 2.1f, 1.7f};
        for (int l = 0; l < LUMA_LEVELS; l++) {
            for (int i = 0; i < LEVELS; i++) {
                // Noise too faint to notice is mostly left alone: it is worth less than the
                // texture that cleaning would take with it.
                float n = lumaNoise[l][i];
                float t = style.denoise * n * Math.min(1f, 0.3f + 0.3f * n);
                // Very noisy photos also have clumps that pass for detail: ask for more.
                float strict = 1f + Math.max(0f, Math.min(1.8f, (n - 0.9f) * 0.45f));
                limit[l][i] = k[l] * strict * t * t;
            }
        }
        final float[] boost = {style.detailFine - 1f, style.detailMedium - 1f, style.detailCoarse - 1f};
        // Beyond this step size a feature is an edge, not texture, and gets less of a boost.
        final float[] edgeSize = {1f / 14f, 1f / 18f, 1f / 24f};

        rows.each(h, 64, (from, to) -> {
            int top = Math.max(0, from - LUMA_HALO);
            int bottom = Math.min(h, to + LUMA_HALO);
            int n = bottom - top;
            int count = to - from;
            float[] a = new float[w * n];
            float[] b = new float[w * n];
            float[] tmp = new float[w * Math.max(n, count + 2)];
            float[] detail = new float[w * count];
            float[] d = new float[w * (count + 2)];
            float[] e = new float[w * (count + 2)];
            for (int i = 0; i < a.length; i++) {
                a[i] = m.y[top * w + i] * (1f / Planes.SCALE);
            }
            for (int l = 0; l < LUMA_LEVELS; l++) {
                smooth(a, b, tmp, w, n, 1 << l);
                difference(a, b, d, w, n, from - top - 1);
                energy(d, e, tmp, w, count + 2);
                float[] lim = limit[l];
                float up = boost[l];
                float es = edgeSize[l];
                for (int r = 0; r < count; r++) {
                    int o = (r + from - top) * w;
                    int s = r * w;
                    int q = (r + 1) * w;
                    int fr = faceMap == null ? -1 : Math.min(gh - 1, (from + r) / CELL) * gw;
                    for (int x = 0; x < w; x++) {
                        int level = (int) b[o + x];
                        float t = lim[level >= LEVELS ? LEVELS - 1 : (level < 0 ? 0 : level)];
                        float near = e[q + x];
                        if (near > t) {
                            float v = d[q + x];
                            v = tame(v, v * v, near, t);
                            float edge = v * es;
                            // Only detail that is clearly there gets the full boost.
                            float keep = 1f - t / near;
                            // Skin is shown as it is: no extra bite for pores and lines.
                            float lift = fr < 0 ? up : up * (1f - 0.6f * faceMap[fr + x / CELL]);
                            detail[s + x] += v * keep * (1f + lift * keep * keep / (1f + edge * edge));
                        }
                    }
                }
                float[] t = a;
                a = b;
                b = t;
            }
            // 'a' now holds what is left after three levels: shading without texture.
            int[] out = new int[w * count];
            float[] lineA = new float[gw];
            float[] lineB = new float[gw];
            float[] rgb = new float[3];
            float[] cbLine = new float[cw];
            float[] crLine = new float[cw];
            for (int r = 0; r < count; r++) {
                int row = from + r;
                mapRow(mapA, lineA, row);
                mapRow(mapB, lineB, row);
                colourRow(cb, cbLine, row);
                colourRow(cr, crLine, row);
                int o = (row - top) * w;
                int s = r * w;
                for (int x = 0; x < w; x++) {
                    float y = a[o + x] + detail[s + x];
                    if (y < 0f) {
                        y = 0f;
                    }
                    // Colour sits between brightness samples: blend the two nearest columns.
                    int c0 = x >> 1;
                    int c1 = (x & 1) == 0 ? (c0 > 0 ? c0 - 1 : c0) : (c0 < cw - 1 ? c0 + 1 : c0);
                    float pb = 0.75f * cbLine[c0] + 0.25f * cbLine[c1];
                    float pr = 0.75f * crLine[c0] + 0.25f * crLine[c1];
                    float wasRed = y + 1.402f * pr;
                    float wasGreen = y - 0.344136f * pb - 0.714136f * pr;
                    float wasBlue = y + 1.772f * pb;
                    float red = Curves.linear(wasRed);
                    float green = Curves.linear(wasGreen);
                    float blue = Curves.linear(wasBlue);

                    float own = brightness(red, green, blue);
                    float stops = log2(own);
                    // The area's brightness, following edges.
                    float gx = (x + 0.5f) * (1f / CELL) - 0.5f;
                    int g0 = gx <= 0f ? 0 : (int) gx;
                    if (g0 > gw - 1) {
                        g0 = gw - 1;
                    }
                    int g1 = g0 < gw - 1 ? g0 + 1 : g0;
                    float gt = gx <= 0f ? 0f : gx - g0;
                    float ga = lineA[g0] + (lineA[g1] - lineA[g0]) * gt;
                    float gb = lineB[g0] + (lineB[g1] - lineB[g0]) * gt;
                    // Fine texture never counts as a change of area, or tone mapping would
                    // flatten it; a real edge does, or it would grow a halo.
                    float fine = Curves.stops(y) - Curves.stops(a[o + x]);
                    fine /= 1f + fine * fine * 2.8f;
                    float area = stops - fine;
                    float base = ga * (area > -11f ? area : -11f) + gb;
                    float local = stops - base;
                    // Contrast within the area; very dark specks are not pushed into black.
                    float clarity = style.clarity;
                    if (faceMap != null) {
                        clarity -= (clarity - 1f) * 0.6f
                                * faceMap[Math.min(gh - 1, row / CELL) * gw + x / CELL];
                    }
                    float shaped = local * clarity;
                    if (shaped < -3f) {
                        shaped = -3f + (shaped + 3f) * 0.6f;
                    }
                    float gain = exp2(toneAt(base) + shaped - stops);
                    red *= gain;
                    green *= gain;
                    blue *= gain;

                    colour(style, red, green, blue, rgb);
                    for (int i = 0; i < 3; i++) {
                        rgb[i] = Curves.encoded(rgb[i]);
                    }
                    if (look != null) {
                        look.sample(rgb);
                    }
                    keepSky(wasRed, wasGreen, wasBlue, base, rgb);
                    // A trace of noise hides the steps between 8-bit levels in smooth skies.
                    float dither = dither(x, row);
                    out[s + x] = 0xFF000000 | (to8(rgb[0] + dither) << 16)
                            | (to8(rgb[1] + dither) << 8) | to8(rgb[2] + dither);
                }
            }
            sink.rows(out, from, count);
        });

    }

    /**
     * People look at the sky first. Lifting the rest of a photo must not make it paler than it
     * was, so blue skies go back to their own colour, a little deeper, and other bright colours,
     * such as a sunset's, get no lighter.
     *
     * @param area brightness of the surroundings, in stops below white
     * @param rgb  the new colour, 0..255; changed in place
     */
    private void keepSky(float r, float g, float b, float area, float[] rgb) {
        float max = r > g ? (r > b ? r : b) : (g > b ? g : b);
        float min = r < g ? (r < b ? r : b) : (g < b ? g : b);
        float range = max - min;
        if (max < 70f || range < 0.05f * max || style.sky <= 0f) {
            return;
        }
        float purity = range / max;
        if (max == b) {
            float hue = 240f + 60f * (r - g) / range;
            float k = style.sky * step(184f, 200f, hue) * (1f - step(236f, 252f, hue))
                    * step(0.05f, 0.17f, purity) * step(70f, 125f, b) * step(-4.4f, -3.0f, area);
            if (k > 0f) {
                float light = 0.299f * r + 0.587f * g + 0.114f * b;
                float deep = 1f - SKY_DEPTH * step(0.12f, 0.40f, purity);
                rgb[0] += k * ((light + (r - light) * SKY_COLOUR) * deep - rgb[0]);
                rgb[1] += k * ((light + (g - light) * SKY_COLOUR) * deep - rgb[1]);
                rgb[2] += k * ((light + (b - light) * SKY_COLOUR) * deep - rgb[2]);
                return;
            }
        }
        float k = 0.9f * style.sky * step(0.22f, 0.45f, purity) * step(-2.4f, -1.4f, area);
        if (k > 0f) {
            float was = 0.299f * r + 0.587f * g + 0.114f * b;
            float is = 0.299f * rgb[0] + 0.587f * rgb[1] + 0.114f * rgb[2];
            if (is > was) {
                float down = 1f + k * (was / is - 1f);
                rgb[0] *= down;
                rgb[1] *= down;
                rgb[2] *= down;
            }
        }
    }

    /** Colourfulness, and fitting colours that got too bright back into range. */
    static void colour(Style style, float r, float g, float b, float[] out) {
        float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
        float max = r > g ? (r > b ? r : b) : (g > b ? g : b);
        float min = r < g ? (r < b ? r : b) : (g < b ? g : b);
        float purity = max > 1e-5f ? (max - min) / max : 0f;
        float muted = 1f - purity;
        float s = style.saturation * (1f + style.vibrance * muted * muted);
        // Less colour in near-black, where it is mostly noise and a purple cast.
        if (lum < 0.02f) {
            float t = lum * 50f;
            s *= 0.55f + 0.45f * t;
        }
        r = lum + (r - lum) * s;
        g = lum + (g - lum) * s;
        b = lum + (b - lum) * s;
        max = r > g ? (r > b ? r : b) : (g > b ? g : b);
        if (max > 1f) {
            // Too bright for the screen. Mostly darken it, which keeps a red red, and give up a
            // little colour for the rest; never let one channel clip, which would shift the hue.
            float down = 1f / (1f + 0.7f * (max - 1f));
            r *= down;
            g *= down;
            b *= down;
            lum *= down;
            max *= down;
            if (lum >= 0.995f) {
                r = 1f;
                g = 1f;
                b = 1f;
            } else if (max > 1f) {
                float k = (1f - lum) / (max - lum);
                r = lum + (r - lum) * k;
                g = lum + (g - lum) * k;
                b = lum + (b - lum) * k;
            }
        }
        out[0] = r > 0f ? r : 0f;
        out[1] = g > 0f ? g : 0f;
        out[2] = b > 0f ? b : 0f;
    }

    /** One image row's worth of a regional map, blended between its two nearest rows. */
    private void mapRow(float[] map, float[] line, int row) {
        float fy = (row + 0.5f) / CELL - 0.5f;
        int y0 = fy <= 0f ? 0 : Math.min(gh - 1, (int) fy);
        int y1 = Math.min(gh - 1, y0 + 1);
        float t = fy <= 0f ? 0f : Math.min(1f, fy - y0);
        for (int i = 0; i < gw; i++) {
            float v = map[y0 * gw + i];
            line[i] = v + (map[y1 * gw + i] - v) * t;
        }
    }

    private void colourRow(short[] plane, float[] line, int row) {
        int r0 = row >> 1;
        int r1 = (row & 1) == 0 ? Math.max(0, r0 - 1) : Math.min(ch - 1, r0 + 1);
        for (int x = 0; x < cw; x++) {
            line[x] = (0.75f * plane[r0 * cw + x] + 0.25f * plane[r1 * cw + x])
                    * (1f / Planes.SCALE);
        }
    }

    private float toneAt(float stops) {
        float p = (stops - LOG_MIN) * LOG_SCALE;
        if (p <= 0f) {
            return tone[0];
        }
        if (p >= LOG_N) {
            return tone[LOG_N];
        }
        int i = (int) p;
        return tone[i] + (tone[i + 1] - tone[i]) * (p - i);
    }

    private static float exp2(float x) {
        float p = (x - EXP_MIN) * EXP_SCALE;
        if (p <= 0f) {
            return EXP[0];
        }
        if (p >= LOG_N) {
            return EXP[LOG_N];
        }
        int i = (int) p;
        return EXP[i] + (EXP[i + 1] - EXP[i]) * (p - i);
    }

    /** Fast log2, accurate to about 0.00001, floored at LOG_MIN. */
    static float log2(float v) {
        if (!(v > 6.2e-5f)) {
            return LOG_MIN;
        }
        int bits = Float.floatToRawIntBits(v);
        int exponent = (bits >>> 23) - 127;
        float x = Float.intBitsToFloat((bits & 0x7FFFFF) | 0x3F800000) - 1f;
        // Polynomial fit of log2(1 + x) on 0..1, exact at both ends.
        float p = x * (1.44250f + x * (-0.71767f + x * (0.45574f + x * (-0.27483f
                + x * (0.11938f - x * 0.02512f)))));
        return exponent + p;
    }

    /** Fixed, unnoticeable noise of about half an 8-bit step. */
    private static float dither(int x, int y) {
        int n = x * 374761393 + y * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n >>> 16) & 0xFF) * (0.9f / 255f) - 0.45f;
    }

    private static int to8(float v) {
        int i = (int) (v + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }
}
