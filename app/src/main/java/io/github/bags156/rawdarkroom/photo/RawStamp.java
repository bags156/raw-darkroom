package io.github.bags156.rawdarkroom.photo;

/**
 * One RAW frame at the size of a stamp: the same cells as {@link SameScene.Stamp} has of the
 * phone's own picture of that moment, so the two can be compared.
 */
public final class RawStamp {

    /** Average red, green and blue of each cell, 1 = the sensor is full, before white balance. */
    final float[][] colour = new float[3][SameScene.COLS * SameScene.ROWS];
    /** The same for each of the four places of the sensor's 2x2 pattern, whatever their colour. */
    private final float[][] place = new float[4][SameScene.COLS * SameScene.ROWS];
    /** How far noise may have moved those averages, squared. */
    private final float[][] doubt = new float[4][SameScene.COLS * SameScene.ROWS];
    /** Something in the cell was blown out. */
    final boolean[] lost = new boolean[SameScene.COLS * SameScene.ROWS];
    /** Distance from the middle of the sensor squared, 1 in its corners. */
    final double[] far = new double[SameScene.COLS * SameScene.ROWS];
    /** Where the cell is on the sensor, 0..1 across and down. */
    private final double[] atX = new double[SameScene.COLS * SameScene.ROWS];
    private final double[] atY = new double[SameScene.COLS * SameScene.ROWS];

    /** Places down a cell to look at. */
    private static final int PARTS = 12;

    /** @param shown share of the sensor's width that the phone's picture shows, 0..1 */
    public RawStamp(RawInfo info, RawFrame frame, double shown) {
        int cols = SameScene.COLS;
        int rows = SameScene.ROWS;
        int count = 4;
        double ratio = info.height / (double) info.width;
        char[] px = new char[info.width * count];
        for (int r = 0; r < rows; r++) {
            double[] sum = new double[cols * 4];
            double[] off = new double[cols * 4];
            int[] of = new int[cols];
            double v = (r + 0.5) / rows - 0.5;
            int tall = (int) (info.height * shown / rows);
            for (int part = 0; part < PARTS; part++) {
                int y = (int) (info.height * (0.5 + v * shown) + tall * ((part + 0.5) / PARTS - 0.5)) & ~1;
                y = Math.max(0, Math.min((info.height & ~1) - count, y));
                frame.data.read(y, count, px);
                for (int c = 0; c < cols; c++) {
                    int from = (int) (info.width * (0.5 + ((double) c / cols - 0.5) * shown)) & ~1;
                    int to = (int) (info.width * (0.5 + ((c + 1.0) / cols - 0.5) * shown));
                    for (int x = Math.max(0, from); x + 1 < Math.min(info.width, to); x += 6) {
                        for (int k = 0; k < 4; k++) {
                            int at = (k >> 1) * info.width + x + (k & 1);
                            float scale = 1f / (info.white - info.black[k]);
                            float s = (px[at] - info.black[k]) * scale;
                            // The same colour two rows down shows how noisy they are.
                            float t = (px[at + 2 * info.width] - info.black[k]) * scale;
                            lost[r * cols + c] |= s > 0.9f || t > 0.9f;
                            sum[c * 4 + k] += s + t;
                            off[c * 4 + k] += (s - t) * (s - t);
                        }
                        of[c] += 2;
                    }
                }
            }
            for (int c = 0; c < cols; c++) {
                int i = r * cols + c;
                for (int k = 0; k < 4; k++) {
                    place[k][i] = of[c] == 0 ? 0f : (float) (sum[c * 4 + k] / of[c]);
                    doubt[k][i] = of[c] == 0 ? 1f : (float) (off[c * 4 + k] / of[c] / of[c]);
                }
                double a = ((c + 0.5) / cols - 0.5) * shown;
                double b = v * shown * ratio;
                far[i] = (a * a + b * b) * 4 / (1 + ratio * ratio);
                atX[i] = 0.5 + a;
                atY[i] = 0.5 + v * shown;
            }
        }
        arrange(info.cfa);
    }

    /** Says which places of the pattern are which colour. */
    public void arrange(int[] cfa) {
        for (int c = 0; c < 3; c++) {
            for (int i = 0; i < colour[c].length; i++) {
                colour[c][i] = average(cfa, c, i);
            }
        }
    }

    /** Takes the lens's falloff out, as far as {@code info.shading} knows it. */
    void shade(RawInfo info) {
        for (int i = 0; i < far.length && info.shading != null; i++) {
            for (int k = 0; k < 4; k++) {
                float g = info.shade(k, (float) atX[i], (float) atY[i]);
                place[k][i] *= g;
                doubt[k][i] *= g * g;
            }
        }
        arrange(info.cfa);
    }

    /** One colour of one cell, if the pattern were {@code cfa}. */
    float average(int[] cfa, int colour, int cell) {
        float sum = 0f;
        for (int k = 0; k < 4; k++) {
            sum += cfa[k] == colour ? place[k][cell] : 0f;
        }
        return colour == 1 ? 0.5f * sum : sum;
    }

    /** How uncertain noise leaves the colour of a cell: about the square of its relative error. */
    double doubt(int cell) {
        double sum = 0;
        for (int k = 0; k < 4; k++) {
            sum += doubt[k][cell] / Math.max(1e-9, (double) place[k][cell] * place[k][cell]);
        }
        return sum;
    }

    /** The darkest of the four places. */
    float least(int cell) {
        return Math.min(Math.min(place[0][cell], place[1][cell]),
                Math.min(place[2][cell], place[3][cell]));
    }
}
