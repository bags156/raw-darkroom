package io.github.bags156.rawdarkroom.photo;

/** How far each step goes in improving a finished photo. */
public final class Style {

    /** Longest side of a photo as a phone's screen shows it, in pixels. */
    private static final float VIEW = 2200f;

    /** Strength of the look that a network chooses for each photo, 0 for none; see {@link ProLook}. */
    float pro = ProLook.ON_FINISHED;
    /** How firmly skies keep their own colour, 0..1. */
    float sky = 1f;
    /**
     * How far to move the photo's tones towards the brightness people expect of such a scene:
     * 0 = leave them, 1 = all the way.
     */
    float toneMatch = 0.55f;
    /** Largest lift of dark areas, in stops. */
    float shadowLift = 1.15f;
    /** Most haze to take out of the darkest tones, in linear light. */
    float maxBlack = 0.002f;
    /** Contrast of larger shapes within their surroundings. */
    float clarity = 1.065f;
    /** Boost of detail one, two and four pixels wide (1 = leave as it is). */
    float detailFine;
    float detailMedium;
    float detailCoarse;
    /** Colourfulness: overall, and extra for muted colours. */
    float saturation = 1f;
    float vibrance = 0.08f;
    /** How hard to clean noise, for brightness and for colour. */
    float denoise = 1f;
    float denoiseColour = 1f;

    /** How dark the scene was: 0 in daylight to 1 at night. */
    float night;
    /** Faces as {left, top, right, bottom}, 0..1 of the picture. */
    float[][] faces = {};

    /**
     * For a photo that a phone has already finished.
     *
     * @param longest longest side in pixels
     * @param night   how dark the scene was: 0 in daylight to 1 at night
     * @param faces   faces as {left, top, right, bottom}, 0..1 of the picture
     */
    public static Style forPhoto(int longest, float night, float[][] faces) {
        Style s = new Style();
        // What counts is how wide a detail is on the screen, not in pixels.
        float scale = VIEW / Math.max(VIEW / 4f, longest);
        s.detailFine = 1f + boost(scale);
        s.detailMedium = 1f + boost(2f * scale);
        s.detailCoarse = 1f + boost(4f * scale);
        s.night = night;
        s.faces = faces == null ? new float[0][] : faces;
        return s;
    }

    /** Boost for detail this many pixels wide on a phone's screen. */
    private static float boost(float width) {
        if (width >= 1f) {
            return 0.28f * (float) Math.pow(width, -0.75);
        }
        // Finer than the screen shows: the phone has sharpened that enough.
        return 0.28f * Math.max(0f, 1f - 1.35f * (1f - width));
    }
}
