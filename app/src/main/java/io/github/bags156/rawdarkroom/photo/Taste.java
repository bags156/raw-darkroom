package io.github.bags156.rawdarkroom.photo;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * Decides how to edit a picture, from what the {@link Eye} saw in it and from its light.
 *
 * <p>Two small networks learned that from 25,000 finished photos by photographers. Each photo was
 * spoiled on purpose, in the ways phones and difficult light do, and the networks had to find the
 * edit that brings the photographer's version back. See tools/learn.
 */
final class Taste {

    /** Light and colour are measured in a copy of this size. */
    static final int SIDE = 64;
    private static final int PIXELS = SIDE * SIDE;
    /** Numbers that describe the light. */
    static final int LIGHT = 69;
    /** Where the numbers about skin start among them. */
    private static final int SKIN = 60;
    private static final int NETWORKS = 2;
    private static final int BODY = 512;
    private static final double[] SHARES = {0.02, 0.1, 0.25, 0.5, 0.75, 0.9, 0.98};

    private static final class Network {
        final Layer eye;
        final Layer light;
        final Layer first;
        final Layer second;
        final Layer last;
        final Layer direct;

        Network(DataInputStream d) throws IOException {
            eye = Layer.read(d, Eye.MARK, 128, true);
            light = Layer.read(d, LIGHT, 192, true);
            first = Layer.read(d, 320, BODY, true);
            second = Layer.read(d, BODY, BODY, true);
            last = Layer.read(d, BODY, Edit.SIZE, true);
            direct = Layer.read(d, LIGHT, BODY, true);
        }

        float[] decide(float[] mark, float[] stats) {
            float[] in = new float[320];
            eye.run(mark, 0, in, 0);
            light.run(stats, 0, in, 128);
            Layer.gelu(in, 0, in.length);
            float[] a = new float[BODY];
            float[] b = new float[BODY];
            first.run(in, 0, a, 0);
            Layer.gelu(a, 0, BODY);
            second.run(a, 0, b, 0);
            Layer.gelu(b, 0, BODY);
            direct.run(stats, 0, a, 0);
            for (int i = 0; i < BODY; i++) {
                b[i] += a[i];
            }
            float[] out = new float[Edit.SIZE];
            last.run(b, 0, out, 0);
            return out;
        }
    }

    private final Network[] networks = new Network[NETWORKS];

    Taste(DataInputStream d) throws IOException {
        for (int i = 0; i < NETWORKS; i++) {
            networks[i] = new Network(d);
        }
    }

    /** The edit, as the networks agree on it, in their own units. */
    float[] decide(float[] mark, float[] stats) {
        float[] strong = new float[mark.length];
        for (int i = 0; i < strong.length; i++) {
            strong[i] = 8f * mark[i];
        }
        float[] sum = new float[Edit.SIZE];
        for (Network n : networks) {
            float[] v = n.decide(strong, stats);
            for (int i = 0; i < sum.length; i++) {
                sum[i] += v[i] / NETWORKS;
            }
        }
        return sum;
    }

    /** How light the skin is, 0..100, or -1 if there is too little of it to matter. */
    static float skinLightness(float[] stats) {
        return stats[SKIN] > 0f ? 50f * (stats[SKIN + 3] + 1f) : -1f;
    }

    /**
     * Describes the light: how bright and colourful the picture is, any tint of its greys, and the
     * same for every area.
     *
     * @param lab   planes of {@link #SIDE} x {@link #SIDE}
     * @param areas shares of the five areas
     * @param skin  how much each place is skin, 0..1
     */
    static float[] describe(float[][] lab, float[][] areas, float[] skin) {
        float[] out = new float[LIGHT];
        float[] light = lab[0];
        float[] a = lab[1];
        float[] b = lab[2];
        float[] colour = new float[PIXELS];
        double all = 0;
        for (int i = 0; i < PIXELS; i++) {
            colour[i] = (float) Math.sqrt(a[i] * a[i] + b[i] * b[i] + 1e-3);
            all += colour[i];
        }
        long[] order = new long[PIXELS];
        for (int i = 0; i < PIXELS; i++) {
            order[i] = (long) ((light[i] + 1) * 1e6) << 16 | i;
        }
        Arrays.sort(order);
        float[] sorted = new float[PIXELS];
        for (int i = 0; i < PIXELS; i++) {
            sorted[i] = light[(int) (order[i] & 0xFFFF)];
        }
        int n = 0;
        for (double share : SHARES) {
            out[n++] = at(sorted, share) / 50f - 1f;
        }
        out[n++] = (float) (all / PIXELS / 15 - 1);
        float[] byColour = colour.clone();
        Arrays.sort(byColour);
        out[n++] = at(byColour, 0.9) / 30f - 1f;
        final float[] ends = {3f, 33f, 66f, 98f};
        for (int k = 0; k < 3; k++) {
            double red = 0;
            double yellow = 0;
            double count = 20;
            for (int i = 0; i < PIXELS; i++) {
                if (colour[i] < 14f && light[i] >= ends[k] && light[i] < ends[k + 1]) {
                    red += a[i];
                    yellow += b[i];
                    count++;
                }
            }
            out[n++] = (float) (red / count / 4);
            out[n++] = (float) (yellow / count / 6);
        }
        for (int k = 0; k < 6; k++) {
            float[] w = k < 5 ? areas[k] : skin;
            double sum = 0;
            double sumLight = 0;
            double sumRed = 0;
            double sumYellow = 0;
            double sumColour = 0;
            for (int i = 0; i < PIXELS; i++) {
                if (w[i] > 0.35f) {
                    sum += w[i];
                    sumLight += w[i] * light[i];
                    sumRed += w[i] * a[i];
                    sumYellow += w[i] * b[i];
                    sumColour += w[i] * colour[i];
                }
            }
            float have = sum > (k == 5 ? 6 : 60) ? 1f : 0f;
            out[n++] = have;
            out[n++] = (float) Math.sqrt(sum / PIXELS + 1e-5);
            if (have > 0f) {
                double mean = sumLight / sum;
                double spread = 0;
                double so = 0;
                float[] marks = {0.1f, 0.5f, 0.9f};
                int found = 0;
                for (int i = 0; i < PIXELS; i++) {
                    int p = (int) (order[i] & 0xFFFF);
                    if (w[p] > 0.35f) {
                        so += w[p];
                        spread += w[p] * (light[p] - mean) * (light[p] - mean);
                        while (found < 3 && so >= marks[found] * sum) {
                            out[n + found++] = light[p] / 50f - 1f;
                        }
                    }
                }
                out[n + 3] = (float) (sumRed / sum / 12);
                out[n + 4] = (float) (sumYellow / sum / 15);
                out[n + 5] = (float) (sumColour / sum / 15 - 1);
                out[n + 6] = (float) (Math.sqrt(spread / sum + 1e-3) / 15 - 1);
            }
            n += 7;
        }
        return out;
    }

    private static float at(float[] sorted, double share) {
        double p = share * (sorted.length - 1);
        int i = (int) p;
        return i + 1 >= sorted.length ? sorted[i]
                : (float) (sorted[i] + (sorted[i + 1] - sorted[i]) * (p - i));
    }

    /** How much a colour is that of skin, of any tone, 0..1. */
    static float skin(float light, float a, float b) {
        float colour = (float) Math.sqrt(a * a + b * b);
        if (colour <= 7f || colour >= 52f || light <= 12f || light >= 94f || a <= 0f) {
            return 0f;
        }
        float hue = (float) Math.toDegrees(Math.atan2(b, a));
        return ramp(hue, 8f, 20f) * ramp(-hue, -80f, -68f) * ramp(colour, 7f, 12f)
                * ramp(-colour, -52f, -42f) * ramp(light, 12f, 22f) * ramp(-light, -94f, -88f);
    }

    private static float ramp(float v, float from, float to) {
        return Math.max(0f, Math.min(1f, (v - from) / (to - from)));
    }
}
