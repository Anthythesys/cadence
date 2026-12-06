package com.cadence.app.data

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.OkHttpClient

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
    /**
     * Looks up lyrics for a track and returns the first matching hit's text.
     *
     * Prefers [LrclibHit.syncedLyrics] (LRC); falls back to [LrclibHit.plainLyrics] when
     * there is no synced text. Returns null on any transport/parse failure or when no
     * usable lyrics are found. Only coroutine cancellation propagates.
     */
    suspend fun lyrics(title: String, artist: String): String? {
        if (title.isBlank()) return null
        val url = "$BASE_URL?track_name=${URLEncoder.encode(title, StandardCharsets.UTF_8)}" +
            "&artist_name=${URLEncoder.encode(artist, StandardCharsets.UTF_8)}"
        return withContext(Dispatchers.IO) {
            try {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .build()
                val response = client.newCall(request).execute()
                try {
                    if (!response.isSuccessful) return@withContext null
                    val body = response.body ?: return@withContext null
                    parseFirstHit(body.string())
                } finally {
                    response.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
        }
    }

    /**
     * Pure, testable parse of an LRCLIB search response body.
     *
     * Returns the first hit's [LrclibHit.syncedLyrics] when non-blank, else its
     * [LrclibHit.plainLyrics], else null. Malformed or empty input never throws; it
     * simply yields null.
     */
    internal fun parseFirstHit(json: String): String? {
        val list: List<LrclibHit> = try {
            kjson.decodeFromString<List<LrclibHit>>(json)
        } catch (e: Throwable) {
            return null
        }
        val hit = list.firstOrNull() ?: return null
        return hit.syncedLyrics?.takeIf { it.isNotBlank() }
            ?: hit.plainLyrics?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val BASE_URL = "https://api.lrclib.net/api/search"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder().build()
    }
}
