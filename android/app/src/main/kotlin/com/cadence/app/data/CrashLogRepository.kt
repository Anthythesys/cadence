package com.cadence.app.data

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Appends uncaught-exception reports to a plain-text file owned by [file].
 *
 * Deliberately dependency-free and JVM-testable: IO is blocking, best-effort and
 * never throws (a full disk or a locked file must not mask the original crash).
 * [clock] is injectable so tests can assert the exact timestamp in a header.
 *
 * The log is capped at [MAX_BYTES]; once it would grow past that, the oldest
 * bytes are dropped so the newest crash is always preserved.
 */
class CrashLogRepository(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    /** Appends one formatted crash entry. Never throws. */
    @Synchronized
    fun append(thread: Thread, throwable: Throwable) {
        try {
            val combined = read() + formatEntry(thread, throwable)
            file.parentFile?.mkdirs()
            file.writeText(cap(combined, MAX_BYTES))
        } catch (t: Throwable) {
            // Best effort: crash logging must never interfere with the crash itself.
        }
    }

    /** Whole log text, or "" when missing/unreadable. Never throws. */
    fun read(): String = try {
        if (file.exists()) file.readText() else ""
    } catch (t: Throwable) {
        ""
    }

    /** Deletes the log file. Never throws. */
    @Synchronized
    fun clear() {
        try {
            if (file.exists() && !file.delete()) {
                // Fall back to truncating when deletion is not permitted.
                file.writeText("")
            }
        } catch (t: Throwable) {
            // Best effort.
        }
    }

    // ---- formatting ----

    private fun formatEntry(thread: Thread, throwable: Throwable): String {
        val timestamp = try {
            clock()
        } catch (t: Throwable) {
            System.currentTimeMillis()
        }
        val formatted = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(timestamp))
        } catch (t: Throwable) {
            timestamp.toString()
        }

        val sb = StringBuilder()
        sb.append("========== Crash at $formatted (timestamp=$timestamp) ==========\n")
        sb.append("Thread: ${thread.name}\n")
        sb.append("Exception: ${throwable.javaClass.name}: ${throwable.message}\n")
        appendStackTrace(sb, throwable)
        appendCauses(sb, throwable.cause)
        sb.append('\n')
        return sb.toString()
    }

    private fun appendCauses(sb: StringBuilder, cause: Throwable?) {
        var current = cause
        val seen = HashSet<Throwable>()
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH && seen.add(current)) {
            sb.append("Caused by: ${current.javaClass.name}: ${current.message}\n")
            appendStackTrace(sb, current)
            current = current.cause
            depth++
        }
    }

    private fun appendStackTrace(sb: StringBuilder, throwable: Throwable) {
        val writer = StringWriter()
        val printer = PrintWriter(writer)
        throwable.printStackTrace(printer)
        printer.flush()
        sb.append(writer.toString())
        if (!sb.endsWith("\n")) sb.append('\n')
    }

    companion object {
        /** 64 KiB cap so a broken app cannot fill the device with crash logs. */
        const val MAX_BYTES = 64 * 1024
        private const val MAX_CAUSE_DEPTH = 20

        /**
         * Keeps only the tail of [text] when it exceeds [maxBytes], dropping the
         * oldest bytes. Works on UTF-8 bytes and never splits a code point, so
         * the returned text is always <= [maxBytes] bytes when truncating.
         */
        internal fun cap(text: String, maxBytes: Int): String {
            if (maxBytes <= 0) return ""
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return text
            var start = bytes.size - maxBytes
            // Advance past UTF-8 continuation bytes to land on a code-point boundary.
            while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) {
                start++
            }
            return String(bytes, start, bytes.size - start, Charsets.UTF_8)
        }
    }
}
