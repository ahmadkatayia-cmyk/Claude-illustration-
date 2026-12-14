// JNI entry points for NativeEngine.kt.
#include <jni.h>
#include <vector>
#include "smudge.h"
#include "fill.h"
#include "dabs.h"
#include "noise.h"
#include <android/bitmap.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_creatiq_penprobe_NativeEngine_replaySmudge(JNIEnv* env, jclass, jintArray pixels, jint w, jint h,
        jfloat radius, jfloatArray dabs, jfloatArray cover, jint side, jboolean alphaLock) {
    if (env->GetArrayLength(pixels) < (jsize)w * h) return JNI_FALSE;
    // Small inputs are copied first, so the pixels can stay pinned without other JNI calls.
    jsize dabLen = env->GetArrayLength(dabs);
    std::vector<float> d((size_t)dabLen);
    env->GetFloatArrayRegion(dabs, 0, dabLen, d.data());
    std::vector<float> c;
    if (cover) {
        jsize n = env->GetArrayLength(cover);
        if (n < side * side) return JNI_FALSE;
        c.resize((size_t)n);
        env->GetFloatArrayRegion(cover, 0, n, c.data());
    }
    auto* px = static_cast<uint32_t*>(env->GetPrimitiveArrayCritical(pixels, nullptr));
    if (!px) return JNI_FALSE;
    creatiq::replaySmudge(px, w, h, radius, d.data(), dabLen / 3, cover ? c.data() : nullptr, side, alphaLock);
    env->ReleasePrimitiveArrayCritical(pixels, px, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_creatiq_penprobe_NativeEngine_dropCreate(JNIEnv*, jclass, jint w, jint h, jint start, jint seed) {
    return reinterpret_cast<jlong>(new creatiq::DropMap(w, h, start, (uint32_t)seed));
}

// One short step: both arrays are pinned only for it (about a millisecond), so the garbage collector
// and the UI are not held up.
extern "C" JNIEXPORT jint JNICALL
Java_com_creatiq_penprobe_NativeEngine_dropRun(JNIEnv* env, jclass, jlong handle, jintArray pixels, jbyteArray cost,
        jint level, jlong budget) {
    auto* map = reinterpret_cast<creatiq::DropMap*>(handle);
    auto* px = static_cast<uint32_t*>(env->GetPrimitiveArrayCritical(pixels, nullptr));
    if (!px) return -3;
    auto* c = static_cast<int8_t*>(env->GetPrimitiveArrayCritical(cost, nullptr));
    if (!c) { env->ReleasePrimitiveArrayCritical(pixels, px, JNI_ABORT); return -3; }
    int done = map->run(px, c, level, budget);
    env->ReleasePrimitiveArrayCritical(cost, c, 0);
    env->ReleasePrimitiveArrayCritical(pixels, px, JNI_ABORT);
    return done;
}

extern "C" JNIEXPORT void JNICALL
Java_com_creatiq_penprobe_NativeEngine_dropFree(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<creatiq::DropMap*>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_creatiq_penprobe_NativeEngine_applyColorDrop(JNIEnv* env, jclass, jintArray pixels, jbyteArray cost,
        jint w, jint h, jint level, jint color, jboolean alphaLock) {
    if (env->GetArrayLength(pixels) < (jsize)w * h || env->GetArrayLength(cost) < (jsize)w * h) return JNI_FALSE;
    auto* px = static_cast<uint32_t*>(env->GetPrimitiveArrayCritical(pixels, nullptr));
    if (!px) return JNI_FALSE;
    auto* c = static_cast<int8_t*>(env->GetPrimitiveArrayCritical(cost, nullptr));
    if (!c) { env->ReleasePrimitiveArrayCritical(pixels, px, 0); return JNI_FALSE; }
    creatiq::applyColorDrop(px, c, w, h, level, (uint32_t)color, alphaLock);
    env->ReleasePrimitiveArrayCritical(cost, c, JNI_ABORT);
    env->ReleasePrimitiveArrayCritical(pixels, px, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_creatiq_penprobe_NativeEngine_autoRegion(JNIEnv* env, jclass, jintArray pixels, jint w, jint h,
        jint sx, jint sy, jint limit, jbyteArray mask) {
    if (env->GetArrayLength(pixels) < (jsize)w * h || env->GetArrayLength(mask) < (jsize)w * h) return JNI_FALSE;
    auto* px = static_cast<uint32_t*>(env->GetPrimitiveArrayCritical(pixels, nullptr));
    if (!px) return JNI_FALSE;
    auto* m = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(mask, nullptr));
    if (!m) { env->ReleasePrimitiveArrayCritical(pixels, px, JNI_ABORT); return JNI_FALSE; }
    creatiq::autoRegion(px, w, h, sx, sy, limit, m);
    env->ReleasePrimitiveArrayCritical(mask, m, 0);
    env->ReleasePrimitiveArrayCritical(pixels, px, JNI_ABORT);
    return JNI_TRUE;
}

// Library-brush dabs into an ALPHA_8 bitmap (see dabs.h); the bitmap is drawn by the caller.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_creatiq_penprobe_NativeEngine_libraryDabs(JNIEnv* env, jclass, jobject bitmap, jint w, jint h, jint ox, jint oy,
        jbyteArray stamp, jbyteArray grain, jfloat grainInv, jfloatArray dabs, jint count) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_A_8 || (int)info.width < w || (int)info.height < h) return JNI_FALSE;
    if (env->GetArrayLength(stamp) < 128 * 128 || (grain && env->GetArrayLength(grain) < 128 * 128)) return JNI_FALSE;
    if (env->GetArrayLength(dabs) < count * 7) return JNI_FALSE;
    std::vector<float> d((size_t)count * 7);
    env->GetFloatArrayRegion(dabs, 0, count * 7, d.data());
    std::vector<uint8_t> st(128 * 128), gr;
    env->GetByteArrayRegion(stamp, 0, 128 * 128, reinterpret_cast<jbyte*>(st.data()));
    if (grain) {
        gr.resize(128 * 128);
        env->GetByteArrayRegion(grain, 0, 128 * 128, reinterpret_cast<jbyte*>(gr.data()));
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) return JNI_FALSE;
    creatiq::libraryDabs(static_cast<uint8_t*>(pixels), (int)info.stride, w, h, ox, oy, st.data(),
        grain ? gr.data() : nullptr, grainInv, d.data(), count);
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

// Noise filter on rows [y0, y1) of the pixel array (see noise.h); several threads call it on
// different rows at once.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_creatiq_penprobe_NativeEngine_noiseRows(JNIEnv* env, jclass, jintArray px, jint w, jint y0, jint y1,
        jfloat inv, jint type, jint octaves, jfloat mix, jint seed) {
    if (w <= 0 || y0 < 0 || y1 < y0 || (jlong)env->GetArrayLength(px) < (jlong)w * y1) return JNI_FALSE;
    auto* p = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(px, nullptr));
    if (!p) return JNI_FALSE;
    creatiq::noiseRows(p, w, y0, y1, inv, type, octaves, mix, seed);
    env->ReleasePrimitiveArrayCritical(px, p, 0);
    return JNI_TRUE;
}
