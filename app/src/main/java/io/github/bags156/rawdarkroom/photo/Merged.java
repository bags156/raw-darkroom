package io.github.bags156.rawdarkroom.photo;

/**
 * The merged photo before finishing. Same layout as a {@link Frame}, with more precision and
 * headroom: values are in 1/64 of an 8-bit step, and brightness runs past 255 where highlights
 * were recovered from darker frames (the sRGB curve simply continues, so 255 is still white at
 * the normal exposure).
 */
public final class Merged {

    public static final int SCALE = 64;

    public final int width;
    public final int height;
    /** Brightness, 0..65535 (255 * 64 = the normal exposure's white). */
    public final char[] y;
    /** Colour, signed around 0. */
    public final short[] cb;
    public final short[] cr;
    /** Highest scene brightness present, in linear light, where 1 is the normal white. */
    public float headroom = 1f;
    /** For RAW: linear level at which a normal frame was blown out, 0 if unknown. */
    float sensorWhite;
    /** Normally exposed frames that went into it, and darker ones that supplied highlights. */
    public int frames = 1;
    public int darkFrames;
    /**
     * Expected remaining noise for each brightness level 0..255, in 8-bit steps: per pixel, per
     * 2x2 average, and for colour. Null when there was only one frame to go by.
     */
    float[] noisePixel;
    float[] noiseCell;
    float[] noiseColour;

    Merged(int width, int height, char[] y, short[] cb, short[] cr) {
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

    /** From one ordinary picture: packed ARGB rows of {@code width}, even-sided. */
    public static Merged fromArgb(final int[] px, final int width, final int height, Rows rows)
            throws InterruptedException {
        final int cw = width / 2;
        final Merged m = new Merged(width, height, new char[width * height],
                new short[cw * (height / 2)], new short[cw * (height / 2)]);
        rows.each(height / 2, 32, (from, to) -> {
            for (int r = from; r < to; r++) {
                for (int x = 0; x < cw; x++) {
                    float sb = 0f;
                    float sr = 0f;
                    for (int k = 0; k < 4; k++) {
                        int i = (2 * r + (k >> 1)) * width + 2 * x + (k & 1);
                        int c = px[i];
                        float red = (c >> 16) & 0xFF;
                        float green = (c >> 8) & 0xFF;
                        float blue = c & 0xFF;
                        m.y[i] = (char) (SCALE * (0.299f * red + 0.587f * green + 0.114f * blue) + 0.5f);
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

    /** A picture in linear light, handed over a few rows at a time. */
    public interface Linear {
        /** Fills red, green and blue, 1 = the normal white, for rows {@code y..y+count}. */
        void read(int y, int count, float[] rgb);
    }

    /** From linear light, which may run past 1 in the highlights. Even-sided. */
    public static Merged fromLinear(final int width, final int height, final Linear in, Rows rows)
            throws InterruptedException {
        final int cw = width / 2;
        final Merged m = new Merged(width, height, new char[width * height],
                new short[cw * (height / 2)], new short[cw * (height / 2)]);
        rows.each(height / 2, 32, (from, to) -> {
            float[] rgb = new float[width * 6];
            for (int r = from; r < to; r++) {
                in.read(2 * r, 2, rgb);
                m.putPair(r, rgb);
            }
        });
        m.headroom = Curves.MAX_LINEAR;
        return m;
    }

    /** Stores two rows of linear colour as brightness and shared colour. */
    void putPair(int r, float[] rgb) {
        int cw = width / 2;
        for (int x = 0; x < cw; x++) {
            float sb = 0f;
            float sr = 0f;
            for (int k = 0; k < 4; k++) {
                int px = 2 * x + (k & 1);
                int i = ((k >> 1) * width + px) * 3;
                float red = Curves.encoded(rgb[i]);
                float green = Curves.encoded(rgb[i + 1]);
                float blue = Curves.encoded(rgb[i + 2]);
                y[(2 * r + (k >> 1)) * width + px] =
                        (char) (SCALE * (0.299f * red + 0.587f * green + 0.114f * blue) + 0.5f);
                sb += -0.168736f * red - 0.331264f * green + 0.5f * blue;
                sr += 0.5f * red - 0.418688f * green - 0.081312f * blue;
            }
            cb[r * cw + x] = clip(sb * (SCALE / 4f));
            cr[r * cw + x] = clip(sr * (SCALE / 4f));
        }
    }

    private static short clip(float v) {
        return (short) Math.max(-32768, Math.min(32767, Math.round(v)));
    }
}
