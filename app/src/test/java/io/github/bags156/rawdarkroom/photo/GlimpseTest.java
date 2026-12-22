package io.github.bags156.rawdarkroom.photo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The viewfinder must tell when red and blue have changed places in the camera's frames. */
public class GlimpseTest {

    private static final int W = 640;
    private static final int H = 480;

    /** An office: beige wall, brown desk, orange chair, a dark screen, a bit of blue. */
    private static int room(double x, double y) {
        if (y > 0.7) {
            return x > 0.6 && x < 0.8 ? 0xE07828 : 0x7A5236;
        }
        if (x < 0.25 && y > 0.3) {
            return 0x202226;
        }
        if (x > 0.85 && y < 0.3) {
            return 0x5078B4;
        }
        int v = (int) (175 + 50 * x - 30 * y);
        return v << 16 | (int) (v * 0.93) << 8 | (int) (v * 0.80);
    }

    private static int grey(double x, double y) {
        int v = (int) (60 + 130 * x + 40 * y);
        return v * 0x010101;
    }

    private interface Picture {
        int at(double x, double y);
    }

    private static Frame frame(Picture p) {
        Frame f = new Frame(W, H);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int c = p.at((x + 0.5) / W, (y + 0.5) / H);
                double r = c >> 16 & 255;
                double g = c >> 8 & 255;
                double b = c & 255;
                double l = 0.299 * r + 0.587 * g + 0.114 * b;
                f.y[y * W + x] = (byte) Math.round(l);
                int i = y / 2 * (W / 2) + x / 2;
                f.cb[i] = (byte) Math.round(128 + (b - l) / 1.772);
                f.cr[i] = (byte) Math.round(128 + (r - l) / 1.402);
            }
        }
        return f;
    }

    /** The viewfinder, upright on a phone whose sensor lies on its side. */
    private static Glimpse finder(Picture p, boolean mirrored) {
        int w = 96;
        int h = 128;
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double u = (y + 0.5) / h;
                double v = (x + 0.5) / w;
                px[y * w + x] = p.at(u, mirrored ? v : 1 - v);
            }
        }
        return new Glimpse(w, h, px);
    }

    @Test
    public void rightAndWrongColoursAreToldApart() {
        SameScene.Stamp good = new SameScene.Stamp(frame(GlimpseTest::room));
        for (boolean mirrored : new boolean[] {false, true}) {
            Glimpse g = finder(GlimpseTest::room, mirrored);
            assertTrue("fit " + g.agrees(good), g.agrees(good) > 0.95);
            assertTrue(g.agrees(good.exchanged()) < 0);
            assertEquals(Boolean.FALSE, g.exchanged(good));
            assertEquals(Boolean.TRUE, g.exchanged(good.exchanged()));
        }
    }

    @Test
    public void framesWithExchangedChannelsArePutRight() {
        Frame f = frame(GlimpseTest::room);
        SameScene.Stamp quick = new SameScene.Stamp(f);
        SameScene.Stamp back = quick.exchanged().exchanged();
        for (int c = 0; c < 3; c++) {
            for (int i = 0; i < quick.v[c].length; i++) {
                assertEquals(quick.v[c][i], back.v[c][i], 0);
            }
        }
    }

    @Test
    public void aGreyRoomOrAnotherViewProvesNothing() {
        SameScene.Stamp grey = new SameScene.Stamp(frame(GlimpseTest::grey));
        assertNull(finder(GlimpseTest::grey, false).exchanged(grey));
        assertNull(finder((x, y) -> room(1 - y, x * x), false)
                .exchanged(new SameScene.Stamp(frame((x, y) -> grey(y, 1 - x)))));
    }
}
