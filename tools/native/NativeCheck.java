package io.github.bags156.rawdarkroom.photo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Develops the same burst in Java and in machine code: the photos must be the same, sooner. */
public final class NativeCheck {

    public static void main(String[] args) throws Exception {
        if (!Native.ready()) {
            throw new IllegalStateException("the native engine did not load");
        }
        int w = args.length > 0 ? Integer.parseInt(args[0]) : 1600;
        int h = w * 3 / 4 & ~1;
        int threads = Runtime.getRuntime().availableProcessors();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Rows rows = new Rows(pool, threads);
        RawInfo info = new RawInfo();
        info.width = w;
        info.height = h;
        info.cfa = new int[] {2, 1, 1, 0};
        info.black = new float[] {64, 63, 65, 64};
        info.gains = new float[] {1.6f, 1f, 2.3f};
        info.matrix = new float[] {1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f};
        info.shadingCols = 5;
        info.shadingRows = 4;
        info.shading = new float[80];
        for (int i = 0; i < 80; i++) {
            info.shading[i] = 1f + 0.1f * ((i / 4 % 5 - 2) * (i / 4 % 5 - 2)) + 0.01f * (i % 4);
        }
        float[] exposure = {1, 1, 1, 1, 1, 1, 1, 0.125f, 0.125f, 3f, 3f};
        RawFrame[] frames = new RawFrame[exposure.length];
        Random random = new Random(5);
        for (int k = 0; k < frames.length; k++) {
            frames[k] = shoot(info, exposure[k], 3 * random.nextGaussian(), 3 * random.nextGaussian(),
                    k * 9, random);
        }
        NightCleaner.get(); // Loaded while the native engine is wanted, so that it has both.
        Merged[] made = new Merged[2];
        for (int round = 0; round < 2; round++) {
            for (int fast = 0; fast < 2; fast++) {
                Native.wanted = fast == 1;
                long t0 = System.nanoTime();
                RawMerger.Outcome o = RawMerger.merge(info, frames, 0, RawView.whole(info), rows);
                long t1 = System.nanoTime();
                Merged before = copy(o.merged);
                NightCleaner.get().clean(o.merged, 1f, rows);
                long t2 = System.nanoTime();
                if (round == 1) {
                    System.out.printf("%s: merge %d ms, cleaning %d ms, agreement %.4f%n",
                            fast == 1 ? "native" : "java  ", (t1 - t0) / 1000000, (t2 - t1) / 1000000,
                            o.agreement);
                    if (fast == 1) {
                        same("merged", made[0], before);
                        same("cleaned", made[1], o.merged);
                    } else {
                        made[0] = before;
                        made[1] = o.merged;
                    }
                }
            }
        }
        pool.shutdown();
    }

    private static Merged copy(Merged m) {
        return new Merged(m.width, m.height, m.y.clone(), m.cb.clone(), m.cr.clone());
    }

    private static void same(String what, Merged a, Merged b) {
        double sum = 0;
        int far = 0;
        for (int i = 0; i < a.y.length; i++) {
            double d = (a.y[i] - b.y[i]) / (double) Merged.SCALE;
            if (Math.abs(d) > 20) {
                far++; // The rim of a lamp, where a hair's breadth decides.
            } else {
                sum += d * d;
            }
        }
        double colour = 0;
        for (int i = 0; i < a.cb.length; i++) {
            double d = (a.cb[i] - b.cb[i]) / (double) Merged.SCALE;
            double e = (a.cr[i] - b.cr[i]) / (double) Merged.SCALE;
            colour += (d * d + e * e) / 2;
        }
        double y = Math.sqrt(sum / a.y.length);
        double c = Math.sqrt(colour / a.cb.length);
        System.out.printf("%s: differs by %.3f of 255 in brightness and %.3f in colour, %d pixels by a lot%n",
                what, y, c, far);
        if (y > 0.3 || c > 0.2 || far > a.y.length / 20000) {
            System.out.println("FAIL: not the same picture");
            System.exit(1);
        }
    }

    /** A made-up scene with fine texture, hard edges, a blown-out lamp and a thing that moves. */
    private static RawFrame shoot(RawInfo info, float exposure, double dx, double dy, int moved,
            Random random) {
        int w = info.width;
        int h = info.height;
        ByteBuffer memory = ByteBuffer.allocateDirect(2 * w * h).order(ByteOrder.nativeOrder());
        CharBuffer px = memory.asCharBuffer();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double u = x - dx;
                double v = y - dy;
                int c = info.cfa[(y & 1) * 2 + (x & 1)];
                double s = 0.05 + 0.03 * Math.sin(u / 5.3 + Math.sin(v / 31)) + 0.02 * Math.sin(v / 3.1);
                s *= c == 0 ? 0.7 : (c == 1 ? 1 : 0.45);
                if (((int) Math.floor(u / 90) + (int) Math.floor(v / 70)) % 3 == 0) {
                    s *= c == 2 ? 0.4 : 2.2;
                }
                if (Math.hypot(u - w * 0.7, v - h * 0.3) < h * 0.08) {
                    s = 3;
                }
                if (Math.hypot(x - w * 0.3 - moved, y - h * 0.6) < h * 0.06) {
                    s = c == 0 ? 0.3 : 0.05;
                }
                s *= exposure < 1 ? 0.92 * exposure : exposure; // Darker than it will claim.
                s += random.nextGaussian() * Math.sqrt(6e-4 * s + 2e-5);
                if (random.nextInt(200000) == 0) {
                    s = 0.9;
                }
                float b = info.black[(y & 1) * 2 + (x & 1)];
                px.put(y * w + x, (char) Math.max(0, Math.min(info.white,
                        Math.round(b + s * (info.white - b)))));
            }
        }
        return new RawFrame((y, n, out) -> {
            CharBuffer in = memory.duplicate().order(ByteOrder.nativeOrder()).asCharBuffer();
            in.position(y * w);
            in.get(out, 0, n * w);
        }, memory, exposure, 6e-4f, 2e-5f);
    }
}
