package io.github.bags156.rawdarkroom.photo;

/**
 * Which part of the sensor the photo shows, at what size, and how the lens bends it: for each
 * pixel of the photo, the place on the sensor it comes from.
 */
public final class RawView {

    public final int width;
    public final int height;
    private final double left;
    private final double top;
    private final double stepX;
    private final double stepY;
    /** Lens distortion as Android describes it, or null: k1, k2, k3, p1, p2 and fx, fy, cx, cy. */
    private final float[] lens;
    private final double fx;
    private final double fy;
    private final double cx;
    private final double cy;

    private RawView(int width, int height, double left, double top, double stepX, double stepY,
            float[] lens, double fx, double fy, double cx, double cy) {
        this.width = width;
        this.height = height;
        this.left = left;
        this.top = top;
        this.stepX = stepX;
        this.stepY = stepY;
        this.lens = lens;
        this.fx = fx;
        this.fy = fy;
        this.cx = cx;
        this.cy = cy;
    }

    /** The whole sensor, one to one. */
    public static RawView whole(RawInfo info) {
        return new RawView(info.width & ~1, info.height & ~1, 0, 0, 1, 1, null, 1, 1, 0, 0);
    }

    /**
     * A crop given in 0..1 of the sensor. Zoomed crops are drawn up to twice as large as their
     * pixels: with a burst that is real detail, beyond that it would be padding.
     *
     * @param aspect width / height wanted, or 0 for the crop's own; the crop is trimmed to fit
     */
    public static RawView crop(RawInfo info, double l, double t, double r, double b, double aspect) {
        double w = (r - l) * info.width;
        double h = (b - t) * info.height;
        double x = l * info.width;
        double y = t * info.height;
        if (aspect > 0 && w / h > aspect * 1.001) {
            x += (w - h * aspect) / 2;
            w = h * aspect;
        } else if (aspect > 0 && w / h < aspect * 0.999) {
            y += (h - w / aspect) / 2;
            h = w / aspect;
        }
        double scale = Math.max(1, Math.min(2, info.width / w));
        int ow = (int) Math.round(w * scale) & ~1;
        int oh = (int) Math.round(h * scale) & ~1;
        return new RawView(ow, oh, x, y, w / ow, h / oh, null, 1, 1, 0, 0);
    }

    /** Photo pixels per sensor pixel, more than 1 when zoomed in. */
    double scale() {
        return 1 / stepX;
    }

    /** The same view with lens distortion removed; focal lengths and centre in sensor pixels. */
    public RawView straightened(float[] k, double focalX, double focalY, double centreX,
            double centreY) {
        return new RawView(width, height, left, top, stepX, stepY, k.clone(), focalX, focalY,
                centreX, centreY);
    }

    /** Sensor position of photo pixel (x, y); whole numbers are pixel centres on both sides. */
    void map(double x, double y, float[] out) {
        double u = left + (x + 0.5) * stepX - 0.5;
        double v = top + (y + 0.5) * stepY - 0.5;
        if (lens != null) {
            double a = (u - cx) / fx;
            double b = (v - cy) / fy;
            double r2 = a * a + b * b;
            double radial = 1 + r2 * (lens[0] + r2 * (lens[1] + r2 * lens[2]));
            double c = a * radial + lens[3] * 2 * a * b + lens[4] * (r2 + 2 * a * a);
            double d = b * radial + lens[4] * 2 * a * b + lens[3] * (r2 + 2 * b * b);
            u = c * fx + cx;
            v = d * fy + cy;
        }
        out[0] = (float) u;
        out[1] = (float) v;
    }
}
