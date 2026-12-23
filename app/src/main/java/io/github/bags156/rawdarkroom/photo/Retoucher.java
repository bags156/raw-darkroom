package io.github.bags156.rawdarkroom.photo;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;

/**
 * Edits a photo the way a photographer would finish a picture like it. {@link #study} looks at the
 * photo once: the {@link Eye} sees what is in it, and {@link Taste} decides on an {@link Edit}.
 * {@link #apply} then carries that out at any size and strength.
 */
public final class Retoucher {

    /** The networks learned to be careful. At this size their edits are as clear as they should be. */
    static final float BOLDNESS = 2.3f;
    /** Longest side of the maps of a photo. */
    private static final int MAP = 512;
    /** How far around a place counts when maps are fitted to edges, as a share of the photo. */
    private static final double REACH = 0.156;
    /** Colours this far from grey begin to count as strong, and at the second distance fully do. */
    private static final float STRONG = 28f;
    private static final float STRONGEST = 68f;
    /** Steps per unit of lightness in the tables. */
    private static final float FINE = 8f;

    private static final String FILE = "eye.bin";
    /** 34 MB in memory: Android may have it back when it runs low. */
    private static SoftReference<Retoucher> loaded = new SoftReference<>(null);

    private final Eye eye;
    private final Taste taste;

    private Retoucher(DataInputStream d) throws IOException {
        if (d.readInt() != 0x45594531) { // "EYE1"
            throw new IOException("not the expected file");
        }
        eye = new Eye(d);
        taste = new Taste(d);
        if (d.read() != -1) {
            throw new IOException("unexpected data at the end");
        }
    }

    /** The one that ships with the app. */
    public static synchronized Retoucher get() throws IOException {
        Retoucher r = loaded.get();
        if (r == null) {
            InputStream in = Retoucher.class.getResourceAsStream(FILE);
            if (in == null) {
                throw new IOException("the app is incomplete: " + FILE + " is missing");
            }
            try (DataInputStream d = new DataInputStream(new BufferedInputStream(in, 1 << 16))) {
                r = new Retoucher(d);
            }
            loaded = new SoftReference<>(r);
        }
        return r;
    }

    /** What to do with one photo, whatever size it is shown or saved at. */
    public static final class Plan {
        /** The networks' own numbers, see {@link Edit}. */
        final float[] said;
        final float skinLightness;
        final int width;
        final int height;
        final float[][] areas;
        final float[] skin;
        final float[] light;

        private Plan(float[] said, float skinLightness, int width, int height, float[][] areas,
                float[] skin, float[] light) {
            this.said = said;
            this.skinLightness = skinLightness;
            this.width = width;
            this.height = height;
            this.areas = areas;
            this.skin = skin;
            this.light = light;
        }

        /** The same photo with another edit. */
        Plan with(float[] numbers) {
            return new Plan(numbers, skinLightness, width, height, areas, skin, light);
        }

        /** What was seen and decided, in short, for the log. */
        @Override
        public String toString() {
            StringBuilder s = new StringBuilder("sees");
            String[] names = {"sky", "people", "plants", "water", "solid"};
            for (int k = 0; k < names.length; k++) {
                float sum = 0f;
                for (float v : areas[k]) {
                    sum += v;
                }
                s.append(' ').append(names[k]).append(' ')
                        .append(Math.round(100 * sum / areas[k].length)).append('%');
            }
            s.append("; does");
            for (float v : Edit.of(said, BOLDNESS, skinLightness, 1f)) {
                s.append(' ').append(Math.round(v * 100) / 100f);
            }
            return s.toString();
        }
    }

    /** Looks at a photo and decides what to do with it. */
    public Plan study(Picture photo, Space space, Rows rows) throws InterruptedException {
        final int side = Eye.SIDE;
        float[][] seen = Grid.small(photo, side, side, rows);
        space.toSrgb(seen);
        Eye.Sight sight = eye.look(seen, rows);

        int s = Taste.SIDE;
        float[][] small = new float[3][];
        for (int k = 0; k < 3; k++) {
            small[k] = Grid.shrink(seen[k], side, side, s, s);
        }
        float[][] lab = Space.lab(small);
        // As in the training, where faint edges did not count.
        float[][] areas = fit(sight, small, s, s, 4, 2e-3, 1e-6, rows);
        float[] stats = Taste.describe(lab, areas, skin(lab, areas));
        float[] said = taste.decide(sight.mark, stats);

        double k = Math.min(1, MAP / (double) Math.max(photo.width(), photo.height()));
        int w = Math.max(1, (int) Math.round(photo.width() * k));
        int h = Math.max(1, (int) Math.round(photo.height() * k));
        small = Grid.small(photo, w, h, rows);
        space.toSrgb(small);
        lab = Space.lab(small);
        int reach = (int) Math.max(1, Math.round(REACH * Math.max(w, h)));
        areas = fit(sight, small, w, h, reach, 1e-3, 0, rows);
        float[] skin = Grid.blur(skin(lab, areas), w, h, Math.max(w, h) / 500.0, rows);
        return new Plan(said, Taste.skinLightness(stats), w, h, areas, skin, lab[0]);
    }

    private static float[][] fit(Eye.Sight sight, float[][] rgb, int w, int h, int radius,
            double eps, double even, Rows rows) throws InterruptedException {
        float[][] maps = new float[Eye.AREAS][];
        for (int k = 0; k < maps.length; k++) {
            maps[k] = Grid.enlarge(sight.areas[k], Eye.ACROSS, Eye.ACROSS, w, h);
        }
        return Grid.fit(rgb, maps, w, h, radius, eps, even, rows);
    }

    private static float[] skin(float[][] lab, float[][] areas) {
        float[] skin = new float[lab[0].length];
        for (int i = 0; i < skin.length; i++) {
            skin[i] = Taste.skin(lab[0][i], lab[1][i], lab[2][i]) * areas[Edit.PERSON][i];
        }
        return skin;
    }

    /**
     * Carries out a plan.
     *
     * @param strength 0 for nothing, 1 for what suits the photo, up to 1.5 for more
     */
    public static void apply(final Plan plan, float strength, final Picture photo, Space space,
            Rows rows, final Picture.Sink sink) throws InterruptedException {
        final float[] e = Edit.of(plan.said, BOLDNESS * strength, plan.skinLightness,
                Math.min(1f, strength));
        final Edit.Curve curve = new Edit.Curve(e);
        final int w = photo.width();
        final int h = photo.height();
        final int gw = plan.width;
        final int gh = plan.height;

        // What the areas add up to at each place of the maps.
        final int size = gw * gh;
        final float[] lighter = new float[size];
        final float[] contrast = new float[size];
        final float[] colour = new float[size];
        final float[] hue = new float[size];
        float[] light = new float[size];
        for (int i = 0; i < size; i++) {
            lighter[i] = plan.skin[i] * e[Edit.SKIN];
            for (int k = 0; k < Eye.AREAS; k++) {
                float share = plan.areas[k][i];
                lighter[i] += share * e[Edit.AREA + 4 * k];
                contrast[i] += share * e[Edit.AREA + 4 * k + 1];
                colour[i] += share * e[Edit.AREA + 4 * k + 2];
                hue[i] += share * e[Edit.AREA + 4 * k + 3];
            }
            light[i] = curve.at(plan.light[i]);
        }
        final Surroundings around = new Surroundings(light, gw, gh, rows);
        final float[][] maps = {lighter, contrast, colour, hue, plan.skin};

        // What depends on lightness alone.
        final int steps = (int) (100 * FINE) + 1;
        final float[] middle = new float[steps];
        final float[] red = new float[steps];
        final float[] yellow = new float[steps];
        final float[] warm = new float[steps];
        for (int i = 0; i < steps; i++) {
            float n = i / FINE;
            middle[i] = clamp(n / 16f) * clamp((100f - n) / 14f);
            float dark = clamp(1f - n / 45f);
            float mid = 1f - Math.min(1f, Math.abs((n - 50f) / 40f));
            float bright = clamp((n - 55f) / 40f);
            float fade = clamp(n / 12f) * clamp((101f - n) / 8f);
            float k = fade / (dark + mid + bright + 1e-6f);
            red[i] = k * (dark * e[Edit.TINT] + mid * e[Edit.TINT + 2] + bright * e[Edit.TINT + 4]);
            yellow[i] = k * (dark * e[Edit.TINT + 1] + mid * e[Edit.TINT + 3]
                    + bright * e[Edit.TINT + 5]);
            warm[i] = fade * e[Edit.SKIN + 1];
        }

        final int[] column = new int[w];
        final float[] part = new float[w];
        final int[] column2 = new int[w];
        final float[] part2 = new float[w];
        for (int x = 0; x < w; x++) {
            float p = place(x, w, gw);
            column[x] = (int) p;
            part[x] = p - column[x];
            p = place(x, w, around.width);
            column2[x] = (int) p;
            part2[x] = p - column2[x];
        }
        final float[] to = space.toXyz;
        final float[] from = space.fromXyz;
        final float more = e[Edit.COLOUR];
        rows.each(h, 32, (first, end) -> {
            int[] px = new int[w * (end - first)];
            photo.read(first, end - first, px);
            float[][] line = new float[maps.length][gw + 1];
            float[] lineLighter = line[0];
            float[] lineContrast = line[1];
            float[] lineColour = line[2];
            float[] lineHue = line[3];
            float[] lineSkin = line[4];
            float[] lineAround = new float[around.rowLength()];
            int stride = lineAround.length / Surroundings.RANGES;
            float[] linear = Space.LIGHT;
            for (int y = first; y < end; y++) {
                around.row(place(y, h, around.height), lineAround);
                float p = place(y, h, gh);
                int g0 = (int) p;
                int g1 = Math.min(gh - 1, g0 + 1);
                float t = p - g0;
                for (int k = 0; k < maps.length; k++) {
                    float[] m = maps[k];
                    for (int i = 0; i < gw; i++) {
                        float v = m[g0 * gw + i];
                        line[k][i] = v + (m[g1 * gw + i] - v) * t;
                    }
                    line[k][gw] = line[k][gw - 1];
                }
                int o = (y - first) * w;
                for (int x = 0; x < w; x++) {
                    int c = px[o + x];
                    float r = linear[c >> 16 & 255];
                    float g = linear[c >> 8 & 255];
                    float b = linear[c & 255];
                    float fx = Space.seen(to[0] * r + to[1] * g + to[2] * b);
                    float fy = Space.seen(to[3] * r + to[4] * g + to[5] * b);
                    float fz = Space.seen(to[6] * r + to[7] * g + to[8] * b);
                    float was = 116f * fy - 16f;

                    int i = column[x];
                    float u = part[x];
                    float skin = lineSkin[i] + (lineSkin[i + 1] - lineSkin[i]) * u;
                    float n = curve.at(was);
                    float near = Surroundings.at(lineAround, stride, column2[x], part2[x], n);
                    n += middle[(int) (n * FINE)]
                            * ((lineContrast[i] + (lineContrast[i + 1] - lineContrast[i]) * u)
                            * (n - near) + lineLighter[i] + (lineLighter[i + 1] - lineLighter[i]) * u);
                    n = n < 0f ? 0f : (n > 100f ? 100f : n);
                    float ca = 500f * (fx - fy);
                    float cb = 200f * (fy - fz);
                    // A strong red or blue keeps what it has. More would make it glow.
                    float strong = ca * ca + cb * cb;
                    strong = strong <= STRONG * STRONG ? 0f
                            : Math.min(1f, ((float) Math.sqrt(strong) - STRONG) * (1f / (STRONGEST - STRONG)));
                    if (n > was) {
                        n = was + (n - was) * (1f - 0.7f * strong);
                    }

                    // Colour goes along with light, a little less than fully.
                    float ratio = (n > 1f ? n : 1f) / (was > 1f ? was : 1f);
                    float root = (float) Math.sqrt(ratio);
                    ratio = root * (float) Math.sqrt(root);
                    ratio = ratio < 0.6f ? 0.6f : (ratio > 1.5f ? 1.5f : ratio);
                    float own = 1f + lineColour[i] + (lineColour[i + 1] - lineColour[i]) * u;
                    float all = 1f + more * (1f - 0.6f * skin);
                    ratio *= (own > 0f ? own : 0f) * (all > 0f ? all : 0f);
                    if (ratio > 1f) {
                        ratio = 1f + (ratio - 1f) * (1f - 0.9f * strong);
                    }
                    ca *= ratio;
                    cb *= ratio;
                    // A small turn, so the start of the series for sine and cosine is enough.
                    float v = (lineHue[i] + (lineHue[i + 1] - lineHue[i]) * u) * (1f - 0.8f * skin);
                    float v2 = v * v;
                    float cos = 1f - v2 * (0.5f - v2 * (1f / 24f));
                    float sin = v * (1f - v2 * (1f / 6f - v2 * (1f / 120f)));
                    int k = (int) (n * FINE);
                    float tint = 1f - 0.5f * skin;
                    float ra = ca * cos - cb * sin + red[k] * tint;
                    float rb = ca * sin + cb * cos + yellow[k] * tint + warm[k] * skin;

                    fy = (n + 16f) * (1f / 116f);
                    fx = Space.light(fy + ra * (1f / 500f));
                    fz = Space.light(fy - rb * (1f / 200f));
                    fy = Space.light(fy);
                    r = from[0] * fx + from[1] * fy + from[2] * fz;
                    g = from[3] * fx + from[4] * fy + from[5] * fz;
                    b = from[6] * fx + from[7] * fy + from[8] * fz;
                    float max = r > g ? (r > b ? r : b) : (g > b ? g : b);
                    if (max > 1f) {
                        // Too bright a colour for the screen gets darker, not another colour.
                        float min = r < g ? (r < b ? r : b) : (g < b ? g : b);
                        float down = 1f / (1f + 0.7f * (max - 1f) * (1f - (min > 0f ? min : 0f) / max));
                        r *= down;
                        g *= down;
                        b *= down;
                    }
                    // A trace of noise hides the steps between 8-bit levels in smooth skies.
                    float grain = grain(x, y);
                    px[o + x] = 0xFF000000 | to8(Space.shown(r) + grain) << 16
                            | to8(Space.shown(g) + grain) << 8 | to8(Space.shown(b) + grain);
                }
            }
            sink.rows(px, first, end - first);
        });
    }

    /** Where a pixel of a line of {@code n} is on a map with {@code size} places. */
    private static float place(int x, int n, int size) {
        return Math.max(0f, Math.min(size - 1f, (x + 0.5f) * size / n - 0.5f));
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    /** Fixed, unnoticeable noise of about half an 8-bit step. */
    private static float grain(int x, int y) {
        int n = x * 374761393 + y * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n >>> 16) & 0xFF) * (0.9f / 255f) - 0.45f;
    }

    private static int to8(float v) {
        int i = (int) (v + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }
}
