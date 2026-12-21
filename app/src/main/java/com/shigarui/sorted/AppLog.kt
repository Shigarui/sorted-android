package com.shigarui.sorted

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Rolling activity log (filesDir/logs/app.log, 512 KB, one older file kept). Every message and stack trace goes
 * through [LogScrubber] first, so logins, keys, tokens, e-mail and IP addresses never reach the file or logcat.
 */
object AppLog {
    private const val MAX = 512 * 1024
    private var logDir: File? = null
    private val lock = Any()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(ctx: Context) {
        logDir = File(ctx.filesDir, "logs").apply { mkdirs() }
    }

    fun dir(): File = logDir ?: File(".")

    /** Written instead of a line when [LogScrubber] fails, so nothing private slips through uncleaned. */
    internal const val HIDDEN = "[line hidden: the privacy filter failed]"

    fun i(tag: String, msg: String) = write("I", tag, msg, null)
    fun w(tag: String, msg: String) = write("W", tag, msg, null)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("E", tag, msg, t)

    private fun write(level: String, tag: String, raw: String, t: Throwable?) {
        // Fail closed: if the privacy filter ever breaks, the line is hidden rather than written uncleaned.
        val msg = runCatching { LogScrubber.scrub(raw) }.getOrDefault(HIDDEN)
        val trace = if (t != null) runCatching { LogScrubber.scrub(Log.getStackTraceString(t)) }.getOrDefault(HIDDEN) else null
        runCatching {
            when (level) {
                "E" -> Log.e("Sorted/$tag", if (trace != null) "$msg\n$trace" else msg)
                "W" -> Log.w("Sorted/$tag", msg)
                else -> Log.i("Sorted/$tag", msg)
            }
        }
        val d = logDir ?: return
        synchronized(lock) {
            try {
                val f = File(d, "app.log")
                if (f.length() > MAX) {
                    val old = File(d, "app.1.log")
                    old.delete()
                    f.renameTo(old)
                }
                val line = "${fmt.format(Date())} $level/$tag: $msg\n" +
                    (if (trace != null) trace + "\n" else "")
                File(d, "app.log").appendText(line)
            } catch (_: Exception) {
            }
        }
    }
}
