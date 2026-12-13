// JNI entry points for NativeEngine.kt.
#include <jni.h>
#include <vector>
#include "smudge.h"
#include "fill.h"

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
Java_com_creatiq_penprobe_NativeEngine_dropCreate(JNIEnv* env, jclass, jintArray pixels, jint w, jint h, jint start,
        jint seed) {
    if (env->GetArrayLength(pixels) < (jsize)w * h) return 0;
    auto* map = new creatiq::DropMap(w, h, start, (uint32_t)seed);
    // Copied in slices (never pinned for long, so the garbage collector and the UI are not held up).
    int rows = w > 0 ? (1 << 20) / w + 1 : 1;
    std::vector<uint32_t> slice((size_t)rows * w);
    for (int y = 0; y < h; y += rows) {
        int y1 = y + rows < h ? y + rows : h;
        env->GetIntArrayRegion(pixels, (jsize)((size_t)y * w), (jsize)((size_t)(y1 - y) * w), reinterpret_cast<jint*>(slice.data()));
        map->prepareRows(slice.data(), y, y1);
    }
    return reinterpret_cast<jlong>(map);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_creatiq_penprobe_NativeEngine_dropRun(JNIEnv* env, jclass, jlong handle, jbyteArray cost, jint level,
        jlong budget) {
    auto* map = reinterpret_cast<creatiq::DropMap*>(handle);
    auto* c = static_cast<int8_t*>(env->GetPrimitiveArrayCritical(cost, nullptr));
    if (!c) return -3;
    int done = map->run(c, level, budget);
    env->ReleasePrimitiveArrayCritical(cost, c, 0);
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
