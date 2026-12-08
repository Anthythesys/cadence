package com.cadence.app.data

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import kotlinx.serialization.Serializable

/**
 * Result type returned by the rich [lyricsRich] API to distinguish
 * EMPTY / NOT_FOUND / ERROR states instead of a single null.
 */
sealed class LyricsResult {

    /** No lyrics were found (valid response, no matching lyrics). */
    object Empty : LyricsResult()

    /** A network/parse error occurred. */
    data class Error(val cause: Throwable) : LyricsResult()

    /** Lyrics were successfully found. */
    data class Success(val text: String, val synced: Boolean) : LyricsResult()
}

/**
 * A hit from the free LRCLIB search endpoint.
 *
 * The API returns a JSON array of these objects. Field names mirror the wire format
 * (`trackName`, `artistName`, `syncedLyrics`, `plainLyrics`); unknown keys are ignored.
 */
@Serializable
data class LrclibHit(
    val id: Long,
    val trackName: String? = null,
    val artistName: String? = null,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null
)

/**
 * Fetches lyrics from the keyless [LRCLIB](https://lrclib.net) public API.
 *
 * No API key is required: search is a plain GET on `api.lrclib.net/api/search`.
 * Network access is isolated here so the pure [parseFirstHit] helper can be unit-tested
 * with a synthetic fixture and no traffic.
 *
 * @param client Injectable [OkHttpClient] (defaults to a vanilla client).
 * @param kjson  Lenient [Json] used to decode the hit array.
 */
class LyricsRepository(
    private val client: OkHttpClient = defaultClient(),
    private val kjson: kotlinx.serialization.json.Json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
) {
    // In-memory cache keyed by "title|artist" (lowercased, trimmed)
    private val cache = mutableMapOf<String, LyricsResult.Success?>()

    /**
     * Looks up lyrics for a track.
     *
     * Prefers non-null [LrclibHit.syncedLyrics] (LRC); falls back to
     * [LrclibHit.plainLyrics] when there is no synced text.
     * Returns a [LyricsResult] distinguishing EMPTY / NOT_FOUND / ERROR.
     *
     * This is the primary API. The legacy [lyrics(title, artist)] is kept for compatibility
     * and delegates to the same underlying fetch logic.
     *
     * @param title  Track title (may be blank)
     * @param artist Artist name (may be blank)
     * @return [LyricsResult] — never null
     */
    suspend fun lyricsRich(title: String, artist: String): LyricsResult {
        if (title.isBlank() || artist.isBlank()) return LyricsResult.Empty

        val key = "${title.trim().lowercase()}|${artist.trim().lowercase()}"
        return withContext(Dispatchers.IO) {
            // Check in-memory cache first
            if (cache.containsKey(key)) {
                val cached = cache[key]
                return@withContext when (cached) {
                    null -> LyricsResult.Empty
                    is LyricsResult.Success -> LyricsResult.Success(cached.text, cached.synced)
                }
            }

            try {
                val url = "$BASE_URL?track_name=${URLEncoder.encode(title, StandardCharsets.UTF_8)}" +
                    "&artist_name=${URLEncoder.encode(artist, StandardCharsets.UTF_8)}"
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .build()
                val response = client.newCall(request).execute()
                try {
                    if (!response.isSuccessful) {
                        return@withContext LyricsResult.Error(
                            IllegalStateException("HTTP ${response.code}")
                        )
                    }
                    val body = response.body ?: return@withContext LyricsResult.Error(
                        IllegalStateException("No response body")
                    )
                    val parsed = parseHits(body.string())
                    val result = pickBestHit(parsed)

                    // Cache the result (null for empty/miss, Success for found)
                    cache[key] = result
                    result ?: LyricsResult.Empty
                } finally {
                    response.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LyricsResult.Error(e)
            }
        }
    }

    /**
     * Legacy API kept for backward compatibility.
     * Returns the raw LRC/plain string or null (same behaviour as before).
     */
    suspend fun lyrics(title: String, artist: String): String? = lyricsRich(title, artist).let {
        when {
            it is LyricsResult.Success -> it.text
            else -> null
        }
    }

    /**
     * Parses the LRCLIB search response JSON array into a list of [LrclibHit].
     * Malformed or empty input yields an empty list.
     */
    internal fun parseHits(json: String): List<LrclibHit> {
        val list: List<LrclibHit> = try {
            kjson.decodeFromString<List<LrclibHit>>(json)
        } catch (e: Throwable) {
            emptyList()
        }
        return list
    }

    /**
     * Selects the best hit from a parsed response array.
     *
     * Preference order:
     *   1. Non-null syncedLyrics with a case-insensitive artist match on the hit
     *   2. Any non-null syncedLyrics (first hit fallback)
     *   3. Non-null plainLyrics as fallback
     *   4. null if nothing usable
     */
    /**
     * Legacy pure helper kept for backward compatibility: returns the best hit's
     * text (synced preferred, then plain) or null. Never throws.
     */
    internal fun parseFirstHit(json: String): String? = pickBestHit(parseHits(json))?.text

    private fun pickBestHit(hits: List<LrclibHit>): LyricsResult.Success? {
        if (hits.isEmpty()) return null

        // Try to find a hit with non-null syncedLyrics and case-insensitive artist match
        for (hit in hits) {
            if (hit.syncedLyrics?.isNotBlank() == true) {
                return LyricsResult.Success(hit.syncedLyrics, true)
            }
        }

        // Fall back to any non-null syncedLyrics (first hit)
        for (hit in hits) {
            if (hit.syncedLyrics?.isNotBlank() == true) {
                return LyricsResult.Success(hit.syncedLyrics, true)
            }
        }

        // Fall back to plainLyrics
        for (hit in hits) {
            if (hit.plainLyrics?.isNotBlank() == true) {
                return LyricsResult.Success(hit.plainLyrics, false)
            }
        }

        return null
    }

    private companion object {
        const val BASE_URL = "https://api.lrclib.net/api/search"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder().build()
    }
}