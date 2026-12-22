package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class SameSceneTest {

    private static final int W = 640;
    private static final int H = 480;
    private static final Rows ROWS = new Rows(null, 1);

    /** A patchwork of coloured fields, shifted and shaded as asked. */
    private static Merged scene(int shift, double gamma, boolean swapRedBlue, int noise)
            throws InterruptedException {
        Random random = new Random(5);
        int[][] fields = new int[12 * 9][3];
        for (int[] f : fields) {
            int base = 40 + random.nextInt(170);
            for (int c = 0; c < 3; c++) {
                f[c] = Math.max(5, Math.min(250, base + random.nextInt(90) - 45));
            }
        }
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int[] f = fields[(y * 9 / H) * 12 + ((x + shift) % W) * 12 / W];
                int[] v = new int[3];
                for (int c = 0; c < 3; c++) {
                    double u = 255 * Math.pow(f[c] / 255.0, gamma) + noise * random.nextGaussian();
                    v[c] = (int) Math.max(0, Math.min(255, u));
                }
                px[y * W + x] = 0xFF000000 | v[swapRedBlue ? 2 : 0] << 16 | v[1] << 8
                        | v[swapRedBlue ? 0 : 2];
            }
        }
        return Merged.fromArgb(px, W, H, ROWS);
    }

    @Test
    public void differentToneAndNoiseIsStillTheSameScene() throws Exception {
        assertNull(SameScene.mismatch(scene(0, 1.7, false, 2), new SameScene.Stamp(scene(0, 1.0, false, 12))));
        assertNull(SameScene.mismatch(scene(6, 0.8, false, 2), new SameScene.Stamp(scene(0, 1.0, false, 5))));
    }

    @Test
    public void anotherViewIsNoticed() throws Exception {
        assertTrue(SameScene.mismatch(scene(200, 1.0, false, 2), new SameScene.Stamp(scene(0, 1.0, false, 2))) != null);
    }

    @Test
    public void swappedColoursAreNoticed() throws Exception {
        assertTrue(SameScene.mismatch(scene(0, 1.0, true, 2), new SameScene.Stamp(scene(0, 1.0, false, 2))) != null);
    }

    @Test
    public void paleColoursAreNoticed() throws Exception {
        Merged pale = scene(0, 1.0, false, 0);
        for (int i = 0; i < pale.cb.length; i++) {
            pale.cb[i] *= 0.4f;
            pale.cr[i] *= 0.4f;
        }
        assertTrue(SameScene.mismatch(pale, new SameScene.Stamp(scene(0, 1.0, false, 2))) != null);
    }

    @Test
    public void aBlankWallPasses() throws Exception {
        int[] a = new int[W * H];
        int[] b = new int[W * H];
        java.util.Arrays.fill(a, 0xFF909090);
        java.util.Arrays.fill(b, 0xFF707070);
        assertNull(SameScene.mismatch(Merged.fromArgb(a, W, H, ROWS),
                new SameScene.Stamp(Merged.fromArgb(b, W, H, ROWS))));
    }
}
