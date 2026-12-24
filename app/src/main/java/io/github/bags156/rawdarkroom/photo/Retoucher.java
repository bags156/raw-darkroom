package io.github.bags156.rawdarkroom.photo;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.util.List;

/**
 * Edits a photo the way photographers finish photos like it. {@link #study} looks at the photo
 * once: the {@link Eye} sees what is in it, {@link Taste} decides what needs repair, and the
 * {@link Library} finds photos like it and works out their looks for this one. {@link #apply} then
 * gives the photo one of those {@link Look}s, at any size and strength.
 */
public final class Retoucher {

    /** How much of the repair to do. The looks do the rest. */
    static final float REPAIR = 0.8f;
    /** So much darker on average, in steps of lightness, a repair may make an ordinary photo. */
    private static final double DARKER = 3;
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
    private static final String LIBRARY = "looks.bin";
    /** 36 MB in memory: Android may have it back when it runs low. */
    private static SoftReference<Retoucher> loaded = new SoftReference<>(null);

    private final Eye eye;
    private final Taste taste;
    private final Library library;

    private Retoucher() throws IOException {
        try (DataInputStream d = open(FILE, 0x45594531)) { // "EYE1"
            eye = new Eye(d);
            taste = new Taste(d);
            end(d);
        }
        try (DataInputStream d = open(LIBRARY, 0x4C4F4B31)) { // "LOK1"
            library = new Library(d);
            end(d);
        }
    }

    private static DataInputStream open(String file, int kind) throws IOException {
        InputStream in = Retoucher.class.getResourceAsStream(file);
        if (in == null) {
            throw new IOException("the app is incomplete: " + file + " is missing");
        }
        DataInputStream d = new DataInputStream(new BufferedInputStream(in, 1 << 16));
        if (d.readInt() != kind) {
            d.close();
            throw new IOException(file + " is not the expected file");
        }
        return d;
    }

    private static void end(DataInputStream d) throws IOException {
        if (d.read() != -1) {
            throw new IOException("unexpected data at the end");
        }
    }

    /** The one that ships with the app. */
    public static synchronized Retoucher get() throws IOException {
        Retoucher r = loaded.get();
        if (r == null) {
            r = new Retoucher();
            loaded = new SoftReference<>(r);
        }
        return r;
    }

    /** How many looks there are, and so numbers for {@link Plan#looks}. */
    public int looks() {
        return library.size();
    }

    /** What was found out about one photo. Good for any size it is shown or saved at. */
    public static final class Plan {
        /** The networks' own numbers, see {@link Edit}. */
        final float[] said;
        final float skinLightness;
        final int width;
        final int height;
        final float[][] areas;
        final float[] skin;
        final float[] light;
        /** How pale each place is, 1 or less: a sky that is deep already need not get deeper. */
        final float[] pale;
        /** How much of the repair to do. */
        private float repair = REPAIR;
        /** How many times as much light a RAW photo gets, 1 or more. */
        private float exposure = 1f;
        /** Factors for X and Z that take the tint of lamps out, or null. */
        private float[] white;
        private Library library;
        private Library.Match match;

        private Plan(float[] said, float skinLightness, int width, int height, float[][] areas,
                float[] skin, float[] light, float[] pale) {
            this.said = said;
            this.skinLightness = skinLightness;
            this.width = width;
            this.height = height;
            this.areas = areas;
            this.skin = skin;
            this.light = light;
            this.pale = pale;
        }

        /** What is in the photo, in a word or two; empty if that is not clear. */
        public List<String> words() {
            return match.words;
        }

        /** How many photos of the library are of scenes like this one. */
        public int photos() {
            return match.photos;
        }

        /**
         * The looks worked out for this photo, the one that suits it best first.
         *
         * @param liked how often each look was chosen before, by {@link #number}; may be null
         */
        public List<Look> looks(int[] liked) {
            return library.order(match, liked);
        }

        public Look blackAndWhite() {
            return match.mono;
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
            s.append("; ").append(match.words).append(", like ").append(match.photos)
                    .append(" photos; looks");
            for (Look l : looks(null)) {
                s.append(' ').append(l.name).append(' ')
                        .append(Math.round(10 * match.score[l.number]) / 10f);
            }
            return s.toString();
        }
    }

    /** The place of a look among {@link #looks} numbers, the same for every photo. */
    public static int number(Look look) {
        return look.number;
    }

    /** The fingerprint of a photo, to compare with those of {@link Words}. Has length one. */
    public float[] mark(Picture photo, Space space, Rows rows) throws InterruptedException {
        float[][] seen = Grid.small(photo, Eye.SIDE, Eye.SIDE, rows);
        space.toSrgb(seen);
        return eye.mark(seen, rows);
    }

    /** Looks at a photo and finds the looks for it. */
    public Plan study(Picture photo, Space space, Rows rows) throws InterruptedException {
        return study(photo, space, rows, false);
    }

    /** @param raw whether this comes straight from the sensor, where it is often dark */
    public Plan study(Picture photo, Space space, Rows rows, boolean raw)
            throws InterruptedException {
        final int side = Eye.SIDE;
        final float[][] seen = Grid.small(photo, side, side, rows);
        space.toSrgb(seen);
        final int[] px = new int[side * side];
        for (int i = 0; i < px.length; i++) {
            px[i] = 0xFF000000 | to8(seen[0][i]) << 16 | to8(seen[1][i]) << 8 | to8(seen[2][i]);
        }
        float exposure = raw ? exposure(seen) : 1f;
        expose(seen, exposure);
        Eye.Sight sight = eye.look(seen, rows);

        int s = Taste.SIDE;
        float[][] small = new float[3][];
        for (int k = 0; k < 3; k++) {
            small[k] = Grid.shrink(seen[k], side, side, s, s);
        }
        float[][] lab = Space.lab(small);
        final float[][] first = lab;
        // As in the training, where faint edges did not count.
        float[][] rough = fit(sight, small, s, s, 4, 2e-3, 1e-6, rows);
        float[] stats = Taste.describe(lab, rough, skin(lab, rough));
        float[] said = taste.decide(sight.mark, stats);

        double k = Math.min(1, MAP / (double) Math.max(photo.width(), photo.height()));
        int w = Math.max(1, (int) Math.round(photo.width() * k));
        int h = Math.max(1, (int) Math.round(photo.height() * k));
        small = Grid.small(photo, w, h, rows);
        space.toSrgb(small);
        expose(small, exposure);
        lab = Space.lab(small);
        int reach = (int) Math.max(1, Math.round(REACH * Math.max(w, h)));
        float[][] areas = fit(sight, small, w, h, reach, 1e-3, 0, rows);
        float[] skin = Grid.blur(skin(lab, areas), w, h, Math.max(w, h) / 500.0, rows);
        // What is taken for a sky but is a deep blue already, such as a screen or a painted wall, must
        // not get deeper.
        float[] pale = new float[w * h];
        for (int i = 0; i < pale.length; i++) {
            pale[i] = clamp((70f - (float) Math.hypot(lab[1][i], lab[2][i])) / 25f);
        }
        Plan plan = new Plan(said, Taste.skinLightness(stats), w, h, areas, skin, lab[0], pale);
        plan.exposure = exposure;

        // A repair may deepen a sky, but not make the photo as a whole dark.
        double before = 0;
        for (float v : plan.light) {
            before += v / plan.light.length;
        }
        double darker = before - lightAfter(plan);
        double allowed = DARKER + Math.max(0, before - 60) * 0.4;
        if (darker > allowed) {
            plan.repair *= (float) (allowed / darker);
        }

        // The looks start from the repaired photo, so that is what has to be measured.
        lab = repaired(plan, px, rows);
        plan.white = White.balance(lab, rough);
        if (plan.white != null) {
            lab = repaired(plan, px, rows);
        }
        plan.library = library;
        plan.match = library.match(sight.mark, rough, first, lab);
        return plan;
    }

    /** How many times as much light a photo from the sensor needs to look ordinary. */
    private static float exposure(float[][] seen) {
        int n = seen[0].length;
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            y[i] = 0.2126f * Space.LIGHT[to8(seen[0][i])] + 0.7152f * Space.LIGHT[to8(seen[1][i])]
                    + 0.0722f * Space.LIGHT[to8(seen[2][i])];
        }
        java.util.Arrays.sort(y);
        double wanted = Math.log(0.17 / Math.max(0.002, y[n / 2])) / Math.log(2) * 0.75;
        // A photo that has bright places already is of something dark, such as a night.
        double room = Math.log(1 / Math.max(0.002, y[n - 1 - n / 200])) / Math.log(2) + 0.8;
        return (float) Math.pow(2, Math.max(0, Math.min(2.5, Math.min(wanted, room))));
    }

    /** Does what {@link #apply} does with more light, for display values. */
    private static void expose(float[][] rgb, float times) {
        if (times <= 1f) {
            return;
        }
        for (int i = 0; i < rgb[0].length; i++) {
            float r = Space.LIGHT[to8(rgb[0][i])];
            float g = Space.LIGHT[to8(rgb[1][i])];
            float b = Space.LIGHT[to8(rgb[2][i])];
            float k = times / (1f + (times - 1f) * (0.2126f * r + 0.7152f * g + 0.0722f * b));
            rgb[0][i] = Math.min(255f, Space.shown(r * k));
            rgb[1][i] = Math.min(255f, Space.shown(g * k));
            rgb[2][i] = Math.min(255f, Space.shown(b * k));
        }
    }

    /** The small copy of a photo after its repair, in Lab at the size the library works with. */
    private static float[][] repaired(Plan plan, final int[] px, Rows rows)
            throws InterruptedException {
        final int side = Eye.SIDE;
        final float[][] out = new float[3][side * side];
        apply(plan, null, 1f, new Picture() {
            @Override
            public int width() {
                return side;
            }

            @Override
            public int height() {
                return side;
            }

            @Override
            public void read(int y, int count, int[] argb) {
                System.arraycopy(px, y * side, argb, 0, count * side);
            }
        }, Space.SRGB, rows, (argb, y, count) -> {
            for (int i = 0; i < count * side; i++) {
                for (int c = 0; c < 3; c++) {
                    out[c][y * side + i] = argb[i] >> 16 - 8 * c & 255;
                }
            }
        });
        float[][] small = new float[3][];
        for (int c = 0; c < 3; c++) {
            small[c] = Grid.shrink(out[c], side, side, Taste.SIDE, Taste.SIDE);
        }
        return Space.lab(small);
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

    /** How light the photo is on average once it is repaired. */
    private static double lightAfter(Plan plan) {
        float[] e = Edit.of(plan.said, plan.repair, plan.skinLightness, 1f);
        Edit.Curve curve = new Edit.Curve(e);
        int n = plan.light.length;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            float v = plan.skin[i] * e[Edit.SKIN];
            for (int k = 0; k < Eye.AREAS; k++) {
                float more = e[Edit.AREA + 4 * k];
                v += plan.areas[k][i] * (k == 0 && more < 0f ? more * plan.pale[i] : more);
            }
            float l = curve.at(plan.light[i]);
            sum += l + clamp(l / 16f) * clamp((100f - l) / 14f) * v;
        }
        return sum / n;
    }

    /**
     * Edits a photo.
     *
     * @param look     one of the plan's, or null for the repair alone
     * @param strength 0 for the original, 1 for the look, and anything in between
     */
    public static void apply(Plan plan, Look look, float strength, Picture photo, Space space,
            Rows rows, Picture.Sink sink) throws InterruptedException {
        apply(plan, look, strength, Tune.NONE, photo, space, rows, sink);
    }

    /** The same, with what the hand adds after the look. */
    public static void apply(final Plan plan, final Look look, final float strength, final Tune tune,
            final Picture photo, Space space, Rows rows, final Picture.Sink sink)
            throws InterruptedException {
        final float[] e = Edit.of(plan.said, plan.repair, plan.skinLightness, 1f);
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
                float more = e[Edit.AREA + 4 * k];
                lighter[i] += share * (k == 0 && more < 0f ? more * plan.pale[i] : more);
                contrast[i] += share * e[Edit.AREA + 4 * k + 1];
                colour[i] += share * e[Edit.AREA + 4 * k + 2];
                hue[i] += share * e[Edit.AREA + 4 * k + 3];
            }
            light[i] = curve.at(plan.light[i]);
        }
        final Surroundings around = new Surroundings(light, gw, gh, rows);
        final float[][] maps = {lighter, contrast, colour, hue, plan.skin, plan.areas[0]};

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
        // A tuned photo is mixed with the original before it is tuned, others at the very end.
        final boolean tuned = !tune.isNone();
        final boolean mix = tuned && strength < 1f;
        final float keep = tuned ? 0f : 1f - strength;
        final float whole = 1f - keep;
        final float[] tones = tune.tones(steps + 1, FINE);
        final float gain0 = plan.exposure;
        final float depth = look == null ? 0f : look.depth;
        final float whiteX = plan.white == null ? 1f : plan.white[0];
        final float whiteZ = plan.white == null ? 1f : plan.white[1];
        final float[] mono = new float[steps];
        for (int i = 0; i < steps; i++) {
            mono[i] = middle[i] * 8f * (float) Math.tanh((i / FINE - 50f) / 22f);
        }
        rows.each(h, 32, (first, end) -> {
            int[] px = new int[w * (end - first)];
            photo.read(first, end - first, px);
            float[][] line = new float[maps.length][gw + 1];
            float[] lineLighter = line[0];
            float[] lineContrast = line[1];
            float[] lineColour = line[2];
            float[] lineHue = line[3];
            float[] lineSkin = line[4];
            float[] lineSky = line[5];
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
                    float fx = to[0] * r + to[1] * g + to[2] * b;
                    float fy = to[3] * r + to[4] * g + to[5] * b;
                    float fz = to[6] * r + to[7] * g + to[8] * b;
                    float l0 = 0f;
                    float a0 = 0f;
                    float b0 = 0f;
                    if (mix) {
                        float s0 = Space.seen(fy);
                        l0 = 116f * s0 - 16f;
                        a0 = 500f * (Space.seen(fx) - s0);
                        b0 = 200f * (s0 - Space.seen(fz));
                    }
                    if (gain0 > 1f) {
                        // More light, but white stays white.
                        float gain = gain0 / (1f + (gain0 - 1f) * (fy > 1f ? 1f : fy));
                        fx *= gain;
                        fy *= gain;
                        fz *= gain;
                    }
                    fx = Space.seen(whiteX * fx);
                    fy = Space.seen(fy);
                    fz = Space.seen(whiteZ * fz);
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

                    if (look != null && look.mono) {
                        // Red filter: skin gets lighter, a blue sky darker.
                        float m = 0.12f * ra + 0.10f * (rb < 0f ? rb : 0f);
                        m = n + (m < -6f ? -6f : (m > 6f ? 6f : m));
                        m = m < 0f ? 0f : (m > 100f ? 100f : m);
                        n = m + mono[(int) (m * FINE)];
                        ra = 0f;
                        rb = 1.2f * middle[(int) (n * FINE)];
                    } else if (look != null) {
                        float l = n;
                        float sky = 1.7f * (lineSky[i] + (lineSky[i + 1] - lineSky[i]) * u);
                        sky = sky > 1f ? 1f : sky;
                        float vivid = (float) Math.sqrt(ra * ra + rb * rb);
                        float intense = (vivid - STRONG) * (1f / (STRONGEST - STRONG));
                        intense = intense < 0f ? 0f : (intense > 1f ? 1f : intense);
                        float at = l * Look.FINE;
                        int q = (int) at;
                        n = look.tone[q] + (look.tone[q + 1] - look.tone[q]) * (at - q);
                        // Less for faces, where it would show every line, and for smooth skies.
                        float apart = (l - near) * depth * (1f - 0.75f * skin) * (1f - 0.5f * sky);
                        n += middle[(int) (n * FINE)] * (apart < -8f ? -8f : (apart > 8f ? 8f : apart));
                        n = n < 0f ? 0f : (n > 100f ? 100f : n);
                        float face = 1.7f * skin;
                        face = face > 1f ? 1f : face;
                        if (n < l) {
                            // Faces stay out of the dark.
                            n += (l - n) * 0.85f * face;
                        } else {
                            // A face that is light already would lose its shape and its colour.
                            float pale = (l - 56f) * (1f / 16f);
                            n -= (n - l) * 0.8f * face * (pale < 0f ? 0f : (pale > 1f ? 1f : pale));
                            // Lighter tones must not wash the sky out.
                            n -= (n - l) * 0.8f * sky;
                            // A strong red has no lighter version. It would only turn pink.
                            n -= (n - l) * 0.7f * intense;
                        }
                        int h360 = (int) (Look.hue(ra, rb) + 0.5f);
                        float gain = look.colour[h360];
                        if (gain > 1f) {
                            gain = 1f + (gain - 1f) * (1f - 0.8f * intense);
                        }
                        // Skin must not turn ruddy, and even less grey.
                        gain = 1f + (gain - 1f) * (1f - (gain > 1f ? 0.85f * skin : 0.95f * face))
                                * (vivid < 6f ? vivid * (1f / 6f) : 1f);
                        float up = (n > 1f ? n : 1f) / (l > 1f ? l : 1f);
                        up = up < 0.3f ? 0.3f : (up > 2f ? 2f : up);
                        root = (float) Math.sqrt(up);
                        gain *= root * (float) Math.sqrt(root);
                        v = look.turn[h360] * (1f - 0.8f * skin);
                        v2 = v * v;
                        cos = (1f - v2 * (0.5f - v2 * (1f / 24f))) * gain;
                        sin = v * (1f - v2 * (1f / 6f)) * gain;
                        q = (int) (n * Look.FINE);
                        float clean = 1f - 0.75f * skin;
                        float reds = look.red[q] * (look.red[q] < 0f ? 1f - 0.95f * face : clean);
                        if (reds > 0f && rb < 4f) {
                            // Warmth turns blue into purple, so skies and blue things take little.
                            float blue = rb < -12f ? 1f : (rb < 0f ? rb * (-1f / 12f) : 0f);
                            float cold = (4f - rb) * 0.1f;
                            reds *= 1f - 0.85f * (cold > 1f ? 1f : cold) * (blue > sky ? blue : sky);
                        }
                        float a = ra * cos - rb * sin + reds;
                        rb = ra * sin + rb * cos + look.yellow[q] * clean;
                        ra = a;
                    }

                    if (tuned) {
                        if (mix) {
                            n = l0 + (n - l0) * strength;
                            ra = a0 + (ra - a0) * strength;
                            rb = b0 + (rb - b0) * strength;
                            n = n < 0f ? 0f : (n > 100f ? 100f : n);
                        }
                        float at = n * FINE;
                        int q = (int) at;
                        float l = tones[q] + (tones[q + 1] - tones[q]) * (at - q);
                        float up = (l > 2f ? l : 2f) / (n > 2f ? n : 2f);
                        float gain = (float) Math.sqrt(up > 2f ? 2f : up);
                        if (tune.colour < 0f) {
                            gain *= 1f + tune.colour;
                        } else {
                            float vivid = (float) Math.sqrt(ra * ra + rb * rb);
                            gain *= 1f + 0.8f * tune.colour * (1f - 0.6f * skin)
                                    * (1f - 0.7f * clamp((vivid - STRONG) / (STRONGEST - STRONG)));
                        }
                        n = l;
                        float warmer = tune.warmth * clamp(n / 14f) * clamp((103f - n) / 12f);
                        ra = ra * gain + 3f * warmer;
                        rb = rb * gain + 15f * warmer;
                    }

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
                    r = (c >> 16 & 255) * keep + (Space.shown(r) + grain) * whole;
                    g = (c >> 8 & 255) * keep + (Space.shown(g) + grain) * whole;
                    b = (c & 255) * keep + (Space.shown(b) + grain) * whole;
                    px[o + x] = 0xFF000000 | to8(r) << 16 | to8(g) << 8 | to8(b);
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
