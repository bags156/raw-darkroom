package io.github.bags156.rawdarkroom.photo;

/**
 * A tiny copy of the viewfinder from the moment the shutter was pressed. It is what the person
 * saw, so it settles any doubt about colours: it reaches the screen by another way than the
 * frames that photos are made from.
 */
public final class Glimpse {

    public final int width;
    public final int height;
    /** From the bottom row up, as graphics chips hand it over. */
    private final int[] argb;

    public Glimpse(int width, int height, int[] argb) {
        this.width = width;
        this.height = height;
        this.argb = argb;
    }

    /** The picture as it was on screen, first row at the top, packed ARGB. */
    public int[] picture() {
        int[] out = new int[argb.length];
        for (int y = 0; y < height; y++) {
            System.arraycopy(argb, (height - 1 - y) * width, out, y * width, width);
        }
        return out;
    }

    /**
     * How well the colours of a camera frame follow the viewfinder: 1 the same, about 0 no
     * relation, below 0 the opposite, as when red and blue have changed places. NaN if it cannot
     * be told: nothing coloured in view, or not the same view.
     */
    public double agrees(SameScene.Stamp frame) {
        SameScene.Stamp best = null;
        double most = 0.75;
        // The screen may show the sensor's picture turned or mirrored; brightness tells how.
        for (int way = 0; way < 8; way++) {
            SameScene.Stamp s = turned(way);
            double like = SameScene.alike(s, frame);
            if (like > most) {
                most = like;
                best = s;
            }
        }
        return best == null ? Double.NaN : SameScene.follows(frame, best);
    }

    /**
     * Whether the two colour channels of a camera frame have changed places: true or false, or
     * null if this view cannot tell.
     */
    public Boolean exchanged(SameScene.Stamp frame) {
        double asIs = agrees(frame);
        double other = agrees(frame.exchanged());
        if (!(Math.max(asIs, other) >= 0.5) || Math.abs(asIs - other) < 0.4) {
            return null;
        }
        return other > asIs;
    }

    private SameScene.Stamp turned(int way) {
        boolean across = (way & 1) != 0;
        boolean flipX = (way & 2) != 0;
        boolean flipY = (way & 4) != 0;
        int cols = SameScene.COLS;
        int rows = SameScene.ROWS;
        float[][] v = new float[3][cols * rows];
        int[] n = new int[cols * rows];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double a = (x + 0.5) / width;
                double b = (y + 0.5) / height;
                double u = across ? b : a;
                double w = across ? a : b;
                u = flipX ? 1 - u : u;
                w = flipY ? 1 - w : w;
                int i = (int) (w * rows) * cols + (int) (u * cols);
                int p = argb[y * width + x];
                float red = p >> 16 & 255;
                float green = p >> 8 & 255;
                float blue = p & 255;
                float l = 0.299f * red + 0.587f * green + 0.114f * blue;
                v[0][i] += l;
                v[1][i] += (blue - l) / 1.772f;
                v[2][i] += (red - l) / 1.402f;
                n[i]++;
            }
        }
        for (float[] plane : v) {
            for (int i = 0; i < plane.length; i++) {
                plane[i] /= Math.max(1, n[i]);
            }
        }
        return new SameScene.Stamp(v);
    }
}
