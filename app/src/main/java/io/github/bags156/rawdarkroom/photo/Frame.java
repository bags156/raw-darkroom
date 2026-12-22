package io.github.bags156.rawdarkroom.photo;

/**
 * One camera frame: full-range YCbCr (JPEG/JFIF convention), brightness at full size and colour
 * at half size in each direction. Width and height are even.
 */
public final class Frame {

    public final int width;
    public final int height;
    public final byte[] y;
    public final byte[] cb;
    public final byte[] cr;

    public Frame(int width, int height) {
        if (width < 2 || height < 2 || (width & 1) != 0 || (height & 1) != 0) {
            throw new IllegalArgumentException("frame must have even sides: " + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        y = new byte[width * height];
        cb = new byte[width * height / 4];
        cr = new byte[width * height / 4];
    }

    /** Rows apart, and columns apart, that {@link #crispness} looks at. */
    public static final int CRISP_ROWS = 6;
    private static final int CRISP_COLUMNS = 3;

    /**
     * How crisp one row is: the sum of squared brightness steps along it. Steps are taken across
     * two pixels, so single-pixel noise counts for less. Compare totals over the same rows.
     */
    public static long crispness(byte[] y, int offset, int width) {
        long sum = 0;
        for (int i = offset + 8, end = offset + width - 8; i < end; i += CRISP_COLUMNS) {
            int d = (y[i] & 0xFF) + (y[i + 1] & 0xFF) - (y[i + 2] & 0xFF) - (y[i + 3] & 0xFF);
            sum += d * d;
        }
        return sum;
    }

    /** How crisp the whole frame is. */
    public long crispness() {
        long sum = 0;
        for (int row = 0; row < height; row += CRISP_ROWS) {
            sum += crispness(y, row * width, width);
        }
        return sum;
    }
}
