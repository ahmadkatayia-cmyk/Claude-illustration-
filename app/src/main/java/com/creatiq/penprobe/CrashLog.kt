package com.creatiq.penprobe

import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val AUTOSAVE_DELAY_MS = 15_000L

/** Keeps the last uncaught error (with memory figures) so it can be read in Diagnostics after a restart. */
internal object CrashLog {
    private const val FILE = "last-crash.txt"
    @Volatile private var installed = false

    fun install(dir: File) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val runtime = Runtime.getRuntime()
                val mb = 1024 * 1024
                File(dir, FILE).writeText(buildString {
                    append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
                    append("App ").append(BuildConfigInfo.version).append(" · ").append(Build.MANUFACTURER).append(' ')
                        .append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE).append('\n')
                    append("Thread: ").append(thread.name).append('\n')
                    append("Java heap: ").append((runtime.totalMemory() - runtime.freeMemory()) / mb).append(" of ")
                        .append(runtime.maxMemory() / mb).append(" MB · native heap ")
                        .append(android.os.Debug.getNativeHeapAllocatedSize() / mb).append(" MB\n\n")
                    append(trace.take(12_000))
                })
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(dir: File): String? = runCatching { File(dir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()
}

internal object BuildConfigInfo {
    var version = "?"
}
