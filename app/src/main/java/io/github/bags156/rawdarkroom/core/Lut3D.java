package io.github.bags156.rawdarkroom.core;

/**
 * A 3D colour lookup table with tetrahedral interpolation.
 *
 * <p>The table maps encoded RGB (whatever transfer the image uses) to encoded RGB. After
 * construction it is read-only, so {@link #sample} can run on many threads at once.
 */
public final class Lut3D {

    /** Computes one table entry: {@code rgb} in 0..1, written back in place. */
    public interface Transform {
        void apply(double[] rgb);
    }

    /** Nodes per axis. */
    public final int size;
    /** RGB triplets, red fastest: index = ((b * size + g) * size + r) * 3. */
    private final float[] data;

    private Lut3D(int size, float[] data) {
        if (size < 2 || data.length != size * size * size * 3) {
            throw new IllegalArgumentException("bad table");
        }
        this.size = size;
        this.data = data;
    }

    /** Builds a table by evaluating {@code transform} at every node. */
    public static Lut3D build(int size, Transform transform) {
        float[] data = new float[size * size * size * 3];
        double[] rgb = new double[3];
        int k = 0;
        for (int b = 0; b < size; b++) {
            for (int g = 0; g < size; g++) {
                for (int r = 0; r < size; r++) {
                    rgb[0] = r / (double) (size - 1);
                    rgb[1] = g / (double) (size - 1);
                    rgb[2] = b / (double) (size - 1);
                    transform.apply(rgb);
                    data[k++] = (float) clamp01(rgb[0]);
                    data[k++] = (float) clamp01(rgb[1]);
                    data[k++] = (float) clamp01(rgb[2]);
                }
            }
        }
        return new Lut3D(size, data);
    }

    public static Lut3D identity(int size) {
        return build(size, rgb -> { });
    }

    /**
     * Looks up one colour without rounding: three values on a 0..255 scale, replaced in place.
     * Tetrahedral interpolation: picks the tetrahedron of the cube that contains the colour, then
     * walks its three edges from the darkest corner to the brightest.
     */
    public void sample(float[] rgb) {
        final float[] d = data;
        final float scale = (size - 1) / 255f;
        final int sr = 3;
        final int sg = 3 * size;
        final int sb = 3 * size * size;
        float pr = clamp255(rgb[0]) * scale;
        float pg = clamp255(rgb[1]) * scale;
        float pb = clamp255(rgb[2]) * scale;
        int ir = Math.min(size - 2, (int) pr);
        int ig = Math.min(size - 2, (int) pg);
        int ib = Math.min(size - 2, (int) pb);
        float fr = pr - ir;
        float fg = pg - ig;
        float fb = pb - ib;
        int o1;
        int o2;
        float w1;
        float w2;
        float w3;
        if (fr > fg) {
            if (fg > fb) {
                o1 = sr; o2 = sr + sg; w1 = fr; w2 = fg; w3 = fb;
            } else if (fr > fb) {
                o1 = sr; o2 = sr + sb; w1 = fr; w2 = fb; w3 = fg;
            } else {
                o1 = sb; o2 = sb + sr; w1 = fb; w2 = fr; w3 = fg;
            }
        } else {
            if (fb > fg) {
                o1 = sb; o2 = sb + sg; w1 = fb; w2 = fg; w3 = fr;
            } else if (fb > fr) {
                o1 = sg; o2 = sg + sb; w1 = fg; w2 = fb; w3 = fr;
            } else {
                o1 = sg; o2 = sg + sr; w1 = fg; w2 = fr; w3 = fb;
            }
        }
        int p0 = ir * sr + ig * sg + ib * sb;
        int p1 = p0 + o1;
        int p2 = p0 + o2;
        int p3 = p0 + sr + sg + sb;
        float k0 = (1f - w1) * 255f;
        float k1 = (w1 - w2) * 255f;
        float k2 = (w2 - w3) * 255f;
        float k3 = w3 * 255f;
        rgb[0] = d[p0] * k0 + d[p1] * k1 + d[p2] * k2 + d[p3] * k3;
        rgb[1] = d[p0 + 1] * k0 + d[p1 + 1] * k1 + d[p2 + 1] * k2 + d[p3 + 1] * k3;
        rgb[2] = d[p0 + 2] * k0 + d[p1 + 2] * k1 + d[p2 + 2] * k2 + d[p3 + 2] * k3;
    }

    private static float clamp255(float v) {
        return v > 0f ? (v < 255f ? v : 255f) : 0f;
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : (Double.isNaN(v) ? 0.0 : v));
    }
}
