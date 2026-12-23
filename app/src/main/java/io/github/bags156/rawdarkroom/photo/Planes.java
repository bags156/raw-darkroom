package io.github.bags156.rawdarkroom.photo;

/** A photo as brightness and, at half the size, colour, with room for more precision than 8 bits. */
public final class Planes {

    public static final int SCALE = 64;

    public final int width;
    public final int height;
    /** Brightness: 255 * {@link #SCALE} is white. */
    public final char[] y;
    /** Colour, signed around 0. */
    public final short[] cb;
    public final short[] cr;
    Planes(int width, int height, char[] y, short[] cb, short[] cr) {
        this.width = width;
        this.height = height;
        this.y = y;
        this.cb = cb;
        this.cr = cr;
    }

    /** Middle brightness of the picture as it is, 0..255. */
    public float middle() {
        int[] seen = new int[256];
        int n = 0;
        for (int i = 0; i < y.length; i += 97) {
            seen[Math.min(255, y[i] / SCALE)]++;
            n++;
        }
        int v = 0;
        for (int sum = seen[0]; sum < n / 2; sum += seen[v]) {
            v++;
        }
        return v;
    }

    /** Rows of a picture in packed ARGB. May be called from several threads at once. */
    public interface Source {
        void read(int y, int count, int[] argb);
    }

    /** Reads a picture. An odd width or height is made even by repeating the last pixels. */
    public static Planes from(final Source in, final int width, final int height, Rows rows)
            throws InterruptedException {
        final int w = width + (width & 1);
        final int cw = w / 2;
        final int ch = (height + 1) / 2;
        final Planes m = new Planes(w, 2 * ch, new char[w * 2 * ch], new short[cw * ch],
                new short[cw * ch]);
        rows.each(ch, 32, (from, to) -> {
            int count = Math.min(height, 2 * to) - 2 * from;
            int[] px = new int[width * count];
            in.read(2 * from, count, px);
            for (int r = from; r < to; r++) {
                for (int x = 0; x < cw; x++) {
                    float sb = 0f;
                    float sr = 0f;
                    for (int k = 0; k < 4; k++) {
                        int row = 2 * r + (k >> 1);
                        int column = 2 * x + (k & 1);
                        int c = px[(Math.min(height - 1, row) - 2 * from) * width
                                + Math.min(width - 1, column)];
                        float red = (c >> 16) & 0xFF;
                        float green = (c >> 8) & 0xFF;
                        float blue = c & 0xFF;
                        m.y[row * w + column] = (char) (SCALE * (0.299f * red + 0.587f * green
                                + 0.114f * blue) + 0.5f);
                        sb += -0.168736f * red - 0.331264f * green + 0.5f * blue;
                        sr += 0.5f * red - 0.418688f * green - 0.081312f * blue;
                    }
                    m.cb[r * cw + x] = (short) Math.round(sb * (SCALE / 4f));
                    m.cr[r * cw + x] = (short) Math.round(sr * (SCALE / 4f));
                }
            }
        });
        return m;
    }
}
