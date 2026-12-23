package io.github.bags156.rawdarkroom.photo;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns words into the same kind of fingerprint that {@link Eye} gives pictures. The closer the two
 * are, the better the words fit the picture.
 *
 * <p>This is the text half of TinyCLIP (Microsoft, MIT License). It reads word pieces one after the
 * other in three rounds. This is a new implementation in plain Java, see tools/learn.
 */
public final class Words {

    private static final String FILE = "words.bin";
    private static final int WIDTH = 256;
    private static final int HEADS = 4;
    private static final int HEAD = WIDTH / HEADS;
    private static final int ROUNDS = 3;
    /** Longest text, in pieces. */
    private static final int LONGEST = 77;
    private static final int GROUP = 16;
    /** Pieces: 256 bytes, the same at the end of a word, longer ones, and two marks. */
    private static final int END_OF_WORD = 256;
    private static final int PAIRS = 512;

    private static SoftReference<Words> loaded = new SoftReference<>(null);

    private final int[] byteToPiece = new int[256];
    /** For two pieces that follow each other, the piece they make. A lower one is made first. */
    private final Map<Integer, Integer> pairs;
    private final int start;
    private final int end;
    /** What each piece stands for: 4-bit steps, with a scale for every {@value #GROUP}. */
    private final byte[] scales;
    private final byte[] steps;
    private final float[] places;
    private final Eye.Round[] rounds = new Eye.Round[ROUNDS];
    private final Eye.Norm last;
    private final Layer name;
    /** What every text has in common. */
    private final float[] common;

    /** The one that ships with the app. */
    public static synchronized Words get() throws IOException {
        Words w = loaded.get();
        if (w == null) {
            InputStream in = Words.class.getResourceAsStream(FILE);
            if (in == null) {
                throw new IOException(FILE + " is missing");
            }
            try (DataInputStream d = new DataInputStream(new BufferedInputStream(in, 1 << 16))) {
                w = new Words(d);
            }
            loaded = new SoftReference<>(w);
        }
        return w;
    }

    private Words(DataInputStream d) throws IOException {
        if (d.readInt() != 0x57524431) { // "WRD1"
            throw new IOException("not a file of words");
        }
        for (int i = 0; i < 256; i++) {
            byteToPiece[d.readUnsignedByte()] = i;
        }
        int n = d.readInt();
        pairs = new HashMap<>(n * 3 / 2);
        byte[] b = new byte[4 * n];
        d.readFully(b);
        for (int i = 0; i < n; i++) {
            int two = (b[4 * i] & 255) << 24 | (b[4 * i + 1] & 255) << 16
                    | (b[4 * i + 2] & 255) << 8 | b[4 * i + 3] & 255;
            pairs.put(two, PAIRS + i);
        }
        start = PAIRS + n;
        end = start + 1;
        int pieces = end + 1;
        scales = new byte[2 * pieces * (WIDTH / GROUP)];
        d.readFully(scales);
        steps = new byte[pieces * WIDTH / 2];
        d.readFully(steps);
        places = Layer.halves(d, LONGEST * WIDTH);
        for (int i = 0; i < ROUNDS; i++) {
            rounds[i] = new Eye.Round(d);
        }
        last = new Eye.Norm(d);
        name = Layer.read(d, WIDTH, Eye.MARK, false);
        common = Layer.halves(d, Eye.MARK);
    }

    /**
     * What to compare with the fingerprints of photos: the direction in which photos of this differ
     * from photos of anything. Has length one.
     */
    public float[] search(String what) {
        float[] v = mark("a photo of " + what);
        for (int i = 0; i < v.length; i++) {
            v[i] -= common[i];
        }
        Eye.toLengthOne(v, 0, v.length);
        return v;
    }

    /** The fingerprint of a text. */
    float[] mark(String text) {
        int[] said = pieces(text);
        int n = said.length;
        float[] y = new float[n * WIDTH];
        for (int i = 0; i < n; i++) {
            meaning(said[i], y, i * WIDTH);
            for (int k = 0; k < WIDTH; k++) {
                y[i * WIDTH + k] += places[i * WIDTH + k];
            }
        }
        float[] z = new float[n * 3 * WIDTH];
        float[] x = new float[WIDTH];
        float[] heard = new float[WIDTH];
        float[] wide = new float[4 * WIDTH];
        for (Eye.Round r : rounds) {
            for (int i = 0; i < n; i++) {
                r.before.run(y, i * WIDTH, x, 0);
                r.ask.run(x, 0, z, i * 3 * WIDTH);
            }
            for (int i = 0; i < n; i++) {
                listen(z, i, heard);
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
        }
        last.run(y, (n - 1) * WIDTH, x, 0);
        float[] mark = new float[Eye.MARK];
        name.run(x, 0, mark, 0);
        Eye.toLengthOne(mark, 0, mark.length);
        return mark;
    }

    /** What piece {@code i} hears from itself and the pieces before it. */
    private static void listen(float[] z, int i, float[] heard) {
        Arrays.fill(heard, 0f);
        float[] share = new float[i + 1];
        for (int h = 0; h < HEADS; h++) {
            int q = 3 * i * WIDTH + h * HEAD;
            for (int j = 0; j <= i; j++) {
                int a = (3 * j + 1) * WIDTH + h * HEAD;
                float fit = 0f;
                for (int k = 0; k < HEAD; k++) {
                    fit += z[q + k] * z[a + k];
                }
                share[j] = fit / (float) Math.sqrt(HEAD);
            }
            Layer.shares(share, i + 1);
            for (int j = 0; j <= i; j++) {
                int t = (3 * j + 2) * WIDTH + h * HEAD;
                for (int k = 0; k < HEAD; k++) {
                    heard[h * HEAD + k] += share[j] * z[t + k];
                }
            }
        }
    }

    private void meaning(int piece, float[] y, int o) {
        int groups = WIDTH / GROUP;
        for (int g = 0; g < groups; g++) {
            int s = 2 * (piece * groups + g);
            float scale = Layer.half((scales[s] & 255) << 8 | scales[s + 1] & 255);
            for (int k = g * GROUP; k < (g + 1) * GROUP; k++) {
                int two = steps[(piece * WIDTH + k) / 2] & 255;
                y[o + k] = ((k % 2 == 0 ? two >> 4 : two & 15) - 8) * scale;
            }
        }
    }

    // ------------------------------------------------------------------------- Word pieces

    /** Cuts a text into the pieces the network knows, between the marks for start and end. */
    int[] pieces(String text) {
        List<Integer> out = new ArrayList<>();
        out.add(start);
        for (String word : words(text.toLowerCase(Locale.ROOT))) {
            pieces(word, out);
        }
        if (out.size() > LONGEST - 1) {
            out = out.subList(0, LONGEST - 1);
        }
        int[] all = new int[out.size() + 1];
        for (int i = 0; i < out.size(); i++) {
            all[i] = out.get(i);
        }
        all[out.size()] = end;
        return all;
    }

    /** Letters stay together, digits stand alone, and so do other signs that follow each other. */
    private static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            int from = i;
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            String ending = c == '\'' ? ending(text, i) : null;
            if (ending != null) {
                i += ending.length();
            } else if (Character.isLetter(c)) {
                while (i < n && Character.isLetter(text.charAt(i))) {
                    i++;
                }
            } else if (Character.isDigit(c)) {
                i++;
            } else {
                while (i < n && !Character.isWhitespace(text.charAt(i))
                        && !Character.isLetterOrDigit(text.charAt(i))) {
                    i++;
                }
            }
            out.add(text.substring(from, i));
        }
        return out;
    }

    private static String ending(String text, int i) {
        for (String s : new String[] {"'s", "'t", "'re", "'ve", "'m", "'ll", "'d"}) {
            if (text.startsWith(s, i)) {
                return s;
            }
        }
        return null;
    }

    private void pieces(String word, List<Integer> out) {
        byte[] b = word.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<Integer> parts = new ArrayList<>();
        for (byte v : b) {
            parts.add(byteToPiece[v & 255]);
        }
        parts.set(b.length - 1, parts.get(b.length - 1) + END_OF_WORD);
        while (parts.size() > 1) {
            int best = Integer.MAX_VALUE;
            for (int i = 0; i + 1 < parts.size(); i++) {
                Integer p = pairs.get(parts.get(i) << 16 | parts.get(i + 1));
                if (p != null && p < best) {
                    best = p;
                }
            }
            if (best == Integer.MAX_VALUE) {
                break;
            }
            for (int i = 0; i + 1 < parts.size(); i++) {
                Integer p = pairs.get(parts.get(i) << 16 | parts.get(i + 1));
                if (p != null && p == best) {
                    parts.set(i, p);
                    parts.remove(i + 1);
                }
            }
        }
        out.addAll(parts);
    }
}
