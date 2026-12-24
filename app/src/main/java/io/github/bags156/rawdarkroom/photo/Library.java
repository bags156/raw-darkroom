package io.github.bags156.rawdarkroom.photo;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What 25,000 photos by photographers have to say about a new one. The photos themselves are not
 * here, only what they add up to: 400 kinds of scene, the looks photographers gave them, how often,
 * and what each look does to such a scene. See tools/learn.
 */
final class Library {

    /** Numbers that sum up the content of a photo. */
    private static final int CONTENT = 64;
    private static final int ROW = 1 + CONTENT + Eye.AREAS;
    /** Looks that change light and colour the way an eye would wish, without a tint. */
    private static final List<String> NATURAL =
            java.util.Arrays.asList("Bright", "Airy", "Vivid", "Rich", "Warm", "Bold");
    /** Natural, but not in a black and white photo. */
    private static final String WARMING = "Warm";
    /** A change of so many steps is plain to see, and what each step less costs a natural look. */
    private static final double VISIBLE = 7;
    private static final double SEEN = 0.35;
    /** What natural looks add in depth, and how much more if they change little otherwise. */
    private static final double DEPTH = 0.12;
    private static final double MORE_DEPTH = 0.5;
    /** How red a wall may look next to how yellow it is. Beyond that it is pink. */
    private static final double PINK = 1;
    private static final double PINK_IN_WARM = 0.2;
    /** So many looks at the start are natural ones. */
    private static final int NATURAL_FIRST = 3;
    /** Kinds of scene that have a say. */
    private static final int NEIGHBOURS = 12;
    /** Families of words. */
    private static final int PEOPLE = 0;
    private static final int ANIMALS = 1;
    private static final int UNSURE = 9;
    private static final int PIXELS = Taste.SIDE * Taste.SIDE;

    /** What was found for a photo. */
    static final class Match {
        /** What is in the photo, in a word or two, the most certain first. */
        final List<String> words = new ArrayList<>();
        /** How many photos of the library are of scenes like this. */
        int photos;
        /** All looks but black and white, each worked out for this photo. */
        Look[] looks;
        Look mono;
        /** How well each look suits the photo; 0 is average. */
        float[] score;
        /** What each look makes of a few places in this photo. */
        float[][] effect;
        /** Looks that improve this photo without giving it a style of their own. */
        boolean[] natural;
    }

    private final int looks;
    private final String[] names;
    private final float[] mean;
    private final float[][] axes = new float[CONTENT][];
    private final float[] spread;
    private final float[] usualAreas;
    /** From content to the usual tone, tint, colourfulness and hue: {@link Look#SIZE} columns. */
    private final float[] usual;
    private final float[][] scenes;
    private final float[] sizes;
    private final float[][] share;
    private final float[][] deeds;
    private final float[] overall;
    /** Each look in brief, for telling how alike two are. */
    private final float[][] brief;
    private final float[] judgeMean;
    private final float[] judgeSpread;
    private final float[][] judge;
    private final String[] word;
    private final int[] family;
    private final float[][] asked;
    private final float[] askedMean;
    private final float[] askedSpread;

    Library(DataInputStream d) throws IOException {
        looks = d.readInt();
        names = new String[looks + 1];
        for (int i = 0; i <= looks; i++) {
            names[i] = d.readUTF();
        }
        mean = Layer.halves(d, Eye.MARK);
        for (int i = 0; i < CONTENT; i++) {
            axes[i] = Layer.halves(d, Eye.MARK);
        }
        spread = floats(d, CONTENT);
        usualAreas = floats(d, Eye.AREAS);
        usual = floats(d, ROW * Look.SIZE);
        int n = d.readInt();
        scenes = new float[n][];
        for (int i = 0; i < n; i++) {
            scenes[i] = Layer.halves(d, Eye.MARK);
        }
        sizes = floats(d, n);
        share = new float[n][];
        deeds = new float[n][];
        for (int i = 0; i < n; i++) {
            share[i] = Layer.halves(d, looks + 1);
        }
        for (int i = 0; i < n; i++) {
            deeds[i] = Layer.halves(d, looks * Look.SIZE);
        }
        overall = floats(d, looks + 1);
        brief = new float[looks][];
        for (int i = 0; i < looks; i++) {
            brief[i] = floats(d, Look.SIZE);
        }
        int features = d.readInt();
        judgeMean = floats(d, features);
        judgeSpread = floats(d, features);
        judge = new float[looks][];
        for (int i = 0; i < looks; i++) {
            judge[i] = floats(d, features + 1);
        }
        int w = d.readInt();
        word = new String[w];
        family = new int[w];
        asked = new float[w][];
        for (int i = 0; i < w; i++) {
            word[i] = d.readUTF();
            family[i] = d.readInt();
            asked[i] = Layer.halves(d, Eye.MARK);
        }
        askedMean = floats(d, w);
        askedSpread = floats(d, w);
    }

    private static float[] floats(DataInputStream d, int n) throws IOException {
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            v[i] = d.readFloat();
        }
        return v;
    }

    /**
     * Finds scenes like this one and works out each look for the photo.
     *
     * @param mark  the photo's fingerprint
     * @param areas shares of the areas at each place
     * @param first the photo in small as it was
     * @param lab   the same after what every photo gets
     */
    Match match(float[] mark, float[][] areas, float[][] first, float[][] lab) {
        float[] content = new float[ROW];
        content[0] = 1f;
        for (int i = 0; i < CONTENT; i++) {
            float s = 0f;
            for (int k = 0; k < Eye.MARK; k++) {
                s += (mark[k] - mean[k]) * axes[i][k];
            }
            content[1 + i] = s / spread[i];
        }
        for (int k = 0; k < Eye.AREAS; k++) {
            double s = 0;
            for (float v : areas[k]) {
                s += v;
            }
            content[1 + CONTENT + k] = (float) (s / areas[k].length - usualAreas[k]) / 0.2f;
        }
        float[] light = new float[Look.SHARES.length];
        float[] own = describe(lab, light);
        float[] there = new float[Look.SIZE];
        System.arraycopy(own, Look.SIZE, there, 0, Look.SIZE);
        for (int j = 0; j < Look.SIZE; j++) {
            float s = 0f;
            for (int i = 0; i < ROW; i++) {
                s += content[i] * usual[i * Look.SIZE + j];
            }
            own[j] = (own[j] - s) * there[j];
        }

        Match m = new Match();
        name(mark, areas[Edit.PERSON], m);

        // The most similar scenes, the nearer the more they count.
        int n = scenes.length;
        final float[] near = new float[n];
        for (int i = 0; i < n; i++) {
            near[i] = dot(scenes[i], mark);
        }
        int[] order = largest(near, NEIGHBOURS);
        double all = 0;
        double[] weight = new double[order.length];
        for (int i = 0; i < order.length; i++) {
            weight[i] = Math.exp((near[order[i]] - near[order[0]]) / 0.035) * Math.sqrt(sizes[order[i]]);
            all += weight[i];
        }
        float photos = 0f;
        double[] chosen = new double[looks];
        double[] sum = new double[looks];
        float[][] goal = new float[looks][Look.SIZE];
        for (int i = 0; i < order.length; i++) {
            int s = order[i];
            double w = weight[i] / all;
            if (w > 0.03) {
                photos += sizes[s];
            }
            for (int k = 0; k < looks; k++) {
                chosen[k] += w * share[s][k];
                double v = w * (share[s][k] + 0.02);
                sum[k] += v;
                for (int j = 0; j < Look.SIZE; j++) {
                    goal[k][j] += (float) (v * deeds[s][k * Look.SIZE + j]);
                }
            }
        }
        m.photos = Math.round(photos);
        float[] common = new float[looks];
        float people = share(areas[Edit.PERSON]);
        float outside = share(areas[Edit.SKY]) + share(areas[Edit.PLANTS]) + share(areas[Edit.WATER]);
        m.looks = new Look[looks];
        m.natural = new boolean[looks];
        double colour = 0;
        for (int i = 0; i < lab[0].length; i++) {
            colour += Math.hypot(lab[1][i], lab[2][i]) / lab[0].length;
        }
        boolean grey = colour < 3;
        for (int k = 0; k < looks; k++) {
            for (int j = 0; j < Look.SIZE; j++) {
                goal[k][j] /= (float) sum[k];
            }
            common[k] = (float) (chosen[k] * Math.pow((chosen[k] + 0.01) / (overall[k] + 0.01), 0.7));
            m.natural[k] = NATURAL.contains(names[k]) && !(grey && WARMING.equals(names[k]));
            m.looks[k] = look(k, goal[k], light, own, m.natural[k], first, lab, people,
                    outside);
        }
        m.mono = new Look(names[looks], looks);

        // How the result would strike the eye, foretold from the photo.
        float[] judged = new float[looks];
        float[] f = new float[judgeMean.length];
        System.arraycopy(content, 1, f, 0, CONTENT);
        System.arraycopy(own, 0, f, CONTENT, Look.SIZE);
        System.arraycopy(light, 0, f, CONTENT + Look.SIZE, light.length);
        for (int k = 0; k < looks; k++) {
            float s = judge[k][0];
            for (int i = 0; i < f.length; i++) {
                float v = (f[i] - judgeMean[i]) / judgeSpread[i];
                s += Math.max(-3f, Math.min(3f, v)) * judge[k][1 + i];
            }
            judged[k] = s;
        }
        standardise(common);
        standardise(judged);
        m.score = new float[looks];
        m.effect = new float[looks][];
        for (int k = 0; k < looks; k++) {
            m.score[k] = 0.5f * common[k] + judged[k] - dull(m.looks[k], lab, people, outside);
            m.effect[k] = effect(m.looks[k], lab);
            if (m.natural[k]) {
                m.score[k] -= (float) (SEEN * Math.max(0, VISIBLE - change(m.looks[k], first, lab)));
            }
        }
        return m;
    }

    /**
     * How far a look is from an improvement that most people would want: how much light, contrast
     * and colour it takes from a photo, how much it burns out, and above all whether it tints what
     * is grey or white, or the skin. Such looks are for choosing on purpose, not to be the first
     * suggestion.
     *
     * @param people  share of the picture that shows people, 0..1
     * @param outside share that shows sky, plants and water. Evening light may glow there.
     */
    static float dull(Look look, float[][] lab, float people, float outside) {
        int n = lab[0].length;
        double before = 0;
        double after = 0;
        double thing = 1e-6;
        double thingBefore = 0;
        double thingAfter = 0;
        double spread = 0;
        double spreadAfter = 0;
        double colour = 0;
        double left = 0;
        double burnt = 0;
        double crushed = 0;
        double grey = 0;
        double[] cast = new double[4];
        float[] shadows = new float[n];
        for (int i = 0; i < n; i++) {
            float x = Math.max(0f, Math.min(100f, lab[0][i]));
            float y = look.tone[(int) (x * Look.FINE)];
            float a = lab[1][i];
            float b = lab[2][i];
            double c = Math.hypot(a, b);
            double gain = look.colour[(int) Look.hue(a, b)];
            shadows[i] = x;
            before += x;
            after += y;
            // On a white background it is the thing in front that must not get dark.
            double front = Math.max(0, Math.min(1, (97 - x) / 8));
            thing += front;
            thingBefore += front * x;
            thingAfter += front * y;
            spread += x * x;
            spreadAfter += y * y;
            colour += c;
            left += c * gain;
            burnt += Math.max(0, y - Math.max(x, 96)) / 4;
            crushed += x > 8 ? Math.max(0, 8 - y) / 8 : 0;
            // Greys, whites and skin show a tint. Strong colours hide it.
            double w = Math.max(0, 1 - c / 28) * Math.min(1, y / 20);
            grey += w;
            cast[0] += w * a;
            cast[1] += w * b;
            cast[2] += w * (a * gain + look.red[(int) (y * Look.FINE)]);
            cast[3] += w * (b * gain + look.yellow[(int) (y * Look.FINE)]);
        }
        before /= n;
        after /= n;
        thingBefore /= thing;
        double darker = Math.max(0, Math.min(thingBefore, 62) - thingAfter / thing);
        double paler = Math.max(0, 1 - left / (colour + 1e-6));
        double flatter = Math.max(0, Math.sqrt(spread / n - before * before)
                - Math.sqrt(Math.max(0, spreadAfter / n - after * after)));
        java.util.Arrays.sort(shadows);
        float black = shadows[n / 20];
        double milky = Math.max(0, look.tone[(int) (black * Look.FINE)] - Math.max(8, black));
        double tinted = 0;
        if (grey > 0) {
            for (int i = 0; i < 4; i++) {
                cast[i] /= grey;
            }
            tinted = Math.max(0, tint(cast[2], cast[3]) - Math.max(1.5, tint(cast[0], cast[1])))
                    * Math.min(1, grey / n / 0.25) * (1 + 2 * Math.min(0.5, people))
                    * (1 - 0.75 * Math.min(1, outside / 0.5));
        }
        return (float) Math.min(4, 0.15 * darker + 0.12 * flatter + 0.08 * milky + 4 * paler
                + 6 * burnt / n + 4 * crushed / n + 0.45 * tinted);
    }

    /**
     * A look for this photo. A natural one that would hardly show is made stronger, for as long as
     * that does the photo no harm.
     */
    private Look look(int k, float[] goal, float[] light, float[] own, boolean natural,
            float[][] first, float[][] lab, float people, float outside) {
        Look l = new Look(names[k], k, goal, light, own, natural);
        if (!natural) {
            return l;
        }
        float harm = dull(l, lab, people, outside) + 0.2f;
        for (float more = 1.2f; more < 2.1f && change(l, first, lab) < VISIBLE; more += 0.2f) {
            float[] g = goal.clone();
            for (int i = 0; i < g.length; i++) {
                g[i] *= more;
            }
            Look stronger = new Look(names[k], k, g, light, own, true);
            if (dull(stronger, lab, people, outside) > harm) {
                break;
            }
            l = stronger;
        }
        l.depth = (float) (DEPTH + MORE_DEPTH * Math.max(0, 1 - change(l, first, lab) / VISIBLE));
        l.lessRed(pink(l, lab) * (float) (1 - Math.min(1, outside / 0.5)));
        return l;
    }

    /** How much too red a look makes what is grey or white. Lamplight on walls is meant to be beige. */
    private static float pink(Look look, float[][] lab) {
        double grey = 0;
        double a = 0;
        double b = 0;
        int n = lab[0].length;
        for (int i = 0; i < n; i++) {
            float x = Math.max(0f, Math.min(100f, lab[0][i]));
            float y = look.tone[(int) (x * Look.FINE)];
            float gain = look.colour[(int) Look.hue(lab[1][i], lab[2][i])];
            double w = Math.max(0, 1 - Math.hypot(lab[1][i], lab[2][i]) / 28)
                    * Math.max(0, Math.min(1, (y - 30) / 25));
            grey += w;
            a += w * (lab[1][i] * gain + look.red[(int) (y * Look.FINE)]);
            b += w * (lab[2][i] * gain + look.yellow[(int) (y * Look.FINE)]);
        }
        if (grey / n < 0.02) {
            return 0f;
        }
        double much = a / grey - PINK - PINK_IN_WARM * Math.max(0, b / grey);
        return (float) (Math.max(0, Math.min(4, much)) * Math.min(1, grey / n / 0.2));
    }

    private static float share(float[] area) {
        float sum = 0f;
        for (float v : area) {
            sum += v / area.length;
        }
        return sum;
    }

    /**
     * How much a look shows, in steps of lightness and colour. It has to show against the photo as it
     * was, and also against what every photo gets, or it would only take that back.
     */
    private static double change(Look look, float[][] first, float[][] lab) {
        double whole = 0;
        double own = 0;
        int n = lab[0].length;
        for (int i = 0; i < n; i++) {
            float x = Math.max(0f, Math.min(100f, lab[0][i]));
            float y = look.tone[(int) (x * Look.FINE)];
            float gain = look.colour[(int) Look.hue(lab[1][i], lab[2][i])];
            float a = lab[1][i] * gain + look.red[(int) (y * Look.FINE)];
            float b = lab[2][i] * gain + look.yellow[(int) (y * Look.FINE)];
            whole += far(y - first[0][i], a - first[1][i], b - first[2][i]);
            own += far(y - x, a - lab[1][i], b - lab[2][i]);
        }
        return Math.min(whole, own) / n;
    }

    private static double far(float l, float a, float b) {
        return Math.sqrt(l * l + a * a + b * b);
    }

    private static float[] effect(Look look, float[][] lab) {
        int step = Math.max(1, lab[0].length / 97);
        int n = (lab[0].length + step - 1) / step;
        float[] out = new float[3 * n];
        for (int j = 0; j < n; j++) {
            int i = j * step;
            float y = look.tone[(int) (Math.max(0f, Math.min(100f, lab[0][i])) * Look.FINE)];
            float gain = look.colour[(int) Look.hue(lab[1][i], lab[2][i])];
            out[3 * j] = y;
            out[3 * j + 1] = lab[1][i] * gain + look.red[(int) (y * Look.FINE)];
            out[3 * j + 2] = lab[2][i] * gain + look.yellow[(int) (y * Look.FINE)];
        }
        return out;
    }

    /** How different two looks make a photo, in steps of lightness and colour. */
    private static double apart(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i += 3) {
            sum += Math.sqrt((a[i] - b[i]) * (a[i] - b[i]) + (a[i + 1] - b[i + 1]) * (a[i + 1] - b[i + 1])
                    + (a[i + 2] - b[i + 2]) * (a[i + 2] - b[i + 2]));
        }
        return sum / (a.length / 3);
    }

    /** How tinted a grey looks. A little warmth is pleasant; green and purple are not. */
    private static double tint(double a, double b) {
        double warm = b > 0 ? Math.max(0, b - 3) * 0.7 : -b;
        return Math.hypot(a < 0 ? 1.6 * a : a, warm);
    }

    /**
     * The looks for a photo, the best first, but no two alike next to each other. It starts with
     * natural ones and those that were chosen several times before; styles come after them.
     *
     * @param liked how often each look was chosen before, by its number
     */
    List<Look> order(Match m, int[] liked) {
        List<Integer> left = new ArrayList<>();
        for (int k = 0; k < looks; k++) {
            left.add(k);
        }
        List<Look> out = new ArrayList<>();
        while (!left.isEmpty()) {
            int best = 0;
            double most = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < left.size(); i++) {
                int k = left.get(i);
                double v = m.score[k];
                if (out.size() < NATURAL_FIRST && !m.natural[k]
                        && (liked == null || k >= liked.length || liked[k] < 3)) {
                    v -= 100;
                }
                if (liked != null && k < liked.length) {
                    // A nudge only: a favourite must not come first on every photo.
                    v += Math.min(1, 0.3 * Math.log1p(liked[k]));
                }
                double alike = 0;
                for (int j = 0; j < out.size(); j++) {
                    double far = 0;
                    for (int q = 0; q < Look.SIZE; q++) {
                        double x = brief[k][q] - brief[out.get(j).number][q];
                        far += x * x;
                    }
                    alike = Math.max(alike, Math.exp(-far / 0.35) / (out.size() - j));
                }
                v -= 1.1 * alike;
                for (Look l : out) {
                    // Two that come out nearly the same on this photo are no choice.
                    v -= Math.max(0, 5 - apart(m.effect[k], m.effect[l.number]));
                }
                if (v > most) {
                    most = v;
                    best = i;
                }
            }
            out.add(m.looks[left.remove(best)]);
        }
        return out;
    }

    int size() {
        return looks + 1;
    }

    /**
     * Describes how a picture is toned.
     *
     * @param light receives its lightness at {@link Look#SHARES}
     * @return {@link Look#SIZE} numbers, and for each how much of the picture stands behind it, 0..1
     */
    static float[] describe(float[][] lab, float[] light) {
        float[] out = new float[2 * Look.SIZE];
        float[] sorted = lab[0].clone();
        Arrays.sort(sorted);
        for (int i = 0; i < light.length; i++) {
            double p = Look.SHARES[i] * (sorted.length - 1);
            int k = Math.min(sorted.length - 2, (int) p);
            light[i] = (float) (sorted[k] + (sorted[k + 1] - sorted[k]) * (p - k));
            out[i] = light[i];
            out[Look.SIZE + i] = 1f;
        }
        double[][] tint = new double[3][3];
        double[][] hue = new double[Look.HUES.length][3];
        for (int i = 0; i < PIXELS; i++) {
            double a = lab[1][i];
            double b = lab[2][i];
            double c = Math.sqrt(a * a + b * b);
            int zone = lab[0][i] <= 35f ? 0 : (lab[0][i] <= 65f ? 1 : 2);
            double grey = Math.max(0, Math.min(1, (20 - c) / 8));
            tint[zone][0] += grey * a;
            tint[zone][1] += grey * b;
            tint[zone][2] += grey;
            double strong = Math.max(0, Math.min(1, (c - 6) / 8));
            if (strong > 0) {
                float h = (float) Math.toDegrees(Math.atan2(b, a));
                for (int k = 0; k < Look.HUES.length; k++) {
                    double w = strong * Look.belongs(h, k);
                    if (w > 0) {
                        double off = h - Look.HUES[k];
                        off -= 360 * Math.floor((off + 180) / 360);
                        hue[k][0] += w * Math.log(Math.max(c, 1));
                        hue[k][1] += w * off;
                        hue[k][2] += w;
                    }
                }
            }
        }
        for (int z = 0; z < 3; z++) {
            float there = (float) Math.min(1, tint[z][2] / PIXELS / 0.05);
            for (int j = 0; j < 2; j++) {
                out[Look.TINT + 2 * z + j] = (float) (tint[z][j] / (tint[z][2] + 40));
                out[Look.SIZE + Look.TINT + 2 * z + j] = there;
            }
        }
        for (int k = 0; k < Look.HUES.length; k++) {
            float there = (float) Math.min(1, hue[k][2] / PIXELS / 0.02);
            out[Look.COLOUR + k] = (float) (hue[k][0] / (hue[k][2] + 1e-6));
            out[Look.HUE + k] = (float) (hue[k][1] / (hue[k][2] + 1e-6));
            out[Look.SIZE + Look.COLOUR + k] = there;
            out[Look.SIZE + Look.HUE + k] = there;
        }
        return out;
    }

    /** Puts what is in the photo into words, but only as far as that is fairly certain. */
    private void name(float[] mark, float[] people, Match m) {
        int n = word.length;
        double[] p = new double[n];
        double most = Double.NEGATIVE_INFINITY;
        float[] fit = new float[n];
        for (int i = 0; i < n; i++) {
            fit[i] = dot(asked[i], mark);
            most = Math.max(most, fit[i]);
        }
        double all = 0;
        for (int i = 0; i < n; i++) {
            p[i] = Math.exp(100 * (fit[i] - most));
            all += p[i];
        }
        // Several questions can stand for one word.
        List<String> found = new ArrayList<>();
        List<double[]> sure = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int at = found.indexOf(word[i]);
            if (at < 0) {
                at = found.size();
                found.add(word[i]);
                sure.add(new double[] {0, 0, family[i]});
            }
            double[] s = sure.get(at);
            s[0] += p[i] / all;
            s[1] = Math.max(s[1], (fit[i] - askedMean[i]) / askedSpread[i]);
        }
        int first = -1;
        int likely = 0;
        for (int i = 0; i < found.size(); i++) {
            double[] s = sure.get(i);
            boolean certain = s[2] == UNSURE ? s[0] >= 0.9 && s[1] >= 4 : s[0] >= 0.4 && s[1] >= 1.3;
            if (certain && (first < 0 || s[0] > sure.get(first)[0])) {
                first = i;
            }
            if (s[0] > sure.get(likely)[0]) {
                likely = i;
            }
        }
        // A picture filled by a person is about the person, whatever they wear or stand next to.
        double filled = 0;
        for (float v : people) {
            filled += v / people.length;
        }
        if (filled > 0.28 && sure.get(likely)[2] != ANIMALS) {
            first = found.indexOf("People");
        }
        if (first < 0) {
            return;
        }
        m.words.add(found.get(first));
        int second = -1;
        for (int i = 0; i < found.size(); i++) {
            double[] s = sure.get(i);
            // One kind of thing is only named once. People, and what is easily mistaken, are only
            // named when that is certain.
            if (i != first && s[2] != sure.get(first)[2] && s[2] != PEOPLE && s[2] != UNSURE
                    && s[0] >= 0.02 && s[1] >= 1.7
                    && (second < 0 || s[1] > sure.get(second)[1])) {
                second = i;
            }
        }
        if (second >= 0) {
            m.words.add(found.get(second));
        }
    }

    private static float dot(float[] a, float[] b) {
        float s = 0f;
        for (int i = 0; i < a.length; i++) {
            s += a[i] * b[i];
        }
        return s;
    }

    private static int[] largest(float[] v, int count) {
        int[] out = new int[Math.min(count, v.length)];
        boolean[] used = new boolean[v.length];
        for (int i = 0; i < out.length; i++) {
            int best = -1;
            for (int k = 0; k < v.length; k++) {
                if (!used[k] && (best < 0 || v[k] > v[best])) {
                    best = k;
                }
            }
            used[best] = true;
            out[i] = best;
        }
        return out;
    }

    private static void standardise(float[] v) {
        double mean = 0;
        for (float x : v) {
            mean += x / v.length;
        }
        double var = 0;
        for (float x : v) {
            var += (x - mean) * (x - mean) / v.length;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) ((v[i] - mean) / (Math.sqrt(var) + 1e-9));
        }
    }
}
