package io.github.bags156.rawdarkroom.core;

/**
 * The camera's own colour rendering: the Natural look for photos this app develops itself.
 *
 * <p>Its aim is the calm, clear rendering that Hasselblad-era OnePlus phones were liked for:
 * clean blacks, steady middle tones, skin and reds that keep their hue, greens and skies that are
 * never vivid. A gentle contrast curve acts partly on red, green and blue separately, as film
 * does, which adds depth without looking processed. Small hue-by-hue adjustments follow in Oklab,
 * a perceptual colour space, with a soft ceiling on neon colours.
 *
 * <p>Greys stay exactly grey, so white balance is the camera's. The look is this project's own,
 * tuned by comparing brightness and colour statistics of published sample photos. It
 * contains no data from, and is not affiliated with, Hasselblad, OPPO or OnePlus.
 */
public final class FilmLook {

    /** How the look is set for one photo. The defaults suit an ordinary daylight scene. */
    public static final class Settings {
        /** Strength of the contrast curve: 1 for a picture developed from RAW. */
        public double tone = 1.0;
        /** Strength of the colour enrichment, on the same scale. */
        public double colour = 1.0;
        /** Strength of the hue adjustments. */
        public double hue = 1.0;
        /** Overall strength, 0 = no change: the slider in the settings. */
        public double strength = 1.0;
    }

    private static final int SIZE = 33;

    // The contrast curve, as display values 0..255 in and out. Middle grey (118) stays put.
    private static final double[] IN =  {0, 14, 27, 41, 60, 85, 118, 162, 189, 221, 240, 255};
    private static final double[] OUT = {0,  3,  9, 19, 38, 69, 118, 169, 195, 223, 240.5, 255};
    private static final double[] SLOPE = slopes(IN, OUT);

    /** How much of the curve acts on each channel by itself; the rest acts on brightness. */
    private static final double PER_CHANNEL = 0.45;

    // Hue bands in Oklab degrees, fading in and out with a raised cosine.
    //                                    centre  half  chroma  hue   light
    //                                            width scale   shift shift
    private static final double[][] BANDS = {
        /* reds: never orange        */ {  27,    26,   1.00,  -1.5, -0.004},
        /* skin and orange: as it is */ {  56,    24,   0.97,  -1.5,  0.004},
        /* yellows                   */ { 100,    22,   0.95,   0.0,  0.000},
        /* greens: calm, true        */ { 138,    34,   0.92,  -2.0, -0.006},
        /* cyans                     */ { 205,    28,   0.94,  +1.5,  0.000},
        /* skies: clear, not vivid   */ { 252,    26,   0.98,  +1.5, -0.006},
        /* deep blues: not purple    */ { 280,    26,   0.96,  -3.0, -0.006},
        /* purples and magentas      */ { 325,    30,   0.96,   0.0,  0.000},
    };

    /** Colours stronger than this are held back softly instead of turning neon. */
    private static final double KNEE = 0.15;
    private static final double RANGE = 0.13;
    private static final double GLOBAL_CHROMA = 1.0;

    private FilmLook() {
    }

    public static Lut3D build(final Settings s) {
        return Lut3D.build(SIZE, rgb -> transform(rgb, s));
    }

    /** One display colour, 0..1 per channel, in place. */
    static void transform(double[] rgb, Settings s) {
        double amount = Math.max(0, Math.min(1, s.strength));
        if (amount <= 0) {
            return;
        }
        double r0 = NaturalColour.decode(rgb[0]);
        double g0 = NaturalColour.decode(rgb[1]);
        double b0 = NaturalColour.decode(rgb[2]);
        double tone = s.tone * amount;

        // The curve on each channel, and on brightness alone.
        double r1 = NaturalColour.decode(curve(rgb[0], tone));
        double g1 = NaturalColour.decode(curve(rgb[1], tone));
        double b1 = NaturalColour.decode(curve(rgb[2], tone));
        double y = 0.2126 * r0 + 0.7152 * g0 + 0.0722 * b0;
        double gain = y <= 1e-7 ? 0
                : NaturalColour.decode(curve(NaturalColour.encode(y), tone)) / y;
        double r = r1 * PER_CHANNEL + r0 * gain * (1 - PER_CHANNEL);
        double g = g1 * PER_CHANNEL + g0 * gain * (1 - PER_CHANNEL);
        double b = b1 * PER_CHANNEL + b0 * gain * (1 - PER_CHANNEL);

        double[] lab = new double[3];
        NaturalColour.linearSrgbToOklab(r, g, b, lab);
        double l = lab[0];
        double c = Math.hypot(lab[1], lab[2]);
        double h = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        if (h < 0) {
            h += 360;
        }
        // Near-greys are left alone, so nothing neutral picks up a tint.
        double colourful = NaturalColour.smoothstep(0.010, 0.040, c);
        double scale = 0;
        double shift = 0;
        double light = 0;
        double weight = 0;
        for (double[] band : BANDS) {
            double w = NaturalColour.bandWeight(h, band[0], band[1]);
            scale += w * (band[2] - 1);
            shift += w * band[3];
            light += w * band[4];
            weight += w;
        }
        if (weight > 1) {
            scale /= weight;
            shift /= weight;
            light /= weight;
        }
        double k = amount * colourful;
        double c2 = c * (1 + k * s.colour * (GLOBAL_CHROMA * (1 + scale) - 1));
        if (c2 > KNEE) {
            double over = c2 - KNEE;
            c2 += amount * (KNEE + over / (1 + over / RANGE) - c2);
        }
        double h2 = Math.toRadians(h + k * s.hue * shift);
        l += k * s.colour * light * NaturalColour.smoothstep(0.15, 0.35, l)
                * (1 - NaturalColour.smoothstep(0.85, 1.0, l)) * Math.min(1, c / 0.10);
        // Colour thins out in the very brightest tones, as it does on film.
        c2 *= 1 - amount * 0.30 * NaturalColour.smoothstep(0.90, 1.0, l);

        double[] lin = new double[3];
        fit(l, c2 * Math.cos(h2), c2 * Math.sin(h2), lin);
        for (int i = 0; i < 3; i++) {
            rgb[i] = NaturalColour.encode(lin[i]);
        }
    }

    /** To linear sRGB, giving up colour but not brightness or hue where it does not fit. */
    private static void fit(double l, double a, double b, double[] lin) {
        NaturalColour.oklabToLinearSrgb(l, a, b, lin);
        if (inside(lin)) {
            return;
        }
        double lo = 0;
        double hi = 1;
        for (int i = 0; i < 18; i++) {
            double mid = 0.5 * (lo + hi);
            NaturalColour.oklabToLinearSrgb(l, a * mid, b * mid, lin);
            if (inside(lin)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        NaturalColour.oklabToLinearSrgb(l, a * lo, b * lo, lin);
    }

    private static boolean inside(double[] lin) {
        for (double v : lin) {
            if (v < -1e-4 || v > 1 + 1e-4) {
                return false;
            }
        }
        return true;
    }

    /** The contrast curve on a 0..1 display value; {@code strength} 0 leaves it alone. */
    static double curve(double v, double strength) {
        double x = Math.max(0, Math.min(1, v)) * 255;
        int i = 0;
        while (i < IN.length - 2 && x > IN[i + 1]) {
            i++;
        }
        double span = IN[i + 1] - IN[i];
        double t = (x - IN[i]) / span;
        double t2 = t * t;
        double t3 = t2 * t;
        double full = OUT[i] * (2 * t3 - 3 * t2 + 1) + OUT[i + 1] * (3 * t2 - 2 * t3)
                + span * (SLOPE[i] * (t3 - 2 * t2 + t) + SLOPE[i + 1] * (t3 - t2));
        return Math.max(0, Math.min(1, (x + strength * (full - x)) / 255));
    }

    /** The display value, 0..1, that the curve turns into {@code out}. */
    public static double before(double out, double strength) {
        double lo = 0;
        double hi = 1;
        for (int i = 0; i < 24; i++) {
            double mid = 0.5 * (lo + hi);
            if (curve(mid, strength) < out) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return 0.5 * (lo + hi);
    }

    /** Slopes for a smooth curve through the points that never overshoots (Fritsch-Carlson). */
    private static double[] slopes(double[] x, double[] y) {
        int n = x.length;
        double[] d = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            d[i] = (y[i + 1] - y[i]) / (x[i + 1] - x[i]);
        }
        double[] m = new double[n];
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) {
            double a = x[i] - x[i - 1];
            double b = x[i + 1] - x[i];
            m[i] = (a + b) * 3 / ((2 * b + a) / d[i - 1] + (b + 2 * a) / d[i]);
        }
        return m;
    }
}
