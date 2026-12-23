package io.github.bags156.rawdarkroom.photo;

import java.util.function.IntBinaryOperator;

/** Pictures drawn by rule, for tests. No photo is in this repository. */
final class Scenes {

    /** A picture that is held in memory, and can be edited into another one. */
    static final class Drawn implements Picture, Picture.Sink {
        final int w;
        final int h;
        final int[] px;

        Drawn(int w, int h) {
            this.w = w;
            this.h = h;
            px = new int[w * h];
        }

        @Override
        public int width() {
            return w;
        }

        @Override
        public int height() {
            return h;
        }

        @Override
        public void read(int y, int count, int[] argb) {
            System.arraycopy(px, y * w, argb, 0, count * w);
        }

        @Override
        public void rows(int[] argb, int y, int count) {
            System.arraycopy(argb, 0, px, y * w, count * w);
        }

        /** Mean of a channel (16, 8 or 0 bits up) over a part of the picture, in 256ths. */
        double mean(int shift, int left, int top, int right, int bottom) {
            double sum = 0;
            int n = 0;
            for (int y = top * h / 256; y < bottom * h / 256; y++) {
                for (int x = left * w / 256; x < right * w / 256; x++) {
                    sum += px[y * w + x] >> shift & 255;
                    n++;
                }
            }
            return sum / n;
        }

        double light(int left, int top, int right, int bottom) {
            return 0.299 * mean(16, left, top, right, bottom)
                    + 0.587 * mean(8, left, top, right, bottom)
                    + 0.114 * mean(0, left, top, right, bottom);
        }
    }

    private Scenes() {
    }

    /** @param colour of a place given in 256ths of the width and height */
    static Drawn draw(int w, int h, IntBinaryOperator colour) {
        Drawn d = new Drawn(w, h);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                d.px[y * w + x] = colour.applyAsInt(x * 256 / w, y * 256 / h);
            }
        }
        return d;
    }

    static int rgb(int r, int g, int b) {
        return 0xFF000000 | clamp(r) << 16 | clamp(g) << 8 | clamp(b);
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int texture(int x, int y, int size) {
        int n = x * 374761393 + y * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n >>> 16) & 0xFF) * size / 128 - size;
    }

    /** Pale sky with clouds, hills, and a meadow. */
    static Drawn meadow(int w, int h) {
        return draw(w, h, (x, y) -> {
            if (y < 128) {
                int cloud = Math.max(0, 60 - Math.abs(y - 50 - x / 8) * 3);
                return rgb(130 + y / 2 + cloud, 170 + y / 3 + cloud, 225 + cloud / 2);
            }
            if (y < 150 + (x - 128) * (x - 128) / 800) {
                return rgb(80 + texture(x, y, 8), 100 + texture(x, y, 8), 95);
            }
            return rgb(85 + texture(x, y, 22), 120 + texture(x, y, 22), 50 + texture(x, y, 14));
        });
    }

    /** A dim room: a wall with a lamp, a wooden floor. */
    static Drawn room(int w, int h) {
        return draw(w, h, (x, y) -> {
            int d = (x - 180) * (x - 180) + (y - 80) * (y - 80);
            int glow = 9000 / (90 + d / 12);
            if (d < 500) {
                return rgb(250, 232, 190);
            }
            if (y > 190) {
                int plank = y / 16 % 2 * 6 + texture(x / 8, y, 5);
                return rgb(70 + plank + glow / 2, 48 + plank + glow / 3, 32 + plank + glow / 5);
            }
            return rgb(88 + glow, 78 + glow * 9 / 10, 64 + glow * 7 / 10);
        });
    }

    /** Somebody's face and shoulders in front of a bright sky. */
    static Drawn portrait(int w, int h) {
        return draw(w, h, (x, y) -> {
            int face = (x - 128) * (x - 128) * 3 + (y - 100) * (y - 100) * 2;
            if (face < 7200) {
                boolean eye = (Math.abs(x - 110) < 6 || Math.abs(x - 146) < 6) && Math.abs(y - 90) < 3;
                boolean mouth = Math.abs(x - 128) < 16 && Math.abs(y - 130) < 3;
                return eye ? rgb(40, 30, 28) : (mouth ? rgb(130, 60, 58)
                        : rgb(158 - (x - 128) / 3, 112 - (x - 128) / 4, 90 - (x - 128) / 5));
            }
            if (face < 11000 && y < 110) {
                return rgb(60 + texture(x, y, 10), 42 + texture(x, y, 8), 30);
            }
            if (y > 165 + Math.abs(x - 128) / 4) {
                return rgb(36, 40, 62);
            }
            return rgb(175 + y / 8, 200 + y / 12, 235);
        });
    }
}
