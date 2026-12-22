package io.github.bags156.rawdarkroom.photo;

/** What a camera says about its RAW pictures: layout, levels, colour and lens. */
public final class RawInfo {

    public int width;
    public int height;
    /** Colour of each pixel in a 2x2 cell, in reading order: 0 red, 1 green, 2 blue. */
    public int[] cfa = {0, 1, 1, 2};
    /** Sensor value of black, for each pixel of the 2x2 cell, and of full brightness. */
    public float[] black = {0, 0, 0, 0};
    public float white = 1023;
    /** White balance: how much to raise red, green and blue so that grey is grey. */
    public float[] gains = {2f, 1f, 1.6f};
    /** White-balanced sensor colour to linear sRGB, row by row; each row sums to about 1. */
    public float[] matrix = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    /**
     * Lens shading: how much to raise each pixel of the 2x2 cell, on a coarse grid over the whole
     * picture ({@code shading[(row * cols + col) * 4 + cell]}); null if there is nothing to do.
     */
    public float[] shading;
    public int shadingCols;
    public int shadingRows;

    /** The four RGGB-like arrangements, as Android numbers them. */
    public static int[] pattern(int android) {
        switch (android) {
            case 1:
                return new int[] {1, 0, 2, 1};
            case 2:
                return new int[] {1, 2, 0, 1};
            case 3:
                return new int[] {2, 1, 1, 0};
            default:
                return new int[] {0, 1, 1, 2};
        }
    }

    /** Which of the four cells is red, first green, second green, blue. */
    int[] planes() {
        int[] p = {0, -1, -1, 3};
        for (int i = 0; i < 4; i++) {
            if (cfa[i] == 0) {
                p[0] = i;
            } else if (cfa[i] == 2) {
                p[3] = i;
            } else if (p[1] < 0) {
                p[1] = i;
            } else {
                p[2] = i;
            }
        }
        return p;
    }

    /** Lens shading for one pixel of the 2x2 cell, at a place 0..1 across and down the sensor. */
    float shade(int cell, float across, float down) {
        if (shading == null) {
            return 1f;
        }
        float gx = Math.max(0f, Math.min(shadingCols - 1, across * (shadingCols - 1)));
        float gy = Math.max(0f, Math.min(shadingRows - 1, down * (shadingRows - 1)));
        int x0 = (int) gx;
        int y0 = (int) gy;
        int x1 = Math.min(shadingCols - 1, x0 + 1);
        int y1 = Math.min(shadingRows - 1, y0 + 1);
        float fx = gx - x0;
        float fy = gy - y0;
        float[] g = shading;
        float a = g[(y0 * shadingCols + x0) * 4 + cell] * (1 - fx)
                + g[(y0 * shadingCols + x1) * 4 + cell] * fx;
        float b = g[(y1 * shadingCols + x0) * 4 + cell] * (1 - fx)
                + g[(y1 * shadingCols + x1) * 4 + cell] * fx;
        return a * (1 - fy) + b * fy;
    }
}
