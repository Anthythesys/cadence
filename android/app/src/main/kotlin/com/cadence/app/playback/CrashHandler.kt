package com.cadence.app.playback

import com.cadence.app.data.CrashLogRepository

/**
 * Dependency-free default uncaught-exception handler.
 *
 * Captures the platform's previous handler once (so Android still shows the
 * normal crash dialog / FATAL EXCEPTION line) and writes a local crash log
 * before delegating. Logging is best-effort and can never mask the crash.
 */
object CrashHandler : Thread.UncaughtExceptionHandler {

    @Volatile
    private var repo: CrashLogRepository? = null

    @Volatile
    private var defaultHandler: Thread.UncaughtExceptionHandler? = null

    private var installed = false

    /** Installs the handler and remembers the platform handler exactly once. */
    fun install(repo: CrashLogRepository) {
        synchronized(this) {
            if (!installed) {
                defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
                installed = true
            }
            this.repo = repo
            try {
                Thread.setDefaultUncaughtExceptionHandler(this)
            } catch (t: Throwable) {
                // Best effort: some runtimes forbid replacing the handler.
            }
        }
    }

    override fun uncaughtException(t: Thread, e: Throwable) {
        // (a) Log first, but never let a logging failure hijack the crash.
        try {
            repo?.append(t, e)
        } catch (ignore: Throwable) {
            // Deliberately swallowed.
        }
        // (b) Always delegate to the captured platform handler when present.
        defaultHandler?.uncaughtException(t, e)
    }
}
