#include "engine.h"

#include <jni.h>

#define EXPORT(type, name) extern "C" JNIEXPORT type JNICALL \
        Java_io_github_bags156_rawdarkroom_photo_Native_##name

namespace {

std::vector<float> floats(JNIEnv *env, jfloatArray a) {
    if (!a) return {};
    std::vector<float> v(env->GetArrayLength(a));
    env->GetFloatArrayRegion(a, 0, jsize(v.size()), v.data());
    return v;
}

/** Pins a Java array for reading; no other call into Java may happen meanwhile. */
template<typename T>
struct Pin {
    JNIEnv *env;
    jarray array;
    T *p;
    Pin(JNIEnv *e, jarray a) : env(e), array(a) {
        p = static_cast<T *>(e->GetPrimitiveArrayCritical(a, nullptr));
    }
    ~Pin() {
        if (p) env->ReleasePrimitiveArrayCritical(array, p, JNI_ABORT);
    }
};

/** Numbers too small to matter count as zero, which some processors need to be fast. */
struct FlushTiny {
#if defined(__aarch64__)
    uint64_t before;
    FlushTiny() {
        __asm__ volatile("mrs %0, fpcr" : "=r"(before));
        __asm__ volatile("msr fpcr, %0" : : "r"(before | (uint64_t(1) << 24)));
    }
    ~FlushTiny() { __asm__ volatile("msr fpcr, %0" : : "r"(before)); }
#elif defined(__x86_64__)
    unsigned before;
    FlushTiny() : before(__builtin_ia32_stmxcsr()) { __builtin_ia32_ldmxcsr(before | 0x8040); }
    ~FlushTiny() { __builtin_ia32_ldmxcsr(before); }
#endif
};

}  // namespace

/** ints and numbers are packed by RawMerger.hand(). */
EXPORT(jlong, burst)(JNIEnv *env, jclass, jintArray ints, jfloatArray numbers, jobjectArray memory,
        jobjectArray flows, jfloatArray kernel, jfloatArray shading, jfloatArray encoded) {
    std::vector<jint> i(env->GetArrayLength(ints));
    env->GetIntArrayRegion(ints, 0, jsize(i.size()), i.data());
    const std::vector<float> f = floats(env, numbers);
    Burst *b = new Burst();
    size_t at = 0;
    const int count = i[at++];
    b->own = i[at++];
    b->stride = i[at++];
    b->height = i[at++];
    b->ow = i[at++];
    b->cols = i[at++];
    b->rows = i[at++];
    b->shadingCols = i[at++];
    b->shadingRows = i[at++];
    for (int k = 0; k < 4; k++) {
        b->plane[k] = i[at++];
        b->offX[k] = i[at++];
        b->offY[k] = i[at++];
        b->cellOf[k] = i[at++];
    }
    b->w = b->stride & ~1;
    b->h = b->height & ~1;
    b->cw = b->w / 2;
    b->ch = b->h / 2;
    size_t n = 0;
    for (float &v : b->black) v = f[n++];
    b->white = f[n++];
    for (float &v : b->balance) v = f[n++];
    for (float &v : b->low) v = f[n++];
    for (float &v : b->gains) v = f[n++];
    for (float &v : b->matrix) v = f[n++];
    b->shortest = f[n++];
    b->floor = f[n++];
    b->share = f[n++];
    b->gain = f[n++];
    b->encodedStep = f[n++];
    b->encodedMost = f[n++];
    b->kernel = floats(env, kernel);
    b->shading = floats(env, shading);
    b->encoded = floats(env, encoded);
    b->encodedCount = int(b->encoded.size()) - 2;
    b->frames.resize(count);
    for (int k = 0; k < count; k++) {
        Burst::Frame &frame = b->frames[k];
        frame.exposure = f[n++];
        frame.shot = f[n++];
        frame.read = f[n++];
        for (float &v : frame.match) v = f[n++];
        for (float &v : frame.zero) v = f[n++];
        jobject m = env->GetObjectArrayElement(memory, k);
        frame.px = static_cast<const uint16_t *>(env->GetDirectBufferAddress(m));
        const bool enough = env->GetDirectBufferCapacity(m) >= jlong(2) * b->stride * b->height;
        env->DeleteLocalRef(m);
        for (int d = 0; d < 2; d++) {
            jfloatArray a = static_cast<jfloatArray>(env->GetObjectArrayElement(flows, 2 * k + d));
            (d == 0 ? frame.dx : frame.dy) = floats(env, a);
            if (a) env->DeleteLocalRef(a);
        }
        if (!frame.px || !enough) {
            delete b;
            return 0;
        }
    }
    return reinterpret_cast<jlong>(b);
}

EXPORT(void, freeBurst)(JNIEnv *, jclass, jlong burst) { delete reinterpret_cast<Burst *>(burst); }

EXPORT(void, band)(JNIEnv *env, jclass, jlong burst, jint from, jint to, jfloatArray mapX,
        jfloatArray mapY, jint h0, jint h1, jobject y, jobject cb, jobject cr, jdoubleArray stats) {
    const Burst &b = *reinterpret_cast<Burst *>(burst);
    const std::vector<float> mx = floats(env, mapX), my = floats(env, mapY);
    double st[4] = {};
    const FlushTiny quick;
    // The band lands in buffers of its own first, so Java's memory is only held for the copy.
    const int count = to - from, width = b.ow, cw = width / 2;
    std::vector<uint16_t> ty(size_t(count) * width);
    std::vector<int16_t> tb(size_t(count / 2) * cw), tr(size_t(count / 2) * cw);
    developBand(b, from, to, mx.data(), my.data(), h0, h1, ty.data() - size_t(from) * width,
            tb.data() - size_t(from / 2) * cw, tr.data() - size_t(from / 2) * cw, st);
    env->SetCharArrayRegion(static_cast<jcharArray>(y), from * width, count * width,
            reinterpret_cast<const jchar *>(ty.data()));
    env->SetShortArrayRegion(static_cast<jshortArray>(cb), from / 2 * cw, count / 2 * cw, tb.data());
    env->SetShortArrayRegion(static_cast<jshortArray>(cr), from / 2 * cw, count / 2 * cw, tr.data());
    env->SetDoubleArrayRegion(stats, 0, 4, st);
}

EXPORT(void, refine)(JNIEnv *env, jclass, jbyteArray ref, jbyteArray alt, jint w, jint h, jint cols,
        jint from, jint to, jfloatArray dx, jfloatArray dy) {
    const int at = from * cols, count = (to - from) * cols;
    std::vector<float> x(count), y(count);
    env->GetFloatArrayRegion(dx, at, count, x.data());
    env->GetFloatArrayRegion(dy, at, count, y.data());
    {
        Pin<uint8_t> p(env, ref), q(env, alt);
        refineBlocks(p.p, q.p, w, h, cols, from, to, x.data(), y.data());
    }
    env->SetFloatArrayRegion(dx, at, count, x.data());
    env->SetFloatArrayRegion(dy, at, count, y.data());
}

EXPORT(jlong, net)(JNIEnv *env, jclass, jfloatArray weights) {
    const std::vector<float> w = floats(env, weights);
    return reinterpret_cast<jlong>(makeNet(w.data(), int(w.size())));
}

EXPORT(jlong, tile)(JNIEnv *, jclass) { return reinterpret_cast<jlong>(makeTile()); }
EXPORT(void, freeTile)(JNIEnv *, jclass, jlong tile) { freeTile(reinterpret_cast<Tile *>(tile)); }
EXPORT(jint, tileWidth)(JNIEnv *, jclass) { return tileCoreWidth(); }
EXPORT(jint, tileHeight)(JNIEnv *, jclass) { return tileCoreHeight(); }

EXPORT(void, clean)(JNIEnv *env, jclass, jlong net, jlong tile, jcharArray y, jshortArray cb,
        jshortArray cr, jcharArray oy, jshortArray ocb, jshortArray ocr, jint w, jint h, jint x0,
        jint y0, jint x1, jint y1, jfloat amount) {
    Tile *t = reinterpret_cast<Tile *>(tile);
    const FlushTiny quick;
    {
        Pin<uint16_t> py(env, y);
        Pin<int16_t> pb(env, cb), pr(env, cr);
        loadTile(t, py.p, pb.p, pr.p, w, w / 2, h / 2, x0, y0);
    }
    runTile(reinterpret_cast<Net *>(net), t);
    const int cw = w / 2, wide = x1 - x0, tall = y1 - y0;
    std::vector<uint16_t> ty(size_t(4) * wide * tall);
    std::vector<int16_t> tb(size_t(wide) * tall), tr(size_t(wide) * tall);
    {
        Pin<uint16_t> py(env, y);
        Pin<int16_t> pb(env, cb), pr(env, cr);
        storeTile(t, py.p, pb.p, pr.p, ty.data(), tb.data(), tr.data(), w, cw, x0, y0, x1, y1, amount);
    }
    for (int r = 0; r < tall; r++) {
        for (int k = 0; k < 2; k++) {
            env->SetCharArrayRegion(oy, (2 * (y0 + r) + k) * w + 2 * x0, 2 * wide,
                    reinterpret_cast<const jchar *>(&ty[size_t(2 * r + k) * 2 * wide]));
        }
        env->SetShortArrayRegion(ocb, (y0 + r) * cw + x0, wide, &tb[size_t(r) * wide]);
        env->SetShortArrayRegion(ocr, (y0 + r) * cw + x0, wide, &tr[size_t(r) * wide]);
    }
}
