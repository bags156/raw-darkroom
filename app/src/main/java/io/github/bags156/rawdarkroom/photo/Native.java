package io.github.bags156.rawdarkroom.photo;

/**
 * The slow steps in machine code (app/src/main/cpp), several times faster than Java. Everything
 * works without it too, only slower.
 */
public final class Native {

    private static final boolean READY = load();
    /** Tests switch it off to compare. */
    static boolean wanted = true;

    private Native() {
    }

    private static boolean load() {
        try {
            String path = System.getProperty("darkroom.engine");
            if (path != null) {
                System.load(path);
            } else {
                System.loadLibrary("engine");
            }
            return true;
        } catch (UnsatisfiedLinkError | SecurityException e) {
            return false;
        }
    }

    /** Whether this phone runs the machine code. */
    public static boolean ready() {
        return READY && wanted;
    }

    /** Hands a burst over; 0 if it cannot be used. The memory must stay until it is freed. */
    static native long burst(int[] ints, float[] numbers, java.nio.ByteBuffer[] memory,
            float[][] flows, float[] kernel, float[] shading, float[] encoded);

    static native void freeBurst(long burst);

    static native void band(long burst, int from, int to, float[] mapX, float[] mapY, int h0, int h1,
            char[] y, short[] cb, short[] cr, double[] stats);

    /** {@link RawFlow}'s fine search for rows of blocks, from the start that dx and dy hold. */
    static native void refine(byte[] ref, byte[] alt, int w, int h, int cols, int from, int to,
            float[] dx, float[] dy);

    static native long net(float[] weights);

    static native long tile();

    static native void freeTile(long tile);

    static native int tileWidth();

    static native int tileHeight();

    static native void clean(long net, long tile, char[] y, short[] cb, short[] cr, char[] outY,
            short[] outCb, short[] outCr, int w, int h, int x0, int y0, int x1, int y1, float amount);
}
