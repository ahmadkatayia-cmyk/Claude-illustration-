// JNI entry points for NativeEngine.kt.
#include <jni.h>
#include <vector>
#include "smudge.h"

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
