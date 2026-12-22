package io.github.bags156.rawdarkroom.camera;

import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.os.SharedMemory;
import android.system.ErrnoException;
import android.util.Size;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The RAW frames of one photo, outside the Java heap, with what the camera said about each. Filled
 * on the camera thread, then read by the photo engine.
 */
final class RawBurst {

    static final class Shot {
        private SharedMemory memory;
        private ByteBuffer pixels;
        long timestamp;
    }

    /** Size kept: the part of the sensor that shows the picture. */
    final int width;
    final int height;
    /** Offset of that part within the camera's RAW images. */
    final int left;
    final int top;
    final String cameraId;
    final CameraCharacteristics chars;
    final List<Shot> shots = new ArrayList<>();
    final Map<Long, TotalCaptureResult> results = new HashMap<>();
    int expected;
    /** Which lens this is, for {@link RawPolicy}. */
    String lens = "";
    String problem;
    /** RAW requests the camera has reported on, or failed. */
    int reported;
    int asked;

    RawBurst(String cameraId, CameraCharacteristics chars, Size size) {
        this.cameraId = cameraId;
        this.chars = chars;
        Rect active = chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
        Size whole = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        // Images are either the active area alone, or everything including a dark rim.
        boolean rim = active != null && whole != null && size.equals(whole)
                && (active.width() < whole.getWidth() || active.height() < whole.getHeight());
        left = rim ? active.left : 0;
        top = rim ? active.top : 0;
        width = (rim ? active.width() : size.getWidth()) & ~1;
        height = (rim ? active.height() : size.getHeight()) & ~1;
    }

    static long bytes(Size size) {
        return 2L * size.getWidth() * size.getHeight();
    }

    /** Copies a RAW image in. The image can be closed straight afterwards. */
    void add(Image image) throws ErrnoException {
        if (image.getWidth() < left + width || image.getHeight() < top + height) {
            throw new IllegalArgumentException("unexpected RAW size");
        }
        Image.Plane plane = image.getPlanes()[0];
        if (plane.getPixelStride() != 2) {
            throw new IllegalArgumentException("unexpected RAW layout");
        }
        Shot shot = new Shot();
        shot.memory = SharedMemory.create("raw", 2 * width * height);
        try {
            shot.pixels = shot.memory.mapReadWrite();
            ByteBuffer in = plane.getBuffer();
            int stride = plane.getRowStride();
            byte[] row = new byte[2 * width];
            for (int r = 0; r < height; r++) {
                in.position((top + r) * stride + 2 * left);
                in.get(row, 0, row.length);
                shot.pixels.put(row, 0, row.length);
            }
        } catch (ErrnoException | RuntimeException e) {
            release(shot);
            throw e;
        }
        shot.timestamp = image.getTimestamp();
        shots.add(shot);
    }

    /** All frames are in, and the camera has reported on every one of them. */
    boolean isComplete() {
        return shots.size() >= expected && results.size() >= shots.size();
    }

    /**
     * What the camera said about a frame, or null. Some cameras stamp a frame and its report a
     * little apart; then the nearest report counts, or, if just as many came, the one in the same
     * place in line.
     */
    TotalCaptureResult resultOf(Shot shot) {
        TotalCaptureResult exact = results.get(shot.timestamp);
        if (exact != null || results.isEmpty()) {
            return exact;
        }
        long best = Long.MAX_VALUE;
        for (Long t : results.keySet()) {
            long off = Math.abs(t - shot.timestamp);
            if (off < best) {
                best = off;
                exact = results.get(t);
            }
        }
        if (best < 8_000_000L) {
            return exact;
        }
        if (results.size() != shots.size()) {
            return null;
        }
        int place = 0;
        for (Shot s : shots) {
            place += s.timestamp < shot.timestamp ? 1 : 0;
        }
        return results.get(new java.util.TreeSet<>(results.keySet()).toArray(new Long[0])[place]);
    }

    /** How many frames and reports came, for the lens test. */
    String tally() {
        long apart = 0;
        for (Shot s : shots) {
            long best = Long.MAX_VALUE;
            for (Long t : results.keySet()) {
                best = Math.min(best, Math.abs(t - s.timestamp));
            }
            apart = Math.max(apart, best);
        }
        return shots.size() + " RAW frames of " + asked + ", " + results.size() + " reports"
                + (shots.isEmpty() || results.isEmpty() ? "" : ", up to " + apart / 1000 + " µs apart");
    }

    /** The frame's memory, for the native engine. */
    ByteBuffer memory(Shot shot) {
        ByteBuffer b = shot.pixels.duplicate();
        b.position(0);
        return b.order(ByteOrder.nativeOrder());
    }

    /** Copies rows of a frame out; safe from several threads. */
    void read(Shot shot, int y, int count, char[] out) {
        ByteBuffer b = shot.pixels.duplicate();
        b.order(ByteOrder.nativeOrder());
        b.position(2 * y * width);
        b.asCharBuffer().get(out, 0, count * width);
    }

    void close() {
        for (Shot s : shots) {
            release(s);
        }
        results.clear();
    }

    private static void release(Shot s) {
        if (s.pixels != null) {
            SharedMemory.unmap(s.pixels);
            s.pixels = null;
        }
        if (s.memory != null) {
            s.memory.close();
            s.memory = null;
        }
    }
}
