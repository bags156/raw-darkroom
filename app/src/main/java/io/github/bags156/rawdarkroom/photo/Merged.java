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
}
