package io.github.bags156.rawdarkroom.photo;

/**
 * One RAW frame at the size of a stamp: the same cells as {@link SameScene.Stamp} has of the
 * phone's own picture of that moment, so the two can be compared.
 */
public final class RawStamp {

    /** Average red, green and blue of each cell, 1 = the sensor is full, before white balance. */
    final float[][] colour = new float[3][SameScene.COLS * SameScene.ROWS];
    /** Something in the cell was blown out. */
    final boolean[] lost = new boolean[SameScene.COLS * SameScene.ROWS];
    /** Distance from the middle of the sensor squared, 1 in its corners. */
    final double[] far = new double[SameScene.COLS * SameScene.ROWS];

    /** @param shown share of the sensor's width that the phone's picture shows, 0..1 */
    public RawStamp(RawInfo info, RawFrame frame, double shown) {
        int cols = SameScene.COLS;
        int rows = SameScene.ROWS;
        int count = 4;
        double ratio = info.height / (double) info.width;
        char[] px = new char[info.width * count];
        for (int r = 0; r < rows; r++) {
            double[] sum = new double[cols * 3];
            int[] of = new int[cols];
            double v = (r + 0.5) / rows - 0.5;
            int tall = (int) (info.height * shown / rows);
            for (int part = 0; part < 6; part++) {
                int y = (int) (info.height * (0.5 + v * shown) + tall * ((part + 0.5) / 6 - 0.5)) & ~1;
                y = Math.max(0, Math.min((info.height & ~1) - count, y));
                frame.data.read(y, count, px);
                for (int c = 0; c < cols; c++) {
                    int from = (int) (info.width * (0.5 + ((double) c / cols - 0.5) * shown)) & ~1;
                    int to = (int) (info.width * (0.5 + ((c + 1.0) / cols - 0.5) * shown));
                    for (int x = Math.max(0, from); x + 1 < Math.min(info.width, to); x += 6) {
                        for (int k = 0; k < 4; k++) {
                            float s = (px[(k >> 1) * info.width + x + (k & 1)] - info.black[k])
                                    / (info.white - info.black[k]);
                            lost[r * cols + c] |= s > 0.9f;
                            sum[c * 3 + info.cfa[k]] += info.cfa[k] == 1 ? 0.5 * s : s;
                        }
                        of[c]++;
                    }
                }
            }
            for (int c = 0; c < cols; c++) {
                int i = r * cols + c;
                for (int k = 0; k < 3; k++) {
                    colour[k][i] = of[c] == 0 ? 0f : (float) (sum[c * 3 + k] / of[c]);
                }
                double a = ((c + 0.5) / cols - 0.5) * shown;
                double b = v * shown * ratio;
                far[i] = (a * a + b * b) * 4 / (1 + ratio * ratio);
            }
        }
    }
}
