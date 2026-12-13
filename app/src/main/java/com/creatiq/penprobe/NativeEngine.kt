package com.creatiq.penprobe

/**
 * The C++ engine. Only the Creatiq GL build (applicationId …gallery.gl, installed next to the
 * stable app) turns it on; each native step gives the same pixels as the Kotlin code it replaces.
 */
internal object NativeEngine {
    val enabled: Boolean by lazy {
        BuildConfig.NATIVE_ENGINE && runCatching { System.loadLibrary("creatiq"); true }.getOrDefault(false)
    }

    /** Smudge replay on unpremultiplied pixels in place; false if the inputs were refused. */
    @JvmStatic external fun replaySmudge(px: IntArray, w: Int, h: Int, radius: Float, dabs: FloatArray,
                                         cover: FloatArray?, side: Int, alphaLock: Boolean): Boolean
}
