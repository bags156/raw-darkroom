package io.github.bags156.rawdarkroom.camera;

import android.content.Context;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.LensShadingMap;
import android.hardware.camera2.params.RggbChannelVector;
import android.util.Pair;
import android.util.Rational;
import android.util.SizeF;

import io.github.bags156.rawdarkroom.photo.RawFrame;
import io.github.bags156.rawdarkroom.photo.RawInfo;
import io.github.bags156.rawdarkroom.photo.RawView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Translates what the camera says about a RAW burst into what the photo engine needs. */
final class RawSetup {

    /** This burst cannot be developed properly; the message says why. */
    static final class Unusable extends Exception {
        Unusable(String why) {
            super(why);
        }
    }

    RawInfo info;
    RawView view;
    RawFrame[] frames;
    /** For the report. */
    String notes = "";

    private RawSetup() {
    }

    static RawSetup of(Context context, Burst burst) throws Unusable {
        RawBurst raw = burst.raw;
        List<RawBurst.Shot> shots = new ArrayList<>();
        List<TotalCaptureResult> results = new ArrayList<>();
        List<Double> usual = new ArrayList<>();
        for (RawBurst.Shot s : raw.shots) {
            TotalCaptureResult r = raw.results.get(s.timestamp);
            if (r == null || light(r) <= 0) {
                continue;
            }
            shots.add(s);
            results.add(r);
            if (Burst.NORMAL.equals(Burst.Tag.of(r.getRequest()).kind)) {
                usual.add(light(r));
            }
        }
        if (usual.isEmpty()) {
            throw new Unusable(raw.problem != null ? raw.problem : "no RAW frame with its details");
        }
        double[] sorted = usual.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double normal = sorted[sorted.length / 2];
        TotalCaptureResult first = null;
        RawSetup setup = new RawSetup();
        setup.frames = new RawFrame[shots.size()];
        for (int k = 0; k < setup.frames.length; k++) {
            TotalCaptureResult r = results.get(k);
            double exposure = light(r) / normal;
            if (Math.abs(exposure - 1) < 0.1) {
                exposure = 1;
                first = first == null ? r : first;
            }
            double[] noise = noise(r);
            final RawBurst.Shot shot = shots.get(k);
            setup.frames[k] = new RawFrame((y, count, out) -> raw.read(shot, y, count, out),
                    (float) exposure, (float) noise[0], (float) noise[1]);
        }
        if (first == null) {
            throw new Unusable("RAW exposures do not match");
        }
        setup.describe(context, burst, raw, first);
        return setup;
    }

    private static double light(CaptureResult r) {
        Long time = r.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = r.get(CaptureResult.SENSOR_SENSITIVITY);
        return time == null || iso == null ? 0 : (double) time * iso;
    }

    private static double[] noise(CaptureResult r) {
        Pair<Double, Double>[] p = r.get(CaptureResult.SENSOR_NOISE_PROFILE);
        double s = 0;
        double o = 0;
        if (p != null) {
            for (Pair<Double, Double> c : p) {
                s += c.first / p.length;
                o += c.second / p.length;
            }
        }
        Integer iso = r.get(CaptureResult.SENSOR_SENSITIVITY);
        double g = iso == null ? 1 : iso / 100.0;
        // Typical values if there are none; the engine checks them against the frames anyway.
        return new double[] {s > 0 ? s : 1.5e-4 * g, o > 0 ? o : 5e-7 * g * g + 4e-7};
    }

    private void describe(Context context, Burst burst, RawBurst raw, TotalCaptureResult r)
            throws Unusable {
        CameraCharacteristics c = raw.chars;
        // On a camera made of several, the frames come from whichever one was in use.
        String physical = r.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
        if (physical != null && !physical.equals(raw.cameraId)) {
            try {
                c = context.getSystemService(CameraManager.class).getCameraCharacteristics(physical);
            } catch (CameraAccessException | RuntimeException e) {
                throw new Unusable("lens " + physical + " is not described");
            }
        }
        Integer cfa = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        if (cfa == null || cfa < 0 || cfa > 3) {
            throw new Unusable("unusual colour filter " + cfa);
        }
        info = new RawInfo();
        info.width = raw.width;
        info.height = raw.height;
        int[] pattern = RawInfo.pattern(cfa);
        for (int i = 0; i < 4; i++) {
            info.cfa[i] = pattern[(((i >> 1) + raw.top) & 1) * 2 + (((i & 1) + raw.left) & 1)];
        }
        levels(c, r, raw);
        colour(c, r);
        shading(c, r);
        view(context, burst, raw, c, r);
        notes = String.format(Locale.US, "%d×%d filter %d black %.0f white %.0f balance %.2f/%.2f "
                        + "matrix %.2f %.2f %.2f / %.2f %.2f %.2f / %.2f %.2f %.2f", info.width,
                info.height, cfa, info.black[0], info.white, info.gains[0], info.gains[2],
                info.matrix[0], info.matrix[1], info.matrix[2], info.matrix[3], info.matrix[4],
                info.matrix[5], info.matrix[6], info.matrix[7], info.matrix[8]) + notes;
    }

    private void levels(CameraCharacteristics c, CaptureResult r, RawBurst raw) throws Unusable {
        float[] dynamic = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
        BlackLevelPattern fixed = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
        for (int i = 0; i < 4; i++) {
            if (dynamic != null && dynamic.length == 4) {
                info.black[i] = dynamic[i];
            } else if (fixed != null) {
                info.black[i] = fixed.getOffsetForIndex((i & 1) + raw.left, (i >> 1) + raw.top);
            }
        }
        Integer white = r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL);
        if (white == null) {
            white = c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        }
        if (white == null || white < info.black[0] * 2 || white < 200) {
            throw new Unusable("no usable white level");
        }
        info.white = white;
    }

    private void colour(CameraCharacteristics c, CaptureResult r) throws Unusable {
        RggbChannelVector g = r.get(CaptureResult.COLOR_CORRECTION_GAINS);
        Rational[] neutral = r.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT);
        if (g != null && g.getRed() > 0.3f && g.getBlue() > 0.3f && g.getGreenEven() > 0.3f) {
            float green = 0.5f * (g.getGreenEven() + g.getGreenOdd());
            info.gains = new float[] {g.getRed() / green, 1f, g.getBlue() / green};
        } else if (neutral != null && neutral.length == 3 && neutral[0].floatValue() > 0.05f
                && neutral[2].floatValue() > 0.05f) {
            float green = neutral[1].floatValue();
            info.gains = new float[] {green / neutral[0].floatValue(), 1f,
                    green / neutral[2].floatValue()};
        } else {
            throw new Unusable("no white balance");
        }

        // From white-balanced sensor colour to sRGB, by the maker's calibration under two lights.
        double[] a = matrix(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1));
        double[] b = matrix(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2));
        double[] m = null;
        if (a != null || b != null) {
            a = a == null ? b : a;
            b = b == null ? a : b;
            Integer light = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1);
            // One is measured in warm light (needs much blue), the other in daylight.
            boolean firstIsWarm = light == null || light != 21 && light != 1 && light != 20;
            double warmth = Math.max(0, Math.min(1,
                    (Math.log(info.gains[2] / info.gains[0]) + 0.35) / 1.1));
            double t = firstIsWarm ? warmth : 1 - warmth;
            double[] mix = new double[9];
            for (int i = 0; i < 9; i++) {
                mix[i] = t * a[i] + (1 - t) * b[i];
            }
            m = level(times(XYZ_D50_TO_SRGB, mix));
        }
        String from = "calibration";
        if (!isSane(m)) {
            m = level(matrix(r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)));
            from = "camera";
            // No real sensor sees colours like a screen: this one was just not filled in.
            if (isSane(m) && m[0] + m[4] + m[8] < 3.1) {
                m = null;
            }
        }
        if (!isSane(m)) {
            throw new Unusable("no usable colour matrix");
        }
        for (int i = 0; i < 9; i++) {
            info.matrix[i] = (float) m[i];
        }
        notes += " (" + from + ")";
    }

    private static final double[] XYZ_D50_TO_SRGB = {
        3.1338561, -1.6168667, -0.4906146,
        -0.9787684, 1.9161415, 0.0334540,
        0.0719453, -0.2289914, 1.4052427};

    private static double[] matrix(ColorSpaceTransform t) {
        if (t == null) {
            return null;
        }
        double[] m = new double[9];
        for (int i = 0; i < 9; i++) {
            m[i] = t.getElement(i % 3, i / 3).doubleValue();
        }
        return m;
    }

    private static double[] times(double[] a, double[] b) {
        double[] m = new double[9];
        for (int i = 0; i < 9; i++) {
            for (int k = 0; k < 3; k++) {
                m[i] += a[i / 3 * 3 + k] * b[k * 3 + i % 3];
            }
        }
        return m;
    }

    /** Scales each row to add up to 1, so that grey stays exactly grey. */
    private static double[] level(double[] m) {
        if (m == null) {
            return null;
        }
        for (int r = 0; r < 3; r++) {
            double s = m[3 * r] + m[3 * r + 1] + m[3 * r + 2];
            if (!(s > 0.3)) {
                return null;
            }
            for (int k = 0; k < 3; k++) {
                m[3 * r + k] /= s;
            }
        }
        return m;
    }

    /** Every colour must mostly come from itself. */
    private static boolean isSane(double[] m) {
        if (m == null) {
            return false;
        }
        for (double v : m) {
            if (Double.isNaN(v) || Math.abs(v) > 4) {
                return false;
            }
        }
        return m[0] > 0.8 && m[4] > 0.8 && m[8] > 0.8;
    }

    private void shading(CameraCharacteristics c, CaptureResult r) {
        LensShadingMap map = r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        Boolean applied = c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED);
        if (map == null || Boolean.TRUE.equals(applied) || map.getColumnCount() < 2
                || map.getRowCount() < 2) {
            notes += Boolean.TRUE.equals(applied) ? " shading done" : " no shading map";
            return;
        }
        info.shadingCols = map.getColumnCount();
        info.shadingRows = map.getRowCount();
        info.shading = new float[4 * info.shadingCols * info.shadingRows];
        for (int cell = 0; cell < 4; cell++) {
            int row = cell >> 1;
            boolean redRow = info.cfa[row * 2] == 0 || info.cfa[row * 2 + 1] == 0;
            int channel = info.cfa[cell] == 0 ? RggbChannelVector.RED
                    : (info.cfa[cell] == 2 ? RggbChannelVector.BLUE
                    : (redRow ? RggbChannelVector.GREEN_EVEN : RggbChannelVector.GREEN_ODD));
            for (int y = 0; y < info.shadingRows; y++) {
                for (int x = 0; x < info.shadingCols; x++) {
                    float g = map.getGainFactor(channel, x, y);
                    info.shading[(y * info.shadingCols + x) * 4 + cell] =
                            Math.max(0.5f, Math.min(16f, g));
                }
            }
        }
    }

    /** The part of the sensor the viewfinder showed, with the lens's bending removed. */
    private void view(Context context, Burst burst, RawBurst raw, CameraCharacteristics c,
            CaptureResult r) throws Unusable {
        double shown = 1.0 / Math.max(1f, burst.zoom);
        if (c != raw.chars) {
            double lens = angle(c);
            double main = angle(raw.chars);
            if (lens <= 0 || main <= 0) {
                throw new Unusable("lens size unknown");
            }
            shown = lens / (main * burst.zoom);
        } else if (burst.zoom < 0.99f) {
            throw new Unusable("zoom below 1 on one lens");
        }
        if (shown > 1.03 || shown < 0.02) {
            throw new Unusable("zoom does not fit the lens");
        }
        shown = Math.min(1, shown);
        double l = 0.5 - shown / 2;
        view = RawView.crop(info, l, l, 1 - l, 1 - l, burst.width / (double) burst.height);

        float[] k = r.get(CaptureResult.LENS_DISTORTION);
        k = k == null ? c.get(CameraCharacteristics.LENS_DISTORTION) : k;
        float[] in = r.get(CaptureResult.LENS_INTRINSIC_CALIBRATION);
        in = in == null ? c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION) : in;
        Rect active = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
        boolean known = k != null && k.length >= 5 && in != null && in.length >= 4 && active != null
                && (k[0] != 0 || k[1] != 0) && in[0] > 0 && in[1] > 0;
        if (known) {
            // These are given for the full sensor, which may have more pixels than its RAW.
            double s = info.width / (double) active.width();
            double t = info.height / (double) active.height();
            float[] corner = {(float) (info.width / 2.0 / (in[0] * s)),
                    (float) (info.height / 2.0 / (in[1] * t))};
            double r2 = corner[0] * corner[0] + corner[1] * corner[1];
            double bend = r2 * (k[0] + r2 * (k[1] + r2 * k[2]));
            if (Math.abs(bend) < 0.5) {
                view = view.straightened(k, in[0] * s, in[1] * t, in[2] * s, in[3] * t);
                notes += String.format(Locale.US, " bend %.1f%%", 100 * bend);
                return;
            }
        }
        double mm = equivalent(c);
        if (mm > 0 && mm < 20 && shown > 0.8) {
            throw new Unusable("this wide lens bends lines, and the phone does not say how much");
        }
        notes += " bend unknown";
    }

    /** Focal length relative to the sensor's size: larger means a narrower view. */
    private static double angle(CameraCharacteristics c) {
        float[] f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        return f == null || f.length == 0 || size == null || size.getWidth() <= 0 ? 0
                : f[0] / size.getWidth();
    }

    private static double equivalent(CameraCharacteristics c) {
        float[] f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        return f == null || f.length == 0 || size == null ? 0
                : f[0] * 43.27 / Math.hypot(size.getWidth(), size.getHeight());
    }
}
