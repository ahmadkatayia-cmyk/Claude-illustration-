package com.creatiq.penprobe

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/**
 * Filters on the GPU with OpenGL ES 3 (first step of the GL engine). Runs on its own thread with an
 * off-screen context: the bitmap goes up as a texture, the passes run in framebuffers, the result is
 * read back into a bitmap. Premultiplied throughout, like Android bitmaps.
 */
internal object GpuFilters {
    private val thread = HandlerThread("creatiq-gl").also { it.start() }
    private val handler = Handler(thread.looper)
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var blurProgram = 0
    private var copyProgram = 0
    private var downProgram = 0
    private var maxTexture = 0
    /** Why the GPU could not be used, if it could not. */
    @Volatile var problem: String? = null
        private set

    private fun <T> onGl(block: () -> T): T {
        if (Thread.currentThread() === thread) return block()
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        handler.post { result.set(runCatching(block)); done.countDown() }
        done.await()
        return result.get().getOrThrow()
    }

    private fun ready(): Boolean {
        if (context != EGL14.EGL_NO_CONTEXT) return true
        if (problem != null) return false
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return fail("EGL init")
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE)
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) || count[0] < 1) return fail("EGL config")
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) return fail("GLES 3 context")
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return fail("EGL current")
        val max = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
        maxTexture = max[0]
        copyProgram = program(COPY)
        blurProgram = program(BLUR)
        downProgram = program(DOWN)
        if (copyProgram == 0 || blurProgram == 0 || downProgram == 0) return fail(problem ?: "shaders")
        return true
    }

    private fun fail(what: String): Boolean {
        problem = "GPU unavailable: $what (EGL 0x${Integer.toHexString(EGL14.eglGetError())})"
        context = EGL14.EGL_NO_CONTEXT
        return false
    }

    private const val VERTEX = """#version 300 es
        out vec2 uv;
        void main() {
            // One triangle covering the target; uv 0..1 over it.
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            uv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }"""
    private const val COPY = """#version 300 es
        precision highp float;
        in vec2 uv; uniform sampler2D tex; out vec4 color;
        void main() { color = texture(tex, uv); }"""
    private const val DOWN = """#version 300 es
        precision highp float;
        in vec2 uv; uniform sampler2D tex; uniform vec2 srcTexel; uniform int factor;
        out vec4 color;
        void main() {
            // Shrink by averaging every source pixel of the block (no skipped pixels, no shimmer).
            vec4 sum = vec4(0.0);
            float c = float(factor - 1) * 0.5;
            for (int j = 0; j < factor; j++)
                for (int i = 0; i < factor; i++)
                    sum += texture(tex, uv + (vec2(float(i), float(j)) - c) * srcTexel);
            color = sum / float(factor * factor);
        }"""
    private const val BLUR = """#version 300 es
        precision highp float;
        in vec2 uv; uniform sampler2D tex; uniform vec2 texel; uniform float sigma; uniform int radius;
        out vec4 color;
        void main() {
            // Gaussian along one axis; pairs of taps share one linear sample.
            vec4 sum = texture(tex, uv);
            float total = 1.0;
            float k = -0.5 / (sigma * sigma);
            for (int i = 1; i <= radius; i += 2) {
                float w1 = exp(k * float(i * i));
                float w2 = exp(k * float((i + 1) * (i + 1)));
                float w = w1 + w2;
                float o = float(i) + w2 / w;
                sum += (texture(tex, uv + texel * o) + texture(tex, uv - texel * o)) * w;
                total += 2.0 * w;
            }
            color = sum / total;
        }"""

    private fun shader(type: Int, body: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, body)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { problem = "shader: " + GLES30.glGetShaderInfoLog(s); GLES30.glDeleteShader(s); return 0 }
        return s
    }

    private fun program(fragment: String): Int {
        val v = shader(GLES30.GL_VERTEX_SHADER, VERTEX)
        val f = shader(GLES30.GL_FRAGMENT_SHADER, fragment)
        if (v == 0 || f == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { problem = "link: " + GLES30.glGetProgramInfoLog(p); return 0 }
        return p
    }

    private fun texture(w: Int, h: Int, from: Bitmap? = null): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (from != null) GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, from, 0)
        else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        return t[0]
    }

    /** Draw [source] through [program] into [target] (w × h). */
    private fun pass(program: Int, source: Int, target: Int, fbo: Int, w: Int, h: Int, setup: () -> Unit = {}) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "tex"), 0)
        setup()
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /**
     * Gaussian blur of [source] (premultiplied, as bitmaps are) with [sigma] in its pixels: shrunk
     * like the CPU blur for wide radii, blurred along x then y, grown back. Null if the GPU can't.
     */
    fun blur(source: Bitmap, sigma: Float): Bitmap? = onGl {
        if (!ready()) return@onGl null
        val w = source.width; val h = source.height
        if (w > maxTexture || h > maxTexture) return@onGl null
        val factor = (sigma / 3f).toInt().coerceIn(1, 8)
        val sw = (w / factor).coerceAtLeast(1); val sh = (h / factor).coerceAtLeast(1)
        val s = sigma / factor
        val radius = (s * 3f).toInt().coerceIn(1, 120)
        val upload = if (source.config == Bitmap.Config.ARGB_8888) source else source.copy(Bitmap.Config.ARGB_8888, false)
        val src = texture(w, h, upload)
        if (upload !== source) upload.recycle()
        val a = texture(sw, sh); val b = texture(sw, sh); val out = texture(w, h)
        val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0)
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
        try {
            if (factor > 1) {
                val texel = GLES30.glGetUniformLocation(downProgram, "srcTexel")
                val fac = GLES30.glGetUniformLocation(downProgram, "factor")
                pass(downProgram, src, a, f[0], sw, sh) { GLES30.glUniform2f(texel, 1f / w, 1f / h); GLES30.glUniform1i(fac, factor) }
            } else pass(copyProgram, src, a, f[0], sw, sh)
            val step = GLES30.glGetUniformLocation(blurProgram, "texel")
            val sig = GLES30.glGetUniformLocation(blurProgram, "sigma")
            val rad = GLES30.glGetUniformLocation(blurProgram, "radius")
            pass(blurProgram, a, b, f[0], sw, sh) { GLES30.glUniform2f(step, 1f / sw, 0f); GLES30.glUniform1f(sig, s); GLES30.glUniform1i(rad, radius) }
            pass(blurProgram, b, a, f[0], sw, sh) { GLES30.glUniform2f(step, 0f, 1f / sh); GLES30.glUniform1f(sig, s); GLES30.glUniform1i(rad, radius) }
            pass(copyProgram, a, out, f[0], w, h)
            val bytes = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
            val error = GLES30.glGetError()
            if (error != GLES30.GL_NO_ERROR) { problem = "GL error 0x${Integer.toHexString(error)}"; return@onGl null }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bytes.rewind(); it.copyPixelsFromBuffer(bytes) }
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, f, 0)
            GLES30.glDeleteVertexArrays(1, vao, 0)
            GLES30.glDeleteTextures(4, intArrayOf(src, a, b, out), 0)
        }
    }
}
