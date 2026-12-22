package io.github.bags156.rawdarkroom.camera;

import android.hardware.DataSpace;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.os.Build;
import android.os.SharedMemory;
import android.system.ErrnoException;

import io.github.bags156.rawdarkroom.photo.Frame;
import io.github.bags156.rawdarkroom.photo.Glimpse;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The frames of one photo on their way from the camera to the photo engine. Pixels live in shared
 * memory, outside the app's limited Java heap, so a long burst (some 20 MB a frame) is no
 * problem. Filled on the camera thread, then handed over whole; {@link #close} frees it.
 */
public final class Burst {

    static final Integer NORMAL = 0;
    static final Integer DARK = 1;
    static final Integer LONG = 2;

    /** Marks a request: which kind of frame it asks for, and in which forms. */
    static final class Tag {
        private static final Tag OTHER = new Tag(NORMAL, false, false);
        final Integer kind;
        final boolean photo;
        final boolean raw;

        Tag(Integer kind, boolean photo, boolean raw) {
            this.kind = kind;
            this.photo = photo;
            this.raw = raw;
        }

        static Tag frame(Integer kind) {
            return new Tag(kind, true, false);
        }

        static Tag of(CaptureRequest r) {
            return r.getTag() instanceof Tag ? (Tag) r.getTag() : OTHER;
        }
    }

    /** One frame in memory. */
    static final class Shot {
        private SharedMemory memory;
        private ByteBuffer pixels;
        long timestamp;
        long crispness;
        /** Average brightness, 0..255. */
        float brightness;
        boolean dark;
    }

    final int width;
    final int height;
    /** Clockwise turn that makes the photo upright: 0, 90, 180 or 270. */
    final int rotation;
    final long time;
    final List<Shot> shots = new ArrayList<>();

    /** Frames still expected; lowered when the camera drops one. */
    int expected;
    /** All frames are in, and only their labels are missing. */
    boolean waiting;
    /** Which kind of frame each sensor timestamp belongs to. */
    final Map<Long, Integer> kinds = new HashMap<>();

    /** The same moment as RAW frames, or null if this camera has none. */
    RawBurst raw;
    /** What the viewfinder showed when the shutter was pressed, or null. */
    Glimpse glimpse;
    /** This camera delivers the two colour channels of its ordinary frames the wrong way round. */
    boolean exchanged;
    /** A mistake to make on purpose, for the emulator test; "" outside it. */
    String fault = "";
    /** The phone's own photo, for cameras that offer RAW but no frames next to it. */
    byte[] jpeg;
    /** Faces as {left, top, right, bottom}, 0..1 of the frame as the sensor sees it. */
    float[][] faces = {};

    // Capture details, for the photo's metadata and the lens test.
    long exposureNs;
    int iso;
    float focal;
    float aperture;
    boolean flash;
    String cameraId = "";
    /** Which lens it was, for {@link RawPolicy}. */
    String lens = "";
    /** Red against blue in the camera's white balance, 0 if unknown; see Style.whiteBalance. */
    float whiteBalance;
    /** How long it took from the press until everything was in, in ms. */
    long took;
    float zoom = 1f;

    Burst(int width, int height, int rotation, long time) {
        this.width = width;
        this.height = height;
        this.rotation = rotation;
        this.time = time;
    }

    /** Copies a camera image in. The image can be closed straight afterwards. */
    void add(Image image) throws ErrnoException {
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("unexpected frame size");
        }
        Shot shot = new Shot();
        int cw = width / 2;
        int ch = height / 2;
        int size = width * height + 2 * cw * ch;
        shot.memory = SharedMemory.create("burst", size);
        try {
            shot.pixels = shot.memory.mapReadWrite();
            ByteBuffer out = shot.pixels;
            boolean studioRange = isStudioRange(image);
            byte[] row = new byte[width];
            long light = 0;
            long looked = 0;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer in = plane.getBuffer();
            int stride = plane.getRowStride();
            for (int r = 0; r < height; r++) {
                in.position(r * stride);
                in.get(row, 0, width);
                if (studioRange) {
                    widen(row, width, 16, 255f / 219f, 0);
                }
                out.put(row, 0, width);
                if (r % Frame.CRISP_ROWS == 0) {
                    shot.crispness += Frame.crispness(row, 0, width);
                    for (int x = 0; x < width; x += 8) {
                        light += row[x] & 0xFF;
                        looked++;
                    }
                }
            }
            shot.brightness = light / (float) looked;
            byte[] line = new byte[cw];
            for (int p = 1; p <= 2; p++) {
                plane = image.getPlanes()[p];
                in = plane.getBuffer();
                stride = plane.getRowStride();
                int step = plane.getPixelStride();
                byte[] raw = new byte[(cw - 1) * step + 1];
                for (int r = 0; r < ch; r++) {
                    in.position(r * stride);
                    in.get(raw, 0, raw.length);
                    for (int x = 0, i = 0; x < cw; x++, i += step) {
                        line[x] = raw[i];
                    }
                    if (studioRange) {
                        widen(line, cw, 128, 255f / 224f, 128);
                    }
                    out.put(line, 0, cw);
                }
            }
        } catch (ErrnoException | RuntimeException e) {
            release(shot);
            throw e;
        }
        shot.timestamp = image.getTimestamp();
        shots.add(shot);
    }

    /** Video-style 16..235 levels, which a few phones use for these frames too. */
    private static boolean isStudioRange(Image image) {
        return Build.VERSION.SDK_INT >= 33
                && DataSpace.getRange(image.getDataSpace()) == DataSpace.RANGE_LIMITED;
    }

    private static void widen(byte[] v, int count, int from, float scale, int to) {
        for (int i = 0; i < count; i++) {
            int x = Math.round(((v[i] & 0xFF) - from) * scale) + to;
            v[i] = (byte) (x < 0 ? 0 : Math.min(255, x));
        }
    }

    /** Ordinary pictures received so far. */
    int photos() {
        return shots.size() + (jpeg == null ? 0 : 1);
    }

    /** True once the camera has said which kind every received frame is. */
    boolean isLabelled() {
        for (Shot s : shots) {
            if (!kinds.containsKey(s.timestamp)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Sorts out which frames are the dark ones. The camera's labels decide, but a frame that is
     * plainly darker than the first one, labelled or not, must never be averaged in as a normal
     * one: labels can come late, and exposure changes can land a frame early.
     */
    void settle() {
        float usual = 0f;
        for (Shot s : shots) {
            if (NORMAL.equals(kinds.get(s.timestamp))) {
                usual = Math.max(usual, s.brightness);
            }
        }
        if (usual == 0f && !shots.isEmpty()) {
            usual = shots.get(0).brightness; // Normal frames are always taken first.
        }
        for (Shot s : shots) {
            s.dark = DARK.equals(kinds.get(s.timestamp)) || s.brightness < 0.75f * usual;
        }
    }

    int normalCount() {
        int n = 0;
        for (Shot s : shots) {
            if (!s.dark) {
                n++;
            }
        }
        return n;
    }

    /** The crispest normally exposed frame, leaning slightly towards the moment of the press. */
    Shot reference() {
        Shot best = null;
        double bestScore = -1;
        int i = 0;
        for (Shot s : shots) {
            if (!s.dark) {
                double score = s.crispness * (1.0 - 0.01 * i);
                if (score > bestScore) {
                    bestScore = score;
                    best = s;
                }
                i++;
            }
        }
        return best;
    }

    /** Copies a frame into {@code into}, or into a new one if that is null. */
    Frame load(Shot shot, Frame into) {
        Frame f = into != null ? into : new Frame(width, height);
        ByteBuffer in = shot.pixels.duplicate();
        in.position(0);
        in.get(f.y);
        boolean swap = exchanged != fault.equals("frames");
        in.get(swap ? f.cr : f.cb);
        in.get(swap ? f.cb : f.cr);
        return f;
    }

    /** How dark the scene was, 0 in daylight to 1 at night, by the light the camera needed. */
    float night() {
        if (exposureNs <= 0 || iso <= 0 || flash) {
            return 0f;
        }
        double t = Math.max(0, Math.min(1, (5.5 - brightness()) / 4.0));
        return (float) (t * t * (3 - 2 * t));
    }

    /** Whether it was lamp light rather than daylight, 0 to 1, by the light the camera needed. */
    float dim() {
        if (exposureNs <= 0 || iso <= 0 || flash) {
            return 0f;
        }
        return (float) Math.max(0, Math.min(1, (9 - brightness()) / 3));
    }

    /** Brightness of the scene as photographers count it: 15 in sunlight, 5 in a living room. */
    private double brightness() {
        double f = aperture > 0.5f ? aperture : 1.8;
        return Math.log(f * f * 1e9 / exposureNs * 100.0 / iso) / Math.log(2);
    }

    /** Coloured specks to expect in ordinary frames, by how far the sensor was turned up. */
    float specks() {
        return flash ? 0f : (float) Math.max(0, Math.min(1, Math.log(iso / 300.0) / Math.log(5)));
    }

    /** Frees one frame's memory as soon as it has been used. */
    void free(Shot shot) {
        release(shot);
    }

    void close() {
        if (raw != null) {
            raw.close();
            raw = null;
        }
        for (Shot s : shots) {
            release(s);
        }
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
