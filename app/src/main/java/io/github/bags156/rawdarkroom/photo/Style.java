package io.github.bags156.rawdarkroom.photo;

import io.github.bags156.rawdarkroom.core.Lut3D;

/** How a merged photo is finished. The defaults are the camera's own rendering. */
public final class Style {

    /** Colour look applied last, or null for none. */
    public Lut3D look;

    /** Boost of fine, medium and coarse detail (1 = leave as captured). */
    public float detailFine = 1.95f;
    public float detailMedium = 1.55f;
    public float detailCoarse = 1.25f;
    /** Contrast of larger shapes within their surroundings. */
    public float clarity = 1.18f;
    /** Overall S-curve strength. */
    public float contrast = 0.20f;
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
}
