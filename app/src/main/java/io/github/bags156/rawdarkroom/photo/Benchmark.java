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
        raw(width, height, rows);
        pool.shutdown();
    }

    /** Nine RAW frames, the night network, and finishing. */
    private static void raw(int w, int h, Rows rows) throws Exception {
        final char[] d = new char[w * h];
        Random random = new Random(7);
        int[] grain = new int[1 << 14];
        for (int i = 0; i < grain.length; i++) {
            grain[i] = (int) (random.nextGaussian() * 12);
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = 180 + ((x / 97 + y / 61) % 3) * 90;
                d[y * w + x] = (char) Math.max(0, v + grain[(x * 7 + y * 131) & 16383]);
            }
        }
        RawInfo info = new RawInfo();
        info.width = w;
        info.height = h;
        java.util.Arrays.fill(info.black, 64f);
        RawFrame[] frames = new RawFrame[9];
        for (int k = 0; k < frames.length; k++) {
            // Shifted by whole cells, so that the frames really move.
            final int shift = 2 * w * (k % 4);
            frames[k] = new RawFrame((y, n, out) -> {
                for (int r = 0; r < n; r++) {
                    int from = (y + r) * w + shift;
                    System.arraycopy(d, from < d.length ? from : (y + r) * w, out, r * w, w);
                }
            }, 1f, 6e-4f, 2e-5f);
        }
        for (int round = 1; round <= 2; round++) {
            long t0 = System.nanoTime();
            Merged m = RawMerger.merge(info, frames, 0, RawView.whole(info), rows).merged;
            long t1 = System.nanoTime();
            try {
                NightCleaner.get().clean(m, 1f, rows);
            } catch (OutOfMemoryError e) {
                // Outside the app there is less memory; the app itself carries on without cleaning.
                System.out.println("not enough memory for night cleaning here");
            }
            long t2 = System.nanoTime();
            Finisher.finish(m, Style.camera(NaturalLook.Source.RAW, true, 1f), rows,
                    (argb, y, count) -> { });
            long t3 = System.nanoTime();
            System.out.println("RAW round " + round + ": 9 frames " + ms(t0, t1) + ", night cleaning "
                    + ms(t1, t2) + ", finish " + ms(t2, t3) + ", total " + ms(t0, t3) + " ms");
        }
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
