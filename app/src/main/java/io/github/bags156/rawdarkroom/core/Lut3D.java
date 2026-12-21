package io.github.bags156.rawdarkroom.core;

/**
 * A 3D colour lookup table with tetrahedral interpolation, applied to packed ARGB pixels.
 *
 * <p>The table maps encoded RGB (whatever transfer the image uses) to encoded RGB. After
 * construction it is read-only, so {@link #apply} can run on many threads at once.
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
    /** Per 8-bit channel value: lower node index along an axis, and the position between nodes. */
    private final int[] lower = new int[256];
    private final float[] frac = new float[256];

    private Lut3D(int size, float[] data) {
        if (size < 2 || data.length != size * size * size * 3) {
            throw new IllegalArgumentException("bad table");
        }
        this.size = size;
        this.data = data;
        for (int v = 0; v < 256; v++) {
            double pos = v * (size - 1) / 255.0;
            int i = (int) Math.floor(pos);
            if (i > size - 2) {
                i = size - 2;
            }
            lower[v] = i;
            frac[v] = (float) (pos - i);
        }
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
     * Applies the table to {@code count} pixels starting at {@code offset}, in place. Pixels are
     * packed ARGB ints, as {@code Bitmap.getPixels} returns them. Alpha is preserved.
     */
    public void apply(int[] px, int offset, int count) {
        apply(px, offset, count, false);
    }

    /**
     * Like {@link #apply(int[], int, int)}, for pixels read raw from a bitmap's memory into
     * little-endian ints: red in the lowest byte, then green, blue and alpha. This is how
     * {@code Bitmap.copyPixelsToBuffer} lays out an ARGB_8888 bitmap, in its own colour space.
     */
    public void applyRgba(int[] px, int offset, int count) {
        apply(px, offset, count, true);
    }

    private void apply(int[] px, int offset, int count, boolean rgba) {
        final float[] d = data;
        final int sr = 3;
        final int sg = 3 * size;
        final int sb = 3 * size * size;
        final int redShift = rgba ? 0 : 16;
        final int blueShift = rgba ? 16 : 0;
        for (int i = offset, end = offset + count; i < end; i++) {
            int c = px[i];
            int r8 = (c >> redShift) & 0xFF;
            int g8 = (c >> 8) & 0xFF;
            int b8 = (c >> blueShift) & 0xFF;
            float fr = frac[r8];
            float fg = frac[g8];
            float fb = frac[b8];
            int base = lower[r8] * sr + lower[g8] * sg + lower[b8] * sb;

            // Tetrahedral interpolation: pick the tetrahedron of the cube that contains the
            // point, then walk its three edges from the 000 corner to the 111 corner.
            int o1;
            int o2;
            float w1;
            float w2;
            float w3;
            if (fr > fg) {
                if (fg > fb) {          // r > g > b
                    o1 = sr; o2 = sr + sg; w1 = fr; w2 = fg; w3 = fb;
                } else if (fr > fb) {   // r > b > g
                    o1 = sr; o2 = sr + sb; w1 = fr; w2 = fb; w3 = fg;
                } else {                // b > r > g
                    o1 = sb; o2 = sb + sr; w1 = fb; w2 = fr; w3 = fg;
                }
            } else {
                if (fb > fg) {          // b > g > r
                    o1 = sb; o2 = sb + sg; w1 = fb; w2 = fg; w3 = fr;
                } else if (fb > fr) {   // g > b > r
                    o1 = sg; o2 = sg + sb; w1 = fg; w2 = fb; w3 = fr;
                } else {                // g > r > b
                    o1 = sg; o2 = sg + sr; w1 = fg; w2 = fr; w3 = fb;
                }
            }
            int p0 = base;
            int p1 = base + o1;
            int p2 = base + o2;
            int p3 = base + sr + sg + sb;
            // out = c0 * (1 - w1) + c1 * (w1 - w2) + c2 * (w2 - w3) + c3 * w3
            float k0 = 1f - w1;
            float k1 = w1 - w2;
            float k2 = w2 - w3;
            float r = d[p0] * k0 + d[p1] * k1 + d[p2] * k2 + d[p3] * w3;
            float g = d[p0 + 1] * k0 + d[p1 + 1] * k1 + d[p2 + 1] * k2 + d[p3 + 1] * w3;
            float b = d[p0 + 2] * k0 + d[p1 + 2] * k1 + d[p2 + 2] * k2 + d[p3 + 2] * w3;
            px[i] = (c & 0xFF000000) | (to8(r) << redShift) | (to8(g) << 8) | (to8(b) << blueShift);
        }
    }

    /**
     * The table as 8-bit RGB triplets, red fastest, then green, then blue: the layout of an
     * OpenGL 3D texture of {@code size}³ texels (x = red, y = green, z = blue).
     */
    public byte[] toRgb8() {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            out[i] = (byte) to8(data[i]);
        }
        return out;
    }

    /**
     * Looks up one colour without rounding: three values on a 0..255 scale, replaced in place.
     * Same interpolation as {@link #apply}.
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

    /** Looks up one encoded colour, 0..1 per channel, with the same interpolation. */
    public void lookup(double[] rgb) {
        int c = 0xFF000000 | (to8((float) rgb[0]) << 16) | (to8((float) rgb[1]) << 8)
                | to8((float) rgb[2]);
        int[] one = {c};
        apply(one, 0, 1);
        rgb[0] = ((one[0] >> 16) & 0xFF) / 255.0;
        rgb[1] = ((one[0] >> 8) & 0xFF) / 255.0;
        rgb[2] = (one[0] & 0xFF) / 255.0;
    }

    private static int to8(float v) {
        int x = (int) (v * 255f + 0.5f);
        return x < 0 ? 0 : (x > 255 ? 255 : x);
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : (Double.isNaN(v) ? 0.0 : v));
    }
}
