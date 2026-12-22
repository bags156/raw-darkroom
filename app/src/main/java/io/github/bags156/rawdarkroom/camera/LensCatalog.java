package io.github.bags156.rawdarkroom.camera;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.util.Range;
import android.util.SizeF;

import io.github.bags156.rawdarkroom.core.ZoomPlan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What the phone lets this app use: every camera Android lists, with its lens, and the zoom stops
 * (0.6, 1, 2, 3.5…) that the camera screen offers.
 */
public final class LensCatalog {

    /** One camera Android lets the app open (or one hidden behind a multi-camera). */
    public static final class Cam {
        public final String id;
        public final boolean front;
        public final boolean listed;
        public final boolean logical;
        public final Set<String> physicalIds;
        /** Shortest focal length, in mm. */
        public final float focal;
        /** 35 mm equivalent focal length, or 0 if the sensor size is unknown. */
        public final float equivalent;
        public final float zoomMin;
        public final float zoomMax;

        Cam(String id, CameraCharacteristics c, boolean listed) {
            this.id = id;
            this.listed = listed;
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            front = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;
            int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            boolean multi = false;
            if (caps != null) {
                for (int cap : caps) {
                    if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                        multi = true;
                    }
                }
            }
            logical = multi;
            physicalIds = multi ? c.getPhysicalCameraIds() : Collections.<String>emptySet();
            float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            float f = 0f;
            if (focals != null && focals.length > 0) {
                f = focals[0];
                for (float v : focals) {
                    f = Math.min(f, v);
                }
            }
            focal = f;
            SizeF sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (sensor != null && f > 0f) {
                double diagonal = Math.hypot(sensor.getWidth(), sensor.getHeight());
                equivalent = diagonal > 0 ? (float) (f * 43.27 / diagonal) : 0f;
            } else {
                equivalent = 0f;
            }
            Range<Float> zoom = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (zoom != null) {
                zoomMin = zoom.getLower();
                zoomMax = zoom.getUpper();
            } else {
                Float digital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                zoomMin = 1f;
                zoomMax = digital == null ? 1f : digital;
            }
        }
    }

    /** A zoom button on the camera screen: which camera, at which zoom ratio. */
    public static final class Stop {
        public final String cameraId;
        public final float zoom;
        /** How the stop compares with the main lens: 0.6, 1, 2, 3.5. */
        public final float factor;

        Stop(String cameraId, float zoom, float factor) {
            this.cameraId = cameraId;
            this.zoom = zoom;
            this.factor = factor;
        }

        public String label(boolean selected) {
            String n = Math.abs(factor - Math.round(factor)) < 0.05f
                    ? Integer.toString(Math.round(factor))
                    : String.format(Locale.US, "%.1f", factor);
            return selected ? n + "×" : n;
        }
    }

    public final List<Cam> cams = new ArrayList<>();
    /** Ids Android reported as unopenable or missing, for the lens test. */
    public final List<String> problems = new ArrayList<>();
    public Cam mainBack;
    public Cam mainFront;
    public final List<Stop> backStops = new ArrayList<>();
    /** Which back camera serves which zoom. */
    public ZoomPlan plan = new ZoomPlan();
    private final Set<String> refused = new LinkedHashSet<>();

    private LensCatalog() {
    }

    /**
     * @param probeHidden also try ids that are not listed (some phones open lenses they do not
     *                    advertise); slower, for the lens test
     */
    public static LensCatalog load(CameraManager manager, boolean probeHidden) {
        LensCatalog cat = new LensCatalog();
        Set<String> listed = new LinkedHashSet<>();
        try {
            Collections.addAll(listed, manager.getCameraIdList());
        } catch (CameraAccessException | RuntimeException e) {
            cat.problems.add("camera list: " + e.getMessage());
        }
        for (String id : listed) {
            cat.add(manager, id, true);
        }
        // Lenses inside a multi-camera.
        Set<String> physical = new LinkedHashSet<>();
        for (Cam c : new ArrayList<>(cat.cams)) {
            physical.addAll(c.physicalIds);
        }
        for (String id : physical) {
            if (!listed.contains(id)) {
                cat.add(manager, id, false);
            }
        }
        boolean reach = false;
        for (Cam c : cat.cams) {
            reach |= !c.front && !c.logical && c.equivalent > 55f;
        }
        // Without a telephoto among them, see whether one answers although it is not listed.
        if (probeHidden || !reach) {
            for (int i = 0; i < 16; i++) {
                String id = Integer.toString(i);
                if (!listed.contains(id) && !physical.contains(id)) {
                    try {
                        CameraCharacteristics c = manager.getCameraCharacteristics(id);
                        cat.cams.add(new Cam(id, c, false));
                    } catch (CameraAccessException | RuntimeException ignored) {
                        // Not a camera.
                    }
                }
            }
        }
        cat.pickMain();
        cat.buildStops();
        return cat;
    }

    private void add(CameraManager manager, String id, boolean listed) {
        try {
            cams.add(new Cam(id, manager.getCameraCharacteristics(id), listed));
        } catch (CameraAccessException | RuntimeException e) {
            problems.add("camera " + id + ": " + e.getMessage());
        }
    }

    public Cam find(String id) {
        for (Cam c : cams) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    private void pickMain() {
        for (Cam c : cams) {
            if (!c.listed) {
                continue;
            }
            if (c.front) {
                if (mainFront == null) {
                    mainFront = c;
                }
            } else if (mainBack == null || (c.logical && !mainBack.logical)) {
                // Prefer a multi-camera: it can switch lenses as you zoom.
                mainBack = c;
            }
        }
    }

    /** Zoom of {@code c} relative to the main back lens: 0.6 for an ultrawide, 3.5 for tele. */
    public float factorOf(Cam c) {
        Cam reference = mainLens();
        if (reference == null || reference.equivalent <= 0f || c.equivalent <= 0f) {
            return 1f;
        }
        return c.equivalent / reference.equivalent;
    }

    /** The main back lens itself: inside a multi-camera, the physical lens used at 1×. */
    private Cam mainLens() {
        if (mainBack == null) {
            return null;
        }
        if (!mainBack.logical || mainBack.physicalIds.isEmpty()) {
            return mainBack;
        }
        // A multi-camera lists every lens's focal length, so pick the physical lens closest to a
        // phone's usual main lens (about 24 mm equivalent).
        Cam best = null;
        for (String id : mainBack.physicalIds) {
            Cam p = find(id);
            if (p != null && p.equivalent > 0f && !p.front
                    && (best == null || Math.abs(p.equivalent - 24f)
                            < Math.abs(best.equivalent - 24f))) {
                best = p;
            }
        }
        return best != null ? best : mainBack;
    }

    private void buildStops() {
        if (mainBack == null) {
            return;
        }
        Cam main = mainBack;
        // Wide end: the ultrawide opened by itself if the phone lists it, or else the
        // multi-camera's own range. On the OnePlus 15 the multi-camera hands out no usable RAW
        // frames of its ultrawide.
        Cam widest = null;
        for (Cam c : cams) {
            if (c.listed && !c.front && c != main && !c.logical && factorOf(c) < 0.8f
                    && !refused.contains(c.id)
                    && (widest == null || factorOf(c) < factorOf(widest))) {
                widest = c;
            }
        }
        if (widest != null) {
            float f = ZoomPlan.known(factorOf(widest));
            plan.add(widest.id, f);
            backStops.add(new Stop(widest.id, 1f, f));
        } else if (main.zoomMin < 0.95f) {
            backStops.add(new Stop(main.id, main.zoomMin, main.zoomMin));
        }
        plan.add(main.id, widest == null ? Math.min(1f, main.zoomMin) : 1f, 1f);
        backStops.add(new Stop(main.id, 1f, 1f));
        if (main.zoomMax >= 2f) {
            backStops.add(new Stop(main.id, 2f, 2f));
        }
        // Telephoto: a lens about 2.5x or longer. Opened by itself wherever possible: asked to
        // zoom, a multi-camera may stay with its main lens and only crop, as on the OnePlus 15.
        Cam tele = null;
        for (Cam c : cams) {
            if (!c.front && c != main && !c.logical && factorOf(c) >= 2.5f
                    && (tele == null || factorOf(c) < factorOf(tele))) {
                tele = c;
            }
        }
        if (tele == null) {
            return;
        }
        float f = ZoomPlan.known(factorOf(tele));
        if (!refused.contains(tele.id)) {
            plan.add(tele.id, f);
            backStops.add(new Stop(tele.id, 1f, f));
            if (tele.zoomMax >= 2f) {
                backStops.add(new Stop(tele.id, 2f, 2f * f));
            }
        } else {
            for (float z : new float[] {f, 2f * f}) {
                if (main.zoomMax >= z) {
                    backStops.add(new Stop(main.id, z, z));
                }
            }
        }
    }

    /** This camera would not open: do without it from now on. */
    public void refuse(String id) {
        refused.add(id);
        backStops.clear();
        plan = new ZoomPlan();
        buildStops();
    }

    public boolean isRefused(String id) {
        return refused.contains(id);
    }
}
