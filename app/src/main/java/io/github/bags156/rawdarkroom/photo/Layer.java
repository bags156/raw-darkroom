package io.github.bags156.rawdarkroom.photo;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;

/** One step of a neural network: every output is a weighted sum of all inputs. */
final class Layer {

    /** So many weights share one scale in the file. */
    private static final int GROUP = 16;
    private static final int GELU_N = 4096;
    private static final float GELU_END = 8f;
    private static final float[] GELU = new float[GELU_N + 2];

    static {
        for (int i = 0; i < GELU.length; i++) {
            double x = -GELU_END + 2 * GELU_END * i / GELU_N;
            GELU[i] = (float) (x * 0.5 * (1 + erf(x / Math.sqrt(2))));
        }
    }

    final int in;
    final int out;
    /** What each input adds to each output: input by input, so that the inner loop is a plain sum. */
    private final float[] weights;
    private final float[] bias;

    private Layer(int in, int out, float[] weights, float[] bias) {
        this.in = in;
        this.out = out;
        this.weights = weights;
        this.bias = bias;
    }

    /** Reads weights kept as 8-bit steps with a scale for every {@value #GROUP}, then the bias. */
    static Layer read(DataInputStream d, int in, int out, boolean withBias) throws IOException {
        int groups = (out + GROUP - 1) / GROUP;
        float[] scale = halves(d, in * groups);
        byte[] steps = new byte[in * out];
        d.readFully(steps);
        float[] w = new float[steps.length];
        for (int i = 0; i < in; i++) {
            for (int j = 0; j < out; j++) {
                w[i * out + j] = steps[i * out + j] * scale[i * groups + j / GROUP];
            }
        }
        return new Layer(in, out, w, withBias ? halves(d, out) : null);
    }

    /** Reads weights kept as 16-bit numbers, without a bias. */
    static Layer readExact(DataInputStream d, int in, int out) throws IOException {
        return new Layer(in, out, halves(d, in * out), null);
    }

    static float[] halves(DataInputStream d, int n) throws IOException {
        byte[] b = new byte[2 * n];
        d.readFully(b);
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            v[i] = half((b[2 * i] & 255) << 8 | b[2 * i + 1] & 255);
        }
        return v;
    }

    /** A 16-bit floating point number. */
    static float half(int bits) {
        int exponent = bits >> 10 & 31;
        int fraction = bits & 1023;
        float v = exponent == 0 ? fraction * 5.9604645e-8f
                : Float.intBitsToFloat((exponent + 112) << 23 | fraction << 13);
        return (bits & 0x8000) != 0 ? -v : v;
    }

    /** Writes the outputs for the inputs at {@code x[p...]} to {@code y[o...]}. */
    void run(float[] x, int p, float[] y, int o) {
        if (bias == null) {
            Arrays.fill(y, o, o + out, 0f);
        } else {
            System.arraycopy(bias, 0, y, o, out);
        }
        add(weights, 0, out, out, x, p, in, 1f, y, o);
    }

    /**
     * Adds {@code count} rows of {@code t}, each times its number in {@code x}, to {@code y}. All
     * the time a network takes goes by in here, so it is written for the compiler to vectorise.
     *
     * @param first where the first row starts
     * @param step  from one row to the next
     * @param n     numbers in a row
     */
    static void add(float[] t, int first, int step, int n, float[] x, int p, int count,
            float scale, float[] y, int o) {
        int k = 0;
        for (; k + 3 < count; k += 4) {
            float a = x[p + k] * scale;
            float b = x[p + k + 1] * scale;
            float c = x[p + k + 2] * scale;
            float d = x[p + k + 3] * scale;
            int ia = first + k * step;
            int ib = ia + step;
            int ic = ib + step;
            int id = ic + step;
            for (int j = 0; j < n; j++) {
                y[o + j] += a * t[ia + j] + b * t[ib + j] + c * t[ic + j] + d * t[id + j];
            }
        }
        for (; k < count; k++) {
            float a = x[p + k] * scale;
            int ia = first + k * step;
            for (int j = 0; j < n; j++) {
                y[o + j] += a * t[ia + j];
            }
        }
    }

    /** The bend between two layers: lets large numbers through and holds negative ones back. */
    static void gelu(float[] v, int o, int n) {
        for (int i = o; i < o + n; i++) {
            float x = v[i];
            float p = (x + GELU_END) * (GELU_N / (2 * GELU_END));
            if (p <= 0f) {
                v[i] = 0f;
            } else if (p < GELU_N) {
                int k = (int) p;
                v[i] = GELU[k] + (GELU[k + 1] - GELU[k]) * (p - k);
            }
        }
    }

    /** Turns numbers into shares that add up to 1; larger numbers get far larger shares. */
    static void shares(float[] v, int n) {
        float most = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            most = Math.max(most, v[i]);
        }
        float sum = 0f;
        for (int i = 0; i < n; i++) {
            v[i] = (float) Math.exp(v[i] - most);
            sum += v[i];
        }
        for (int i = 0; i < n; i++) {
            v[i] /= sum;
        }
    }

    /** The error function, to about 1e-7: a series near 0, a fit further out. */
    private static double erf(double x) {
        double z = Math.abs(x);
        double r;
        if (z < 2.5) {
            double term = z;
            double sum = z;
            for (int n = 1; n < 60; n++) {
                term *= -z * z / n;
                sum += term / (2 * n + 1);
            }
            r = 2 / Math.sqrt(Math.PI) * sum;
        } else {
            double t = 1 / (1 + 0.5 * z);
            r = 1 - t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196
                    + t * (0.09678418 + t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398
                    + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))));
        }
        return x < 0 ? -r : r;
    }
}
