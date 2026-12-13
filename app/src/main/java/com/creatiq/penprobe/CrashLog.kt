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
                    (r.description?.takeIf { it.isNotBlank() }?.let { "\n   $it" } ?: "") +
                    (if (r.reason == android.app.ApplicationExitInfo.REASON_ANR) anrMainThread(r)?.let {
                        "\n   What the app was doing (main thread):\n$it" } ?: "" else "")
            }
        }.getOrNull()
    }
}

/**
 * The main thread's stack from Android's ANR trace: the app's own lines first, so the screenshot
 * shows which part of Creatiq kept the screen from answering.
 */
@android.annotation.TargetApi(Build.VERSION_CODES.R)
private fun anrMainThread(r: android.app.ApplicationExitInfo): String? = runCatching {
    val text = r.traceInputStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@runCatching null
    val lines = text.lines()
    val start = lines.indexOfFirst { it.startsWith("\"main\"") }
    if (start < 0) return@runCatching null
    val block = lines.drop(start).takeWhile { it.isNotBlank() }
    stackSummary(block.first(), block.drop(1).map { it.trim() })
}.getOrNull()

/** A short stack: the state line, then up to 12 frames, Creatiq's frames kept even if deep. */
internal fun stackSummary(head: String, frames: List<String>): String {
    val calls = frames.filter { it.startsWith("at ") || it.startsWith("native:") || it.startsWith("- ") }
    val ours = calls.filter { "creatiq" in it }
    val shown = (calls.take(6) + ours.take(10)).distinct().take(16)
    return "   " + head.take(120) + "\n" + shown.joinToString("\n") { "     " + it.removePrefix("at ").take(110) }
}

/**
 * Watches the main thread: when it does not answer for [STALL_MS], its stack is written down
 * (once per freeze, with how long it lasted), so a freeze that ends in "not responding" can be traced.
 */
internal object UiWatchdog {
    private const val FILE = "last-freeze.txt"
    private const val STALL_MS = 2_000L
    @Volatile private var started = false

    fun start(dir: File) {
        if (started) return
        started = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val mainThread = android.os.Looper.getMainLooper().thread
        val answered = java.util.concurrent.atomic.AtomicLong(0)
        val ping = Runnable { answered.set(android.os.SystemClock.uptimeMillis()) }
        Thread({
            val clock = { android.os.SystemClock.uptimeMillis() }
            while (true) {
                val sent = clock()
                main.post(ping)
                Thread.sleep(STALL_MS)
                if (answered.get() >= sent) continue
                // Frozen: note where, then keep the record updated with the length until it answers.
                val trace = mainThread.stackTrace.map { "at $it" }
                val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
                fun write(ms: Long, over: Boolean) = runCatching {
                    File(dir, FILE).writeText("$time · screen froze ${if (over) "" else "at least "}$ms ms · App ${BuildConfigInfo.version}\n" +
                        stackSummary("The app was in:", trace))
                }
                write(clock() - sent, false)
                while (answered.get() < sent && clock() - sent < 60_000) Thread.sleep(250)
                val end = answered.get()
                write((if (end >= sent) end else clock()) - sent, end >= sent)
            }
        }, "creatiq-watchdog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun read(dir: File): String? = runCatching { File(dir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()
}

internal object BuildConfigInfo {
    var version = "?"
}
