package io.github.bags156.rawdarkroom.photo;

/** One RAW frame of a burst: where its numbers are, and how it was exposed. */
public final class RawFrame {

    /** Gives access to sensor rows, wherever they are kept. Must be safe from several threads. */
    public interface Rows16 {
        /** Copies {@code count} rows from {@code y} into {@code out}, one char per pixel. */
        void read(int y, int count, char[] out);
    }

    final Rows16 data;
    /** The same rows one after another in memory outside the Java heap, or null. */
    final java.nio.ByteBuffer memory;
    /** Light gathered compared with a normal frame of the burst: 0.125 = three stops less. */
    final float exposure;
    /**
     * Noise at 0..1 sensor levels: variance = {@code shot * level + read}, averaged over the
     * colours. Used to weigh frames against each other and to tell noise from movement.
     */
    final float shot;
    final float read;
    /** Fine corrections per place in the 2x2 cell: a factor, and what to add to black. */
    final float[] match;
    final float[] zero;

    public RawFrame(Rows16 data, float exposure, float shot, float read) {
        this(data, null, exposure, shot, read);
    }

    /** @param memory the whole frame, two bytes a pixel in the phone's own byte order */
    public RawFrame(Rows16 data, java.nio.ByteBuffer memory, float exposure, float shot, float read) {
        this.data = data;
        this.memory = memory != null && memory.isDirect() ? memory : null;
        this.exposure = exposure;
        this.shot = Math.max(1e-7f, shot);
        this.read = Math.max(1e-9f, read);
        match = new float[] {1f, 1f, 1f, 1f};
        zero = new float[4];
    }

    /** The same frame with its measured brightness; see {@link FrameMatch}. */
    RawFrame(RawFrame f, float exposure, float[] match, float[] zero) {
        data = f.data;
        memory = f.memory;
        this.exposure = exposure;
        shot = f.shot;
        read = f.read;
        this.match = match;
        this.zero = zero;
    }

    public boolean isShort() {
        return exposure < 0.9f;
    }

    public boolean isLong() {
        return exposure > 1.1f;
    }
}
