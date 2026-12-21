package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

/**
 * The simplest possible rendering of one frame. Only used if the full processing fails (out of
 * memory, say), so that a photo is never lost.
 */
public final class Plain {

    private Plain() {
    }

    /** @param look colour table to apply, or null */
    public static void render(final Frame f, final Lut3D look, Rows rows, final Finisher.Sink sink)
            throws InterruptedException {
        final int w = f.width;
        rows.each(f.height, 32, (from, to) -> {
            int[] out = new int[w * (to - from)];
            for (int r = from; r < to; r++) {
                int c = (r / 2) * (w / 2);
                for (int x = 0; x < w; x++) {
                    float y = f.y[r * w + x] & 0xFF;
                    float cb = (f.cb[c + x / 2] & 0xFF) - 128f;
                    float cr = (f.cr[c + x / 2] & 0xFF) - 128f;
                    out[(r - from) * w + x] = 0xFF000000
                            | (to8(y + 1.402f * cr) << 16)
                            | (to8(y - 0.344136f * cb - 0.714136f * cr) << 8)
                            | to8(y + 1.772f * cb);
                }
            }
            if (look != null) {
                look.apply(out, 0, out.length);
            }
            sink.rows(out, from, to - from);
        });
    }

    private static int to8(float v) {
        int i = (int) (v + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }
}
