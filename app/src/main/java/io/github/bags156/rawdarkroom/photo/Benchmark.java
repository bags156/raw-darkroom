package io.github.bags156.rawdarkroom.photo;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Times the photo engine on a made-up 12.5 MP burst. Run it on a phone or emulator with:
 *
 * <pre>
 * adb shell 'CLASSPATH=$(pm path io.github.bags156.rawdarkroom | cut -d: -f2) \
 *     app_process / io.github.bags156.rawdarkroom.photo.Benchmark'
 * </pre>
 */
public final class Benchmark {

    private Benchmark() {
    }

    public static void main(String[] args) throws Exception {
        int width = args.length > 0 ? Integer.parseInt(args[0]) : 4096;
        int height = width * 3 / 4 & ~1;
        int threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Rows rows = new Rows(pool, threads);
        System.out.println(width + "x" + height + ", " + threads + " threads");
        Frame reference = scene(width, height, 0, 0, 1f, 1);
        Frame normal = scene(width, height, 5, -3, 1f, 2);
        Frame dark = scene(width, height, -4, 6, 0.45f, 3);
        for (int round = 1; round <= 3; round++) {
            long t0 = System.nanoTime();
            BurstMerger merger = new BurstMerger(reference, rows);
            long t1 = System.nanoTime();
            for (int i = 0; i < 4; i++) {
                merger.add(normal);
            }
            long t2 = System.nanoTime();
            merger.addDark(dark);
            merger.addDark(dark);
            long t3 = System.nanoTime();
            Merged merged = merger.finish();
            long t4 = System.nanoTime();
            Finisher.finish(merged, new Style(), rows, (argb, y, count) -> { });
            long t5 = System.nanoTime();
            System.out.println("round " + round + ": start " + ms(t0, t1) + ", 4 frames " + ms(t1, t2)
                    + ", 2 dark " + ms(t2, t3) + ", close " + ms(t3, t4) + ", finish " + ms(t4, t5)
                    + ", total " + ms(t0, t5) + " ms");
        }
        pool.shutdown();
    }

    private static long ms(long from, long to) {
        return (to - from) / 1_000_000;
    }

    private static Frame scene(int w, int h, int dx, int dy, float level, long seed) {
        Frame f = new Frame(w, h);
        Random random = new Random(seed);
        byte[] noise = new byte[1 << 16];
        for (int i = 0; i < noise.length; i++) {
            noise[i] = (byte) Math.round(random.nextGaussian() * 3);
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx = x - dx;
                int sy = y - dy;
                int v = 70 + ((sx * 13 ^ sy * 7) & 31) + (sx >> 6 & 63);
                if (sy < h / 5) {
                    v = 300;
                }
                v = Math.round(v * level) + noise[(x * 31 + y * 1009) & 0xFFFF];
                f.y[y * w + x] = (byte) Math.max(0, Math.min(255, v));
            }
        }
        for (int i = 0; i < f.cb.length; i++) {
            f.cb[i] = (byte) (118 + noise[i & 0xFFFF]);
            f.cr[i] = (byte) (136 + noise[(i * 7) & 0xFFFF]);
        }
        return f;
    }
}
