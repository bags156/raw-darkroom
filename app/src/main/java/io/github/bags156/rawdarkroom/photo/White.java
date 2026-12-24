package io.github.bags156.rawdarkroom.photo;

/**
 * Finds the tint that lamps give a room. Phones leave some of it in, and what should be white comes
 * out yellow or green.
 */
final class White {

    /** A little warmth belongs to lamplight. So much of it stays, in steps of Lab. */
    private static final float WARM = 4.5f;
    /** Of what is more, this part is taken away. */
    private static final float PART = 0.7f;
    /** Green has no place in a white wall. */
    private static final float GREEN = 0.9f;
    /** The largest correction. */
    private static final float MOST = 13f;
    /** Greys and whites must fill at least this share of the picture to go by them. */
    private static final double ENOUGH = 0.06;

    private White() {
    }

    /**
     * @param lab   the photo
     * @param areas where there is what, as {@link Eye} gives it
     * @return factors for X and Z, or null if the photo is fine
     */
    static float[] balance(float[][] lab, float[][] areas) {
        int n = lab[0].length;
        double all = 0;
        double a = 0;
        double b = 0;
        double outside = 0;
        for (int i = 0; i < n; i++) {
            double open = areas[Edit.SKY][i] + areas[Edit.PLANTS][i] + areas[Edit.WATER][i];
            outside += open / n;
            // Bright and pale: walls, ceilings, paper, tiles. Skin is not.
            double c = Math.hypot(lab[1][i], lab[2][i]);
            double w = Math.max(0, 1 - c / 34) * unit((lab[0][i] - 35) / 25)
                    * unit((99 - lab[0][i]) / 6) * Math.max(0, 1 - open - areas[Edit.PERSON][i]);
            all += w;
            a += w * lab[1][i];
            b += w * lab[2][i];
        }
        // Daylight is as it should be, and an evening sky is meant to be warm.
        double inside = unit((0.45 - outside) / 0.25) * unit((all / n - ENOUGH) / 0.06);
        if (inside <= 0) {
            return null;
        }
        a /= all;
        b /= all;
        double less = Math.max(0, b - WARM) * PART;
        double red = a < 0.5 ? (a - 0.5) * GREEN : Math.max(0, a - 2.5) * PART;
        double size = Math.hypot(less, red);
        double k = inside * (size > MOST ? MOST / size : 1);
        less *= k;
        red *= k;
        if (Math.hypot(less, red) < 0.7) {
            return null;
        }
        // For a light grey: from its tint to what is left of it.
        double y = (72 + 16) / 116.0;
        double x = Math.pow((y + (a - red) / 500) / (y + a / 500), 3);
        double z = Math.pow((y - (b - less) / 200) / (y - b / 200), 3);
        return new float[] {(float) x, (float) z};
    }

    private static double unit(double v) {
        return Math.max(0, Math.min(1, v));
    }
}
