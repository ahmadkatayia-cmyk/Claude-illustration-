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

    /**
     * Why Android ended the app's last runs (Android 11+): low memory, not responding, a crash in
     * native code… These are the closes an uncaught-error handler never sees.
     */
    fun exitReasons(context: android.content.Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (reasons.isEmpty()) return@runCatching null
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
            reasons.joinToString("\n") { r ->
                val why = when (r.reason) {
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android: low memory"
                    android.app.ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "crash"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in native code (graphics driver?)"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
                    android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "closed normally"
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
                    android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped by the user"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much resource use"
                    android.app.ApplicationExitInfo.REASON_OTHER -> "other"
                    else -> "reason ${r.reason}"
                }
                "${time.format(Date(r.timestamp))} · $why · memory ${r.pss / 1024} MB (resident ${r.rss / 1024} MB)" +
                    (r.description?.takeIf { it.isNotBlank() }?.let { "\n   $it" } ?: "")
            }
        }.getOrNull()
    }
}

internal object BuildConfigInfo {
    var version = "?"
}
