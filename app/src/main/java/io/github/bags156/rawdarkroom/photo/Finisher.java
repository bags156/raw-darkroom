package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

import java.util.Arrays;

/**
 * Turns a {@link Merged} photo into the final picture:
 *
 * <ol>
 *   <li>measures the noise that is left, by brightness and by scale;
 *   <li>cleans colour noise, which is what makes dim photos look blotchy;
 *   <li>splits brightness into fine, medium and coarse detail, drops what is only noise and
 *       strengthens the rest, holding back at hard edges so they do not grow halos;
 *   <li>tone maps by region: dark areas are lifted and bright ones held back as a whole, while
 *       the contrast inside them is kept or increased;
 *   <li>sets the black point and contrast, enriches colour, and applies the colour look;
 *   <li>describes how much brighter highlights really were, for an Ultra HDR gain map.
 * </ol>
 */
public final class Finisher {

    /** Receives finished rows, packed ARGB, {@code count} rows from row {@code y}. Any thread. */
    public interface Sink {
        void rows(int[] argb, int y, int count);
    }

    /** What the finisher worked out, and the HDR gain map. */
    public static final class Result {
        /** Extra stops of brightness per 4x4 cell, 0..255 = 0..gainStops; null if none. */
        public byte[] gainMap;
        public int gainWidth;
        public int gainHeight;
        public float gainStops;
        /** For logs and tests. */
        public float exposureStops;
        public float shadowLift;
        public float white;
        public float black;
        public float noise;
        /** How much the light looked like that of lamps, 0 to 1. */
        public float lampLight;
        /** How far whites in lamp light were moved from green towards pink, as a logarithm. */
        public float tint;
        /** How the pro look mixed its three tables, or null without it. */
        public float[] mix;
        /** How much a dim scene looked like a room rather than a street at night, 0 to 1. */
        public float room;
        /** What the colour look was set for, or null without one. */
        public Scene scene;
    }

    private static final int CELL = 8;
    private static final int LUMA_LEVELS = 3;
    private static final int COLOUR_LEVELS = 5;
    private static final int LUMA_HALO = 2 * (1 + 2 + 4);
    private static final int COLOUR_HALO = 2 * (1 + 2 + 4 + 8 + 16);
    private static final int GAIN_CELL = 4;
    /** Noise is tracked by brightness up to four times white, for recovered highlights. */
    private static final int LEVELS = 1024;
    private static final int NOISE_BINS = 32;
    private static final int BIN = LEVELS / NOISE_BINS;

    /** Most noise expected in a single frame that the phone has already cleaned, 8-bit steps. */
    private static final float ONE_FRAME_LUMA = 3f;
    private static final float ONE_FRAME_COLOUR = 1.3f;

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
    /**
     * What is white looks amber in lamp light, to a degree that differs, but neither green nor
     * pink. This is how far red then goes up for each step that blue goes down, as logarithms.
     */
    private static final double AMBER = 0.78;
    /** Most to correct towards that, as a logarithm. */
    private static final double MOST_TINT = 0.07;
    /** How much a lamp in the picture is held back, at most. */
    private static final double HOLD = 0.26;
    /** The pro look may brighten the middle of a picture up to here, as a display value 0..1. */
    private static final float MOST_MIDDLE = 0.58f;
    /** Whites this bright need no help, 0..1. */
    private static final float WHITE_ENOUGH = 0.95f;
    /** The middle of a room should end up here, however dim the room is. */
    private static final double MID_ROOM = 107;
    /** Most stops of light to add for that. */
    private static final double MOST_FOR_ROOM = 1.6;
    /** Most stops that opening the shadows may brighten the middle of a dim picture by. */
    private static final double MOST_MIDDLE_RISE = 0.75;

    /** The linear light that the look will show as {@code display}. */
    private double levelOf(double display) {
        double v = style.look == null ? display : style.look.before(display);
        return Curves.decodeExact(v / 255);
    }

    /** The brightness, in stops, that the look and the S-curve will show as {@code display}. */
    private double stopsOf(double display) {
        double lo = 0;
        double hi = 1;
        double want = levelOf(display);
        for (int i = 0; i < 24; i++) {
            double mid = 0.5 * (lo + hi);
            if (contrast(style, mid) < want) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return Math.log(Math.max(1e-6, hi)) / Math.log(2);
    }

    private final Merged m;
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
    /** How much of the range above the mid-tones to keep back, 0..1. */
    private double hold;
    /** How much to change red, green and blue so that lamp light looks like lamp light. */
    private final float[] lamp = {1f, 1f, 1f};
    /** The colour look for this scene, or null. */
    private Lut3D look;
    /** How much each 8x8 cell belongs to a face, 0..1; null without faces. */
    private float[] faceMap;

    private Finisher(Merged m, Style style, Rows rows) {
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

    public static Result finish(Merged m, Style style, Rows rows, Sink sink)
            throws InterruptedException {
        Finisher f = new Finisher(m, style, rows);
        f.measureNoise();
        if (style.specks > 0f) {
            short[][] c = ColourSpecks.remove(m, style.specks, rows);
            System.arraycopy(c[0], 0, m.cb, 0, m.cb.length);
            System.arraycopy(c[1], 0, m.cr, 0, m.cr.length);
        }
        f.cleanColour();
        f.findLight();
        f.buildTone();
        f.render(sink);
        return f.result;
    }

    // -------------------------------------------------------------------------------- Noise

    /**
     * Estimates noise from the calmest small patches at each brightness: in a patch with no
     * detail, whatever is there is noise. When the burst already told us the noise level, that is
     * an upper limit, so a scene that is all texture is not mistaken for a noisy one.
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
                            c0[r * full + x] = m.y[o + x] * (1f / Merged.SCALE);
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
                lumaNoise[l] = spread(luma[l], l == 0 ? 1.10f : (l == 1 ? 1.18f : 1.32f),
                        m.noisePixel != null);
                float[] limit = l == 0 ? m.noisePixel : m.noiseCell;
                float share = l == 0 ? 1.0f : (l == 1 ? 0.95f : 0.7f);
                cap(lumaNoise[l], limit, share, ONE_FRAME_LUMA * (l == 0 ? 1f : (l == 1 ? 0.7f : 0.45f)));
            }
        }
        if (m.noisePixel == null && lumaNoise[0] != null) {
            tellNoiseFromTexture();
        }
        result.noise = lumaNoise[0][90];
        measureColourNoise();
    }

    /**
     * With a single frame, an all-over texture (grass, a carpet) could pass for noise. Noise is
     * strongest at the finest scale and fades quickly; texture does not, which gives it away.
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
                            c0[r * full + x] = in[o + x] * (1f / Merged.SCALE);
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
                                s / (float) (patch / 2 * ((2 * patch + 2) / 3) * Merged.SCALE);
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
            colourNoise[l] = spread(bins, correction[l], m.noiseColour != null);
            cap(colourNoise[l], m.noiseColour, share[l], ONE_FRAME_COLOUR * share[l]);
        }
    }

    /**
     * Limits an estimate to what the burst itself showed, or, with only one frame to go by, to
     * what a phone's own processing plausibly leaves behind.
     */
    private static void cap(float[] noise, float[] measured, float share, float otherwise) {
        for (int i = 0; i < LEVELS; i++) {
            // Recovered highlights come from fewer frames, so allow them more.
            float most = measured != null
                    ? (i < 256 ? measured[i] * share : measured[255] * share * 6f) : otherwise;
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
                if (level < 3f || (level > 247f && level < 258f)) {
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

    /**
     * The calm end of each bin, joined into a value for every brightness level.
     *
     * @param measured whether the burst has measured the noise too, which then limits the result
     */
    private static float[] spread(float[][] bins, float correction, boolean measured) {
        float[] v = new float[NOISE_BINS];
        for (int b = 0; b < NOISE_BINS; b++) {
            v[b] = bins[b].length < 12 ? -1f : bins[b][bins[b].length * 6 / 100] * correction;
        }
        // Noise shrinks, if anything, as tones get brighter. A bright bin that reads noisier than
        // the mid-tones is really full of texture (foliage, clouds), which must be kept. Beyond
        // white, values come from a darker frame and are allowed a little more. When the burst has
        // measured the noise, that is the better limit: some phones smooth their shadows, and
        // calm shadows then say nothing about the other tones.
        float calm = Float.MAX_VALUE;
        for (int b = 0; b < NOISE_BINS; b++) {
            if (v[b] < 0f) {
                continue;
            }
            if (b >= 3 && calm < Float.MAX_VALUE && (b >= 8 || !measured)) {
                v[b] = Math.min(v[b], calm * (b < 8 ? 1.2f : 2f));
            }
            if (b >= 1 && b < 8) {
                // With a burst, compare highlights with the tones next to them.
                calm = measured ? v[b] : Math.min(calm, v[b]);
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
        // Just below white, tones are already partly made of the darker, noisier frames.
        if (v[8] >= 0f) {
            for (int i = 200; i < 272; i++) {
                out[i] = Math.max(out[i], filled[8] * Math.min(1f, (i - 200) / 36f));
            }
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
                ab[i] = m.cb[top * cw + i] * (1f / Merged.SCALE);
                ar[i] = m.cr[top * cw + i] * (1f / Merged.SCALE);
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
        return (short) Math.max(-32767, Math.min(32767, Math.round(v * Merged.SCALE)));
    }

    /**
     * Lamp light. Phones leave a good part of its yellow in their ordinary frames, and what we
     * take for white follows them. The phone's own camera takes more of it out: compared on a
     * photo of the same room, its red was 1.05 and its blue 1.12 times ours, against green.
     */
    private void findLight() {
        if (style.dim <= 0f) {
            return;
        }
        int step = Math.max(1, ch / 150);
        int most = (ch / step + 1) * (cw / step + 1);
        float[] light = new float[most];
        float[] red = new float[most];
        float[] blue = new float[most];
        int n = 0;
        double reds = 0;
        double blues = 0;
        for (int r = step / 2; r < ch; r += step) {
            for (int x = step / 2; x < cw; x += step) {
                float y = m.y[2 * r * w + 2 * x] * (1f / Merged.SCALE);
                if (y < 30f || y > 235f) {
                    continue;
                }
                float b = cb[r * cw + x] * (1f / Merged.SCALE);
                float d = cr[r * cw + x] * (1f / Merged.SCALE);
                float g = Math.max(1e-3f, Curves.linear(y - 0.344136f * b - 0.714136f * d));
                // Every spot counts alike, bright or dark.
                light[n] = y;
                red[n] = Curves.linear(y + 1.402f * d) / g;
                blue[n] = Curves.linear(y + 1.772f * b) / g;
                reds += red[n];
                blues += blue[n];
                n++;
            }
        }
        if (n < 100) {
            return;
        }
        // Everything together is yellowish in lamp light, but in a room full of wood it always is.
        // So the whitest of the bright things have to be yellowish too.
        float[] white = whitest(light, red, blue, n);
        float k = style.dim * (1f - NaturalLook.step(0.55f, 0.85f, (float) (blues / n)))
                * NaturalLook.step(1.02f, 1.2f, (float) (reds / n))
                * (1f - NaturalLook.step(0.78f, 0.92f, white[1]));
        if (style.whiteBalance > 0f) {
            // And the camera itself has to have turned blue up a lot more than red.
            k *= 1f - NaturalLook.step(0.6f, 0.95f, style.whiteBalance);
        }
        result.lampLight = k;
        style.calm(k);
        lamp[2] = 1f + 0.03f * k;
        double amber = -Math.log(Math.max(0.05f, white[1]));
        double off = AMBER * amber - Math.log(Math.max(0.05f, white[0]));
        double tint = Math.max(-MOST_TINT, Math.min(MOST_TINT, off)) * style.dim
                * NaturalLook.step(0.03f, 0.12f, (float) amber);
        lamp[0] *= (float) Math.exp(0.75 * tint);
        lamp[1] *= (float) Math.exp(-0.25 * tint);
        lamp[2] *= (float) Math.exp(-0.25 * tint);
        result.tint = (float) tint;
    }

    /** Red and blue against green in the least coloured third of the picture's brighter half. */
    private static float[] whitest(float[] light, float[] red, float[] blue, int n) {
        float[] sorted = Arrays.copyOf(light, n);
        Arrays.sort(sorted);
        float bright = sorted[n / 2];
        float[] colour = new float[n];
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (light[i] >= bright) {
                colour[c++] = colourOf(red[i], blue[i]);
            }
        }
        float[] order = Arrays.copyOf(colour, c);
        Arrays.sort(order);
        float limit = order[c / 3];
        float[] reds = new float[n];
        float[] blues = new float[n];
        int f = 0;
        for (int i = 0; i < n; i++) {
            if (light[i] >= bright && colourOf(red[i], blue[i]) <= limit) {
                reds[f] = red[i];
                blues[f++] = blue[i];
            }
        }
        Arrays.sort(reds, 0, f);
        Arrays.sort(blues, 0, f);
        return new float[] {reds[f / 2], blues[f / 2]};
    }

    private static float colourOf(float red, float blue) {
        return (float) (Math.abs(Math.log(Math.max(0.01f, red)))
                + Math.abs(Math.log(Math.max(0.01f, blue))));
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
                                    * (0.25f / Merged.SCALE);
                            float b = cb[r * cw + x] * (1f / Merged.SCALE);
                            float d = cr[r * cw + x] * (1f / Merged.SCALE);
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
        // look right with their middle tone just below mid-grey; night should stay night.
        double centre = 0.35 * mean + 0.65 * p50;
        double night = style.night;
        double middle = MID_DAY + (MID_NIGHT - MID_DAY) * night;
        double ev = style.toneMatch * (stopsOf(middle) - centre);
        // What just filled the sensor becomes this bright, in stops, if nothing else changes.
        double filled = m.sensorWhite > 0f ? Math.log(m.sensorWhite) / Math.log(2) : 0;
        if (style.expected > 0f) {
            // Snow should be bright and a stage dark; the phone's exposure meter knows which. But
            // where its picture is blown out, ours need not follow.
            // In lamp light it knows best how dark a room should look.
            middle += (0.6 + 0.35 * result.lampLight) * (Math.max(40, Math.min(200, style.expected)) - middle);
            double like = style.toneMatch * (stopsOf(middle) - centre);
            double most = Math.max(ev + (style.expected < 200f ? 0.8 : 0), -0.3 - filled);
            ev = Math.min(like, most);
        }
        if (style.expected <= 0f && m.sensorWhite <= 0f && m.middle() > middle) {
            // The phone's own picture, and it kept snow, paper or a white wall bright.
            middle += 0.8 * (Math.min(225, m.middle()) - middle);
            ev = style.toneMatch * (stopsOf(middle) - centre);
        }
        if (m.sensorWhite > 0f) {
            // What filled the sensor was meant to be bright.
            ev = Math.max(ev, Math.log(0.6 * (1.0 - 0.75 * night)) / Math.log(2) - filled);
        }
        ev = Math.max(-1.2, Math.min(style.toneMatch > 0.6f ? 3.5 : 0.8, ev));
        if (faceShare > 0.002f) {
            ev += faceExposure(cells, ev) * Math.min(1f, faceShare * 40f);
        }
        if (style.dim > 0f) {
            // A dim room is not a night street. In a street, a few lit things stand out from the
            // dark; in a room, the light reaches everything, and people expect to see it all. The
            // phone's own frames leave rooms too dark, the more so with a lamp in the picture.
            // How far the brightest tenth stands out tells the two apart. The brightest fifth
            // does so less clearly, but still works when a big lamp fills more than a tenth.
            double room = style.dim * Math.max(
                    1 - NaturalLook.step(1.6f, 2.4f, percentile(sorted, 0.90) - p50),
                    1 - NaturalLook.step(1.15f, 1.5f, percentile(sorted, 0.80) - p50));
            result.room = (float) room;
            double enough = levelOf(MID_ROOM);
            double more = 0;
            while (more < MOST_FOR_ROOM && toneOf(Math.pow(2, p50 + ev + more),
                    liftFor(p10 + ev + more, centre + ev + more), whiteFor(p997 + ev + more), 0)
                    < enough) {
                more += 0.04;
            }
            ev += room * more;
            // A lamp that is itself in the picture need not become white for that.
            hold = HOLD * room
                    * NaturalLook.step(2.3f, 3.0f, percentile(sorted, 0.98) - p50);
        }
        exposure = (float) Math.pow(2, ev);
        double white = whiteFor(p997 + ev);
        double lift = liftFor(p10 + ev, centre + ev);
        result.exposureStops = (float) ev;
        result.shadowLift = (float) lift;
        result.white = (float) white;

        if (style.look != null || style.pro > 0f) {
            Scene scene = new Scene();
            scene.key = (float) (centre + ev);
            scene.range = percentile(sorted, 0.95) - Math.max(-10f, percentile(sorted, 0.08));
            scene.colourfulness = colourfulness();
            scene.night = style.night;
            scene.lamp = result.lampLight;
            scene.faces = faceShare;
            look = style.look == null ? null : style.look.forScene(scene);
            result.scene = scene;
        }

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
            float street = style.night * (1f - (style.dim > 0f ? result.room : 1f));
            float strength = style.pro * (1f - 0.7f * street);
            // Much black in view can make it brighten the rest more than is good for it.
            float[] green = seen[1].clone();
            Arrays.sort(green);
            float usual = green[green.length / 2];
            float becomes = pro.grey(mix, usual);
            float most = Math.max(MOST_MIDDLE, usual + 0.05f);
            if (becomes > most) {
                strength *= (most - usual) / (becomes - usual);
            }
            look = pro.table(mix, strength, result.lampLight, ProLook.OPEN, style.finished);
            float is = brightest(seen, look);
            float phone = style.expectedBright > 0f ? style.expectedBright
                    : (m.sensorWhite > 0f ? 0f : new SameScene.Stamp(m).bright);
            float want = Math.min(WHITE_ENOUGH, phone / 255f);
            if (is > 0.6f && want > is) {
                // Clouds, paper and white walls must not be greyer than in the phone's picture.
                look = pro.table(mix, strength, result.lampLight, ProLook.OPEN, style.finished, is,
                        Math.min(want, is * 1.2f));
            }
            result.mix = mix;
        }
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

    /** The picture as the pro look gets to see it: small, upright, with its tones but no detail. */
    private float[][] seen() throws InterruptedException {
        final int n = ProLook.SEEN;
        final float[][] out = new float[3][n * n];
        rows.each(n, 16, (from, to) -> {
            float[] rgb = new float[3];
            for (int r = from; r < to; r++) {
                for (int c = 0; c < n; c++) {
                    float[] sum = new float[3];
                    for (int s = 0; s < 9; s++) {
                        float across = (c + (s % 3 + 0.5f) / 3f) / n;
                        float down = (r + (s / 3 + 0.5f) / 3f) / n;
                        float u = style.turn == 90 ? down : (style.turn == 180 ? 1f - across
                                : (style.turn == 270 ? 1f - down : across));
                        float t = style.turn == 90 ? 1f - across : (style.turn == 180 ? 1f - down
                                : (style.turn == 270 ? across : down));
                        int x = Math.min(cw - 1, (int) (u * cw));
                        int y = Math.min(ch - 1, (int) (t * ch));
                        int i = 2 * y * w + 2 * x;
                        float v = (m.y[i] + m.y[i + 1] + m.y[i + w] + m.y[i + w + 1])
                                * (0.25f / Merged.SCALE);
                        float pb = cb[y * cw + x] * (1f / Merged.SCALE);
                        float pr = cr[y * cw + x] * (1f / Merged.SCALE);
                        float red = Curves.linear(v + 1.402f * pr) * lamp[0];
                        float green = Curves.linear(v - 0.344136f * pb - 0.714136f * pr) * lamp[1];
                        float blue = Curves.linear(v + 1.772f * pb) * lamp[2];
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
                    float t = 1f - NaturalLook.step(0.55f, 1f, (float) Math.sqrt(dx * dx + dy * dy));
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

    /**
     * How far to move exposure for the faces, in stops. Faces between deep and pale skin tones in
     * good light are left as they are; only ones lost in shadow or glare pull on the exposure.
     */
    private double faceExposure(float[] cells, double ev) {
        double sum = 0;
        double weight = 0;
        for (int i = 0; i < cells.length; i++) {
            if (faceMap[i] > 0.5f) {
                sum += Math.max(-9f, cells[i]) * faceMap[i];
                weight += faceMap[i];
            }
        }
        if (weight <= 0) {
            return 0;
        }
        double face = sum / weight + ev;
        if (face < -2.3) {
            return Math.min(0.7, 0.45 * (-2.3 - face));
        }
        return face > -1.0 ? Math.max(-0.4, 0.6 * (-1.0 - face)) : 0;
    }

    /** Average purity of colour over the parts bright enough to show it. */
    private float colourfulness() {
        double sum = 0;
        int n = 0;
        int step = Math.max(1, ch / 200);
        for (int r = step / 2; r < ch; r += step) {
            for (int x = step / 2; x < cw; x += step) {
                float y = m.y[2 * r * w + 2 * x] * (1f / Merged.SCALE);
                if (y < 30f || y > 250f) {
                    continue;
                }
                float b = cb[r * cw + x] * (1f / Merged.SCALE);
                float d = cr[r * cw + x] * (1f / Merged.SCALE);
                sum += Math.sqrt(b * b + d * d) / y;
                n++;
            }
        }
        return n == 0 ? 0f : (float) (sum / n);
    }

    /**
     * The brightest part of the scene becomes white. Where nothing reaches it, the bright tones
     * are stretched part of the way, or paper and clouds would look grey.
     *
     * @param brightest in stops, after exposure
     */
    private double whiteFor(double brightest) {
        double white = Math.max(0.45, Math.min(Curves.MAX_LINEAR, Math.pow(2, brightest) * 1.06));
        return white >= 1.0 ? white : 1.0 - (1.0 - white) * Math.min(1.0, 0.9 * style.toneMatch)
                * (1.0 - 0.7 * style.night * (1.0 - result.room));
    }

    /**
     * How far to open the shadows, in stops: as far as such a scene is expected to show them. This
     * acts on areas, not on pixels, so texture inside them keeps its contrast.
     *
     * @param low    the darker parts, in stops, after exposure
     * @param centre the middle, likewise
     */
    private double liftFor(double low, double centre) {
        double dark = stopsOf(LOW_DAY + (LOW_NIGHT - LOW_DAY) * style.night) - low;
        double lift = Math.max(0, Math.min(style.shadowLift, Math.min(1.0, 1.6 * style.toneMatch) * dark));
        // One black corner must not wash out a whole dim room, though: that is what a fireplace
        // or a dark doorway would do, by opening the middle tones along with it.
        double rise = opening(centre);
        if (lift * rise > MOST_MIDDLE_RISE) {
            lift += style.dim * (MOST_MIDDLE_RISE / rise - lift);
        }
        return lift;
    }

    /** How much of the shadow lift a brightness gets: none from the mid-tones up or in true black. */
    private static double opening(double stops) {
        double t = clamp01((-1.4 - stops) / 3.2);
        return t * t * (3 - 2 * t) * clamp01((stops + 11) / 3.5);
    }

    /** Linear light in (after exposure), linear light out, 0..1. Rising throughout. */
    private double toneOf(double x, double lift, double white, double black) {
        x *= Math.pow(2, lift * opening(Math.log(Math.max(1e-9, x)) / Math.log(2)));
        // Highlights: straight up to the knee, then a smooth roll-off that lands white on 1.
        final double knee = 0.42;
        if (white > 1.0 && x > knee) {
            double slope = (white - knee) / (1 - knee);
            double u = (x - knee) / (white - knee);
            x = knee + (1 - hold) * (1 - knee) * (slope * u) / (1 + (slope - 1) * u);
        }
        if (white < 1.0) {
            double u = clamp01(x / white);
            x *= 1 + (1 / white - 1) * u * u * (3 - 2 * u);
        }
        x = Math.min(1.0, x);
        x = Math.max(0.0, (x - black) / (1.0 - black));
        // S-curve around the middle, in a perceptual scale.
        return contrast(style, x);
    }

    /** The S-curve: linear light in and out, 0..1, steeper in the middle and gentler at the ends. */
    static double contrast(Style style, double x) {
        double v = Math.pow(x, 1 / 2.2);
        v -= style.contrast * Math.sin(2 * Math.PI * v) / (2 * Math.PI);
        return Math.pow(Math.max(0, v), 2.2);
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
        final int gainW = w / GAIN_CELL;
        final int gainH = h / GAIN_CELL;
        final byte[] gains = style.hdrStops > 0f && gainW > 0 && gainH > 0
                ? new byte[gainW * gainH] : null;
        final int[] brightest = new int[gainH + 1];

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

        // Bands are multiples of the gain map's cell.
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
                a[i] = m.y[top * w + i] * (1f / Merged.SCALE);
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
            float[] sceneSum = gains == null ? null : new float[gainW];
            float[] shownSum = gains == null ? null : new float[gainW];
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
                    float red = Curves.linear(y + 1.402f * pr);
                    float green = Curves.linear(y - 0.344136f * pb - 0.714136f * pr);
                    float blue = Curves.linear(y + 1.772f * pb);
                    if (lamp[2] != 1f) {
                        // White is white already.
                        float fade = Math.max(0f, Math.min(1f, (1f - green) * 3f));
                        red *= 1f + (lamp[0] - 1f) * fade;
                        green *= 1f + (lamp[1] - 1f) * fade;
                        blue *= 1f + (lamp[2] - 1f) * fade;
                    }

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
                    if (sceneSum != null) {
                        int gc = x / GAIN_CELL;
                        if (gc < gainW) {
                            sceneSum[gc] += own * exposure;
                            shownSum[gc] += brightness(rgb[0], rgb[1], rgb[2]);
                        }
                    }
                    float er = Curves.encoded(rgb[0]);
                    float eg = Curves.encoded(rgb[1]);
                    float eb = Curves.encoded(rgb[2]);
                    if (look != null) {
                        rgb[0] = er;
                        rgb[1] = eg;
                        rgb[2] = eb;
                        look.sample(rgb);
                        er = rgb[0];
                        eg = rgb[1];
                        eb = rgb[2];
                    }
                    // A trace of noise hides the steps between 8-bit levels in smooth skies.
                    float dither = dither(x, row);
                    out[s + x] = 0xFF000000 | (to8(er + dither) << 16) | (to8(eg + dither) << 8)
                            | to8(eb + dither);
                }
                if (sceneSum != null && (row % GAIN_CELL) == GAIN_CELL - 1) {
                    int gr = row / GAIN_CELL;
                    if (gr < gainH) {
                        int peak = 0;
                        for (int gc = 0; gc < gainW; gc++) {
                            int v = gainOf(sceneSum[gc] * (1f / 16f), shownSum[gc] * (1f / 16f));
                            gains[gr * gainW + gc] = (byte) v;
                            peak = Math.max(peak, v);
                        }
                        brightest[gr] = peak;
                    }
                    Arrays.fill(sceneSum, 0f);
                    Arrays.fill(shownSum, 0f);
                }
            }
            sink.rows(out, from, count);
        });

        if (gains != null) {
            int peak = 0;
            for (int v : brightest) {
                peak = Math.max(peak, v);
            }
            if (peak > 24) {
                result.gainMap = gains;
                result.gainWidth = gainW;
                result.gainHeight = gainH;
                result.gainStops = style.hdrStops;
            }
        }
    }

    /**
     * How much brighter than the standard picture an HDR screen should show a spot, 0..255. Only
     * real highlights get any: lamps, sun, reflections, sky near the sun.
     */
    private int gainOf(float scene, float shown) {
        if (scene <= 0.6f || shown <= 0.05f) {
            return 0;
        }
        float t = Math.min(1f, (scene - 0.6f) * 1.6f);
        t = t * t * (3f - 2f * t);
        float stops = (float) (Math.log(Math.max(1f, scene / shown)) / Math.log(2)) * t;
        return Math.round(255f * Math.min(1f, stops / style.hdrStops));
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
                    * (1f / Merged.SCALE);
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
