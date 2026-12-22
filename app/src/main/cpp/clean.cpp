// The night network of NightCleaner.java. Same steps, other order of numbers: all channels of a
// pixel lie next to each other, so a kernel is applied to many of them at once.
#include "engine.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>

namespace {

constexpr int HALO = 24;
constexpr int TW = 320;
constexpr int TH = 240;
constexpr int A = 16, B = 32, C = 48, IN = 6;
constexpr float SCALE = 64.f;
constexpr float UNIT = 1.f / (255.f * SCALE);
constexpr float MOST = 1.2f;

typedef float f4 __attribute__((vector_size(16)));

inline f4 load(const float *p) {
    f4 v;
    memcpy(&v, p, sizeof v);
    return v;
}
inline void save(float *p, f4 v) { memcpy(p, &v, sizeof v); }
inline f4 all(float v) { return f4{v, v, v, v}; }
inline f4 positive(f4 v) {
    const f4 zero = all(0.f);
    return (f4) ((v > zero) & (__typeof__(v > zero)) v);
}

struct Layer {
    int out = 0, in = 0, taps = 0;
    /** Blocks of up to 8 outputs: [block][tap][input][8]. */
    std::vector<float> k;
    std::vector<float> bias;

    const float *read(const float *p, int o, int i, int t) {
        out = o;
        in = i;
        taps = t;
        const int blocks = (o + 7) / 8;
        k.assign(blocks * 8 * i * t, 0.f);
        for (int a = 0; a < o; a++)
            for (int b = 0; b < i; b++)
                for (int c = 0; c < t; c++) k[((a / 8 * t + c) * i + b) * 8 + a % 8] = *p++;
        bias.assign(blocks * 8, 0.f);
        for (int a = 0; a < o; a++) bias[a] = *p++;
        return p;
    }
};

/** A picture with channels together and a rim of one zero pixel around it. */
struct Plane {
    int w = 0, h = 0, c = 0;
    float *base = nullptr;
    void make(int width, int height, int channels) {
        w = width;
        h = height;
        c = channels;
        const size_t n = size_t(w + 2) * (h + 2) * c * sizeof(float);
        base = static_cast<float *>(aligned_alloc(64, (n + 63) / 64 * 64));
        memset(base, 0, n);
    }
    ~Plane() { free(base); }
    float *at(int x, int y) { return base + (size_t(y + 1) * (w + 2) + x + 1) * c; }
};

/** N pixels of 8 outputs of a 3x3 convolution. */
template<int N>
inline void conv8(const float *const *rows, int in, const float *k, const float *bias, float *out,
        int outStep, bool rectify) {
    f4 lo[N], hi[N];
    for (int n = 0; n < N; n++) {
        lo[n] = load(bias);
        hi[n] = load(bias + 4);
    }
    for (int r = 0; r < 3; r++) {
        const float *p = rows[r];
        const int length = 3 * in;
        for (int i = 0; i < length; i++) {
            const f4 k0 = load(k);
            const f4 k1 = load(k + 4);
            k += 8;
            for (int n = 0; n < N; n++) {
                const f4 v = all(p[n * in + i]);
                lo[n] += v * k0;
                hi[n] += v * k1;
            }
        }
    }
    for (int n = 0; n < N; n++) {
        save(out + n * outStep, rectify ? positive(lo[n]) : lo[n]);
        save(out + n * outStep + 4, rectify ? positive(hi[n]) : hi[n]);
    }
}

#if defined(__aarch64__)
constexpr int RUN = 6;
#else
constexpr int RUN = 4;
#endif

void conv(const Layer &l, Plane &in, Plane &out, bool rectify) {
    const int blocks = (l.out + 7) / 8;
    // The last layer has fewer outputs than a block.
    float spill[RUN * 8];
    for (int y = 0; y < in.h; y++) {
        for (int b = 0; b < blocks; b++) {
            const float *k = l.k.data() + size_t(b) * 9 * l.in * 8;
            const float *bias = l.bias.data() + b * 8;
            const int width = std::min(8, l.out - b * 8);
            int x = 0;
            while (x < in.w) {
                const float *rows[3] = {in.at(x - 1, y - 1), in.at(x - 1, y), in.at(x - 1, y + 1)};
                float *to = out.at(x, y) + b * 8;
                const int run = in.w - x >= RUN ? RUN : 1;
                float *dst = width == 8 ? to : spill;
                const int step = width == 8 ? out.c : 8;
                if (run == RUN) {
                    conv8<RUN>(rows, l.in, k, bias, dst, step, rectify);
                } else {
                    conv8<1>(rows, l.in, k, bias, dst, step, rectify);
                }
                if (width != 8) {
                    for (int n = 0; n < run; n++)
                        for (int c = 0; c < width; c++) to[n * out.c + c] = spill[n * 8 + c];
                }
                x += run;
            }
        }
    }
}

/** Every 2x2 block becomes one pixel; negatives to zero. */
void halve(const Layer &l, Plane &in, Plane &out) {
    const int blocks = (l.out + 7) / 8;
    for (int y = 0; y < out.h; y++) {
        for (int x = 0; x < out.w; x++) {
            const float *p[4] = {in.at(2 * x, 2 * y), in.at(2 * x + 1, 2 * y),
                    in.at(2 * x, 2 * y + 1), in.at(2 * x + 1, 2 * y + 1)};
            float *to = out.at(x, y);
            for (int b = 0; b < blocks; b++) {
                const float *k = l.k.data() + size_t(b) * 4 * l.in * 8;
                f4 s0 = load(&l.bias[b * 8]), s1 = load(&l.bias[b * 8 + 4]);
                for (int t = 0; t < 4; t++) {
                    for (int i = 0; i < l.in; i++, k += 8) {
                        const f4 v = all(p[t][i]);
                        s0 += v * load(k);
                        s1 += v * load(k + 4);
                    }
                }
                save(to + b * 8, positive(s0));
                save(to + b * 8 + 4, positive(s1));
            }
        }
    }
}

/** Mixes channels, doubles the size, and adds the result to `sum`. */
void addDoubled(const Layer &l, Plane &in, Plane &sum) {
    const int blocks = l.out / 8;
    for (int y = 0; y < in.h; y++) {
        for (int x = 0; x < in.w; x++) {
            const float *p = in.at(x, y);
            for (int b = 0; b < blocks; b++) {
                const float *k = l.k.data() + size_t(b) * l.in * 8;
                f4 s0 = load(&l.bias[b * 8]), s1 = load(&l.bias[b * 8 + 4]);
                for (int i = 0; i < l.in; i++, k += 8) {
                    const f4 v = all(p[i]);
                    s0 += v * load(k);
                    s1 += v * load(k + 4);
                }
                for (int t = 0; t < 4; t++) {
                    float *to = sum.at(2 * x + (t & 1), 2 * y + (t >> 1)) + b * 8;
                    save(to, load(to) + s0);
                    save(to + 4, load(to + 4) + s1);
                }
            }
        }
    }
}

}  // namespace

struct Net {
    Layer e1, e2, d1, e3, e4, d2, m1, m2, m3, u2, f2, u1, f1, out;
};

struct Tile {
    Plane in, res, a, a2, b, b2, c, c2;
    Tile() {
        in.make(TW, TH, IN);
        res.make(TW, TH, IN);
        a.make(TW, TH, A);
        a2.make(TW, TH, A);
        b.make(TW / 2, TH / 2, B);
        b2.make(TW / 2, TH / 2, B);
        c.make(TW / 4, TH / 4, C);
        c2.make(TW / 4, TH / 4, C);
    }
};

Net *makeNet(const float *p, int count) {
    Net *n = new Net();
    const float *start = p;
    p = n->e1.read(p, A, IN, 9);
    p = n->e2.read(p, A, A, 9);
    p = n->d1.read(p, B, A, 4);
    p = n->e3.read(p, B, B, 9);
    p = n->e4.read(p, B, B, 9);
    p = n->d2.read(p, C, B, 4);
    p = n->m1.read(p, C, C, 9);
    p = n->m2.read(p, C, C, 9);
    p = n->m3.read(p, C, C, 9);
    p = n->u2.read(p, B, C, 1);
    p = n->f2.read(p, B, B, 9);
    p = n->u1.read(p, A, B, 1);
    p = n->f1.read(p, A, A, 9);
    p = n->out.read(p, IN, A, 9);
    if (p - start != count) {
        delete n;
        return nullptr;
    }
    return n;
}

void freeNet(Net *n) { delete n; }
Tile *makeTile() { return new Tile(); }
void freeTile(Tile *t) { delete t; }
int tileCoreWidth() { return TW - 2 * HALO; }
int tileCoreHeight() { return TH - 2 * HALO; }

void loadTile(Tile *t, const uint16_t *y, const int16_t *cb, const int16_t *cr, int w, int cw,
        int ch, int x0, int y0) {
    for (int r = 0; r < TH; r++) {
        const int sy = std::clamp(y0 - HALO + r, 0, ch - 1);
        const uint16_t *up = y + size_t(2 * sy) * w;
        const uint16_t *down = up + w;
        float *to = t->in.at(0, r);
        for (int x = 0; x < TW; x++, to += IN) {
            const int sx = std::clamp(x0 - HALO + x, 0, cw - 1);
            to[0] = std::min(MOST, up[2 * sx] * UNIT);
            to[1] = std::min(MOST, up[2 * sx + 1] * UNIT);
            to[2] = std::min(MOST, down[2 * sx] * UNIT);
            to[3] = std::min(MOST, down[2 * sx + 1] * UNIT);
            to[4] = cb[size_t(sy) * cw + sx] * UNIT;
            to[5] = cr[size_t(sy) * cw + sx] * UNIT;
        }
    }
}

void runTile(const Net *n, Tile *t) {
    conv(n->e1, t->in, t->a2, true);
    conv(n->e2, t->a2, t->a, true);
    halve(n->d1, t->a, t->b2);
    conv(n->e3, t->b2, t->b, true);
    conv(n->e4, t->b, t->b2, true);
    halve(n->d2, t->b2, t->c);
    conv(n->m1, t->c, t->c2, true);
    conv(n->m2, t->c2, t->c, true);
    conv(n->m3, t->c, t->c2, true);
    addDoubled(n->u2, t->c2, t->b2);
    conv(n->f2, t->b2, t->b, true);
    addDoubled(n->u1, t->b, t->a);
    conv(n->f1, t->a, t->a2, true);
    conv(n->out, t->a2, t->res, false);
}

static inline uint16_t tone(float v) {
    return uint16_t(std::clamp(v, 0.f, 65535.f) + 0.5f * (v < 65535.f));
}

void storeTile(const Tile *t, const uint16_t *y, const int16_t *cb, const int16_t *cr, uint16_t *oy,
        int16_t *ocb, int16_t *ocr, int w, int cw, int x0, int y0, int x1, int y1, float amount) {
    const size_t wide = x1 - x0;
    for (int r = y0; r < y1; r++) {
        const float *res = const_cast<Tile *>(t)->res.at(HALO, r - y0 + HALO);
        for (int x = x0; x < x1; x++, res += IN) {
            const size_t p = size_t(2 * r) * w + 2 * x;
            const float top = std::max(std::max(y[p], y[p + 1]), std::max(y[p + w], y[p + w + 1])) * UNIT;
            float k = amount / UNIT;
            if (top > 0.95f) k *= std::max(0.f, 1.f - (top - 0.95f) * 8.f);
            uint16_t *to = oy + ((r - y0) * 2 * wide + (x - x0)) * 2;
            to[0] = tone(y[p] - k * res[0]);
            to[1] = tone(y[p + 1] - k * res[1]);
            to[2 * wide] = tone(y[p + w] - k * res[2]);
            to[2 * wide + 1] = tone(y[p + w + 1] - k * res[3]);
            const size_t q = size_t(r) * cw + x, o = (r - y0) * wide + (x - x0);
            ocb[o] = int16_t(std::clamp(cb[q] - k * res[4], -32768.f, 32767.f));
            ocr[o] = int16_t(std::clamp(cr[q] - k * res[5], -32768.f, 32767.f));
        }
    }
}
