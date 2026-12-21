package io.github.bags156.rawdarkroom.camera;

import android.annotation.SuppressLint;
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
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Drives one camera through Camera2: preview into the renderer's surface, zoom, tap to focus and
 * expose, flash, and full-resolution JPEG capture. All camera work happens on its own thread;
 * callbacks arrive on the main thread, except {@link Callback#onJpeg}, which arrives on the
 * camera thread so the bytes can be handed straight to the saver.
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

    public interface Callback {
        /** The camera is streaming. Main thread. */
        void onOpened(Info info);

        /** The camera could not be opened or was lost. Main thread. */
        void onError(String message);

        /** A photo's JPEG bytes. Camera thread. */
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
    private int state = IDLE;
    private long precaptureStarted;
    private int pendingOrientation;

    private float lastFocal = -1f;
    private String lastPhysical;

    public CameraController(Context context, Callback callback) {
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

    /** Closes the camera and waits (briefly) until it has gone. */
    public void close() {
        final CountDownLatch done = new CountDownLatch(1);
        camera.post(() -> {
            generation++;
            closeNow();
            done.countDown();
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
            if (session == null || info == null || state != IDLE) {
                return;
            }
            pendingOrientation = jpegOrientation(deviceOrientation);
            if (flash != FLASH_OFF && info.flash) {
                startPrecapture();
            } else {
                captureStill();
            }
        });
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
        Size photo = pick(map.getOutputSizes(ImageFormat.JPEG), MAX_PIXELS, Integer.MAX_VALUE);
        Size preview = pick(map.getOutputSizes(SurfaceTexture.class), Long.MAX_VALUE, MAX_PREVIEW_SIDE);
        if (photo == null || preview == null) {
            fail("This camera reports no usable sizes.");
            return;
        }
        zoom = Math.max(zMin, Math.min(zMax, zoom));
        info = new Info(cameraId, facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT,
                orientation == null ? 90 : orientation, zMin, zMax,
                flashAvailable != null && flashAvailable, tapFocus, photo, preview);

        texture.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
        previewSurface = new Surface(texture);
        reader = ImageReader.newInstance(photo.getWidth(), photo.getHeight(), ImageFormat.JPEG, 3);
        reader.setOnImageAvailableListener(r -> {
            try (Image image = r.acquireNextImage()) {
                if (image == null) {
                    return;
                }
                ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                byte[] bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
                callback.onJpeg(bytes, System.currentTimeMillis());
            } catch (RuntimeException ignored) {
                // A dropped photo; the shutter stays usable.
            }
        }, camera);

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

    private void createSession(final int gen) {
        List<OutputConfiguration> outputs = new ArrayList<>();
        outputs.add(new OutputConfiguration(previewSurface));
        outputs.add(new OutputConfiguration(reader.getSurface()));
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
                        fail("The camera could not be set up.");
                    }
                });
        try {
            device.createCaptureSession(config);
        } catch (CameraAccessException | RuntimeException e) {
            fail("The camera could not be set up: " + e.getMessage());
        }
    }

    private void closeNow() {
        state = IDLE;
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
        if (reader != null) {
            reader.close();
            reader = null;
        }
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
        if (state == IDLE) {
            return;
        }
        Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
        boolean timedOut = SystemClock.uptimeMillis() - precaptureStarted > 1500;
        if (state == WAITING_PRECAPTURE) {
            if (ae == null || timedOut) {
                captureStill();
            } else if (ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE
                    || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                    || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED) {
                state = WAITING_DONE;
            }
        } else if (state == WAITING_DONE) {
            if (ae == null || ae != CaptureResult.CONTROL_AE_STATE_PRECAPTURE || timedOut) {
                captureStill();
            }
        }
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
            captureStill();
        }
    }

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
