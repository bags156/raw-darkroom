import io.github.bags156.rawdarkroom.photo.Merged;
import io.github.bags156.rawdarkroom.photo.RawFrame;
import io.github.bags156.rawdarkroom.photo.RawInfo;
import io.github.bags156.rawdarkroom.photo.RawMerger;
import io.github.bags156.rawdarkroom.photo.RawView;
import io.github.bags156.rawdarkroom.photo.Rows;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.imageio.ImageIO;

/**
 * Makes training pairs for the night network: photographs a known scene with a simulated dim,
 * shaky, noisy sensor, merges the burst with the app's own engine, and stores that next to what
 * a perfect camera would have given.
 *
 * <p>Usage: NightData pictures.txt out.bin count seed. The list names one .hdr or .png per line.
 */
public class NightData {

    private static final int SIDE = 512;
    /** Left out at each edge, where frames do not overlap. */
    private static final int RIM = 32;
    private static final int KEPT = SIDE - 2 * RIM;
    private static final int RECORD = KEPT * KEPT * 4 + KEPT * KEPT * 2 + 16;
    /** A typical phone sensor's colours to sRGB, and back. */
    private static final double[] TO_SRGB = {1.61, -.67, .06, -.163, 1.369, -.206, .064, -.821, 1.757};
    private static final double[] TO_SENSOR = inverse(TO_SRGB);

    private record Picture(float[] rgb, int width, int height, boolean panorama) {
    }

    public static void main(String[] args) throws Exception {
        List<String> names = Files.readAllLines(Path.of(args[0]));
        int count = Integer.parseInt(args[2]);
        long seed = Long.parseLong(args[3]);
        ExecutorService pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        try (RandomAccessFile file = new RandomAccessFile(args[1], "rw")) {
            file.setLength((long) RECORD * count);
            FileChannel out = file.getChannel();
            List<Future<?>> jobs = new ArrayList<>();
            // Six patches from each picture before the next one is read.
            for (int first = 0; first < count; first += 6) {
                final int from = first;
                jobs.add(pool.submit(() -> {
                    Random choice = new Random(seed * 77 + from);
                    Picture p = read(names.get(choice.nextInt(names.size())));
                    for (int i = from; i < Math.min(count, from + 6); i++) {
                        ByteBuffer pair = pair(p, new Random(seed * 1_000_003 + i));
                        out.write(pair, (long) RECORD * i);
                    }
                    return null;
                }));
            }
            for (Future<?> j : jobs) {
                j.get();
            }
        }
        pool.shutdown();
    }

    private static ByteBuffer pair(Picture p, Random r) throws InterruptedException {
        // The scene: how dim, what light, how colourful.
        final float[] scene = patch(p, r);
        double iso = 2 * Math.pow(40, r.nextDouble()); // In hundreds.
        double level = 0.0025 * Math.pow(48, r.nextDouble());
        float[] light = new float[SIDE * SIDE / 16];
        for (int i = 0; i < light.length; i++) {
            light[i] = luminance(scene, i * 48);
        }
        Arrays.sort(light);
        double scale = level / Math.max(1e-6, light[light.length / 2]);
        float colour = 0.7f + 0.7f * r.nextFloat();
        double[] cast = {Math.exp(.25 * r.nextGaussian()), 1, Math.exp(.25 * r.nextGaussian())};
        float[] balance = {1.4f + r.nextFloat(), 1f, 1.4f + 1.2f * r.nextFloat()};
        final float[] sensor = new float[scene.length];
        for (int i = 0; i < scene.length; i += 3) {
            float l = luminance(scene, i);
            for (int c = 0; c < 3; c++) {
                double v = (l + (scene[i + c] - l) * colour) * cast[c] * scale;
                scene[i + c] = (float) Math.max(0, Math.min(8, v));
            }
            for (int c = 0; c < 3; c++) {
                sensor[i + c] = (float) Math.max(0, mix(TO_SENSOR, c, scene, i)) / balance[c];
            }
            // Colours the sensor cannot see are not asked for either.
            float[] seen = {sensor[i] * balance[0], sensor[i + 1], sensor[i + 2] * balance[2]};
            for (int c = 0; c < 3; c++) {
                scene[i + c] = (float) Math.max(0, mix(TO_SRGB, c, seen, 0));
            }
        }

        // The burst: 6 to 15 frames, sometimes very few, sometimes with long ones or movement.
        double shot = 1.6e-4 * iso;
        double read = .45e-6 * iso * iso + 4e-7;
        int normal = r.nextInt(12) == 0 ? 1 + r.nextInt(3) : 6 + r.nextInt(10);
        int longer = r.nextInt(2) * (1 + r.nextInt(3));
        int[] moving = r.nextInt(3) > 0 ? null
                : new int[] {60 + r.nextInt(250), 60 + r.nextInt(250), 60 + r.nextInt(140)};
        RawInfo info = new RawInfo();
        info.width = SIDE;
        info.height = SIDE;
        info.white = 1023;
        Arrays.fill(info.black, 64);
        info.gains = balance;
        for (int i = 0; i < 9; i++) {
            info.matrix[i] = (float) TO_SRGB[i];
        }
        double claimed = Math.exp((r.nextDouble() - .5) * .6); // Phones misjudge their noise.
        RawFrame[] frames = new RawFrame[normal + longer];
        for (int k = 0; k < frames.length; k++) {
            float exposure = k < normal ? 1 : 2;
            char[] d = shoot(sensor, info.cfa, k, exposure, moving, shot, read, r);
            frames[k] = new RawFrame((y, n, to) -> System.arraycopy(d, y * SIDE, to, 0, n * SIDE),
                    exposure, (float) (shot * claimed), (float) (read * claimed));
        }

        Rows rows = new Rows(null, 1);
        RawMerger.Outcome o = RawMerger.merge(info, frames, 0, RawView.whole(info), rows);
        final float gain = o.gain;
        Merged perfect = Merged.fromLinear(SIDE, SIDE, (y, n, rgb) -> {
            for (int i = 0; i < n * SIDE * 3; i++) {
                rgb[i] = Math.min(16f, scene[y * SIDE * 3 + i] * gain);
            }
        }, rows);
        ByteBuffer b = ByteBuffer.allocate(RECORD).order(ByteOrder.LITTLE_ENDIAN);
        for (Merged m : new Merged[] {o.merged, perfect}) {
            for (int y = RIM; y < SIDE - RIM; y++) {
                for (int x = RIM; x < SIDE - RIM; x++) {
                    b.putChar(m.y[y * SIDE + x]);
                }
            }
            for (short[] plane : new short[][] {m.cb, m.cr}) {
                for (int y = RIM / 2; y < (SIDE - RIM) / 2; y++) {
                    for (int x = RIM / 2; x < (SIDE - RIM) / 2; x++) {
                        b.putShort(plane[y * SIDE / 2 + x]);
                    }
                }
            }
        }
        b.putFloat((float) iso).putFloat((float) level).putFloat(frames.length).putFloat(o.agreement);
        return b.flip();
    }

    /** One frame: shake, something that moves, one colour per pixel, noise, and 10-bit steps. */
    private static char[] shoot(float[] sensor, int[] cfa, int k, float exposure, int[] moving,
            double shot, double read, Random r) {
        double dx = k == 0 ? 0 : r.nextGaussian() * 3;
        double dy = k == 0 ? 0 : r.nextGaussian() * 3;
        double turn = k == 0 ? 0 : r.nextGaussian() * .0012;
        double cos = Math.cos(turn);
        double sin = Math.sin(turn);
        char[] out = new char[SIDE * SIDE];
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                int c = cfa[(y & 1) * 2 + (x & 1)];
                double u = (x - SIDE / 2) * cos - (y - SIDE / 2) * sin + SIDE / 2 + dx;
                double v = (x - SIDE / 2) * sin + (y - SIDE / 2) * cos + SIDE / 2 + dy;
                if (k > 0 && moving != null && u > moving[0] && u < moving[0] + moving[2]
                        && v > moving[1] && v < moving[1] + moving[2]) {
                    u += 40 + 9 * k;
                }
                double s = exposure * (k == 0 ? sensor[(y * SIDE + x) * 3 + c]
                        : between(sensor, c, (float) u, (float) v));
                s += r.nextGaussian() * Math.sqrt(shot * s + read);
                out[y * SIDE + x] = (char) Math.max(0, Math.min(1023, Math.round(64 + 959 * s)));
            }
        }
        return out;
    }

    /** Bicubic reading between pixels. */
    private static float between(float[] v, int c, float x, float y) {
        x = Math.max(1, Math.min(SIDE - 3.001f, x));
        y = Math.max(1, Math.min(SIDE - 3.001f, y));
        int i = (int) x;
        int j = (int) y;
        float[] row = new float[4];
        for (int k = 0; k < 4; k++) {
            int o = ((j + k - 1) * SIDE + i) * 3 + c;
            row[k] = cubic(v[o - 3], v[o], v[o + 3], v[o + 6], x - i);
        }
        return Math.max(0, cubic(row[0], row[1], row[2], row[3], y - j));
    }

    private static float cubic(float a, float b, float c, float d, float t) {
        return b + .5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
    }

    private static float luminance(float[] v, int i) {
        return .2f * v[i] + .7f * v[i + 1] + .1f * v[i + 2];
    }

    private static double mix(double[] m, int row, float[] v, int i) {
        return m[3 * row] * v[i] + m[3 * row + 1] * v[i + 1] + m[3 * row + 2] * v[i + 2];
    }

    /** A square of the picture, mostly the busiest of four, sometimes mirrored or turned. */
    private static float[] patch(Picture p, Random r) {
        int tries = r.nextInt(10) < 7 ? 4 : 1;
        boolean mirrored = r.nextBoolean();
        boolean turned = r.nextInt(3) == 0;
        // The top and bottom of a panorama are stretched.
        int low = p.panorama ? p.height / 6 : 0;
        int high = Math.max(low + 1, (p.panorama ? p.height * 5 / 6 : p.height) - SIDE);
        float[] best = null;
        double most = -1;
        for (int n = 0; n < tries; n++) {
            int left = r.nextInt(Math.max(1, p.width - SIDE + 1));
            int top = low + r.nextInt(high - low);
            float[] v = new float[SIDE * SIDE * 3];
            for (int y = 0; y < SIDE; y++) {
                for (int x = 0; x < SIDE; x++) {
                    int a = turned ? y : x;
                    int b = turned ? x : y;
                    a = mirrored ? SIDE - 1 - a : a;
                    int from = (Math.min(p.height - 1, top + b) * p.width
                            + Math.min(p.width - 1, left + a)) * 3;
                    System.arraycopy(p.rgb, from, v, (y * SIDE + x) * 3, 3);
                }
            }
            double busy = 0;
            for (int i = 3; i < v.length - SIDE * 3; i += 9) {
                busy += Math.abs(Math.log((v[i] + 1e-3) / (v[i - 3] + 1e-3)));
            }
            if (busy > most) {
                most = busy;
                best = v;
            }
        }
        return best;
    }

    private static Picture read(String name) throws IOException {
        if (name.endsWith(".hdr")) {
            return readHdr(name);
        }
        BufferedImage im = ImageIO.read(new File(name));
        int w = im.getWidth();
        int h = im.getHeight();
        int[] px = im.getRGB(0, 0, w, h, null, 0, w);
        float[] v = new float[w * h * 3];
        for (int i = 0; i < px.length; i++) {
            for (int c = 0; c < 3; c++) {
                double s = ((px[i] >> (16 - 8 * c)) & 255) / 255.0;
                v[i * 3 + c] = (float) (s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4));
            }
        }
        return new Picture(v, w, h, false);
    }

    /** Radiance pictures with run-length coding, as Poly Haven publishes them. */
    private static Picture readHdr(String name) throws IOException {
        byte[] b = Files.readAllBytes(Path.of(name));
        int i = 0;
        while (!(b[i] == '\n' && b[i + 1] == '\n')) {
            i++;
        }
        i += 2;
        int start = i;
        while (b[i] != '\n') {
            i++;
        }
        String[] size = new String(b, start, i - start).trim().split(" ");
        i++;
        int h = Integer.parseInt(size[1]);
        int w = Integer.parseInt(size[3]);
        float[] v = new float[w * h * 3];
        byte[] line = new byte[w * 4];
        for (int y = 0; y < h; y++) {
            if (b[i] != 2 || b[i + 1] != 2) {
                throw new IOException("not run-length coded: " + name);
            }
            i += 4;
            for (int c = 0; c < 4; c++) {
                for (int x = 0; x < w;) {
                    int n = b[i++] & 255;
                    if (n > 128) {
                        Arrays.fill(line, c * w + x, c * w + x + n - 128, b[i++]);
                        x += n - 128;
                    } else {
                        System.arraycopy(b, i, line, c * w + x, n);
                        i += n;
                        x += n;
                    }
                }
            }
            for (int x = 0; x < w; x++) {
                int e = line[3 * w + x] & 255;
                float f = e == 0 ? 0 : (float) Math.scalb(1.0, e - 136);
                for (int c = 0; c < 3; c++) {
                    v[(y * w + x) * 3 + c] = ((line[c * w + x] & 255) + .5f) * f;
                }
            }
        }
        return new Picture(v, w, h, true);
    }

    private static double[] inverse(double[] m) {
        double[] r = new double[9];
        double det = 0;
        for (int i = 0; i < 9; i++) {
            int a = (i % 3 + 1) % 3;
            int b = (i % 3 + 2) % 3;
            int c = (i / 3 + 1) % 3;
            int d = (i / 3 + 2) % 3;
            r[i] = m[a * 3 + c] * m[b * 3 + d] - m[a * 3 + d] * m[b * 3 + c];
        }
        for (int i = 0; i < 3; i++) {
            det += m[i] * r[i * 3];
        }
        for (int i = 0; i < 9; i++) {
            r[i] /= det;
        }
        return r;
    }
}
