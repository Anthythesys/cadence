package com.cadence.app.source

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

/**
 * Resolves Spotify-sourced tracks (title + artist) to YouTube video IDs using
 * [YouTubeSearch], with a positive-result cache that survives app restarts.
 *
 * The optional [cacheFile] persists resolved video ids so re-playing an imported
 * Spotify playlist does not re-run a YouTube search for every track on each
 * cold start (which also keeps YouTube search pressure low).
 *
 * Negative results are intentionally NOT cached — search index and library
 * updates mean a miss today may be a hit tomorrow.
 */
class SpotifyTrackResolver(
    private val search: suspend (String) -> List<SearchHit>,
    /** Optional persistent cache; when provided, positive results are stored here. */
    private val cacheFile: File? = null
) {
    private val cache: MutableMap<String, String> = loadCache(cacheFile)
    private val lock = Any()

    /**
     * Resolves a track to a YouTube video ID, or null if no usable hit is found.
     *
     * Caches positive results by the normalized "title|artist" key.
     * Rethrows [CancellationException]; all other failures yield null.
     */
    suspend fun resolveVideoId(title: String, artist: String): String? {
        val key = cacheKey(title, artist)
        synchronized(lock) { cache[key]?.let { return it } }

        val query = "$title $artist"
        val hits: List<SearchHit>
        try {
            hits = search(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return null
        }

        val best = pickBestHit(hits, title, artist)
        val videoId = best?.id?.takeIf { isValidVideoId(it) }
        if (videoId != null) {
            synchronized(lock) { cache[key] = videoId }
            saveCache()
        }
        return videoId
    }

    /** Loads positive results from [file] (a JSON map of cacheKey to video id). */
    private fun loadCache(file: File?): MutableMap<String, String> {
        if (file == null) return mutableMapOf()
        return try {
            if (file.exists()) json.decodeFromString<Map<String, String>>(file.readText()).toMutableMap()
            else emptyMap()
        } catch (e: Throwable) {
            mutableMapOf()
        }.toMutableMap()
    }

    /** Persists the positive-result cache; best-effort, never throws. */
    private fun saveCache() {
        val file = cacheFile ?: return
        try {
            val snapshot = synchronized(lock) { cache.toMap() }
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(snapshot))
        } catch (e: Throwable) {
            // Best-effort: a full disk must not break playback.
        }
    }

    companion object {
        private val json: Json = Json { ignoreUnknownKeys = true }

        /**
         * Normalized cache key: "title|artist" with both parts normalized.
         */
        fun cacheKey(title: String, artist: String): String =
            "${normalize(title)}|${normalize(artist)}"

        /**
         * Picks the best [SearchHit] for the given track.
         *
         * Prefers hits with [type == "Song"]. Among candidates, scores by token
         * overlap of normalized title (and artist match as tiebreak). Returns
         * the best hit or null if the list is empty.
         */
        internal fun pickBestHit(
            hits: List<SearchHit>,
            title: String,
            artist: String,
        ): SearchHit? {
            if (hits.isEmpty()) return null

            val normTitle = normalize(title)
            val normArtist = normalize(artist)
            val titleTokens = normTitle.split(" ").filter { it.isNotBlank() }.toSet()

            // Prefer Song/Video type hits; fall back to all hits if none are Song/Video type
            val candidates = hits.filter { it.type in setOf("Song", "Video") }
                .takeIf { it.isNotEmpty() } ?: hits

            var bestHit: SearchHit? = null
            var bestScore = -1
            var bestArtistMatch = false

            for (hit in candidates) {
                val hitNormTitle = normalize(hit.title)
                val hitNormArtist = normalize(hit.artist)
                val hitTitleTokens = hitNormTitle.split(" ").filter { it.isNotBlank() }.toSet()

                // Token overlap score
                val overlap = titleTokens.intersect(hitTitleTokens).size
                // Artist match as tiebreak
                val artistMatch = hitNormArtist == normArtist

                // Higher overlap wins; if tie, artist match wins; if still tie, first wins
                val isBetter = when {
                    overlap > bestScore -> true
                    overlap == bestScore && artistMatch && !bestArtistMatch -> true
                    else -> false
                }

                if (isBetter) {
                    bestHit = hit
                    bestScore = overlap
                    bestArtistMatch = artistMatch
                }
            }

            return bestHit
        }

        /**
         * Normalizes a string for comparison: lowercase, collapse whitespace,
         * strip punctuation and diacritics-lite.
         */
        internal fun normalize(s: String): String {
            // Lowercase and replace common diacritics with base letters
            val withoutDiacritics = s.lowercase()
                .replace(Regex("[áàâãäå]"), "a")
                .replace(Regex("[éèêë]"), "e")
                .replace(Regex("[íìîï]"), "i")
                .replace(Regex("[óòôõö]"), "o")
                .replace(Regex("[úùûü]"), "u")
                .replace(Regex("[ç]"), "c")
                .replace(Regex("[ñ]"), "n")
                .replace(Regex("[ýỳ]"), "y")

            // Keep only letters, digits, and spaces; replace everything else with space
            val decomposed = withoutDiacritics.map { c ->
                when {
                    c.isLetterOrDigit() && c <= '\u007F' -> c // ASCII letters/digits only
                    c.isWhitespace() -> ' '
                    else -> ' '
                }
            }.joinToString("")

            // Collapse whitespace and trim
            return decomposed
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        /**
         * Validates an 11-character YouTube video ID: [A-Za-z0-9_-].
         */
        fun isValidVideoId(id: String): Boolean =
            id.length == 11 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}