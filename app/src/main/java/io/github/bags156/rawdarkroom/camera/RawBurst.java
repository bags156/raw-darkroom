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
        if (shots.size() < expected) {
            return false;
        }
        for (Shot s : shots) {
            if (!results.containsKey(s.timestamp)) {
                return false;
            }
        }
        return true;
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
