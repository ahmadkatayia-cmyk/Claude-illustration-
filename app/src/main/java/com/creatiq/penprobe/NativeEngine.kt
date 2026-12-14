package com.creatiq.penprobe

/**
 * The C++ engine. Only the Creatiq GL build (applicationId …gallery.gl, installed next to the
 * stable app) turns it on; each native step gives the same pixels as the Kotlin code it replaces.
 */
internal object NativeEngine {
    /** Why the C++ library did not load (null when it did, or in builds without it). */
    @Volatile var loadError: String? = null
        private set

    val enabled: Boolean by lazy {
        BuildConfig.NATIVE_ENGINE && runCatching { System.loadLibrary("creatiq"); true }
            .getOrElse { loadError = "${it.javaClass.simpleName}: ${it.message}"; false }
    }

    /** Smudge replay on unpremultiplied pixels in place; false if the inputs were refused. */
    @JvmStatic external fun replaySmudge(px: IntArray, w: Int, h: Int, radius: Float, dabs: FloatArray,
                                         cover: FloatArray?, side: Int, alphaLock: Boolean): Boolean

    /** ColorDrop threshold map (see DropCosts): create, run level by level with a work budget, free. */
    @JvmStatic external fun dropCreate(w: Int, h: Int, start: Int, seed: Int): Long
    /** The level now final; when the budget ran out first, -100 minus that level. */
    @JvmStatic external fun dropRun(handle: Long, px: IntArray, cost: ByteArray, level: Int, budget: Long): Int
    @JvmStatic external fun dropFree(handle: Long)

    @JvmStatic external fun applyColorDrop(px: IntArray, cost: ByteArray, w: Int, h: Int, level: Int, color: Int,
                                           alphaLock: Boolean): Boolean

    @JvmStatic external fun autoRegion(px: IntArray, w: Int, h: Int, sx: Int, sy: Int, limit: Int, mask: ByteArray): Boolean

    /** Library-brush dabs (7 floats each, see libraryDabPlacement) as coverage into an ALPHA_8 bitmap. */
    @JvmStatic external fun libraryDabs(bitmap: android.graphics.Bitmap, w: Int, h: Int, ox: Int, oy: Int,
                                        stamp: ByteArray, grain: ByteArray?, grainInv: Float,
                                        dabs: FloatArray, count: Int): Boolean
    /** Noise filter on rows [y0, y1) in place, the same pixels as applyNoise in Kotlin. */
    @JvmStatic external fun noiseRows(px: IntArray, w: Int, y0: Int, y1: Int, inv: Float, type: Int,
                                      octaves: Int, mix: Float, seed: Int): Boolean
}
