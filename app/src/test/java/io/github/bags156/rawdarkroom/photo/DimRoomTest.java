package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** How bright a dim room comes out: white things white, but no washed-out middle tones. */
public class DimRoomTest {

    private static final int W = 640;
    private static final int H = 480;

    /**
     * White trim, a grey wall that takes up most of the picture, and a black fireplace.
     *
     * @param light how much light there is in the picture, 1 for plenty
     * @param black share of the height that the fireplace takes up
     */
    private static int[] room(NaturalLook.Source source, double light, double black, float dim,
            float night, float expected) throws Exception {
        return scene(source, light, 0.80, 0.18, black, dim, night, expected);
    }

    private static int[] scene(NaturalLook.Source source, double light, double top, double middle,
            double black, float dim, float night, float expected) throws Exception {
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double v = 1 + 0.05 * Math.sin(x / 9.0) * Math.sin(y / 7.0);
                v *= y < H * 0.12 ? top : (y >= H * (1 - black) ? 0.0015 : middle);
                int c = (int) Math.round(255 * Math.pow(Math.min(1, v * light), 1 / 2.2));
                px[y * W + x] = 0xFF000000 | c << 16 | c << 8 | c;
            }
        }
        Rows rows = new Rows(null, 1);
        Style style = Style.camera(source, true, 1f);
        style.dim = dim;
        style.night = night;
        style.expected = expected;
        int[] out = new int[W * H];
        Finisher.finish(Merged.fromArgb(px, W, H, rows), style, rows,
                (a, y, n) -> System.arraycopy(a, 0, out, y * W, n * W));
        return out;
    }

    /** Middle green value of the rows between two shares of the height. */
    private static int level(int[] px, double from, double to) {
        int a = (int) (from * H) * W;
        int[] g = Arrays.copyOfRange(px, a, (int) (to * H) * W);
        for (int i = 0; i < g.length; i++) {
            g[i] = g[i] >> 8 & 255;
        }
        Arrays.sort(g);
        return g[g.length / 2];
    }

    @Test
    public void whiteTrimLooksWhiteInADarkFrame() throws Exception {
        int[] px = room(NaturalLook.Source.PHONE, 0.3, 0.3, 1, 0.9f, 0);
        assertTrue("trim " + level(px, 0.02, 0.1), level(px, 0.02, 0.1) > 165);
        assertTrue("wall " + level(px, 0.2, 0.6), level(px, 0.2, 0.6) < 135);
    }

    @Test
    public void aLampInThePictureDoesNotKeepTheRoomDark() throws Exception {
        // The phone's own picture is dark because of the lamp.
        int[] px = scene(NaturalLook.Source.RAW, 0.4, 2.2, 0.18, 0.05, 1, 0.7f, 70);
        int wall = level(px, 0.2, 0.9);
        int lamp = level(px, 0.02, 0.1);
        assertEquals(107, wall, 14);
        assertTrue("lamp " + lamp, lamp > 200 && lamp < 246);
    }

    @Test
    public void aStreetAtNightIsNotLitUp() throws Exception {
        // A few lit things, and ever darker away from them, as in OnePlus 13 photos of streets.
        int[] px = new int[W * H];
        java.util.Random random = new java.util.Random(3);
        double[] stops = new double[20 * 15];
        for (int i = 0; i < stops.length; i++) {
            stops[i] = -5.1 + 2.2 * random.nextGaussian();
        }
        for (int i = 0; i < px.length; i++) {
            double v = Math.pow(2, Math.min(0, stops[i / W / 32 * 20 + i % W / 32]));
            int c = (int) Math.round(255 * Math.pow(v, 1 / 2.2));
            px[i] = 0xFF000000 | c << 16 | c << 8 | c;
        }
        Style style = Style.camera(NaturalLook.Source.PHONE, true, 1f);
        style.dim = 1;
        style.night = 1;
        Rows rows = new Rows(null, 1);
        Finisher.Result r = Finisher.finish(Merged.fromArgb(px, W, H, rows), style, rows,
                (a, y, n) -> { });
        assertEquals(0, r.room, 0.05);
    }

    @Test
    public void aRoomThatIsBrightEnoughStaysAsItIs() throws Exception {
        int[] dim = room(NaturalLook.Source.PHONE, 1, 0, 1, 0, 0);
        int[] day = room(NaturalLook.Source.PHONE, 1, 0, 0, 0, 0);
        assertArrayEquals(day, dim);
    }

    @Test
    public void aBlackFireplaceDoesNotWashOutTheRoom() throws Exception {
        int with = level(room(NaturalLook.Source.RAW, 0.5, 0.3, 1, 0.9f, 70), 0.2, 0.6);
        int without = level(room(NaturalLook.Source.RAW, 0.5, 0, 1, 0.9f, 70), 0.2, 0.6);
        // The shadows still open, and take the wall along by up to three quarters of a stop.
        assertEquals(without, with, 55);
    }

    @Test
    public void nightStaysNight() throws Exception {
        // Street lamps are bright already, so the dark street has no reason to be.
        int[] px = room(NaturalLook.Source.RAW, 1, 0.6, 1, 1, 0);
        assertTrue("black " + level(px, 0.6, 1), level(px, 0.6, 1) < 30);
    }
}
