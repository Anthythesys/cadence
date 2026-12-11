package com.cadence.app.source

import kotlinx.coroutines.CancellationException

/**
 * Resolves Spotify-sourced tracks (title + artist) to YouTube video IDs using
 * [YouTubeSearch], with an in-memory cache for positive results.
 *
 * Negative results are intentionally NOT cached — search index and library
 * updates mean a miss today may be a hit tomorrow.
 */
class SpotifyTrackResolver(
    private val search: suspend (String) -> List<SearchHit>,
    private val cache: MutableMap<String, String> = mutableMapOf(),
) {

    /**
     * Resolves a track to a YouTube video ID, or null if no usable hit is found.
     *
     * Caches positive results by the normalized "title|artist" key.
     * Rethrows [CancellationException]; all other failures yield null.
     */
    suspend fun resolveVideoId(title: String, artist: String): String? {
        val key = cacheKey(title, artist)
        val cached = cache[key]
        if (cached != null) return cached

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
        videoId?.let { cache[key] = it }
        return videoId
    }

    companion object {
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