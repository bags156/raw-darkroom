// The merging half of RawMerger.java; see there for the why. The one difference: movement counts
// as constant over eight sensor pixels, a matter of hundredths of a pixel, so that they can be
// worked on together.
#include "engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace {

constexpr int NODE = 8;
constexpr int WIDTHS = 8;
constexpr int STEPS = 64;
/** Photo pixels across that are finished before moving on. */
constexpr int PIECE = 256;

typedef std::vector<float> Floats;
typedef float f4 __attribute__((vector_size(16)));
typedef int32_t i4 __attribute__((vector_size(16)));

inline f4 load(const float *p) {
    f4 v;
    memcpy(&v, p, sizeof v);
    return v;
}
inline void save(float *p, f4 v) { memcpy(p, &v, sizeof v); }
inline f4 all(float v) { return f4{v, v, v, v}; }
inline f4 pick(i4 mask, f4 a, f4 b) { return (f4) (((i4) a & mask) | ((i4) b & ~mask)); }
inline f4 most(f4 a, f4 b) { return pick(a > b, a, b); }
inline f4 least(f4 a, f4 b) { return pick(a < b, a, b); }

/** Buffers of one band. */
struct Scratch {
    Floats store, delayed, base[4], other[4], num[4], den[4], steady[4], level, rough, green, err,
            smooth, sum, value, worth, line, share;
    std::vector<uint8_t> blown[4], width;
    std::vector<std::vector<uint8_t>> trust;
};

/** Sensor rows of one frame; in each row first the even columns, then the odd ones. */
struct Strip {
    int index, top, count;
    const float *v;
};

/** Movement at (x, y), blended between blocks unless they disagree. */
inline void flowAt(const Burst &b, const Burst::Frame &f, float x, float y, float *out) {
    float gx = std::clamp(x * (0.5f / 16) - 0.5f, 0.f, float(b.cols - 1));
    float gy = std::clamp(y * (0.5f / 16) - 0.5f, 0.f, float(b.rows - 1));
    const int x0 = int(gx), y0 = int(gy);
    const int x1 = std::min(b.cols - 1, x0 + 1), y1 = std::min(b.rows - 1, y0 + 1);
    const float fx = gx - x0, fy = gy - y0;
    const int i00 = y0 * b.cols + x0, i01 = y0 * b.cols + x1;
    const int i10 = y1 * b.cols + x0, i11 = y1 * b.cols + x1;
    const float *dx = f.dx.data(), *dy = f.dy.data();
    auto far = [&](int i, int j) {
        return std::fabs(dx[i] - dx[j]) > 3.f || std::fabs(dy[i] - dy[j]) > 3.f;
    };
    if (far(i00, i01) || far(i00, i10) || far(i11, i01) || far(i11, i10)) {
        const int i = (fy < 0.5f ? y0 : y1) * b.cols + (fx < 0.5f ? x0 : x1);
        out[0] = dx[i];
        out[1] = dy[i];
        return;
    }
    const float p = (1 - fx) * (1 - fy), q = fx * (1 - fy), r = (1 - fx) * fy, s = fx * fy;
    out[0] = p * dx[i00] + q * dx[i01] + r * dx[i10] + s * dx[i11];
    out[1] = p * dy[i00] + q * dy[i01] + r * dy[i10] + s * dy[i11];
}

inline void segment(const Burst &b, const Burst::Frame *f, float x0, float x1, float y, float *p,
        float *q) {
    if (!f) {
        p[0] = p[1] = q[0] = q[1] = 0.f;
        return;
    }
    flowAt(b, *f, x0, y, p);
    flowAt(b, *f, x1, y, q);
    if (std::fabs(p[0] - q[0]) > 2.f || std::fabs(p[1] - q[1]) > 2.f) {
        q[0] = p[0];
        q[1] = p[1];
    }
}

const Burst::Frame *moved(const Burst &b, int k) { return k == b.own ? nullptr : &b.frames[k]; }

void rangeY(const Burst &b, const Burst::Frame *f, float from, float to, float *out) {
    out[0] = out[1] = 0.f;
    if (!f) return;
    const int r0 = std::clamp(int(from * (0.5f / 16) - 0.5f), 0, b.rows - 1);
    const int r1 = std::clamp(int(to * (0.5f / 16) - 0.5f) + 1, 0, b.rows - 1);
    float lo = 3e38f, hi = -3e38f;
    for (int i = r0 * b.cols; i < (r1 + 1) * b.cols; i++) {
        lo = std::min(lo, f->dy[i]);
        hi = std::max(hi, f->dy[i]);
    }
    out[0] = lo;
    out[1] = hi;
}

/** Sensor rows of one frame, scaled so that 1 is white, with stray pixels pulled in.
 * Only the 2x2 cells from `left` to `right` are filled in. */
Strip strip(const Burst &b, int k, int h0, int h1, int left, int right, Scratch &s) {
    float range[2];
    rangeY(b, moved(b, k), 2 * h0, 2 * h1, range);
    const int top = std::clamp(int(std::floor(2 * h0 + range[0])) - 3, 0, b.h - 2);
    const int bottom = std::clamp(int(std::ceil(2 * h1 + range[1])) + 4, top + 1, b.h);
    const int count = bottom - top, w = b.w;
    const Burst::Frame &f = b.frames[k];
    if (s.store.size() < size_t(count) * w) {
        s.store.resize(size_t(count) * w);
    }
    float *v = s.store.data();
    const int cw = b.cw;
    for (int r = 0; r < count; r++) {
        const int cell = ((top + r) & 1) << 1;
        const uint16_t *__restrict in = f.px + size_t(top + r) * b.stride;
        for (int odd = 0; odd < 2; odd++) {
            const float zero = b.black[cell + odd] + f.zero[cell + odd];
            const float scale = f.match[cell + odd] / ((b.white - b.black[cell + odd]) * f.exposure);
            float *__restrict o = v + size_t(r) * w + odd * cw;
            for (int x = left; x < right; x++) o[x] = (float(in[2 * x + odd]) - zero) * scale;
        }
    }
    const float shot = 30.f * f.shot, read = 30.f * f.read;
    // Results wait two rows, so that every pixel is judged by untouched neighbours.
    s.delayed.resize(size_t(3) * w);
    float *wait = s.delayed.data();
    for (int r = 2; r < count + 2; r++) {
        const int done = r - 2;
        if (done >= 2 && done < count - 2) {
            for (int odd = 0; odd < 2; odd++) {
                memcpy(v + size_t(done) * w + odd * cw + left, wait + size_t(done % 3) * w + odd * cw + left,
                        (right - left) * sizeof(float));
            }
        }
        if (r >= count - 2) continue;
        for (int odd = 0; odd < 2; odd++) {
            const float *__restrict o = v + size_t(r) * w + odd * cw;
            const float *__restrict u = o - 2 * w, *__restrict d = o + 2 * w;
            float *__restrict out = wait + size_t(r % 3) * w + odd * cw;
            out[left] = o[left];
            out[right - 1] = o[right - 1];
            for (int x = left + 1; x < right - 1; x++) {
                const float c = o[x];
                const float side = o[x - 1] > o[x + 1] ? o[x - 1] : o[x + 1];
                const float rows = u[x] > d[x] ? u[x] : d[x];
                const float hi = side > rows ? side : rows;
                const float over = c - hi;
                const float limit = shot * (hi > 0.f ? hi : 0.f) + read;
                const bool stray = (over > 0.f) & (over * over > limit) & (over > 0.35f * hi);
                out[x] = stray ? hi : c;
            }
        }
    }
    return {k, top, count, v};
}

inline int rowOf(const Strip &s, int y, int parity) {
    int r = y - s.top;
    if (r < 0) {
        r = ((s.top & 1) == parity) ? 0 : 1;
    } else if (r >= s.count) {
        r = s.count - 1;
        if (((s.top + r) & 1) != parity) r--;
    }
    return r < 0 ? 0 : r;
}

/** The four colours at the middle of every 2x2 cell of the reference, from any frame. */
void planes(const Burst &b, const Strip &s, int h0, int h1, Floats *out) {
    const Burst::Frame *flow = moved(b, s.index);
    const int w = b.w, cw = b.cw, last = cw - 1;
    float p[2], q[2];
    for (int r = h0; r < h1; r++) {
        const float y = 2 * r + 0.5f;
        for (int start = 0; start < cw; start += NODE) {
            segment(b, flow, 2 * start + 0.5f, 2 * (start + NODE) + 0.5f, y, p, q);
            for (int half = 0; half < 2; half++) {
                const int from = start + half * 4, end = std::min(cw, from + 4);
                const float at = (half * 4 + 1.5f) * (1.f / NODE);
                const float mx = p[0] + (q[0] - p[0]) * at, my = p[1] + (q[1] - p[1]) * at;
                for (int c = 0; c < 4; c++) {
                    float *o = out[c].data() + size_t(r - h0) * cw;
                    const int ox = b.offX[c], oy = b.offY[c];
                    const float u = from + (0.5f + mx - ox) * 0.5f, v = (y + my - oy) * 0.5f;
                    const int iu = int(std::floor(u)), iv = int(std::floor(v));
                    const float fu = u - iu, fv = v - iv;
                    const float *y0 = s.v + size_t(rowOf(s, 2 * iv + oy, oy)) * w + ox * cw;
                    const float *y1 = s.v + size_t(rowOf(s, 2 * iv + 2 + oy, oy)) * w + ox * cw;
                    if (iu >= 0 && iu + 4 <= last && end == from + 4) {
                        const f4 a = load(y0 + iu), c0 = load(y1 + iu);
                        const f4 top = a + (load(y0 + iu + 1) - a) * fu;
                        const f4 low = c0 + (load(y1 + iu + 1) - c0) * fu;
                        save(o + from, top + (low - top) * fv);
                        continue;
                    }
                    for (int x = from; x < end; x++) {
                        const int x0 = std::clamp(iu + x - from, 0, last);
                        const int x1 = std::clamp(iu + x - from + 1, 0, last);
                        const float top = y0[x0] + (y0[x1] - y0[x0]) * fu;
                        const float low = y1[x0] + (y1[x1] - y1[x0]) * fu;
                        o[x] = top + (low - top) * fv;
                    }
                }
            }
        }
    }
}

/** Calls f(row, up, mid, down) for each row, and handles both ends of a row like the middle. */
template<typename F>
inline void around(int hn, int cw, F f) {
    for (int r = 0; r < hn; r++) {
        const int u = (r > 0 ? r - 1 : r) * cw, o = r * cw, d = (r < hn - 1 ? r + 1 : r) * cw;
        f(0, 0, cw > 1 ? 1 : 0, u, o, d);
        for (int x = 1; x < cw - 1; x++) f(x, x - 1, x + 1, u, o, d);
        if (cw > 1) f(cw - 1, cw - 2, cw - 1, u, o, d);
    }
}

void average9(const float *__restrict p, float *__restrict out, int hn, int cw) {
    around(hn, cw, [=](int x, int l, int q, int u, int o, int d) {
        out[o + x] = (p[u + l] + p[u + x] + p[u + q] + p[o + l] + p[o + x] + p[o + q] + p[d + l]
                + p[d + x] + p[d + q]) * (1.f / 9.f);
    });
}

void survey(const Floats *p, Scratch &s, int hn, int cw) {
    const size_t size = size_t(hn) * cw;
    float *__restrict g = s.green.data();
    const float *g1 = p[1].data(), *g2 = p[2].data();
    for (size_t i = 0; i < size; i++) g[i] = 0.5f * (g1[i] + g2[i]);
    average9(g, s.level.data(), hn, cw);
    float *__restrict rough = s.rough.data();
    around(hn, cw, [=](int x, int l, int q, int u, int o, int d) {
        const float gx = (g[u + q] + 2.f * g[o + q] + g[d + q]) - (g[u + l] + 2.f * g[o + l] + g[d + l]);
        const float gy = (g[d + l] + 2.f * g[d + x] + g[d + q]) - (g[u + l] + 2.f * g[u + x] + g[u + q]);
        rough[o + x] = (gx * gx + gy * gy) * (1.f / 64.f);
    });
}

void compare(const Burst &b, const Floats *a, const Floats *p, int k, int hn, Scratch &s,
        double *stats) {
    const int cw = b.cw;
    const int size = hn * cw;
    const float e = b.frames[k].exposure;
    const float shot = 0.50f * (b.frames[b.own].shot + b.frames[k].shot);
    const float read = 0.50f * (b.frames[b.own].read + b.frames[k].read);
    const float fullA = 0.93f, fullB = 0.93f / e;
    float *__restrict err = s.err.data();
    const float *__restrict level = s.level.data(), *__restrict rough = s.rough.data();
    std::fill(err, err + size, 0.f);
    for (int c = 0; c < 4; c++) {
        const float *__restrict x = a[c].data(), *__restrict y = p[c].data();
        for (int i = 0; i < size; i++) {
            const float l = std::max(level[i], 0.f);
            const float bright = x[i] >= fullA ? 0.f : std::min(0.f, x[i] - 0.75f * fullB);
            const float dark = std::min(0.f, y[i] - 0.80f * fullA);
            const float d = y[i] >= fullB ? bright : (x[i] >= fullA ? dark : x[i] - y[i]);
            const float own = std::max(x[i], l);
            err[i] += d * d / (shot * own + read + 0.10f * rough[i] + 0.0006f * own * own);
        }
    }
    for (int i = 0; i < size; i++) err[i] *= 0.25f;
    average9(err, s.smooth.data(), hn, cw);
    const float *__restrict m = s.smooth.data();
    uint8_t *__restrict t = s.trust[k].data();
    around(hn, cw, [=](int x, int l, int q, int u, int o, int d) {
        const float worst = std::max(m[o + x], std::max(std::max(m[u + l], m[u + q]),
                std::max(m[d + l], m[d + q])));
        const float ok = std::clamp((5.5f - worst) * (1.f / 3.1f), 0.f, 1.f);
        t[o + x] = uint8_t(int(100.f * ok));
    });
    long sum = 0;
    for (int i = 0; i < size; i++) sum += t[i];
    stats[0] += sum * 0.01;
    stats[1] += size;
}

void boxed(const float *in, float *tmp, float *out, int hn, int cw, int radius) {
    for (int r = 0; r < hn; r++) {
        float s = 0.f;
        const float *p = in + size_t(r) * cw;
        for (int x = -radius; x < cw; x++) {
            if (x + radius < cw) s += p[x + radius];
            if (x - radius - 1 >= 0) s -= p[x - radius - 1];
            if (x >= 0) tmp[size_t(r) * cw + x] = s;
        }
    }
    std::fill(out, out + size_t(hn) * cw, 0.f);
    for (int r = 0; r < hn; r++) {
        float *o = out + size_t(r) * cw;
        for (int k = std::max(0, r - radius); k <= std::min(hn - 1, r + radius); k++) {
            const float *q = tmp + size_t(k) * cw;
            for (int x = 0; x < cw; x++) o[x] += q[x];
        }
    }
}

void guess(Floats &v, const Floats &den, const std::vector<uint8_t> &blown, int hn, int cw) {
    const int size = hn * cw;
    Floats sum(size), n(size), a(size), c(size), tmp(size);
    for (int i = 0; i < size; i++) {
        if (v[i] >= 0.8f && (den[i] > 0.f || blown[i])) {
            sum[i] = v[i];
            n[i] = 1.f;
        }
    }
    for (int radius = 3; radius <= 12; radius += 9) {
        boxed(sum.data(), tmp.data(), a.data(), hn, cw, radius);
        boxed(n.data(), tmp.data(), c.data(), hn, cw, radius);
        bool more = false;
        for (int i = 0; i < size; i++) {
            if (v[i] < 0.f && den[i] <= 0.f && !blown[i]) {
                if (c[i] > 0.5f) {
                    v[i] = a[i] / c[i];
                } else if (radius == 12) {
                    v[i] = 1.f;
                } else {
                    more = true;
                }
            }
        }
        if (!more) return;
    }
}

inline void order(float &a, float &b) {
    const float t = std::min(a, b);
    b = std::max(a, b);
    a = t;
}

/** The middle one of nine, by a fixed list of comparisons. */
inline float median9(float *p) {
    order(p[1], p[2]); order(p[4], p[5]); order(p[7], p[8]);
    order(p[0], p[1]); order(p[3], p[4]); order(p[6], p[7]);
    order(p[1], p[2]); order(p[4], p[5]); order(p[7], p[8]);
    order(p[0], p[3]); order(p[5], p[8]); order(p[4], p[7]);
    order(p[3], p[6]); order(p[1], p[4]); order(p[2], p[5]);
    order(p[4], p[7]); order(p[4], p[2]); order(p[6], p[4]);
    order(p[4], p[2]);
    return p[4];
}

void defringe(const Burst &b, Scratch &s, int hn) {
    const int cw = b.cw, size = hn * cw;
    float *green = s.green.data();
    for (int i = 0; i < size; i++) {
        green[i] = std::max(0.f, 0.5f * (s.base[1][i] + s.base[2][i])) + b.floor;
    }
    s.share.resize(size);
    for (int c = 0; c < 4; c += 3) {
        float *p = s.base[c].data();
        float *share = s.share.data();
        for (int i = 0; i < size; i++) share[i] = (std::max(0.f, p[i]) + b.low[c]) / green[i];
        for (int r = 1; r < hn - 1; r++) {
            for (int x = 1; x < cw - 1; x++) {
                const int o = r * cw + x;
                const float l = s.level[o] + 4.f * b.floor;
                const float busy = s.rough[o] / (0.004f * l * l) - 0.5f;
                if (busy <= 0.f) continue;
                float near[9];
                memcpy(near, share + o - cw - 1, 12);
                memcpy(near + 3, share + o - 1, 12);
                memcpy(near + 6, share + o + cw - 1, 12);
                const float want = median9(near) * green[o] - b.low[c];
                p[o] += (want - p[o]) * std::min(1.f, busy);
            }
        }
    }
}

void widths(const Burst &b, Scratch &s, int hn) {
    const float *__restrict p1 = s.base[1].data(), *__restrict p2 = s.base[2].data();
    const float *__restrict den = s.den[1].data();
    uint8_t *__restrict out = s.width.data();
    around(hn, b.cw, [=](int x, int l, int q, int u, int o, int d) {
        float g = 0.f;
        for (const float *p : {p1, p2}) {
            const float gx = p[o + q] - p[o + l], gy = p[d + x] - p[u + x];
            const float g2 = 2.f * p[o + x] - p[o + l] - p[o + q];
            const float g3 = 2.f * p[o + x] - p[u + x] - p[d + x];
            g += gx * gx + gy * gy + 0.5f * (g2 * g2 + g3 * g3);
        }
        const float noise = 5.f / std::max(1e-6f, den[o + x]);
        const float t = g / (g + 2.5f * noise + 1e-9f);
        out[o + x] = uint8_t(int((WIDTHS - 1) * t + 0.5f));
    });
}

void relate(const Burst &b, const Strip &s, const Floats *base, const uint8_t *trust, int h0, int h1,
        int left, int right, float *value, float *worth) {
    const Burst::Frame &f = b.frames[s.index];
    const Burst::Frame *flow = moved(b, s.index);
    const float e = f.exposure, shot = f.shot, read = f.read, full = 0.93f / e;
    const int hn = h1 - h0, cw = b.cw, w = b.w;
    const f4 zero = all(0.f), one = all(1.f);
    float p[2], q[2];
    for (int r = 0; r < s.count; r++) {
        const int y = s.top + r, cell = (y & 1) << 1;
        const float *of[2] = {base[b.plane[cell]].data(), base[b.plane[cell + 1]].data()};
        const float lows[2] = {b.low[b.plane[cell]], b.low[b.plane[cell + 1]]};
        const float *v = s.v + size_t(r) * w;
        float *val = value + size_t(r) * w;
        float *wor = worth + size_t(r) * w;
        for (int start = 2 * left; start < 2 * right; start += 2 * NODE) {
            const int end = std::min(w, start + 2 * NODE);
            segment(b, flow, start, start + 2 * NODE, y, p, q);
            if (flow) {
                const float ux = p[0], uy = p[1];
                segment(b, flow, start - ux, start + 2 * NODE - ux, y - uy, p, q);
                if (std::fabs(p[0] - ux) > 1.f || std::fabs(p[1] - uy) > 1.f) {
                    std::fill(wor + start, wor + end, 0.f);
                    std::fill(val + start, val + end, 0.f);
                    continue;
                }
            }
            for (int from = start; from < end; from += 8) {
                const float at = (from - start + 3.5f) * (0.5f / NODE);
                const float mx = p[0] + (q[0] - p[0]) * at, my = p[1] + (q[1] - p[1]) * at;
                const float gy = std::clamp((y - my - 0.5f) * 0.5f - h0, 0.f, float(hn - 1));
                const int y0 = int(gy);
                const float fy = gy - y0;
                const int i = y0 * cw, j = y0 < hn - 1 ? i + cw : i;
                const uint8_t *trusts = trust ? trust + (fy < 0.5f ? i : j) : nullptr;
                f4 vals[2], wors[2];
                for (int odd = 0; odd < 2; odd++) {
                    const float gx = from / 2 + (odd - mx - 0.5f) * 0.5f;
                    int x0 = int(std::floor(gx));
                    const float fx = gx - x0;
                    const float *a = of[odd];
                    f4 clean, wt = one;
                    if (x0 >= 0 && x0 + 5 <= cw) {
                        const f4 a0 = load(a + i + x0), b0 = load(a + j + x0);
                        const f4 top = a0 + (load(a + i + x0 + 1) - a0) * fx;
                        clean = top + (b0 + (load(a + j + x0 + 1) - b0) * fx - top) * fy;
                        if (trusts) {
                            const uint8_t *t = trusts + x0 + (fx < 0.5f ? 0 : 1);
                            wt = __builtin_convertvector((i4{t[0], t[1], t[2], t[3]}), f4) * 0.01f;
                        }
                    } else {
                        for (int k = 0; k < 4; k++) {
                            const int l = std::clamp(x0 + k, 0, cw - 1), m = std::clamp(x0 + k + 1, 0, cw - 1);
                            const float top = a[i + l] + (a[i + m] - a[i + l]) * fx;
                            const float low = a[j + l] + (a[j + m] - a[j + l]) * fx;
                            clean[k] = top + (low - top) * fy;
                            if (trusts) wt[k] = trusts[fx < 0.5f ? l : m] * 0.01f;
                        }
                    }
                    const int here = from / 2;
                    f4 mine;
                    if (here + 4 <= cw) {
                        mine = load(v + odd * cw + here);
                    } else {
                        for (int k = 0; k < 4; k++) mine[k] = v[odd * cw + std::min(cw - 1, here + k)];
                    }
                    const float lo = lows[odd];
                    clean = most(clean, zero);
                    const f4 left = (full - clean) * (e * 12.f);
                    const i4 use = (left > zero) & (mine * e <= all(0.985f));
                    wt = pick(use, wt * least(one, left), zero);
                    wt *= (clean + lo) / (clean * shot + read);
                    vals[odd] = wt * (mine + lo);
                    wors[odd] = wt * (clean + lo);
                }
                float out[8], out2[8];
                save(out, __builtin_shufflevector(vals[0], vals[1], 0, 4, 1, 5));
                save(out + 4, __builtin_shufflevector(vals[0], vals[1], 2, 6, 3, 7));
                save(out2, __builtin_shufflevector(wors[0], wors[1], 0, 4, 1, 5));
                save(out2 + 4, __builtin_shufflevector(wors[0], wors[1], 2, 6, 3, 7));
                const size_t n = size_t(std::min(8, end - from)) * sizeof(float);
                memcpy(val + from, out, n);
                memcpy(wor + from, out2, n);
            }
        }
    }
}

/** Adds one reading's surroundings, first by place relative to it, to the four places. */
template<int CELL>
inline void put(float *to, f4 v) {
    save(to, load(to) + __builtin_shufflevector(v, v, CELL, CELL ^ 1, CELL ^ 2, CELL ^ 3));
}

inline f4 sides(f4 inner, f4 outer) {
    return __builtin_shufflevector(inner, outer, 1, 0, 5, 4)
            + __builtin_shufflevector(inner, outer, 3, 2, 7, 6);
}

/** One pixel of the photo: 3x3 readings around `at`, whose place in its 2x2 cell is CELL. */
template<int CELL>
inline void collect(const float *value, const float *worth, int w, f4 across, float up, float on,
        float down, float *to) {
    put<CELL>(to, sides(load(value - 1) * across * on,
            (load(value - w - 1) * up + load(value + w - 1) * down) * across));
    put<CELL>(to + 4, sides(load(worth - 1) * across * on,
            (load(worth - w - 1) * up + load(worth + w - 1) * down) * across));
}

inline void collect(int cell, const float *value, const float *worth, int w, f4 across, float up,
        float on, float down, float *to) {
    switch (cell) {
        case 0: collect<0>(value, worth, w, across, up, on, down, to); break;
        case 1: collect<1>(value, worth, w, across, up, on, down, to); break;
        case 2: collect<2>(value, worth, w, across, up, on, down, to); break;
        default: collect<3>(value, worth, w, across, up, on, down, to);
    }
}

void gather(const Burst &b, const Strip &s, const uint8_t *trust, const float *mapX, const float *mapY,
        int nodes, int count, int h0, int h1, int first, int last, const Scratch &t,
        float *__restrict sum) {
    const int ow = b.ow, hn = h1 - h0, cw = b.cw, w = b.w;
    const Burst::Frame *flow = moved(b, s.index);
    const float *value = t.value.data(), *worth = t.worth.data();
    const uint8_t *width = t.width.data();
    const float *kernel = b.kernel.data();
    for (int r = 0; r < count; r++) {
        const int nr = r / NODE;
        const float ty = (r - nr * NODE) * (1.f / NODE);
        for (int start = first; start < last; start += NODE) {
            const int end = std::min(ow, start + NODE), n = nr * nodes + start / NODE;
            const float ax = mapX[n] + (mapX[n + nodes] - mapX[n]) * ty;
            const float ay = mapY[n] + (mapY[n + nodes] - mapY[n]) * ty;
            const float bx = mapX[n + 1] + (mapX[n + 1 + nodes] - mapX[n + 1]) * ty;
            const float by = mapY[n + 1] + (mapY[n + 1 + nodes] - mapY[n + 1]) * ty;
            const float rx = (bx - ax) * (1.f / NODE), ry = (by - ay) * (1.f / NODE);
            float dx = rx, dy = ry, px = ax, py = ay;
            if (flow) {
                float m[2], z[2];
                flowAt(b, *flow, ax, ay, m);
                flowAt(b, *flow, bx, by, z);
                px += m[0];
                py += m[1];
                if (std::fabs(z[0] - m[0]) <= 2.f && std::fabs(z[1] - m[1]) <= 2.f) {
                    dx += (z[0] - m[0]) * (1.f / NODE);
                    dy += (z[1] - m[1]) * (1.f / NODE);
                }
            }
            const bool even = std::fabs(dx - 1.f) < 0.02f && std::fabs(dy) < 0.02f;
            for (int from4 = start; from4 < end; from4 += 4) {
                const int stop = std::min(end, from4 + 4);
                // Unzoomed, four neighbours sit alike between the readings.
                const float mx = px + dx * (from4 - start + 1.5f) - 1.5f;
                const float my = py + dy * (from4 - start + 1.5f) - s.top;
                const int jx = int(std::floor(mx + 0.5f)), jy = int(std::floor(my + 0.5f));
                if (even && jx >= 1 && jy >= 1 && jx + 6 <= w && jy <= s.count - 2) {
                    const int kx = int((mx - jx + 0.5f) * STEPS + 0.5f) * 3;
                    const int ky = int((my - jy + 0.5f) * STEPS + 0.5f) * 3;
                    const int cy = std::clamp(int((ay + ry * (from4 - start)) * 0.5f) - h0, 0, hn - 1);
                    const size_t i = size_t(jy) * w + jx;
                    const int cell = ((jy + s.top) & 1) << 1 | (jx & 1);
                    for (int x = from4; x < stop; x++) {
                        const int cx = std::clamp(int((ax + rx * (x - start)) * 0.5f), 0, cw - 1);
                        const int o = cy * cw + cx, n4 = x - from4;
                        if (trust && !trust[o]) continue;
                        const float *k = kernel + size_t(width[o]) * (STEPS + 1) * 3;
                        const f4 across = {k[kx], k[kx + 1], k[kx + 2], 0.f};
                        collect(cell ^ (n4 & 1), value + i + n4, worth + i + n4, w, across, k[ky], k[ky + 1],
                                k[ky + 2], sum + (size_t(r) * ow + x) * 8);
                    }
                    continue;
                }
                for (int x = from4; x < stop; x++) {
                    const int at = x - start;
                    float sx = px + dx * at, sy = py + dy * at - s.top;
                    if (!flow) {
                        sx = std::clamp(sx, 1.f, float(w - 2));
                        sy = std::clamp(sy, 1.f, float(s.count - 2));
                    }
                    const int ix = int(sx + 0.5f), iy = int(sy + 0.5f);
                    if (ix < 1 || iy < 1 || ix > w - 2 || iy > s.count - 2) continue;
                    const int cx = std::clamp(int((ax + rx * at) * 0.5f), 0, cw - 1);
                    const int cy = std::clamp(int((ay + ry * at) * 0.5f) - h0, 0, hn - 1);
                    const int o = cy * cw + cx;
                    if (trust && !trust[o]) continue;
                    const float *k = kernel + size_t(width[o]) * (STEPS + 1) * 3;
                    const float *kx = k + int((sx - ix + 0.5f) * STEPS + 0.5f) * 3;
                    const float *ky = k + int((sy - iy + 0.5f) * STEPS + 0.5f) * 3;
                    const size_t i = size_t(iy) * w + ix;
                    collect(((iy + s.top) & 1) << 1 | (ix & 1), value + i, worth + i, w,
                            f4{kx[0], kx[1], kx[2], 0.f}, ky[0], ky[1], ky[2],
                            sum + (size_t(r) * ow + x) * 8);
                }
            }
        }
    }
}

float shade(const Burst &b, int cell, float x, float y) {
    if (b.shading.empty()) return 1.f;
    const int cols = b.shadingCols, rows = b.shadingRows;
    const float gx = std::clamp(x / (b.stride - 1) * (cols - 1), 0.f, float(cols - 1));
    const float gy = std::clamp(y / (b.height - 1) * (rows - 1), 0.f, float(rows - 1));
    const int x0 = int(gx), y0 = int(gy);
    const int x1 = std::min(cols - 1, x0 + 1), y1 = std::min(rows - 1, y0 + 1);
    const float fx = gx - x0, fy = gy - y0;
    const float *g = b.shading.data();
    const float p = g[(y0 * cols + x0) * 4 + cell] * (1 - fx) + g[(y0 * cols + x1) * 4 + cell] * fx;
    const float q = g[(y1 * cols + x0) * 4 + cell] * (1 - fx) + g[(y1 * cols + x1) * 4 + cell] * fx;
    return p * (1 - fy) + q * fy;
}

inline float encode(const Burst &b, float linear) {
    if (!(linear > 0.f)) return 0.f;
    const float p = std::sqrt(linear) * b.encodedStep;
    if (p >= b.encodedCount) return b.encodedMost;
    const int i = int(p);
    return b.encoded[i] + (b.encoded[i + 1] - b.encoded[i]) * (p - i);
}

inline int16_t clip(float v) {
    return int16_t(std::clamp(int(std::floor(v + 0.5f)), -32768, 32767));
}

/** Two rows of linear colour as brightness and shared colour, like Merged.putPair. */
void putPair(const Burst &b, int r, const float *rgb, uint16_t *y, int16_t *cb, int16_t *cr) {
    const int width = b.ow, cw = width / 2;
    for (int x = 0; x < cw; x++) {
        float sb = 0.f, sr = 0.f;
        for (int k = 0; k < 4; k++) {
            const int px = 2 * x + (k & 1), i = ((k >> 1) * width + px) * 3;
            const float red = encode(b, rgb[i]), green = encode(b, rgb[i + 1]), blue = encode(b, rgb[i + 2]);
            y[size_t(2 * r + (k >> 1)) * width + px] =
                    uint16_t(int(64.f * (0.299f * red + 0.587f * green + 0.114f * blue) + 0.5f));
            sb += -0.168736f * red - 0.331264f * green + 0.5f * blue;
            sr += 0.5f * red - 0.418688f * green - 0.081312f * blue;
        }
        cb[size_t(r) * cw + x] = clip(sb * 16.f);
        cr[size_t(r) * cw + x] = clip(sr * 16.f);
    }
}

void render(const Burst &b, int from, int count, const float *mapX, const float *mapY, int nodes,
        int h0, int h1, Scratch &s, uint16_t *y, int16_t *cb, int16_t *cr) {
    const int ow = b.ow, hn = h1 - h0, cw = b.cw;
    s.line.resize(size_t(ow) * 6);
    float *line = s.line.data();
    const float *mat = b.matrix;
    const float top = 1.f / b.shortest;
    const float *base[4] = {s.base[0].data(), s.base[1].data(), s.base[2].data(), s.base[3].data()};
    float near[4], far[4], c[4];
    for (int r = 0; r < count; r++) {
        const int nr = r / NODE;
        const float ty = (r - nr * NODE) * (1.f / NODE);
        const int out = (r & 1) * ow * 3;
        for (int start = 0; start < ow; start += NODE) {
            const int end = std::min(ow, start + NODE), n = nr * nodes + start / NODE;
            const float ax = mapX[n] + (mapX[n + nodes] - mapX[n]) * ty;
            const float ay = mapY[n] + (mapY[n + nodes] - mapY[n]) * ty;
            const float bx = mapX[n + 1] + (mapX[n + 1 + nodes] - mapX[n + 1]) * ty;
            const float by = mapY[n + 1] + (mapY[n + 1 + nodes] - mapY[n + 1]) * ty;
            for (int p = 0; p < 4; p++) {
                near[p] = shade(b, b.cellOf[p], ax, ay);
                far[p] = shade(b, b.cellOf[p], bx, by);
            }
            for (int x = start; x < end; x++) {
                const float t = (x - start) * (1.f / NODE);
                const float gx = std::clamp((ax + (bx - ax) * t - 0.5f) * 0.5f, 0.f, float(cw - 1));
                const float gy = std::clamp((ay + (by - ay) * t - 0.5f) * 0.5f - h0, 0.f, float(hn - 1));
                const int x0 = int(gx), y0 = int(gy), x1 = x0 < cw - 1 ? 1 : 0;
                const int i = y0 * cw + x0, j = y0 < hn - 1 ? i + cw : i;
                const float fx = gx - x0, fy = gy - y0;
                const float *sum = &s.sum[(size_t(r) * ow + x) * 8];
                const float *weight = sum + 4;
                const float all = weight[0] + weight[1] + weight[2] + weight[3];
                float ratio = 1.f;
                if (all > 0.f) {
                    float up = 0.f, down = 0.f;
                    const float some = b.share * all;
                    for (int p = 0; p < 4; p++) {
                        const float g = weight[p];
                        if (g > 0.f) {
                            const float say = 1.f / (g + some);
                            up += say * sum[p];
                            down += say * g;
                        }
                    }
                    ratio = up / down;
                }
                ratio = std::clamp(ratio, 0.f, 12.f);
                float peak = 0.f, filling = 0.f;
                for (int p = 0; p < 4; p++) {
                    const float *q = base[p];
                    const float v = (q[i] + (q[i + x1] - q[i]) * fx) * (1.f - fy)
                            + (q[j] + (q[j + x1] - q[j]) * fx) * fy;
                    peak = std::max(peak, v);
                    filling += p == 1 || p == 2 ? 0.5f * v : 0.f;
                    c[p] = ((v + b.low[p]) * ratio - b.low[p]) * (near[p] + (far[p] - near[p]) * t);
                }
                float red = c[0] * b.gains[0];
                float green = 0.5f * (c[1] + c[2]) * b.gains[1];
                float blue = c[3] * b.gains[2];
                const float missing = std::min(red, blue) - green;
                if (missing > 0.f && filling > 0.75f && filling < 1.5f) {
                    green += missing * std::min(1.f, std::min((filling - 0.75f) * 8.f, (1.5f - filling) * 5.f));
                }
                float lost = (peak / top - 0.86f) * 12.f;
                if (lost > 0.f) {
                    lost = std::min(lost, 1.f);
                    const float max = std::max(red, std::max(green, blue));
                    red += (max - red) * lost;
                    green += (max - green) * lost;
                    blue += (max - blue) * lost;
                }
                float *to = line + out + x * 3;
                to[0] = b.gain * (mat[0] * red + mat[1] * green + mat[2] * blue);
                to[1] = b.gain * (mat[3] * red + mat[4] * green + mat[5] * blue);
                to[2] = b.gain * (mat[6] * red + mat[7] * green + mat[8] * blue);
            }
        }
        if (r & 1) putPair(b, (from + r) / 2, line, y, cb, cr);
    }
}

}  // namespace

void developBand(const Burst &b, int from, int to, const float *mapX, const float *mapY, int h0,
        int h1, uint16_t *y, int16_t *cb, int16_t *cr, double *stats) {
    Scratch s;
    const int count = to - from, nodes = b.ow / NODE + 2, hn = h1 - h0;
    const int frames = int(b.frames.size());
    const size_t size = size_t(hn) * b.cw;
    for (int c = 0; c < 4; c++) {
        s.base[c].resize(size);
        s.other[c].resize(size);
        s.steady[c].resize(size);
        s.num[c].assign(size, 0.f);
        s.den[c].assign(size, 0.f);
        s.blown[c].assign(size, 0);
    }
    for (Floats *f : {&s.level, &s.rough, &s.green, &s.err, &s.smooth}) f->resize(size);
    s.width.resize(size);
    s.trust.resize(frames);

    // 1. Clean colour at half size.
    Strip st = strip(b, b.own, h0, h1, 0, b.cw, s);
    planes(b, st, h0, h1, s.base);
    survey(s.base, s, hn, b.cw);
    for (int c = 0; c < 4; c++) average9(s.base[c].data(), s.steady[c].data(), hn, b.cw);
    for (int k = 0; k < frames; k++) {
        const Burst::Frame &f = b.frames[k];
        const Floats *p = s.base;
        const uint8_t *t = nullptr;
        if (k != b.own) {
            st = strip(b, k, h0, h1, 0, b.cw, s);
            planes(b, st, h0, h1, s.other);
            p = s.other;
            s.trust[k].resize(size);
            compare(b, s.base, s.other, k, hn, s, stats);
            t = s.trust[k].data();
        }
        const float e = f.exposure, shot = f.shot, read = f.read, full = 0.93f / e;
        const bool darkest = e <= b.shortest * 1.01f, dim = e < 0.9f;
        for (int c = 0; c < 4; c++) {
            const float *__restrict in = p[c].data();
            const float *__restrict calm = s.steady[c].data(), *__restrict level = s.level.data();
            float *__restrict n = s.num[c].data(), *__restrict d = s.den[c].data();
            uint8_t *__restrict lost = s.blown[c].data();
            for (size_t i = 0; i < size; i++) {
                const float v = in[i];
                float wt = t ? t[i] * (1.f / 100.f) : 1.f;
                float near = calm[i];
                const bool speaks = (v > near) & ((v * e > 0.97f) | (dim & (near > 0.85f)));
                near = speaks ? v : near;
                const bool over = near >= full;
                lost[i] |= uint8_t(over & darkest & (wt > 0.f));
                const float left = (full - near) * e * 12.f;
                wt = over ? 0.f : wt * std::min(1.f, left);
                const float l = t ? level[i] : v;
                wt /= shot * std::max(l, 0.f) + read;
                n[i] += wt * v;
                d[i] += wt;
            }
        }
    }
    const float top = 0.95f / b.shortest;
    bool guessed = false;
    for (int c = 0; c < 4; c++) {
        int unknown = 0;
        float *p = s.base[c].data();
        for (size_t i = 0; i < size; i++) {
            if (s.den[c][i] > 0.f) {
                p[i] = s.num[c][i] / s.den[c][i];
            } else if (s.blown[c][i]) {
                p[i] = top;
            } else {
                p[i] = -1.f;
                unknown++;
            }
        }
        if (unknown > 0) {
            guess(s.base[c], s.den[c], s.blown[c], hn, b.cw);
            guessed = true;
        }
    }
    if (guessed) {
        for (size_t i = 0; i < size; i++) {
            float most = 0.f;
            bool any = false;
            for (int c = 0; c < 4; c++) {
                any |= s.den[c][i] <= 0.f && !s.blown[c][i];
                most = std::max(most, s.base[c][i] * b.balance[c]);
            }
            for (int c = 0; any && c < 4; c++) {
                if (s.den[c][i] <= 0.f && !s.blown[c][i]) {
                    s.base[c][i] = std::max(s.base[c][i], most / b.balance[c]);
                }
            }
        }
    }
    defringe(b, s, hn);
    const Burst::Frame &own = b.frames[b.own];
    for (size_t i = 0; i < size; i += 7) {
        stats[2] += s.den[1][i] * (own.shot * std::max(0.f, s.level[i]) + own.read);
        stats[3]++;
    }
    widths(b, s, hn);

    // 2. Full-size detail, relative to that colour.
    s.sum.assign(size_t(b.ow) * count * 8, 0.f);
    // A piece at a time, so that everything it touches stays close to the processor.
    for (int first = 0; first < b.ow; first += PIECE) {
        const int last = std::min(b.ow, first + PIECE);
        float lo = 3e38f, hi = -3e38f;
        for (int row = 0; row < count / NODE + 2; row++) {
            for (int n = first / NODE; n <= (last + NODE - 1) / NODE; n++) {
                lo = std::min(lo, mapX[row * nodes + n]);
                hi = std::max(hi, mapX[row * nodes + n]);
            }
        }
        for (int k = 0; k < frames; k++) {
            const Burst::Frame &f = b.frames[k];
            float least = 0.f, most = 0.f;
            for (float d : f.dx) {
                least = std::min(least, d);
                most = std::max(most, d);
            }
            // Whole runs of movement, with some room around them.
            const int left = std::clamp(int(lo + least) - 8, 0, b.w - 2 * NODE) / (2 * NODE) * NODE;
            const int right = std::min(b.cw, (std::clamp(int(hi + most) + 8, 0, b.w) / (2 * NODE) + 1) * NODE);
            st = strip(b, k, h0, h1, left, right, s);
            if (s.value.size() < s.store.size() + 4) {
                s.value.resize(s.store.size() + 4);
                s.worth.resize(s.store.size() + 4);
            }
            const uint8_t *t = k == b.own ? nullptr : s.trust[k].data();
            relate(b, st, s.base, t, h0, h1, left, right, s.value.data(), s.worth.data());
            gather(b, st, t, mapX, mapY, nodes, count, h0, h1, first, last, s, s.sum.data());
        }
    }

    // 3. Together, in proper colour.
    render(b, from, count, mapX, mapY, nodes, h0, h1, s, y, cb, cr);
}

namespace {

void refine(const uint8_t *ref, const uint8_t *alt, int w, int h, int x0, int y0, float *d) {
    constexpr int WINDOW = 24;
    const float ox = d[0], oy = d[1];
    for (int pass = 0; pass < 2; pass++) {
        const int ix = int(std::floor(d[0])), iy = int(std::floor(d[1]));
        const float fx = d[0] - ix, fy = d[1] - iy;
        const int l = std::max(1, std::max(x0, -ix)), t = std::max(1, std::max(y0, -iy));
        const int r = std::min(w - 2, std::min(x0 + WINDOW, w - 2 - ix));
        const int b = std::min(h - 2, std::min(y0 + WINDOW, h - 2 - iy));
        if (r - l < 8 || b - t < 8) return;
        const float w00 = (1 - fx) * (1 - fy), w01 = fx * (1 - fy), w10 = (1 - fx) * fy, w11 = fx * fy;
        float gxx = 0, gxy = 0, gyy = 0, ex = 0, ey = 0;
        for (int y = t; y < b; y++) {
            const uint8_t *__restrict p = ref + size_t(y) * w;
            const uint8_t *__restrict q = alt + ptrdiff_t(y + iy) * w + ix;
            for (int x = l; x < r; x++) {
                const float gx = float(int(p[x + 1]) - int(p[x - 1])) * 0.5f;
                const float gy = float(int(p[x + w]) - int(p[x - w])) * 0.5f;
                const float a = w00 * float(int(q[x])) + w01 * float(int(q[x + 1]))
                        + w10 * float(int(q[x + w])) + w11 * float(int(q[x + w + 1]));
                const float e = float(int(p[x])) - a;
                const float trust = 1.f / (1.f + e * e * 0.004f);
                const float tx = gx * trust, ty = gy * trust;
                gxx += gx * tx;
                gxy += gx * ty;
                gyy += gy * ty;
                ex += tx * e;
                ey += ty * e;
            }
        }
        const float a = gxx + 40.f, c = gyy + 40.f;
        const float det = a * c - gxy * gxy;
        if (!(det > 1.f)) return;
        const float nx = d[0] + std::clamp((c * ex - gxy * ey) / det, -0.8f, 0.8f);
        const float ny = d[1] + std::clamp((a * ey - gxy * ex) / det, -0.8f, 0.8f);
        if (std::fabs(nx - ox) > 1.3f || std::fabs(ny - oy) > 1.3f) return;
        d[0] = nx;
        d[1] = ny;
    }
}

}  // namespace

void refineBlocks(const uint8_t *ref, const uint8_t *alt, int w, int h, int cols, int from, int to,
        float *dx, float *dy) {
    for (int by = from; by < to; by++) {
        for (int bx = 0; bx < cols; bx++) {
            const int px = std::min(w - 1, bx * 16 + 8), py = std::min(h - 1, by * 16 + 8);
            float d[2] = {dx[(by - from) * cols + bx], dy[(by - from) * cols + bx]};
            refine(ref, alt, w, h, px - 12, py - 12, d);
            dx[(by - from) * cols + bx] = 2.f * d[0];
            dy[(by - from) * cols + bx] = 2.f * d[1];
        }
    }
}
