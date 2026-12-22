package io.github.bags156.rawdarkroom.camera;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.Face;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.RggbChannelVector;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Drives one camera through Camera2: preview into the renderer's surface, zoom, tap to focus and
 * expose, flash, and full-resolution burst capture. All camera work happens on its own thread;
 * callbacks arrive on the main thread, except {@link Callback#onBurst} and
 * {@link Callback#onJpeg}, which arrive on the camera thread so the photo can be handed straight
 * to the saver.
 *
 * <p>A photo is a burst: several frames at the exposure the viewfinder shows, then a few much
 * darker ones that keep the highlights. The photo engine merges them. Cameras that cannot supply
 * full-size uncompressed frames fall back to a single JPEG.
 */
public final class CameraController {

    public static final int FLASH_OFF = 0;
    public static final int FLASH_AUTO = 1;
    public static final int FLASH_ON = 2;

    /** 4:3 photos up to about 12.5 MP: the lenses' native binned size, cleanest per pixel. */
    private static final long MAX_PIXELS = 13_000_000L;
    private static final int MAX_PREVIEW_SIDE = 1920;
    /** A tapped focus point is held this long, then continuous focus resumes. */
    private static final long FOCUS_HOLD_MS = 8_000;
    /** The longest the shutter waits for the lens to stop hunting. */
    private static final long FOCUS_WAIT_MS = 500;
    /** Bursts stop here, so that nobody has to hold still for long. */
    private static final long BURST_NS = 900_000_000L;
    private static final long BURST_TIMEOUT_MS = 5_000;
    /** Nothing new for this long means that nothing more will come. */
    private static final long QUIET_MS = 1_000;
    /** The same once the camera has reported on every frame: only stragglers are missing. */
    private static final long STRAGGLER_MS = 300;
    private static final long LABEL_WAIT_MS = 600;
    /** How much darker the highlight frames are, and how many: some cameras need a frame or two. */
    private static final double DARKER = 6.0;
    private static final int DARK_FRAMES = 3;

    /** RAW frames larger than this take too long to develop. */
    private static final long MAX_RAW_PIXELS = 17_000_000L;
    private static final long RAW_BURST_NS = 1_300_000_000L;
    private static final long RAW_TIMEOUT_MS = 5_000;
    /** Ordinary frames taken along with the RAW ones, in case those cannot be used. */
    private static final int SPARE_FRAMES = 4;
    private static final double RAW_DARKER = 8.0;
    private static final int RAW_DARK_FRAMES = 2;
    private static final double RAW_LONGER = 4.0;
    /** Longest exposure that stabilised hands can hold at 1x. */
    private static final long LONGEST_NS = 125_000_000L;

    public interface Callback {
        /** The camera is streaming. Main thread. */
        void onOpened(Info info);

        /** The camera could not be opened or was lost. Main thread. */
        void onError(String message);

        /** A photo's frames. Camera thread; the receiver must close it. */
        void onBurst(Burst burst);

        /** A photo's JPEG bytes, from cameras without burst support. Camera thread. */
        void onJpeg(byte[] jpeg, long time);

        /** The lens in use changed (focal length in mm, physical camera id or null). Main thread. */
        void onLens(float focalMm, String physicalId);

        /** Something worth telling the user that does not stop the camera. Main thread. */
        void onNotice(String message);
    }

    /** What the open camera can do. */
    public static final class Info {
        public final String id;
        public final boolean front;
        public final int sensorOrientation;
        public final float zoomMin;
        public final float zoomMax;
        public final boolean flash;
        public final boolean tapToFocus;
        public final Size photoSize;
        public final Size previewSize;

        Info(String id, boolean front, int sensorOrientation, float zoomMin, float zoomMax,
                boolean flash, boolean tapToFocus, Size photoSize, Size previewSize) {
            this.id = id;
            this.front = front;
            this.sensorOrientation = sensorOrientation;
            this.zoomMin = zoomMin;
            this.zoomMax = zoomMax;
            this.flash = flash;
            this.tapToFocus = tapToFocus;
            this.photoSize = photoSize;
            this.previewSize = previewSize;
        }
    }

    private final Context context;
    private final CameraManager manager;
    private final Callback callback;
    private final HandlerThread thread;
    private final Handler camera;
    private final Handler main = new Handler(Looper.getMainLooper());

    // Owned by the camera thread.
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private Surface previewSurface;
    private CameraCharacteristics chars;
    private Info info;
    private CaptureRequest.Builder previewBuilder;
    private boolean zoomRatioSupported;
    private boolean continuousFocus;
    private float zoom = 1f;
    private int flash = FLASH_OFF;
    private MeteringRectangle[] regions;
    private long regionsSetAt;
    private int generation;

    // Capture with flash: wait for the pre-flash metering before taking the photo.
    private static final int IDLE = 0;
    private static final int WAITING_PRECAPTURE = 1;
    private static final int WAITING_DONE = 2;
    private static final int WAITING_FOCUS = 3;
    private int state = IDLE;
    private long precaptureStarted;
    private int pendingOrientation;

    // Burst capture.
    /** Ways to take photos, best first. */
    private static final int RAW_AND_FRAMES = 0;
    private static final int RAW_AND_JPEG = 1;
    private static final int FRAMES = 2;
    private static final int JPEG = 3;
    private int mode = JPEG;
    /** "camera:mode" combinations that this phone refused. */
    private final Set<String> refused = new HashSet<>();
    private Size frameSize;
    private Size jpegSize;
    private Size rawSize;
    private ImageReader rawReader;
    private Burst burst;
    private long burstStarted;
    /** When the last frame or report of this burst arrived. */
    private long news;
    /** The shutter was pressed again during a burst: take another when it is done. */
    private boolean again;
    private int againOrientation;

    // What the viewfinder's automatic exposure and focus last settled on.
    private long seenExposure;
    private int seenIso;
    private int seenBoost = 100;
    private long seenFrameTime;
    private int seenAe = -1;
    private int seenAf = -1;
    private float[][] seenFaces = {};

    private float lastFocal = -1f;
    private String lastPhysical;

    public CameraController(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.manager = context.getSystemService(CameraManager.class);
        this.callback = callback;
        thread = new HandlerThread("camera");
        thread.start();
        camera = new Handler(thread.getLooper());
    }

    public CameraManager manager() {
        return manager;
    }

    // ----------------------------------------------------------------------- Public controls

    /** Opens {@code cameraId} and streams into {@code texture}, closing any camera already open. */
    public void open(final String cameraId, final SurfaceTexture texture, final float startZoom) {
        camera.post(() -> {
            closeNow();
            generation++;
            zoom = startZoom;
            regions = null;
            openNow(cameraId, texture, generation);
        });
    }

    /**
     * Closes the camera and waits until it has gone. A photo being taken gets a moment to finish
     * first, so leaving the app right after pressing the shutter does not lose it.
     */
    public void close() {
        final CountDownLatch done = new CountDownLatch(1);
        final long deadline = SystemClock.uptimeMillis() + 900;
        camera.post(new Runnable() {
            @Override
            public void run() {
                again = false;
                if (burst != null && SystemClock.uptimeMillis() < deadline) {
                    camera.postDelayed(this, 40);
                    return;
                }
                generation++;
                closeNow();
                done.countDown();
            }
        });
        try {
            done.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void release() {
        close();
        thread.quitSafely();
    }

    public void setZoom(final float ratio) {
        camera.post(() -> {
            if (info == null) {
                return;
            }
            float z = Math.max(info.zoomMin, Math.min(info.zoomMax, ratio));
            if (Math.abs(z - zoom) < 0.001f) {
                return;
            }
            zoom = z;
            regions = null; // A tapped point means something else at another zoom.
            updatePreview();
        });
    }

    public void setFlash(final int mode) {
        camera.post(() -> {
            flash = mode;
            updatePreview();
        });
    }

    /**
     * Focuses and meters on a point of the preview.
     *
     * @param x 0..1 across the upright preview, as shown on screen
     * @param y 0..1 down the upright preview
     */
    public void focusAt(final float x, final float y) {
        camera.post(() -> {
            if (session == null || info == null || chars == null || previewBuilder == null) {
                return;
            }
            Rect active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (active == null) {
                return;
            }
            // Screen (upright, mirrored for selfies) to sensor coordinates.
            float sx = info.front ? 1f - x : x;
            float sy = y;
            float nx;
            float ny;
            switch (info.sensorOrientation) {
                case 90:
                    nx = sy;
                    ny = 1f - sx;
                    break;
                case 180:
                    nx = 1f - sx;
                    ny = 1f - sy;
                    break;
                case 270:
                    nx = 1f - sy;
                    ny = sx;
                    break;
                default:
                    nx = sx;
                    ny = sy;
                    break;
            }
            int w = Math.max(1, active.width() / 8);
            int h = Math.max(1, active.height() / 8);
            int cx = Math.round(nx * active.width());
            int cy = Math.round(ny * active.height());
            int left = Math.max(0, Math.min(active.width() - w, cx - w / 2));
            int top = Math.max(0, Math.min(active.height() - h, cy - h / 2));
            regions = new MeteringRectangle[] {
                new MeteringRectangle(left, top, w, h, MeteringRectangle.METERING_WEIGHT_MAX - 1)
            };
            regionsSetAt = SystemClock.uptimeMillis();
            updatePreview();
            if (info.tapToFocus) {
                try {
                    previewBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                    session.capture(previewBuilder.build(), null, camera);
                    previewBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
                } catch (CameraAccessException | RuntimeException ignored) {
                    // Focus stays as it was.
                }
            }
            final int gen = generation;
            camera.postDelayed(() -> {
                if (gen == generation && regions != null
                        && SystemClock.uptimeMillis() - regionsSetAt >= FOCUS_HOLD_MS - 50) {
                    regions = null;
                    updatePreview();
                }
            }, FOCUS_HOLD_MS);
        });
    }

    /**
     * Takes a photo. {@code deviceOrientation} is the phone's rotation in degrees (0, 90, 180,
     * 270) as an OrientationEventListener reports it.
     */
    public void capture(final int deviceOrientation) {
        camera.post(() -> {
            if (session == null || info == null) {
                return;
            }
            if (state != IDLE || burst != null) {
                again = true;
                againOrientation = deviceOrientation;
                return;
            }
            pendingOrientation = jpegOrientation(deviceOrientation);
            if (info.flash && (flash == FLASH_ON || (flash == FLASH_AUTO
                    && seenAe == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED))) {
                startPrecapture();
            } else if (isHunting()) {
                state = WAITING_FOCUS;
                precaptureStarted = SystemClock.uptimeMillis();
            } else {
                takePhoto(false);
            }
        });
    }

    private boolean isHunting() {
        return seenAf == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
                || seenAf == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN;
    }

    // --------------------------------------------------------------------- Opening, closing

    @SuppressLint("MissingPermission") // The activity only opens the camera once it is granted.
    private void openNow(String cameraId, SurfaceTexture texture, final int gen) {
        try {
            chars = manager.getCameraCharacteristics(cameraId);
        } catch (CameraAccessException | RuntimeException e) {
            fail("This camera is not available: " + e.getMessage());
            return;
        }
        final CameraCharacteristics c = chars;
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        Integer orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Range<Float> zoomRange = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        zoomRatioSupported = zoomRange != null;
        float zMin = 1f;
        float zMax;
        if (zoomRange != null) {
            zMin = zoomRange.getLower();
            zMax = zoomRange.getUpper();
        } else {
            Float digital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            zMax = digital == null ? 1f : digital;
        }
        Boolean flashAvailable = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        int[] afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        continuousFocus = contains(afModes, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        Integer maxAf = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        boolean tapFocus = maxAf != null && maxAf > 0
                && contains(afModes, CaptureRequest.CONTROL_AF_MODE_AUTO);

        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) {
            fail("This camera reports no output sizes.");
            return;
        }
        jpegSize = pick(map.getOutputSizes(ImageFormat.JPEG), MAX_PIXELS, Integer.MAX_VALUE);
        Size preview = pick(map.getOutputSizes(SurfaceTexture.class), Long.MAX_VALUE, MAX_PREVIEW_SIDE);
        if (jpegSize == null || preview == null) {
            fail("This camera reports no usable sizes.");
            return;
        }
        frameSize = pick(map.getOutputSizes(ImageFormat.YUV_420_888), MAX_PIXELS, Integer.MAX_VALUE);
        if (frameSize != null && ((frameSize.getWidth() & 1) != 0 || (frameSize.getHeight() & 1) != 0
                || area(frameSize) < area(jpegSize) * 7 / 10)) {
            frameSize = null;
        }
        rawSize = rawSize(c, map);
        // Much smaller RAW frames than photos are binned ones, for previews.
        if (rawSize != null && area(rawSize) < area(jpegSize) * 6 / 10) {
            rawSize = null;
        }
        if (rawSize == null) {
            RawPolicy.note(context, cameraId, "offers no RAW");
        }
        if (rawSize != null && !RawPolicy.allows(context, cameraId)) {
            rawSize = null;
        }
        mode = nextMode(cameraId, RAW_AND_FRAMES);
        Size photo = photoSize();
        zoom = Math.max(zMin, Math.min(zMax, zoom));
        info = new Info(cameraId, facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT,
                orientation == null ? 90 : orientation, zMin, zMax,
                flashAvailable != null && flashAvailable, tapFocus, photo, preview);

        texture.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
        previewSurface = new Surface(texture);
        openReader();

        try {
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    if (gen != generation) {
                        d.close();
                        return;
                    }
                    device = d;
                    createSession(gen);
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    d.close();
                    if (d == device) {
                        device = null;
                        fail("Another app is using the camera.");
                    }
                }

                @Override
                public void onError(CameraDevice d, int error) {
                    d.close();
                    if (d == device && burst != null && burst.raw != null) {
                        RawPolicy.failed(context, burst.raw.lens, "the camera stopped", true);
                    }
                    if (d == device || device == null) {
                        device = null;
                        fail("The camera stopped (error " + error + "). Try again.");
                    }
                }
            }, camera);
        } catch (CameraAccessException | RuntimeException e) {
            fail("The camera could not be opened: " + e.getMessage());
        }
    }

    private static long area(Size s) {
        return (long) s.getWidth() * s.getHeight();
    }

    /** The largest RAW size, if this camera has RAW frames of a kind the photo engine knows. */
    private static Size rawSize(CameraCharacteristics c, StreamConfigurationMap map) {
        int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        Integer cfa = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        Size[] sizes = map.getOutputSizes(ImageFormat.RAW_SENSOR);
        if (!contains(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                || !contains(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                || sizes == null || (cfa != null && cfa > 3)) {
            return null;
        }
        Size best = null;
        for (Size s : sizes) {
            if (area(s) <= MAX_RAW_PIXELS && (best == null || area(s) > area(best))) {
                best = s;
            }
        }
        return best;
    }

    private boolean hasRaw() {
        return mode == RAW_AND_FRAMES || mode == RAW_AND_JPEG;
    }

    private boolean hasFrames() {
        return mode == RAW_AND_FRAMES || mode == FRAMES;
    }

    /** The best way from {@code from} on that this camera has not refused. */
    private int nextMode(String id, int from) {
        for (int m = from; m < JPEG; m++) {
            boolean raw = m != FRAMES;
            boolean frames = m != RAW_AND_JPEG;
            if ((!raw || rawSize != null) && (!frames || frameSize != null)
                    && !refused.contains(id + ":" + m)) {
                return m;
            }
        }
        return JPEG;
    }

    private Size photoSize() {
        return hasFrames() ? frameSize : jpegSize;
    }

    private void openReader() {
        Size size = photoSize();
        if (hasFrames()) {
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                    ImageFormat.YUV_420_888, 5);
            reader.setOnImageAvailableListener(this::onBurstImage, camera);
        } else {
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.JPEG, 3);
            reader.setOnImageAvailableListener(this::onJpegImage, camera);
        }
        if (hasRaw()) {
            rawReader = ImageReader.newInstance(rawSize.getWidth(), rawSize.getHeight(),
                    ImageFormat.RAW_SENSOR, 6);
            rawReader.setOnImageAvailableListener(this::onRawImage, camera);
        }
    }

    private void closeReaders() {
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (rawReader != null) {
            rawReader.close();
            rawReader = null;
        }
    }

    private void onRawImage(ImageReader r) {
        try (Image image = r.acquireNextImage()) {
            if (image == null || burst == null || burst.raw == null) {
                return;
            }
            news = SystemClock.uptimeMillis();
            try {
                burst.raw.add(image);
            } catch (ErrnoException | RuntimeException e) {
                burst.raw.expected--;
                burst.raw.problem = "RAW frame not stored: " + e.getMessage();
            }
        } catch (RuntimeException ignored) {
            // The reader is closing.
        }
        checkBurst();
    }

    private void onJpegImage(ImageReader r) {
        try (Image image = r.acquireNextImage()) {
            if (image == null) {
                return;
            }
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            if (burst != null) {
                burst.jpeg = bytes; // Taken along with RAW frames.
                checkBurst();
                return;
            }
            callback.onJpeg(bytes, System.currentTimeMillis());
        } catch (RuntimeException ignored) {
            // A dropped photo; the shutter stays usable.
        }
    }

    private void onBurstImage(ImageReader r) {
        try (Image image = r.acquireNextImage()) {
            if (image == null || burst == null) {
                return;
            }
            news = SystemClock.uptimeMillis();
            try {
                burst.add(image);
            } catch (ErrnoException | RuntimeException e) {
                burst.expected--;
            }
        } catch (RuntimeException ignored) {
            // The reader is closing.
        }
        checkBurst();
    }

    /** This camera cannot stream all that next to the viewfinder: ask for less. */
    private boolean askForLess(int gen) {
        if (mode == JPEG || device == null || info == null || gen != generation) {
            return false;
        }
        refused.add(info.id + ":" + mode);
        if (hasRaw()) {
            RawPolicy.note(context, info.id, mode == RAW_AND_FRAMES
                    ? "RAW next to full-size frames refused" : "RAW next to photos refused");
        }
        mode = nextMode(info.id, mode + 1);
        closeReaders();
        openReader();
        info = new Info(info.id, info.front, info.sensorOrientation, info.zoomMin, info.zoomMax,
                info.flash, info.tapToFocus, photoSize(), info.previewSize);
        createSession(gen);
        return true;
    }

    /** Whether the phone promises that this works. Trying what does not can stop the camera. */
    private boolean isPromised(SessionConfiguration config) {
        if (!hasRaw()) {
            return true;
        }
        try {
            return device.isSessionConfigurationSupported(config);
        } catch (CameraAccessException | RuntimeException e) {
            // The phone does not answer; Android itself promises these two.
            Integer level = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
            return mode == RAW_AND_JPEG
                    || (level != null && level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3);
        }
    }

    private void createSession(final int gen) {
        List<OutputConfiguration> outputs = new ArrayList<>();
        outputs.add(new OutputConfiguration(previewSurface));
        outputs.add(new OutputConfiguration(reader.getSurface()));
        if (rawReader != null) {
            outputs.add(new OutputConfiguration(rawReader.getSurface()));
        }
        SessionConfiguration config = new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                outputs, camera::post, new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession s) {
                        if (gen != generation || device == null) {
                            s.close();
                            return;
                        }
                        session = s;
                        try {
                            previewBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                            previewBuilder.addTarget(previewSurface);
                        } catch (CameraAccessException | RuntimeException e) {
                            fail("The camera preview could not start: " + e.getMessage());
                            return;
                        }
                        updatePreview();
                        final Info opened = info;
                        main.post(() -> callback.onOpened(opened));
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession s) {
                        if (!askForLess(gen)) {
                            fail("The camera could not be set up.");
                        }
                    }
                });
        try {
            if (!isPromised(config)) {
                askForLess(gen);
                return;
            }
            device.createCaptureSession(config);
        } catch (CameraAccessException | RuntimeException e) {
            if (!askForLess(gen)) {
                fail("The camera could not be set up: " + e.getMessage());
            }
        }
    }

    private void closeNow() {
        state = IDLE;
        if (burst != null) {
            deliverBurst(); // Whatever has arrived is still a photo.
        }
        seenExposure = 0;
        seenIso = 0;
        seenAe = -1;
        seenAf = -1;
        seenFaces = new float[0][];
        if (session != null) {
            try {
                session.close();
            } catch (RuntimeException ignored) {
                // Already gone.
            }
            session = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        closeReaders();
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
        }
        previewBuilder = null;
        info = null;
        lastFocal = -1f;
        lastPhysical = null;
    }

    private void fail(final String message) {
        closeNow();
        main.post(() -> callback.onError(message));
    }

    // ------------------------------------------------------------------------------ Requests

    /** Settings shared by the preview and the photo: zoom, focus, exposure, flash. */
    private void applyCommon(CaptureRequest.Builder b, boolean still) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        if (zoomRatioSupported) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
        } else {
            b.set(CaptureRequest.SCALER_CROP_REGION, cropFor(zoom));
        }
        if (regions != null && info.tapToFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AF_REGIONS, regions);
        } else if (continuousFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        }
        Integer maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
        if (regions != null && maxAe != null && maxAe > 0) {
            b.set(CaptureRequest.CONTROL_AE_REGIONS, regions);
        }
        if (info.flash && flash == FLASH_AUTO) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
        } else if (info.flash && flash == FLASH_ON) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        }
        int[] faceModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
        if (contains(faceModes, CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE)) {
            b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                    CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE);
        }
        if (still) {
            int[] nr = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            if (contains(nr, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
            }
            int[] edge = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
            if (contains(edge, CaptureRequest.EDGE_MODE_HIGH_QUALITY)) {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY);
            }
        }
    }

    private Rect cropFor(float z) {
        Rect active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active == null) {
            return new Rect();
        }
        int w = Math.round(active.width() / Math.max(1f, z));
        int h = Math.round(active.height() / Math.max(1f, z));
        int left = (active.width() - w) / 2;
        int top = (active.height() - h) / 2;
        return new Rect(left, top, left + w, top + h);
    }

    private void updatePreview() {
        if (session == null || previewBuilder == null) {
            return;
        }
        applyCommon(previewBuilder, false);
        try {
            session.setRepeatingRequest(previewBuilder.build(), previewCallback, camera);
        } catch (CameraAccessException | RuntimeException e) {
            // The session is closing; a new one will start the preview again.
        }
    }

    private final CameraCaptureSession.CaptureCallback previewCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request,
                        TotalCaptureResult result) {
                    onPreviewResult(result);
                }
            };

    private void onPreviewResult(CaptureResult result) {
        Float focal = result.get(CaptureResult.LENS_FOCAL_LENGTH);
        String physical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
        if (focal != null && (Math.abs(focal - lastFocal) > 0.01f
                || (physical != null && !physical.equals(lastPhysical)))) {
            lastFocal = focal;
            lastPhysical = physical;
            final float f = focal;
            final String p = physical;
            main.post(() -> callback.onLens(f, p));
        }
        Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
        Integer af = result.get(CaptureResult.CONTROL_AF_STATE);
        Long exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
        Integer boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
        Long frameTime = result.get(CaptureResult.SENSOR_FRAME_DURATION);
        seenAe = ae == null ? -1 : ae;
        seenAf = af == null ? -1 : af;
        seenExposure = exposure == null ? 0 : exposure;
        seenIso = iso == null ? 0 : iso;
        seenBoost = boost == null ? 100 : boost;
        seenFrameTime = frameTime == null ? 0 : frameTime;
        seenFaces = faces(result);
        if (state == IDLE) {
            return;
        }
        if (state == WAITING_FOCUS) {
            if (!isHunting() || SystemClock.uptimeMillis() - precaptureStarted > FOCUS_WAIT_MS) {
                takePhoto(false);
            }
            return;
        }
        boolean timedOut = SystemClock.uptimeMillis() - precaptureStarted > 1500;
        if (state == WAITING_PRECAPTURE) {
            if (ae == null || timedOut) {
                takePhoto(true);
            } else if (ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE
                    || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                    || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED) {
                state = WAITING_DONE;
            }
        } else if (state == WAITING_DONE) {
            if (ae == null || ae != CaptureResult.CONTROL_AE_STATE_PRECAPTURE || timedOut) {
                takePhoto(true);
            }
        }
    }

    /** Faces the camera sees, as shares of the visible frame. */
    private float[][] faces(CaptureResult result) {
        Face[] found = result.get(CaptureResult.STATISTICS_FACES);
        Rect frame = zoomRatioSupported
                ? chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                : result.get(CaptureResult.SCALER_CROP_REGION);
        if (found == null || found.length == 0 || frame == null || frame.isEmpty()) {
            return new float[0][];
        }
        List<float[]> list = new ArrayList<>();
        for (Face f : found) {
            Rect b = f.getBounds();
            if (b == null || f.getScore() < 30) {
                continue;
            }
            float left = zoomRatioSupported ? 0 : frame.left;
            float top = zoomRatioSupported ? 0 : frame.top;
            list.add(new float[] {(b.left - left) / frame.width(), (b.top - top) / frame.height(),
                    (b.right - left) / frame.width(), (b.bottom - top) / frame.height()});
        }
        return list.toArray(new float[0][]);
    }

    private void startPrecapture() {
        try {
            applyCommon(previewBuilder, false);
            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            state = WAITING_PRECAPTURE;
            precaptureStarted = SystemClock.uptimeMillis();
            session.capture(previewBuilder.build(), previewCallback, camera);
            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
        } catch (CameraAccessException | RuntimeException e) {
            takePhoto(true);
        }
    }

    // --------------------------------------------------------------------------------- Burst

    /** @param withFlash one frame lit by the flash, instead of a burst */
    private void takePhoto(boolean withFlash) {
        state = IDLE;
        int raws = withFlash ? 0 : rawFrames();
        if (raws > 0) {
            captureRaw(raws);
        } else if (hasFrames()) {
            captureBurst(withFlash);
        } else {
            captureStill();
        }
    }

    /** More frames in dimmer light, where there is more noise to average away. */
    private int normalFrames() {
        double gain = seenIso * (seenBoost / 100.0);
        int n = gain <= 0 ? 6 : (gain <= 125 ? 5 : (gain <= 500 ? 7 : (gain <= 2000 ? 9 : 12)));
        long each = Math.max(33_000_000L, Math.max(seenExposure, seenFrameTime));
        return (int) Math.min(n, Math.max(3, BURST_NS / each));
    }

    private Burst newBurst(boolean withFlash) {
        Burst b = new Burst(info.photoSize.getWidth(), info.photoSize.getHeight(),
                pendingOrientation, System.currentTimeMillis());
        b.cameraId = info.id;
        b.lens = RawPolicy.lens(info.id, lastPhysical);
        burstStarted = SystemClock.uptimeMillis();
        b.zoom = zoom;
        b.flash = withFlash;
        b.exposureNs = seenExposure;
        b.iso = Math.round(seenIso * (seenBoost / 100f));
        b.faces = seenFaces;
        return b;
    }

    private void captureBurst(boolean withFlash) {
        if (session == null || device == null || reader == null) {
            return;
        }
        final Burst b = newBurst(withFlash);
        try {
            List<CaptureRequest> requests = new ArrayList<>();
            int normal = withFlash ? 1 : normalFrames();
            for (int i = 0; i < normal; i++) {
                CaptureRequest.Builder r = frameRequest(normal == 1);
                r.addTarget(reader.getSurface());
                // The viewfinder keeps moving during the burst.
                r.addTarget(previewSurface);
                if (!withFlash) {
                    asSeen(r);
                }
                r.setTag(Burst.Tag.frame(Burst.NORMAL));
                requests.add(r.build());
            }
            if (!withFlash) {
                double light = (double) seenExposure * seenIso * (seenBoost / 100.0) / DARKER;
                for (int i = 0; i < DARK_FRAMES; i++) {
                    CaptureRequest.Builder r = frameRequest(false);
                    r.addTarget(reader.getSurface());
                    if (!expose(r, light, seenExposure, 100)) {
                        break;
                    }
                    r.setTag(Burst.Tag.frame(Burst.DARK));
                    requests.add(r.build());
                }
            }
            b.expected = requests.size();
            send(b, requests, BURST_TIMEOUT_MS);
        } catch (CameraAccessException | RuntimeException e) {
            abandon(b, e);
        }
    }

    private void send(final Burst b, List<CaptureRequest> requests, long timeout)
            throws CameraAccessException {
        burst = b;
        news = SystemClock.uptimeMillis();
        session.captureBurst(requests, burstCallback, camera);
        camera.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (burst != b) {
                    return;
                }
                long now = SystemClock.uptimeMillis();
                boolean allReported = b.raw != null && b.raw.reported >= b.raw.asked
                        && b.photos() >= b.expected;
                boolean begun = b.photos() > 0 || (b.raw != null && b.raw.reported > 0);
                long quiet = allReported ? STRAGGLER_MS : (begun ? QUIET_MS : 2 * QUIET_MS);
                if (now - news > quiet || now - burstStarted > timeout) {
                    deliverBurst(); // Late frames are not worth waiting for.
                } else {
                    camera.postDelayed(this, 50);
                }
            }
        }, 50);
    }

    private void abandon(Burst b, Exception e) {
        burst = null;
        b.close();
        main.post(() -> callback.onNotice("The photo could not be taken: " + e.getMessage()));
    }

    /**
     * How many normally exposed RAW frames to take now, 0 for none. More in dimmer light, where
     * there is more noise to average away, and never more than fits in memory next to the photos
     * still being developed.
     */
    private int rawFrames() {
        if (!hasRaw() || rawReader == null || seenExposure <= 0 || seenIso <= 0
                || !RawPolicy.allows(context, RawPolicy.lens(info.id, lastPhysical))) {
            return 0;
        }
        // Beyond ten, waiting costs more than another frame adds; the night network does the rest.
        int n = seenIso <= 125 ? 6 : (seenIso <= 500 ? 8 : 10);
        long each = Math.max(33_000_000L, Math.max(seenExposure, seenFrameTime));
        n = (int) Math.min(n, Math.max(4, RAW_BURST_NS / each));
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        long spare = memory.availMem - memory.threshold - 700_000_000L;
        long room = spare / RawBurst.bytes(rawSize) - RAW_DARK_FRAMES - longFrames();
        if (room < 4) {
            RawPolicy.note(context, info.id, "too little memory ("
                    + (memory.availMem >> 20) + " MB free)");
            return 0;
        }
        return (int) Math.min(n, room);
    }

    private int longFrames() {
        return 2;
    }

    /** RAW frames in three exposures, with a few ordinary ones of the same moment alongside. */
    private void captureRaw(int normal) {
        if (session == null || device == null || reader == null || rawReader == null) {
            return;
        }
        final Burst b = newBurst(false);
        b.raw = new RawBurst(info.id, chars, rawSize);
        b.raw.lens = b.lens;
        try {
            List<CaptureRequest> requests = new ArrayList<>();
            int spares = hasFrames() ? SPARE_FRAMES : 1;
            for (int i = 0; i < normal; i++) {
                CaptureRequest.Builder r = rawRequest(i < spares);
                r.addTarget(previewSurface);
                asSeen(r);
                r.setTag(new Burst.Tag(Burst.NORMAL, i < spares, true));
                requests.add(r.build());
                b.expected += i < spares ? 1 : 0;
            }
            double light = (double) seenExposure * seenIso;
            for (int i = 0; i < RAW_DARK_FRAMES; i++) {
                boolean spare = i == 0 && hasFrames();
                CaptureRequest.Builder r = rawRequest(spare);
                if (expose(r, light / RAW_DARKER, seenExposure, seenBoost)) {
                    r.setTag(new Burst.Tag(Burst.DARK, spare, true));
                    requests.add(r.build());
                    b.expected += spare ? 1 : 0;
                }
            }
            // Longer frames gather more light for the shadows, as long as hands can hold still.
            long time = (long) Math.min(seenExposure * RAW_LONGER, LONGEST_NS / Math.max(1f, zoom));
            for (int i = 0; i < longFrames() && time >= 1.5 * seenExposure; i++) {
                CaptureRequest.Builder r = rawRequest(false);
                if (expose(r, (double) time * seenIso, time, seenBoost)) {
                    r.setTag(new Burst.Tag(Burst.LONG, false, true));
                    requests.add(r.build());
                }
            }
            b.raw.expected = requests.size();
            b.raw.asked = requests.size();
            send(b, requests, RAW_TIMEOUT_MS);
        } catch (CameraAccessException | RuntimeException e) {
            RawPolicy.failed(context, b.raw.lens, "not accepted: " + e.getMessage(), false);
            abandon(b, e);
        }
    }

    private CaptureRequest.Builder rawRequest(boolean spare) throws CameraAccessException {
        CaptureRequest.Builder r = frameRequest(false);
        r.addTarget(rawReader.getSurface());
        if (spare) {
            r.addTarget(reader.getSurface());
            if (!hasFrames()) {
                r.set(CaptureRequest.JPEG_ORIENTATION, 0); // Turned later, like the RAW.
                r.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
            }
        }
        int[] maps = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES);
        if (contains(maps, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)) {
            r.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON);
        }
        return r;
    }

    private void asSeen(CaptureRequest.Builder r) {
        r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        r.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        lockExposure(r);
    }

    /**
     * A full-size frame with as little of the phone's own processing as possible: its noise
     * smoothing and sharpening would only get in the way of merging, and cannot be undone.
     */
    private CaptureRequest.Builder frameRequest(boolean alone) throws CameraAccessException {
        CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
        applyCommon(b, false);
        int[] nr = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
        int[] edge = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
        if (alone && contains(nr, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
        } else if (contains(nr, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
        } else if (contains(nr, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        }
        if (contains(edge, CaptureRequest.EDGE_MODE_OFF)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
        } else if (contains(edge, CaptureRequest.EDGE_MODE_FAST)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
        }
        int[] corners = chars.get(CameraCharacteristics.SHADING_AVAILABLE_MODES);
        if (contains(corners, CaptureRequest.SHADING_MODE_HIGH_QUALITY)) {
            // The RAW frames are checked against these, so their corners must be right.
            b.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY);
        }
        int[] tone = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);
        if (contains(tone, CaptureRequest.TONEMAP_MODE_FAST)) {
            // The same curve as the viewfinder, so the photo is as bright as it looked.
            b.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST);
        }
        int[] ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        if (contains(ois, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
        }
        b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false);
        return b;
    }

    /** Every normal frame gets the exposure and white balance the viewfinder has now. */
    private void lockExposure(CaptureRequest.Builder b) {
        if (Boolean.TRUE.equals(chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE))) {
            b.set(CaptureRequest.CONTROL_AE_LOCK, true);
        }
        if (Boolean.TRUE.equals(chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE))) {
            b.set(CaptureRequest.CONTROL_AWB_LOCK, true);
        }
    }

    /**
     * Sets an exposure by hand. Lower sensitivity comes before a shorter time, because that keeps
     * more light and so less noise.
     *
     * @param light time in nanoseconds times ISO
     * @param longest the longest time to use
     * @param boost what the camera should add after the sensor, 100 for nothing
     * @return false if this camera does not allow it
     */
    private boolean expose(CaptureRequest.Builder b, double light, long longest, int boost) {
        int[] caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        Range<Integer> isos = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        Range<Long> times = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        if (!contains(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                || isos == null || times == null || seenExposure <= 0 || seenIso <= 0) {
            return false;
        }
        lockExposure(b);
        int iso = isos.clamp((int) Math.round(light / longest));
        long time = times.clamp((long) (light / iso));
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
        b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, time);
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(33_333_333L, Math.max(time, seenFrameTime)));
        Range<Integer> boosts = chars.get(
                CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE);
        if (boosts != null) {
            b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, boosts.clamp(boost));
        }
        return true;
    }

    private final CameraCaptureSession.CaptureCallback burstCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureStarted(CameraCaptureSession s, CaptureRequest request,
                        long timestamp, long frameNumber) {
                    if (burst != null && Burst.Tag.of(request).photo) {
                        burst.kinds.put(timestamp, Burst.Tag.of(request).kind);
                        checkBurst();
                    }
                }

                @Override
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request,
                        TotalCaptureResult result) {
                    if (burst == null) {
                        return;
                    }
                    Burst.Tag tag = Burst.Tag.of(request);
                    Long at = result.get(CaptureResult.SENSOR_TIMESTAMP);
                    news = SystemClock.uptimeMillis();
                    if (burst.raw != null && tag.raw) {
                        burst.raw.reported++;
                        if (at != null) {
                            burst.raw.results.put(at, result);
                        }
                    }
                    if (!Burst.NORMAL.equals(tag.kind)) {
                        checkBurst();
                        return;
                    }
                    Long time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                    Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
                    Integer boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
                    RggbChannelVector gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS);
                    if (gains != null && gains.getRed() > 0.1f && gains.getBlue() > 0.1f
                            && gains.getRed() + gains.getBlue() > 2.1f) {
                        burst.whiteBalance = gains.getRed() / gains.getBlue();
                    }
                    Float focal = result.get(CaptureResult.LENS_FOCAL_LENGTH);
                    Float aperture = result.get(CaptureResult.LENS_APERTURE);
                    burst.exposureNs = time == null ? burst.exposureNs : time;
                    burst.iso = iso == null ? burst.iso
                            : Math.round(iso * (boost == null ? 1f : boost / 100f));
                    burst.focal = focal == null ? 0f : focal;
                    burst.aperture = aperture == null ? 0f : aperture;
                    checkBurst();
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) {
                    if (burst != null) {
                        Burst.Tag tag = Burst.Tag.of(r);
                        burst.expected -= tag.photo ? 1 : 0;
                        if (burst.raw != null && tag.raw) {
                            burst.raw.expected--;
                            burst.raw.reported++;
                        }
                        checkBurst();
                    }
                }

                @Override
                public void onCaptureBufferLost(CameraCaptureSession s, CaptureRequest request,
                        Surface target, long frameNumber) {
                    if (burst != null && reader != null && target.equals(reader.getSurface())) {
                        burst.expected--;
                        checkBurst();
                    } else if (burst != null && burst.raw != null && rawReader != null
                            && target.equals(rawReader.getSurface())) {
                        burst.raw.expected--;
                        checkBurst();
                    }
                }
            };

    private void checkBurst() {
        final Burst b = burst;
        if (b == null || b.photos() < b.expected || (b.raw != null && !b.raw.isComplete())) {
            return;
        }
        if (b.isLabelled()) {
            deliverBurst();
        } else if (!b.waiting) {
            // The pictures can overtake the notes on which is which. Give those a moment.
            b.waiting = true;
            camera.postDelayed(() -> {
                if (burst == b) {
                    deliverBurst();
                }
            }, LABEL_WAIT_MS);
        }
    }

    private void deliverBurst() {
        Burst b = burst;
        burst = null;
        b.took = SystemClock.uptimeMillis() - burstStarted;
        b.settle();
        if (b.normalCount() > 0 || b.jpeg != null) {
            callback.onBurst(b);
        } else {
            b.close();
            main.post(() -> callback.onNotice("The photo could not be taken. Try again."));
        }
        if (again && session != null) {
            again = false;
            capture(againOrientation);
        }
    }

    // --------------------------------------------------------------------- Single JPEG photos

    private void captureStill() {
        state = IDLE;
        if (session == null || device == null) {
            return;
        }
        try {
            CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            b.addTarget(previewSurface);
            applyCommon(b, true);
            b.set(CaptureRequest.JPEG_ORIENTATION, pendingOrientation);
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
            session.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) {
                    main.post(() -> callback.onNotice("The photo could not be taken. Try again."));
                }
            }, camera);
        } catch (CameraAccessException | RuntimeException e) {
            main.post(() -> callback.onNotice("The photo could not be taken: " + e.getMessage()));
        }
        again = false;
    }

    // -------------------------------------------------------------------------------- Helpers

    private int jpegOrientation(int deviceOrientation) {
        if (deviceOrientation < 0) {
            deviceOrientation = 0;
        }
        int rounded = ((deviceOrientation + 45) / 90 * 90) % 360;
        if (info.front) {
            rounded = -rounded;
        }
        return (info.sensorOrientation + rounded + 360) % 360;
    }

    /** The largest 4:3 size within the limits, or the largest size at all if none is 4:3. */
    private static Size pick(Size[] sizes, long maxPixels, int maxSide) {
        if (sizes == null || sizes.length == 0) {
            return null;
        }
        Size best = null;
        Size anyBest = null;
        for (Size s : sizes) {
            long px = (long) s.getWidth() * s.getHeight();
            if (px > maxPixels || Math.max(s.getWidth(), s.getHeight()) > maxSide) {
                continue;
            }
            if (anyBest == null || px > (long) anyBest.getWidth() * anyBest.getHeight()) {
                anyBest = s;
            }
            float ratio = Math.max(s.getWidth(), s.getHeight())
                    / (float) Math.min(s.getWidth(), s.getHeight());
            if (Math.abs(ratio - 4f / 3f) < 0.01f
                    && (best == null || px > (long) best.getWidth() * best.getHeight())) {
                best = s;
            }
        }
        if (best != null) {
            return best;
        }
        return anyBest != null ? anyBest : sizes[0];
    }

    private static boolean contains(int[] values, int value) {
        if (values == null) {
            return false;
        }
        for (int v : values) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }
}
