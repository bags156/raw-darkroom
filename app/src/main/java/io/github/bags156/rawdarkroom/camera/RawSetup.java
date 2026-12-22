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

import io.github.bags156.rawdarkroom.photo.Falloff;
import io.github.bags156.rawdarkroom.photo.FilterPattern;
import io.github.bags156.rawdarkroom.photo.LightColour;
import io.github.bags156.rawdarkroom.photo.Merged;
import io.github.bags156.rawdarkroom.photo.RawColour;
import io.github.bags156.rawdarkroom.photo.RawFrame;
import io.github.bags156.rawdarkroom.photo.RawInfo;
import io.github.bags156.rawdarkroom.photo.RawMerger;
import io.github.bags156.rawdarkroom.photo.RawStamp;
import io.github.bags156.rawdarkroom.photo.RawView;
import io.github.bags156.rawdarkroom.photo.SameScene;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Translates what the camera says about a RAW burst into what the photo engine needs. */
final class RawSetup {

    /** This burst cannot be developed properly; the message says why. */
    static final class Unusable extends Exception {
        /** Nothing is known to be wrong with this lens; the next photo may tell. */
        final boolean undecided;

        Unusable(String why) {
            this(why, false);
        }

        Unusable(String why, boolean undecided) {
            super(why);
            this.undecided = undecided;
        }
    }

    RawInfo info;
    RawView view;
    RawFrame[] frames;
    /** For the report. */
    String notes = "";

    /** Nothing has shown yet that red and blue are where the phone says. */
    private boolean unproven;
    /** The phone does not say how dark the corners get. */
    private boolean findFalloff;
    /** Share of the sensor's width in the photo. */
    private double shown;

    private RawSetup() {
    }

    static RawSetup of(Context context, Burst burst, SameScene.Stamp phone) throws Unusable {
        RawBurst raw = burst.raw;
        List<RawBurst.Shot> shots = new ArrayList<>();
        List<TotalCaptureResult> results = new ArrayList<>();
        List<Double> usual = new ArrayList<>();
        for (RawBurst.Shot s : raw.shots) {
            TotalCaptureResult r = raw.resultOf(s);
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
            throw new Unusable((raw.problem != null ? raw.problem : "no RAW frame with its details")
                    + " (" + raw.tally() + ")");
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
                    raw.memory(shot),
                    (float) exposure, (float) noise[0], (float) noise[1]);
        }
        if (first == null) {
            throw new Unusable("RAW exposures do not match");
        }
        RawStamp stamp = setup.describe(context, burst, raw, first, phone);
        // White balance first, roughly, so that brightness is weighed right, and once more when
        // the corners no longer tint it.
        float[] light = LightColour.match(setup.info, stamp, phone);
        Falloff f = Falloff.fit(setup.info, stamp, phone, !setup.findFalloff);
        float[] more = LightColour.match(setup.info, stamp, phone);
        setup.notes += String.format(Locale.US, ", light ×%.2f/%.2f, corners ×%.2f %s, ×%.2f %s",
                light[0] * more[0], light[1] * more[1], f.stated,
                setup.findFalloff ? "(not stated)" : "stated", f.found,
                f.measured ? "measured" : "assumed");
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

    private RawStamp describe(Context context, Burst burst, RawBurst raw, TotalCaptureResult r,
            SameScene.Stamp phone) throws Unusable {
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
        if (burst.fault.equals("raw")) {
            for (int i = 0; i < 4; i++) {
                info.cfa[i] = 2 - info.cfa[i];
            }
        }
        levels(c, r, raw);
        view(context, burst, raw, c, r);
        RawStamp stamp = new RawStamp(info, frames[RawMerger.sharpest(info, frames)], shown);
        String filter = filter(context, raw, stamp, phone);
        colour(c, r);
        shading(c, r);
        notes = String.format(Locale.US, "%d×%d filter %s black %.0f white %.0f balance %.2f/%.2f "
                        + "matrix %.2f %.2f %.2f / %.2f %.2f %.2f / %.2f %.2f %.2f", info.width,
                info.height, filter, info.black[0], info.white, info.gains[0], info.gains[2],
                info.matrix[0], info.matrix[1], info.matrix[2], info.matrix[3], info.matrix[4],
                info.matrix[5], info.matrix[6], info.matrix[7], info.matrix[8]) + notes;
        return stamp;
    }

    /**
     * Settles which pixels are red and blue. The phone's word is not enough: photos from a
     * OnePlus 15 came out with the two exchanged.
     */
    private String filter(Context context, RawBurst raw, RawStamp stamp, SameScene.Stamp phone) {
        FilterPattern found = FilterPattern.find(info.cfa, stamp, phone);
        String stated = FilterPattern.name(info.cfa);
        int[] known = RawPolicy.pattern(context, raw.lens);
        if (found.sure) {
            info.cfa = found.cfa;
            RawPolicy.setPattern(context, raw.lens, found.cfa);
        } else if (known != null) {
            info.cfa = known;
        } else {
            unproven = true;
        }
        stamp.arrange(info.cfa);
        String used = FilterPattern.name(info.cfa);
        return String.format(Locale.US, "%s (%s, %s, fits %.2f)", used,
                used.equals(stated) ? "as stated" : "stated " + stated,
                found.sure ? "seen" : (unproven ? "unproven" : "seen before"), found.fit);
    }

    /**
     * Has the last word on whether the merged photo is right.
     *
     * @throws Unusable if it is not, or if red and blue may have changed places
     */
    void check(Context context, Burst burst, Merged merged, SameScene.Stamp phone)
            throws Unusable {
        String mismatch = SameScene.mismatch(merged, phone);
        if (mismatch != null) {
            throw new Unusable(mismatch + "; " + notes, unproven);
        }
        if (unproven) {
            if (!SameScene.provesRedAndBlue(merged, phone)) {
                throw new Unusable("nothing in view tells red from blue on this lens yet; " + notes,
                        true);
            }
            RawPolicy.setPattern(context, burst.raw.lens, info.cfa);
        }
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

        Integer first = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1);
        Byte second = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2);
        RawColour found = RawColour.find(
                new double[][] {matrix(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)),
                        matrix(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2))},
                new double[][] {matrix(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)),
                        matrix(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2))},
                new int[] {first == null ? 21 : first, second == null ? 17 : second},
                matrix(r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)), info.gains);
        if (found == null) {
            throw new Unusable("no usable colour matrix");
        }
        for (int i = 0; i < 9; i++) {
            info.matrix[i] = (float) found.matrix[i];
        }
        notes += " (" + found.source + ")";
    }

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

    private void shading(CameraCharacteristics c, CaptureResult r) {
        LensShadingMap map = r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        Boolean applied = c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED);
        if (Boolean.TRUE.equals(applied)) {
            notes += " shading done";
            return;
        }
        if (map == null || map.getColumnCount() < 2 || map.getRowCount() < 2 || isEmpty(map)) {
            findFalloff = true;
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

    /** A map of nothing but ones was never measured. */
    private static boolean isEmpty(LensShadingMap map) {
        float[] g = new float[map.getGainFactorCount()];
        map.copyGainFactors(g, 0);
        for (float v : g) {
            if (Math.abs(v - 1f) > 0.02f) {
                return false;
            }
        }
        return true;
    }

    /** The part of the sensor the viewfinder showed, with the lens's bending removed. */
    private void view(Context context, Burst burst, RawBurst raw, CameraCharacteristics c,
            CaptureResult r) throws Unusable {
        shown = 1.0 / Math.max(1f, burst.zoom);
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
