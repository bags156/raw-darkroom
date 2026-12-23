package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;
import io.github.bags156.rawdarkroom.core.NaturalColour;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Colours and tones each photo the way a professional would. A small neural network looks at the
 * picture and mixes three colour tables into one that suits it: brighter for a dim room, gentler
 * for a sunset. It learned that from 5,000 photos that a professional retouched by hand.
 *
 * <p>The network and its numbers are "Image-Adaptive 3D Lookup Tables" by Hui Zeng and others
 * (Apache License 2.0), see tools/look. This is a new implementation in plain Java.
 */
public final class ProLook {

    /** The network sees the picture at this size, whatever its shape. */
    public static final int SEEN = 256;
    private static final int NODES = 33;
    private static final int TABLES = 3;
    private static final int[] WIDTHS = {3, 16, 32, 64, 128, 128};
    private static final int LAST = 8;
    private static final float LEAK = 0.2f;
    /** How much of a red's or an orange's own hue to keep. */
    private static final double KEEP_HUE = 0.75;
    /** Degrees to turn yellow towards orange in lamp light. */
    private static final double LAMP_TURN = 10;
    /** How firmly skies keep the depth and hue they had. */
    private static final double SKY = 1.0;

    /** How a picture usually comes out, for when there is no picture to look at. */
    private static final float[] USUAL = {1.55f, -0.10f, -1.15f};
    /** A phone's own pictures already carry some contrast and colour. */
    public static final float ON_FINISHED = 0.8f;
    /** How far to keep the darkest tones from sinking to black. */
    static final float OPEN = 0.7f;

    private static ProLook loaded;
    private static boolean missing;

    private final float[][] kernels = new float[WIDTHS.length][];
    private final float[][] biases = new float[WIDTHS.length][];
    /** Scale and offset of the normalisation after a layer, or null. */
    private final float[][] scales = new float[WIDTHS.length][];
    private final float[][] offsets = new float[WIDTHS.length][];
    private final float[][] tables = new float[TABLES][];

    private ProLook(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(in);
        for (int l = 0; l + 1 < WIDTHS.length; l++) {
            kernels[l] = read(d, WIDTHS[l] * WIDTHS[l + 1] * 9);
            biases[l] = read(d, WIDTHS[l + 1]);
            if (l < 4) {
                scales[l] = read(d, WIDTHS[l + 1]);
                offsets[l] = read(d, WIDTHS[l + 1]);
            }
        }
        int end = WIDTHS.length - 1;
        kernels[end] = read(d, TABLES * WIDTHS[end] * LAST * LAST);
        biases[end] = read(d, TABLES);
        for (int t = 0; t < TABLES; t++) {
            tables[t] = read(d, NODES * NODES * NODES * 3);
        }
        if (d.read() != -1) {
            throw new IOException("unexpected data after the tables");
        }
    }

    private static float[] read(DataInputStream d, int n) throws IOException {
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            v[i] = NightCleaner.half(d.readUnsignedShort());
        }
        return v;
    }

    /** The look that ships with the app, or null if it cannot be read. */
    public static synchronized ProLook get() {
        if (loaded == null && !missing) {
            try (InputStream in = ProLook.class.getResourceAsStream("pro.bin")) {
                loaded = in == null ? null : new ProLook(new java.io.BufferedInputStream(in, 1 << 16));
            } catch (IOException e) {
                loaded = null;
            }
            missing = loaded == null;
        }
        return loaded;
    }

    /** What a mix makes of a grey, 0..1 in and out. */
    float grey(float[] weights, float v) {
        float p = Math.max(0f, Math.min(1f, v)) * (NODES - 1);
        int i = Math.min(NODES - 2, (int) p);
        float sum = 0f;
        for (int t = 0; t < TABLES; t++) {
            int a = 3 * i * (NODES * NODES + NODES + 1) + 1;
            int b = 3 * (i + 1) * (NODES * NODES + NODES + 1) + 1;
            sum += weights[t] * (tables[t][a] + (tables[t][b] - tables[t][a]) * (p - i));
        }
        return Math.max(0f, Math.min(1f, sum));
    }

    /** The usual table, for when there is no picture to look at. */
    public Lut3D usual(float strength) {
        return table(USUAL, strength, 0f, OPEN, true);
    }

    /** The table for a finished picture, such as one from another camera app. */
    public Lut3D forPicture(int[] argb, int width, int height, float strength) {
        return table(weigh(small(argb, width, height)), ON_FINISHED * strength, 0f, OPEN, true);
    }

    /** Any upright picture in packed ARGB at the size the network looks at. */
    public static float[][] small(int[] argb, int width, int height) {
        float[][] out = new float[3][SEEN * SEEN];
        for (int r = 0; r < SEEN; r++) {
            float y = Math.max(0f, Math.min(height - 1.001f, (r + 0.5f) * height / SEEN - 0.5f));
            for (int c = 0; c < SEEN; c++) {
                float x = Math.max(0f, Math.min(width - 1.001f, (c + 0.5f) * width / SEEN - 0.5f));
                int i = (int) y * width + (int) x;
                float fx = x - (int) x;
                float fy = y - (int) y;
                for (int k = 0; k < 3; k++) {
                    int s = 16 - 8 * k;
                    float top = (argb[i] >> s & 255) * (1f - fx) + (argb[i + 1] >> s & 255) * fx;
                    float low = (argb[i + width] >> s & 255) * (1f - fx)
                            + (argb[i + width + 1] >> s & 255) * fx;
                    out[k][r * SEEN + c] = (top * (1f - fy) + low * fy) * (1f / 255f);
                }
            }
        }
        return out;
    }

    /**
     * How much of each table a picture needs.
     *
     * @param rgb red, green and blue of {@link #SEEN} x {@link #SEEN} pixels, display values 0..1,
     *            the right way up
     */
    public float[] weigh(float[][] rgb) {
        float[][] x = rgb;
        int size = SEEN;
        for (int l = 0; l + 1 < WIDTHS.length; l++) {
            x = step(x, size, l);
            size /= 2;
        }
        int end = WIDTHS.length - 1;
        float[] out = new float[TABLES];
        for (int t = 0; t < TABLES; t++) {
            float sum = biases[end][t];
            for (int c = 0; c < WIDTHS[end]; c++) {
                int k = (t * WIDTHS[end] + c) * LAST * LAST;
                for (int i = 0; i < LAST * LAST; i++) {
                    sum += kernels[end][k + i] * x[c][i];
                }
            }
            out[t] = sum;
        }
        return out;
    }

    /** One 3x3 convolution over every other pixel, with leaky rectifier and normalisation. */
    private float[][] step(float[][] in, int size, int l) {
        int half = size / 2;
        int from = WIDTHS[l];
        int to = WIDTHS[l + 1];
        float[][] out = new float[to][half * half];
        for (int o = 0; o < to; o++) {
            float[] y = out[o];
            for (int c = 0; c < from; c++) {
                float[] x = in[c];
                int k = (o * from + c) * 9;
                for (int r = 0; r < half; r++) {
                    for (int j = 0; j < 3; j++) {
                        int row = 2 * r + j - 1;
                        if (row < 0 || row >= size) {
                            continue; // Outside is zero.
                        }
                        float k0 = kernels[l][k + 3 * j];
                        float k1 = kernels[l][k + 3 * j + 1];
                        float k2 = kernels[l][k + 3 * j + 2];
                        int p = row * size;
                        int q = r * half;
                        y[q] += k1 * x[p] + k2 * x[p + 1];
                        for (int i = 1; i < half; i++) {
                            y[q + i] += k0 * x[p + 2 * i - 1] + k1 * x[p + 2 * i]
                                    + k2 * x[p + 2 * i + 1];
                        }
                    }
                }
            }
            double sum = 0;
            double squares = 0;
            for (int i = 0; i < y.length; i++) {
                float v = y[i] + biases[l][o];
                v = v < 0f ? LEAK * v : v;
                y[i] = v;
                sum += v;
                squares += (double) v * v;
            }
            if (scales[l] != null) {
                double mean = sum / y.length;
                double spread = Math.sqrt(Math.max(0, squares / y.length - mean * mean) + 1e-5);
                float a = (float) (scales[l][o] / spread);
                float b = (float) (offsets[l][o] - mean * a);
                for (int i = 0; i < y.length; i++) {
                    y[i] = y[i] * a + b;
                }
            }
        }
        return out;
    }

    /**
     * The colour table for one picture.
     *
     * @param strength 0 for no change to 1
     * @param lamp     how much the light is that of lamps, 0..1. The professional's photos hardly
     *                 had any, and what is beige would come out greenish: turn it towards amber.
     * @param open     how far to keep the darkest tones from sinking to black, 0..1
     * @param finished whether a camera has already given the picture its colours
     */
    public Lut3D table(final float[] weights, final float strength, final float lamp,
            final float open, final boolean finished) {
        return table(weights, strength, lamp, open, finished, 1f, 1f);
    }

    /** The same, with what would come out at brightness {@code is} raised to {@code want}. */
    Lut3D table(final float[] weights, final float strength, final float lamp, final float open,
            final boolean finished, final float is, final float want) {
        final double[] lab = new double[3];
        final double[] lin = new double[3];
        return Lut3D.build(NODES, c -> {
            int i = 3 * ((int) Math.round(c[2] * (NODES - 1)) * NODES * NODES
                    + (int) Math.round(c[1] * (NODES - 1)) * NODES
                    + (int) Math.round(c[0] * (NODES - 1)));
            NaturalColour.linearSrgbToOklab(NaturalColour.decode(c[0]), NaturalColour.decode(c[1]),
                    NaturalColour.decode(c[2]), lab);
            final double lightWas = lab[0];
            final double hueWas = Math.toDegrees(Math.atan2(lab[2], lab[1]));
            final double chromaWas = Math.hypot(lab[1], lab[2]);
            double lightest = NaturalColour.smoothstep(0.60, 0.92,
                    Math.min(c[0], Math.min(c[1], c[2])));
            double dark = Math.max(c[0], Math.max(c[1], c[2]));
            // Its curve is steep near black. A phone's screen shows more there than a print does.
            double keep = open * (1 - NaturalColour.smoothstep(0.04, 0.30, dark));
            for (int k = 0; k < 3; k++) {
                double v = weights[0] * tables[0][i + k] + weights[1] * tables[1][i + k]
                        + weights[2] * tables[2][i + k];
                v = Math.max(0, Math.min(1, v));
                v += keep * Math.max(0, 0.9 * c[k] - v);
                // White stays white, and what is nearly white does not turn grey next to it.
                v += lightest * Math.max(0, c[k] - v);
                c[k] += strength * (v - c[k]);
            }
            NaturalColour.linearSrgbToOklab(NaturalColour.decode(c[0]), NaturalColour.decode(c[1]),
                    NaturalColour.decode(c[2]), lab);
            double hue = Math.toDegrees(Math.atan2(lab[2], lab[1]));
            double chroma = Math.hypot(lab[1], lab[2]);
            // Reds and oranges, skin among them, keep the hue they had.
            double warm = NaturalColour.smoothstep(0, 18, hueWas)
                    * (1 - NaturalColour.smoothstep(66, 84, hueWas))
                    * NaturalColour.smoothstep(0.03, 0.08, chromaWas);
            hue += KEEP_HUE * strength * warm * Math.max(-25, Math.min(25, hueWas - hue));
            hue -= LAMP_TURN * lamp * NaturalColour.smoothstep(62, 80, hue)
                    * (1 - NaturalColour.smoothstep(104, 128, hue));
            // Skies keep their blue: the professional's were paler, and turned slightly purple.
            double sky = SKY * NaturalColour.smoothstep(0.018, 0.055, chromaWas)
                    * NaturalColour.smoothstep(0.50, 0.70, lightWas) * strength
                    * between(hueWas < 0 ? hueWas + 360 : hueWas, 205, 228, 274, 292);
            double light = lab[0] - sky * Math.max(0, lab[0] - lightWas);
            hue += sky * turn(hueWas - hue);
            chroma += sky * Math.max(0, (finished ? 1.04 : 1.10) * chromaWas - chroma);
            // Strong colours do not get lighter still, or a red bag starts to shine.
            light -= 0.75 * NaturalColour.smoothstep(0.13, 0.19, chromaWas)
                    * Math.max(0, light - lightWas);
            // Light makes a colour stronger; more than that is paint, on faces above all.
            double most = finished ? 1.18 : 1.40;
            double skin = between(hueWas, 0, 18, 66, 84)
                    * NaturalColour.smoothstep(0.012, 0.035, chromaWas);
            most += skin * ((finished ? 1.02 : 1.16) - most);
            most *= chromaWas * Math.max(1, light / Math.max(0.05, lightWas));
            chroma = Math.min(chroma, Math.max(most, chromaWas) + 0.004);
            hue = Math.toRadians(hue);
            NaturalColour.oklabToLinearSrgb(light, chroma * Math.cos(hue), chroma * Math.sin(hue), lin);
            for (int k = 0; k < 3; k++) {
                c[k] = NaturalColour.encode(Math.max(0, Math.min(1, lin[k])));
            }
            if (want > is) {
                brighten(c, is, want);
            }
        });
    }

    /** 1 between b and c, 0 outside a and d. */
    private static double between(double v, double a, double b, double c, double d) {
        return NaturalColour.smoothstep(a, b, v) * (1 - NaturalColour.smoothstep(c, d, v));
    }

    /** The short way round between two hues. */
    private static double turn(double degrees) {
        return degrees > 180 ? degrees - 360 : (degrees < -180 ? degrees + 360 : degrees);
    }

    /** Raises the bright tones so that {@code is} becomes {@code want}; the middle stays. */
    private static void brighten(double[] c, double is, double want) {
        double light = 0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2];
        double more = light < is
                ? light * (1 + (want / is - 1) * NaturalColour.smoothstep(0.45 * is, is, light))
                : want + (1 - want) * (light - is) / (1 - is);
        if (light <= 0 || more <= light) {
            return;
        }
        double most = Math.max(c[0], Math.max(c[1], c[2])) * more / light;
        // A colour that no longer fits fades instead of changing its hue.
        double keep = most > 1 ? (1 - more) / Math.max(1e-6, most - more) : 1;
        for (int k = 0; k < 3; k++) {
            c[k] = Math.max(0, Math.min(1, more + (c[k] * more / light - more) * keep));
        }
    }
}
