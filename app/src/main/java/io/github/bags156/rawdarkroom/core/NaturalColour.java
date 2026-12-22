package io.github.bags156.rawdarkroom.core;

/**
 * Natural Colour: a colour profile for photos the stock camera has already processed.
 *
 * <p>It re-renders colour the way the older Hasselblad-tuned OnePlus phones were known for:
 * accurate hues, restrained saturation, believable skin, quieter greens, deep but not purple
 * skies, and highlights that fade towards white. It does not touch exposure or local contrast,
 * because the camera has already handled those well.
 *
 * <p>Everything happens in Oklab (a perceptual colour space), hue by hue, and the result is baked
 * into a {@link Lut3D} so applying it costs a table lookup per pixel. Near-grey colours are left
 * alone apart from a very slight warmth, so white balance stays the camera's.
 *
 * <p>This is a hand-tuned interpretation (version 1, tuned by eye). It is not measured from, or
 * affiliated with, Hasselblad's or OnePlus's processing. When matched photo pairs from a
 * Hasselblad-era phone are available, the bands below are the parameters to fit.
 */
public final class NaturalColour {

    /** The colour space the photo's pixels are encoded in. Both use the sRGB transfer curve. */
    public enum Gamut { SRGB, DISPLAY_P3 }

    public static final float DEFAULT_STRENGTH = 1f;
    /** Nodes per axis of the baked table. 33 is the usual size for photographic LUTs. */
    public static final int LUT_SIZE = 33;

    // Hue bands, in Oklab hue degrees. Each band fades in and out with a raised cosine.
    //                                   centre  half   chroma  hue     light
    //                                           width  scale   shift   shift
    private static final double[][] BANDS = {
        /* reds: less crimson       */ {  27,     26,   0.92,   +2.0,   0.000},
        /* skin and orange          */ {  56,     24,   0.97,    0.0,  +0.012},
        /* yellows: golden          */ { 100,     22,   0.94,   -2.0,   0.000},
        /* greens: olive, quieter   */ { 138,     34,   0.82,   -7.0,  -0.012},
        /* cyans: towards blue      */ { 205,     28,   0.86,   +5.0,   0.000},
        /* blues: deeper skies      */ { 260,     26,   1.00,   +1.0,  -0.020},
        /* purples                  */ { 310,     26,   0.88,    0.0,   0.000},
        /* magentas                 */ { 345,     24,   0.85,    0.0,   0.000},
    };

    /** Skin hues are pulled gently together towards this hue, for consistent skin. */
    private static final double SKIN_HUE = 56;
    private static final double SKIN_HALF_WIDTH = 24;
    private static final double SKIN_PULL = 0.25;
    /** Pinks, lips and skin together: colours the camera look must not turn yellow. */
    private static final double ROSY_HUE = 42;
    private static final double ROSY_HALF_WIDTH = 50;

    /** Overall saturation, slightly restrained. */
    private static final double GLOBAL_CHROMA = 0.93;
    /** Above this chroma, vivid colours are compressed softly instead of left neon. */
    private static final double CHROMA_KNEE = 0.14;
    private static final double CHROMA_RANGE = 0.16;
    /** Strength of the gentle film S-curve on lightness. */
    private static final double TONE_S = 0.08;
    /** How far colour fades in the brightest and darkest tones. */
    private static final double HIGHLIGHT_FADE = 0.35;
    private static final double SHADOW_FADE = 0.20;
    /** Very slight warmth (Oklab a and b), applied to mid-tones only. */
    private static final double WARM_A = 0.0012;
    private static final double WARM_B = 0.0060;

    /** How much of the calming to apply: all of it to the stock camera's vivid photos. */
    private static final double STOCK_RESTRAINT = 1.0;
    private static final double CAMERA_RESTRAINT = 0.35;

    private NaturalColour() {
    }

    /** Bakes the profile at the given strength (0 = no change, 1 = full) into a table. */
    public static Lut3D build(Gamut gamut, float strength) {
        return build(gamut, strength, STOCK_RESTRAINT);
    }

    /**
     * Bakes the profile for the app's own camera, whose photos start out neutral. The hues, skin
     * and highlights are the same; colours are calmed much less, because nothing has pushed them.
     */
    public static Lut3D buildForCamera(float strength) {
        return build(Gamut.SRGB, strength, CAMERA_RESTRAINT);
    }

    private static Lut3D build(Gamut gamut, float strength, final double restraint) {
        final double s = Params.clamp(strength, 0f, 1f);
        final Gamut g = gamut == null ? Gamut.SRGB : gamut;
        return Lut3D.build(LUT_SIZE, rgb -> transform(rgb, g, s, restraint));
    }

    /** Transforms one encoded colour (0..1 per channel) in place. */
    static void transform(double[] rgb, Gamut gamut, double strength) {
        transform(rgb, gamut, strength, STOCK_RESTRAINT);
    }

    private static void transform(double[] rgb, Gamut gamut, double strength, double restraint) {
        if (strength <= 0.0) {
            return;
        }
        double r = decode(rgb[0]);
        double g = decode(rgb[1]);
        double b = decode(rgb[2]);
        if (gamut == Gamut.DISPLAY_P3) {
            double sr = 1.2249401 * r - 0.2249404 * g;
            double sg = -0.0420569 * r + 1.0420571 * g;
            double sb = -0.0196376 * r - 0.0786361 * g + 1.0982735 * b;
            r = sr;
            g = sg;
            b = sb;
        }
        double[] lab = new double[3];
        linearSrgbToOklab(r, g, b, lab);
        double L0 = lab[0];
        double a0 = lab[1];
        double b0 = lab[2];

        double[] out = new double[3];
        adjust(L0, a0, b0, restraint, out);

        double L = L0 + strength * (out[0] - L0);
        double a = a0 + strength * (out[1] - a0);
        double bb = b0 + strength * (out[2] - b0);

        // Back to the photo's gamut, keeping lightness and hue and giving up chroma if a colour
        // no longer fits.
        double[] lin = new double[3];
        if (!toGamut(L, a, bb, gamut, lin)) {
            double lo = 0.0;
            double hi = 1.0;
            for (int i = 0; i < 20; i++) {
                double mid = 0.5 * (lo + hi);
                if (toGamut(L, a * mid, bb * mid, gamut, lin)) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            toGamut(L, a * lo, bb * lo, gamut, lin);
        }
        rgb[0] = encode(lin[0]);
        rgb[1] = encode(lin[1]);
        rgb[2] = encode(lin[2]);
    }

    /** The look itself, at full strength: Oklab in, Oklab out. */
    private static void adjust(double L, double a, double b, double restraint, double[] out) {
        double C = Math.hypot(a, b);
        double h = Math.toDegrees(Math.atan2(b, a));
        if (h < 0) {
            h += 360.0;
        }

        // Hue-specific changes fade out for near-greys, so neutrals are not tinted.
        double colourful = smoothstep(0.012, 0.045, C);

        double chromaScale = 0.0;
        double hueShift = 0.0;
        double lightShift = 0.0;
        double weightSum = 0.0;
        for (double[] band : BANDS) {
            double w = bandWeight(h, band[0], band[1]);
            if (w > 0.0) {
                chromaScale += w * (band[2] - 1.0);
                hueShift += w * band[3];
                lightShift += w * band[4];
                weightSum += w;
            }
        }
        if (weightSum > 1.0) {
            chromaScale /= weightSum;
            hueShift /= weightSum;
            lightShift /= weightSum;
        }
        chromaScale = 1.0 + restraint * chromaScale * colourful;
        // Hue moves are part of the look either way, a little gentler on neutral photos.
        hueShift *= colourful * (0.5 + 0.5 * restraint);
        lightShift *= colourful;

        // Skin: gather skin hues a little towards one pleasant hue, only for skin-like chroma and
        // lightness.
        double skin = bandWeight(h, SKIN_HUE, SKIN_HALF_WIDTH)
                * smoothstep(0.02, 0.04, C) * (1.0 - smoothstep(0.12, 0.17, C))
                * smoothstep(0.30, 0.45, L) * (1.0 - smoothstep(0.88, 0.96, L));
        // The camera's own photos need little of it, and too much turns lips and cheeks ochre.
        hueShift += restraint * SKIN_PULL * skin * hueDelta(SKIN_HUE, h);

        double h2 = Math.toRadians(h + hueShift);
        double C2 = C * chromaScale * (1.0 - restraint * (1.0 - GLOBAL_CHROMA) * colourful);
        if (C2 > CHROMA_KNEE) {
            double over = C2 - CHROMA_KNEE;
            double calmed = CHROMA_KNEE + over / (1.0 + over / CHROMA_RANGE);
            C2 += restraint * (calmed - C2);
        }

        // Lightness: a gentle film S-curve, endpoints fixed.
        double L2 = L + lightShift * smoothstep(0.1, 0.3, L) * (1.0 - smoothstep(0.85, 1.0, L));
        if (L2 > 0.0 && L2 < 1.0) {
            L2 -= TONE_S * Math.sin(2.0 * Math.PI * L2) / (2.0 * Math.PI);
        }

        // Colour fades towards white in the highlights and towards neutral in deep shadows.
        C2 *= 1.0 - HIGHLIGHT_FADE * smoothstep(0.80, 1.0, L2);
        C2 *= 1.0 - SHADOW_FADE * (1.0 - smoothstep(0.04, 0.22, L2));

        double a2 = C2 * Math.cos(h2);
        double b2 = C2 * Math.sin(h2);

        // A touch of warmth in the mid-tones. Skin is warm already: on the camera's own photos,
        // more would only yellow it.
        double mid = smoothstep(0.05, 0.25, L2) * (1.0 - smoothstep(0.85, 1.0, L2));
        double rosy = bandWeight(h, ROSY_HUE, ROSY_HALF_WIDTH) * smoothstep(0.012, 0.030, C);
        mid *= 1.0 - (1.0 - restraint) * Math.min(1.0, 1.5 * rosy);
        a2 += WARM_A * mid;
        b2 += WARM_B * mid;

        out[0] = L2;
        out[1] = a2;
        out[2] = b2;
    }

    // ------------------------------------------------------------------------------- Helpers

    /** Raised-cosine weight of hue {@code h} in a band, 1 at the centre, 0 at the edges. */
    static double bandWeight(double h, double centre, double halfWidth) {
        double d = Math.abs(hueDelta(centre, h));
        if (d >= halfWidth) {
            return 0.0;
        }
        return 0.5 * (1.0 + Math.cos(Math.PI * d / halfWidth));
    }

    /** Signed shortest angle from {@code from} to {@code to}, in degrees, -180..180. */
    static double hueDelta(double to, double from) {
        double d = (to - from) % 360.0;
        if (d > 180.0) {
            d -= 360.0;
        } else if (d < -180.0) {
            d += 360.0;
        }
        return d;
    }

    static double smoothstep(double e0, double e1, double x) {
        double t = (x - e0) / (e1 - e0);
        if (t <= 0.0) {
            return 0.0;
        }
        if (t >= 1.0) {
            return 1.0;
        }
        return t * t * (3.0 - 2.0 * t);
    }

    static double decode(double v) {
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    static double encode(double v) {
        if (v <= 0.0) {
            return 0.0;
        }
        if (v >= 1.0) {
            return 1.0;
        }
        return v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055;
    }

    static void linearSrgbToOklab(double r, double g, double b, double[] lab) {
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        lab[0] = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
        lab[1] = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s;
        lab[2] = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
    }

    static void oklabToLinearSrgb(double L, double a, double b, double[] rgb) {
        double l = L + 0.3963377774 * a + 0.2158037573 * b;
        double m = L - 0.1055613458 * a - 0.0638541728 * b;
        double s = L - 0.0894841775 * a - 1.2914855480 * b;
        l = l * l * l;
        m = m * m * m;
        s = s * s * s;
        rgb[0] = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
        rgb[1] = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
        rgb[2] = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s;
    }

    /**
     * Converts Oklab to linear RGB in the given gamut. Returns false if the colour falls outside
     * it (beyond a tiny tolerance); {@code out} is filled either way.
     */
    private static boolean toGamut(double L, double a, double b, Gamut gamut, double[] out) {
        oklabToLinearSrgb(L, a, b, out);
        if (gamut == Gamut.DISPLAY_P3) {
            double r = out[0];
            double g = out[1];
            double bl = out[2];
            out[0] = 0.8224621 * r + 0.1775380 * g;
            out[1] = 0.0331941 * r + 0.9668058 * g;
            out[2] = 0.0170827 * r + 0.0723974 * g + 0.9105199 * bl;
        }
        final double eps = 1e-4;
        double max = Math.max(1.0, L);
        for (int i = 0; i < 3; i++) {
            if (out[i] < -eps || out[i] > max + eps) {
                return false;
            }
        }
        return true;
    }
}
