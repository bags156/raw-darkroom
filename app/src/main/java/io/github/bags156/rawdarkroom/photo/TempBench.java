package io.github.bags156.rawdarkroom.photo;

/** Temporary: which way of writing the convolution runs fastest on Android. */
public final class TempBench {
    static final int W = 384;
    static final int H = 192;

    static void v1(float[] in, float[] to, float[] k, int p, int w) {
        final float k0 = k[0], k1 = k[1], k2 = k[2], k3 = k[3], k4 = k[4], k5 = k[5], k6 = k[6], k7 = k[7], k8 = k[8];
        final int u = p - w;
        final int d = p + w;
        for (int x = 1; x < w - 1; x++) {
            to[p + x] += k0 * in[u + x - 1] + k1 * in[u + x] + k2 * in[u + x + 1]
                    + k3 * in[p + x - 1] + k4 * in[p + x] + k5 * in[p + x + 1]
                    + k6 * in[d + x - 1] + k7 * in[d + x] + k8 * in[d + x + 1];
        }
    }

    static void v2(float[] in, float[] to, float[] k, int p, int w) {
        final float k0 = k[0], k1 = k[1], k2 = k[2], k3 = k[3], k4 = k[4], k5 = k[5], k6 = k[6], k7 = k[7], k8 = k[8];
        final int o1 = p + 1, o0 = p, o2 = p + 2;
        final int u0 = p - w, u1 = u0 + 1, u2 = u0 + 2;
        final int d0 = p + w, d1 = d0 + 1, d2 = d0 + 2;
        final int n = w - 2;
        for (int x = 0; x < n; x++) {
            to[o1 + x] += k0 * in[u0 + x] + k1 * in[u1 + x] + k2 * in[u2 + x]
                    + k3 * in[o0 + x] + k4 * in[o1 + x] + k5 * in[o2 + x]
                    + k6 * in[d0 + x] + k7 * in[d1 + x] + k8 * in[d2 + x];
        }
    }

    static void triple(float[] in, float[] to, float k0, float k1, float k2, int q, int p, int n) {
        final int a = q - 1, b = q + 1;
        for (int x = 0; x < n; x++) {
            to[p + x] += k0 * in[a + x] + k1 * in[q + x] + k2 * in[b + x];
        }
    }

    static void v3(float[] in, float[] to, float[] k, int p, int w) {
        triple(in, to, k[0], k[1], k[2], p - w + 1, p + 1, w - 2);
        triple(in, to, k[3], k[4], k[5], p + 1, p + 1, w - 2);
        triple(in, to, k[6], k[7], k[8], p + w + 1, p + 1, w - 2);
    }

    static void single(float[] a, float[] to, float k, int n) {
        for (int x = 0; x < n; x++) {
            to[x] += k * a[x];
        }
    }

    static void rows(float[] a, float[] to, float k0, float k1, float k2, int n) {
        for (int x = 0; x < n; x++) {
            to[x] += k0 * a[x] + k1 * a[x + 1] + k2 * a[x + 2];
        }
    }

    static void one(float[] in, float[] to, float k, int q, int p, int n) {
        for (int x = 0; x < n; x++) {
            to[p + x] += k * in[q + x];
        }
    }

    public static void main(String[] args) {
        float[] in = new float[W * H];
        float[] out = new float[W * H];
        float[] k = new float[9];
        for (int i = 0; i < in.length; i++) {
            in[i] = (i * 7919 % 1000) / 1000f;
        }
        for (int i = 0; i < 9; i++) {
            k[i] = 0.01f * i;
        }
        float[] a = new float[W];
        float[] to = new float[W];
        for (int round = 0; round < 3; round++) {
            for (int v = 1; v <= 6; v++) {
                long t0 = System.nanoTime();
                int reps = 120;
                for (int r = 0; r < reps; r++) {
                    for (int y = 1; y < H - 1; y++) {
                        int p = y * W;
                        switch (v) {
                            case 1: v1(in, out, k, p, W); break;
                            case 2: v2(in, out, k, p, W); break;
                            case 3: v3(in, out, k, p, W); break;
                            case 4: for (int t = 0; t < 9; t++) single(a, to, k[t], W); break;
                            case 5: for (int t = 0; t < 9; t += 3) rows(a, to, k[t], k[t + 1], k[t + 2], W - 2); break;
                            default: for (int t = 0; t < 9; t++) one(in, out, k[t], p + 1 + (t % 3) - 1 + (t / 3 - 1) * W, p + 1, W - 2); break;
                        }
                    }
                }
                double s = (System.nanoTime() - t0) / 1e9;
                System.out.printf("round %d variant %d: %.2f billion a second%n", round, v, 9.0 * W * (H - 2) * reps / s / 1e9);
            }
        }
        System.out.println(out[5000] + to[7]);
    }
}
