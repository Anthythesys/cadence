package com.cadence.app.source.genre

import com.cadence.app.CadenceApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Resolves track genres using a prioritized chain:
 * 1. Manual override (highest priority, never overwritten)
 * 2. Cached iTunes / audio / manual entry in GenreCatalog
 * 3. iTunes Search API lookup (keyless)
 * 4. Audio classifier hook (pluggable, set via [setAudioClassifierHook])
 *
 * All IO happens off the main thread (Dispatchers.IO). Callers must provide their own scope.
 *
 * The audio classifier hook is a clean extension point: a later package (the ONNX audio
 * classifier agent) can plug in by calling [setAudioClassifierHook] with a suspend function
 * that takes (title, artist, localFile) and returns a GenreGuess or null. The hook runs
 * after iTunes lookup fails, so it's a true fallback.
 */
class GenreResolver private constructor(
    private val app: CadenceApp,
    // Settable hook for the audio classifier (set by the later package)
    private var audioClassifierHook: (suspend (String, String, File?) -> GenreGuess?)? = null
) {

    // GenreGuess is a top-level type in this package (GenreGuess.kt).

    companion object {
        @Volatile private var instance: GenreResolver? = null

        /** Get or create the singleton for the given app. */
        fun get(app: CadenceApp): GenreResolver = instance ?: GenreResolver(app).also { instance = it }

        /** For tests: replace the singleton. */
        fun setInstance(resolver: GenreResolver?) { instance = resolver }
    }

    /**
     * Classify a track's genre using the full fallback chain.
     * Order: manual override → cached → iTunes → audio classifier hook → null.
     * Runs on Dispatchers.IO.
     */
    suspend fun classify(title: String, artist: String, localFile: File? = null): GenreGuess? =
        withContext(Dispatchers.IO) {
            // 1. Manual override (stored in catalog with source="manual", confidence=1.0)
            val catalog = app.genreCatalog
            val manualEntry = catalog.get(title, artist)
            if (manualEntry != null && manualEntry.source == "manual") {
                return@withContext GenreGuess(manualEntry.genre, "manual", manualEntry.confidence)
            }

            // 2. Any cached entry (itunes, audio, or manual from earlier)
            val cachedEntry = catalog.get(title, artist)
            if (cachedEntry != null) {
                return@withContext GenreGuess(cachedEntry.genre, cachedEntry.source, cachedEntry.confidence)
            }

            // 3. iTunes lookup
            val itunesGuess = app.iTunesGenreSource.lookup(title, artist)
            if (itunesGuess != null) {
                catalog.put(title, artist, itunesGuess.genre, "itunes", itunesGuess.confidence)
                return@withContext itunesGuess
            }

            // 4. Audio classifier hook (pluggable, set by the ONNX agent package)
            val hook = audioClassifierHook
            if (hook != null) {
                val audioGuess = hook(title, artist, localFile)
                if (audioGuess != null) {
                    catalog.put(title, artist, audioGuess.genre, "audio", audioGuess.confidence)
                    return@withContext audioGuess
                }
            }

            // 5. No genre found
            null
        }

    /**
     * Classify with an explicit fallback hook for one-off calls (e.g., testing).
     * Useful when you want to test a specific classifier without setting the global hook.
     */
    suspend fun classifyWithFallback(
        title: String,
        artist: String,
        localFile: File? = null,
        fallback: (suspend (String, String, File?) -> GenreGuess?)? = null
    ): GenreGuess? = withContext(Dispatchers.IO) {
        // Same logic as classify() but with an optional one-shot fallback
        val catalog = app.genreCatalog

        val manualEntry = catalog.get(title, artist)
        if (manualEntry != null && manualEntry.source == "manual") {
            return@withContext GenreGuess(manualEntry.genre, "manual", manualEntry.confidence)
        }

        val cachedEntry = catalog.get(title, artist)
        if (cachedEntry != null) {
            return@withContext GenreGuess(cachedEntry.genre, cachedEntry.source, cachedEntry.confidence)
        }

        val itunesGuess = app.iTunesGenreSource.lookup(title, artist)
        if (itunesGuess != null) {
            catalog.put(title, artist, itunesGuess.genre, "itunes", itunesGuess.confidence)
            return@withContext itunesGuess
        }

        // Try provided fallback first, then global hook
        val hook = fallback ?: audioClassifierHook
        if (hook != null) {
            val audioGuess = hook(title, artist, localFile)
            if (audioGuess != null) {
                catalog.put(title, artist, audioGuess.genre, "audio", audioGuess.confidence)
                return@withContext audioGuess
            }
        }

        null
    }

    /**
     * Set a manual genre override for a track.
     * This is persisted with source="manual", confidence=1.0 and can never be overwritten.
     */
    fun manual(title: String, artist: String, genre: String) {
        app.genreCatalog.manual(title, artist, genre)
    }

    /**
     * Set the global audio classifier hook.
     * Called by the ONNX audio classifier package when it initializes.
     * The hook runs after iTunes lookup fails.
     *
     * @param hook A suspend function (title, artist, localFile) -> GenreGuess?
     *             Returning null means "could not classify".
     */
    fun setAudioClassifierHook(hook: (suspend (String, String, File?) -> GenreGuess?)?) {
        audioClassifierHook = hook
    }

    /**
     * Backfill genres for a batch of uncached tracks.
     * For each (title, artist) pair not already in the catalog, performs an iTunes lookup
     * with rate limiting (delay between calls to respect ~20 req/min default).
     * Persists any found genres into the catalog.
     * Runs on Dispatchers.IO. Returns count of newly cached entries.
     */
    suspend fun backfill(
        items: List<Pair<String, String>>,
        maxPerMinute: Int = 20
    ): Int = withContext(Dispatchers.IO) {
        val catalog = app.genreCatalog
        val iTunes = app.iTunesGenreSource
        val delayMs = (60_000.0 / maxPerMinute).toLong()

        var count = 0
        for ((title, artist) in items) {
            // Skip if already cached (any source)
            if (catalog.get(title, artist) != null) continue

            val guess = iTunes.lookup(title, artist)
            if (guess != null) {
                catalog.put(title, artist, guess.genre, "itunes", guess.confidence)
                count++
            }
            // Rate limit between calls
            delay(delayMs)
        }
        count
    }

    /** Expose catalog snapshot for inspection/debug. */
    fun catalogSnapshot(): Map<String, CatalogEntry> = app.genreCatalog.entries()
}