package com.voidlysmart

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only debug log (owner request 2026-12-19). Ring buffer persisted in
 * app-private storage; never uploaded automatically. Export is owner-driven
 * (copy/share from the viewer). Credentials/tokens are redacted; hop IPs may
 * appear only as already shown in the UI and the export is marked as such.
 */
internal object TraceDebugLog {
    const val MAX_LINES = 300
    private val lines = ArrayDeque<String>()
    @Volatile private var file: File? = null
    @Volatile private var crashHandlerInstalled = false

    fun init(context: Context) {
        if (file == null) {
            file = File(context.filesDir, "trace-debug.log")
            synchronized(lines) {
                if (lines.isEmpty()) {
                    runCatching {
                        file?.takeIf { it.exists() }?.readLines()
                            ?.takeLast(MAX_LINES)?.forEach { lines.addLast(it) }
                    }
                }
            }
        }
        installCrashHandler(context)
    }

    private fun installCrashHandler(context: Context) {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                initFileOnly(context)
                log(
                    "CRASH thread=${thread.name} ${error.javaClass.name}: " +
                        (error.message ?: "") + "\n" +
                        error.stackTraceToString().lineSequence().take(40)
                            .joinToString("\n")
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun initFileOnly(context: Context) {
        if (file == null) file = File(context.filesDir, "trace-debug.log")
    }

    fun log(message: String) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val entry = "$stamp ${redact(message)}"
        synchronized(lines) {
            entry.lineSequence().forEach { lines.addLast(it) }
            while (lines.size > MAX_LINES) lines.removeFirst()
            runCatching { file?.writeText(lines.joinToString("\n")) }
        }
    }

    fun snapshot(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clear() {
        synchronized(lines) {
            lines.clear()
            runCatching { file?.delete() }
        }
    }

    /** Redacts credentials/tokens/keys; leaves IPs (already UI-visible). */
    internal fun redact(text: String): String = text
        .replace(
            Regex("(?i)(password|passwd|token|secret|api[_-]?key|authorization)\\s*[:=]\\s*\\S+"),
            "$1=[redacted]"
        )
        .replace(Regex("(?i)bearer\\s+\\S+"), "Bearer [redacted]")
        .replace(Regex("://[^/@\\s]+@"), "://[redacted]@")
}
