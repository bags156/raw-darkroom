package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

/** How a merged photo is finished. The defaults are the camera's own rendering. */
public final class Style {

    /** A colour look that is set for each scene. */
    public interface Look {
        Lut3D forScene(Scene scene);

        /** The display value, 0..255, that this look will turn into {@code out}. */
        double before(double out);
    }

    /** Colour look applied last, or null for none. */
    public Look look;
    /** Strength of the look that a network chooses for each picture, 0 for none; see {@link ProLook}. */
    public float pro;
    /** How far the picture must be turned to be upright, clockwise: 0, 90, 180 or 270. */
    public int turn;

    /**
     * How far to move the picture's tones towards the brightness people expect of such a scene:
     * 0 = leave them, 1 = all the way. RAW pictures have no brightness of their own yet.
     */
    public float toneMatch = 0.45f;
    /** How dark the scene was: 0 in daylight to 1 at night. */
    public float night;
    /**
     * Whether there was so little light that it may have come from lamps: 0 no, 1 yes. A room lit
     * by its windows can be as dark, so the finisher looks at the colour of the light too.
     */
    public float dim;
    /**
     * How much the camera turned up red compared with blue to make white white: about 1.1 in
     * daylight and 0.45 in the light of a bulb; 0 if unknown.
     */
    public float whiteBalance;
    /** Coloured specks to expect that calm areas do not show, 0 to 1; see {@link ColourSpecks}. */
    public float specks;
    /** Middle brightness, 0..255, of the phone's own picture of this scene; 0 if unknown. */
    public float expected;
    /** The same for its brightest twentieth. */
    public float expectedBright;
    /** Whether the phone has already given the picture its colours. */
    public boolean finished;
    /** Faces as {left, top, right, bottom}, 0..1 of the frame before turning it upright. */
    public float[][] faces = {};

    /** Boost of fine, medium and coarse detail (1 = leave as captured). */
    public float detailFine = 1.95f;
    public float detailMedium = 1.55f;
    public float detailCoarse = 1.25f;
    /** Contrast of larger shapes within their surroundings. */
    public float clarity = 1.18f;
    /** Overall S-curve strength. */
    public float contrast = 0.20f;
    /** Most haze to take out of the darkest tones, in linear light. */
    public float maxBlack = 0.022f;
    /** Largest lift of dark areas, in stops. */
    public float shadowLift = 1.15f;
    /** Colourfulness: overall, and extra for muted colours. */
    public float saturation = 1.10f;
    public float vibrance = 0.22f;
    /** How hard to clean noise that survives the merge, for brightness and for colour. */
    public float denoise = 1.0f;
    public float denoiseColour = 1.0f;
    /** Most extra brightness for highlights on an HDR screen, in stops; 0 for none. */
    public float hdrStops = 1.5f;

    /**
     * Adapts to lamp light: {@code how} is 0 in daylight to 1. Rooms lit by lamps look right with
     * calm colours and open shadows; the bite that suits a landscape makes them harsh. In
     * daylight the same would look dull.
     */
    void calm(float how) {
        float k = 0.55f * how;
        detailFine -= k * (detailFine - 1f);
        detailMedium -= k * (detailMedium - 1f);
        detailCoarse -= k * (detailCoarse - 1f);
        clarity -= k * (clarity - 1f);
        saturation *= 1f - 0.07f * how;
        vibrance *= 1f - 0.5f * how;
    }

    /**
     * Prepares for ordinary frames taken with the sensor turned up: {@code how} is 0 to 1. What
     * the phone's own smoothing left at edges is as much noise as detail, so it is not sharpened
     * as much.
     */
    public void expectSpecks(float how) {
        specks = how;
        detailFine -= 0.6f * how * (detailFine - 1f);
        detailMedium -= 0.35f * how * (detailMedium - 1f);
    }

    /** The camera's rendering, with the look at a strength or without it. */
    public static Style camera(NaturalLook.Source source, boolean natural, float strength) {
        Style s = new Style();
        boolean raw = source == NaturalLook.Source.RAW;
        if (raw) {
            // Nothing has been done to this picture yet.
            s.toneMatch = 0.85f;
            s.shadowLift = 2.2f;
            s.detailFine = 2.0f;
            s.detailMedium = 1.75f;
            s.detailCoarse = 1.5f;
            s.clarity = 1.32f;
        } else if (natural) {
            // The phone has already added contrast and sharpness of its own.
            s.toneMatch = 0.55f;
            s.detailFine = 1.65f;
            s.detailMedium = 1.32f;
            s.detailCoarse = 1.14f;
            s.clarity = 1.10f;
            s.maxBlack = 0.008f;
        }
        if (natural && strength > 0f && ProLook.get() != null) {
            // The network was taught on plain pictures, and brings contrast and colour itself.
            float k = Math.min(1f, strength);
            s.pro = raw ? k : ProLook.ON_FINISHED * k;
            s.finished = !raw;
            s.contrast = (raw ? 0.45f : 0.20f) * (1f - k);
            s.saturation = 1f + (raw ? 0.18f : 0.10f) * (1f - k);
            s.vibrance = 0.22f * (1f - k) + 0.08f * k;
            s.clarity = 1f + (s.clarity - 1f) * 0.65f;
            s.detailFine = 1f + (s.detailFine - 1f) * 0.65f;
            s.detailMedium = 1f + (s.detailMedium - 1f) * 0.65f;
            s.detailCoarse = 1f + (s.detailCoarse - 1f) * 0.65f;
            s.maxBlack *= 0.25f;
        } else if (natural && strength > 0f) {
            // The look brings most of the contrast and colour; fade the plain ones out for it.
            float k = Math.min(1f, strength);
            s.look = new NaturalLook(source, strength);
            s.contrast = (raw ? 0.45f : 0.20f) * (1f - k) + 0f;
            s.saturation = (raw ? 1.18f : 1.10f) * (1f - k) + k * 1.0f;
            s.vibrance = 0.22f * (1f - k) + 0.12f * k;
        } else if (raw) {
            s.contrast = 0.45f;
            s.saturation = 1.18f;
        }
        return s;
    }
}
