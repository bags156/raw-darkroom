package io.github.bags156.rawdarkroom.photo;

import java.io.DataInputStream;
import java.io.IOException;

/**
 * Sees what is in a picture: the kind of scene as a whole, and roughly where there is sky, people,
 * plants, water and everything else.
 *
 * <p>This is the picture half of TinyCLIP (Microsoft, MIT License), a network that learned from 15
 * million captioned photos which words fit a picture. It cuts the picture into 14 x 14 patches that
 * exchange what they know in ten rounds. This is a new implementation in plain Java, see
 * tools/learn.
 */
final class Eye {

    /** The network sees the picture at this size, whatever its shape. */
    static final int SIDE = 224;
    /** Patches in a row and in a column. */
    static final int ACROSS = 14;
    /** Length of the fingerprint of a scene. */
    static final int MARK = 512;
    /** Sky, person, plants, water, and everything solid. */
    static final int AREAS = 5;

    private static final int PATCH = SIDE / ACROSS;
    /** All patches, after one more place that collects the scene as a whole. */
    private static final int PLACES = 1 + ACROSS * ACROSS;
    private static final int WIDTH = 256;
    private static final int HEADS = 4;
    private static final int HEAD = WIDTH / HEADS;
    private static final int ROUNDS = 10;
    /** The words' own list: the last three, building, room and thing, are all solid. */
    private static final int KINDS = 7;
    private static final float[] MEAN = {0.48145466f, 0.4578275f, 0.40821073f};
    private static final float[] SPREAD = {0.26862954f, 0.26130258f, 0.27577711f};

    /** What was seen. */
    static final class Sight {
        /** The scene as a whole, a direction in {@link #MARK} dimensions. */
        final float[] mark = new float[MARK];
        /** For each area its share of each patch. */
        final float[][] areas = new float[AREAS][ACROSS * ACROSS];
    }

    static final class Norm {
        final float[] scale;
        final float[] offset;

        Norm(DataInputStream d) throws IOException {
            scale = Layer.halves(d, WIDTH);
            offset = Layer.halves(d, WIDTH);
        }

        void run(float[] x, int p, float[] y, int o) {
            float mean = 0f;
            for (int i = 0; i < WIDTH; i++) {
                mean += x[p + i];
            }
            mean /= WIDTH;
            float var = 0f;
            for (int i = 0; i < WIDTH; i++) {
                float d = x[p + i] - mean;
                var += d * d;
            }
            float k = (float) (1 / Math.sqrt(var / WIDTH + 1e-5));
            for (int i = 0; i < WIDTH; i++) {
                y[o + i] = (x[p + i] - mean) * k * scale[i] + offset[i];
            }
        }
    }

    /** One round of listening to each other and thinking. */
    static final class Round {
        final Norm before;
        /** What a place asks, what it answers to, and what it tells, side by side. */
        final Layer ask;
        final Layer hear;
        final Norm between;
        final Layer widen;
        final Layer narrow;

        Round(DataInputStream d) throws IOException {
            before = new Norm(d);
            ask = Layer.read(d, WIDTH, 3 * WIDTH, true);
            hear = Layer.read(d, WIDTH, WIDTH, true);
            between = new Norm(d);
            widen = Layer.read(d, WIDTH, 4 * WIDTH, true);
            narrow = Layer.read(d, 4 * WIDTH, WIDTH, true);
        }
    }

    private final Layer patches;
    private final float[] whole;
    private final float[] places;
    private final Norm start;
    private final Round[] rounds = new Round[ROUNDS];
    private final Norm end;
    private final Layer name;
    /** The words for each kind, in the same dimensions as a fingerprint. */
    private final float[] words;

    Eye(DataInputStream d) throws IOException {
        patches = Layer.readExact(d, 3 * PATCH * PATCH, WIDTH);
        whole = Layer.halves(d, WIDTH);
        places = Layer.halves(d, PLACES * WIDTH);
        start = new Norm(d);
        for (int i = 0; i < ROUNDS; i++) {
            rounds[i] = new Round(d);
        }
        end = new Norm(d);
        name = Layer.read(d, WIDTH, MARK, false);
        words = Layer.halves(d, KINDS * MARK);
    }

    /** @param rgb planes of {@link #SIDE} x {@link #SIDE} sRGB display values, 0..255 */
    Sight look(float[][] rgb, Rows rows) throws InterruptedException {
        return look(rgb, true, rows);
    }

    /** The fingerprint alone, which takes less time. */
    float[] mark(float[][] rgb, Rows rows) throws InterruptedException {
        return look(rgb, false, rows).mark;
    }

    private Sight look(final float[][] rgb, boolean everywhere, Rows rows)
            throws InterruptedException {
        final float[] y = new float[PLACES * WIDTH];
        rows.each(PLACES, 16, (from, to) -> {
            float[] x = new float[3 * PATCH * PATCH];
            for (int i = from; i < to; i++) {
                int o = i * WIDTH;
                if (i == 0) {
                    System.arraycopy(whole, 0, y, 0, WIDTH);
                } else {
                    int top = (i - 1) / ACROSS * PATCH;
                    int left = (i - 1) % ACROSS * PATCH;
                    for (int k = 0, n = 0; k < 3; k++) {
                        for (int r = 0; r < PATCH; r++) {
                            for (int c = 0; c < PATCH; c++, n++) {
                                x[n] = (rgb[k][(top + r) * SIDE + left + c] / 255f - MEAN[k])
                                        / SPREAD[k];
                            }
                        }
                    }
                    patches.run(x, 0, y, o);
                }
                for (int j = 0; j < WIDTH; j++) {
                    y[o + j] += places[o + j];
                }
                start.run(y, o, y, o);
            }
        });
        for (int i = 0; i + 1 < ROUNDS; i++) {
            round(rounds[i], y, prepare(rounds[i], y, rows), PLACES, rows);
        }
        Sight sight = new Sight();
        Round last = rounds[ROUNDS - 1];
        float[] z = prepare(last, y, rows);
        round(last, y, z, 1, rows);
        float[] tmp = new float[WIDTH];
        end.run(y, 0, tmp, 0);
        name.run(tmp, 0, sight.mark, 0);
        toLengthOne(sight.mark, 0, MARK);
        if (everywhere) {
            where(last, z, sight.areas, rows);
        }
        return sight;
    }

    /** What every place asks, answers to and tells, {@code 3 * WIDTH} numbers each. */
    private static float[] prepare(final Round r, final float[] y, Rows rows)
            throws InterruptedException {
        final float[] z = new float[PLACES * 3 * WIDTH];
        rows.each(PLACES, 8, (from, to) -> {
            float[] x = new float[WIDTH];
            for (int i = from; i < to; i++) {
                r.before.run(y, i * WIDTH, x, 0);
                r.ask.run(x, 0, z, i * 3 * WIDTH);
            }
        });
        return z;
    }

    /** One part of {@link #prepare}'s result, number by number instead of place by place. */
    private static float[] turned(float[] z, int part) {
        float[] t = new float[WIDTH * PLACES];
        for (int i = 0; i < PLACES; i++) {
            for (int k = 0; k < WIDTH; k++) {
                t[k * PLACES + i] = z[(3 * i + part) * WIDTH + k];
            }
        }
        return t;
    }

    /** The first {@code count} places listen to all others, and then think. */
    private static void round(final Round r, final float[] y, final float[] z, int count, Rows rows)
            throws InterruptedException {
        final float[] answers = turned(z, 1);
        final float scale = (float) (1 / Math.sqrt(HEAD));
        rows.each(count, 8, (from, to) -> {
            float[] heard = new float[WIDTH];
            float[] wide = new float[4 * WIDTH];
            float[] x = new float[WIDTH];
            for (int i = from; i < to; i++) {
                listen(z, 3 * i * WIDTH, answers, scale, z, 2 * WIDTH, 3 * WIDTH, heard);
                r.hear.run(heard, 0, x, 0);
                int o = i * WIDTH;
                for (int k = 0; k < WIDTH; k++) {
                    y[o + k] += x[k];
                }
                r.between.run(y, o, x, 0);
                r.widen.run(x, 0, wide, 0);
                Layer.gelu(wide, 0, wide.length);
                r.narrow.run(wide, 0, x, 0);
                for (int k = 0; k < WIDTH; k++) {
                    y[o + k] += x[k];
                }
            }
        });
    }

    /** Collects what the places tell, most from those whose answer fits the question. */
    private static void listen(float[] question, int q, float[] answers, float scale, float[] tells,
            int first, int step, float[] heard) {
        float[] share = new float[PLACES];
        java.util.Arrays.fill(heard, 0f);
        for (int h = 0; h < HEADS; h++) {
            java.util.Arrays.fill(share, 0f);
            Layer.add(answers, h * HEAD * PLACES, PLACES, PLACES, question, q + h * HEAD, HEAD,
                    scale, share, 0);
            Layer.shares(share, PLACES);
            Layer.add(tells, first + h * HEAD, step, HEAD, share, 0, PLACES, 1f, heard, h * HEAD);
        }
    }

    /**
     * Names every patch. In the last round each patch listens only to patches that tell the same,
     * which keeps it about itself instead of about the scene.
     */
    private void where(final Round last, final float[] z, final float[][] areas, Rows rows)
            throws InterruptedException {
        final float[] same = new float[PLACES * 3 * WIDTH];
        for (int i = 0; i < PLACES; i++) {
            int o = (3 * i + 2) * WIDTH;
            System.arraycopy(z, o, same, o, WIDTH);
            for (int h = 0; h < HEADS; h++) {
                toLengthOne(same, o + h * HEAD, HEAD);
            }
        }
        final float[] answers = turned(same, 2);
        rows.each(PLACES - 1, 8, (from, to) -> {
            float[] heard = new float[WIDTH];
            float[] x = new float[WIDTH];
            float[] mark = new float[MARK];
            float[] kinds = new float[KINDS];
            for (int i = from; i < to; i++) {
                listen(same, (3 * (i + 1) + 2) * WIDTH, answers, 20f, z, 2 * WIDTH, 3 * WIDTH, heard);
                last.hear.run(heard, 0, x, 0);
                end.run(x, 0, x, 0);
                name.run(x, 0, mark, 0);
                toLengthOne(mark, 0, MARK);
                for (int k = 0; k < KINDS; k++) {
                    float fit = 0f;
                    for (int j = 0; j < MARK; j++) {
                        fit += mark[j] * words[k * MARK + j];
                    }
                    kinds[k] = 130f * fit;
                }
                Layer.shares(kinds, KINDS);
                for (int k = 0; k < KINDS; k++) {
                    areas[Math.min(k, AREAS - 1)][i] += kinds[k];
                }
            }
        });
    }

    static void toLengthOne(float[] v, int o, int n) {
        double sum = 0;
        for (int i = o; i < o + n; i++) {
            sum += v[i] * v[i];
        }
        float k = (float) (1 / Math.max(1e-12, Math.sqrt(sum)));
        for (int i = o; i < o + n; i++) {
            v[i] *= k;
        }
    }
}
