package com.cadence.app.source.genre

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * iTunes Search API genre lookup.
 * Keyless: `GET https://itunes.apple.com/search?term=<title+artist>&entity=song&limit=5&country=US`
 * Returns JSON `results[].primaryGenreName`, `artistName`, `trackName`.
 */
class ITunesGenreSource(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    /**
     * Look up the primary genre for a track via iTunes Search API.
     * Returns null on transport/parse/404/rate-limit errors.
     * Re-throws CancellationException.
     */
    suspend fun lookup(title: String, artist: String): GenreGuess? = try {
        val query = URLEncoder.encode("$title $artist", "UTF-8")
        val url = "https://itunes.apple.com/search?term=$query&entity=song&limit=5&country=US"
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            // Read the body INSIDE use{} — reading it after the block throws
            // "IllegalStateException: closed" because use{} has already closed it.
            val body = response.body?.string() ?: return null
            val result = json.decodeFromString<ITunesResponse>(body)

            val guess = pickBest(result.results, title, artist)
            android.util.Log.d("GenreLookup", "iTunes $title|$artist: ${result.results.size} results, best=${guess?.primaryGenreName}")
            guess?.let { GenreGuess(it.primaryGenreName, "itunes", 0.8f) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Swallow transport/parse/404/rate-limit; caller treats null as "no result"
        android.util.Log.w("GenreLookup", "iTunes failed for $title|$artist: ${e::class.simpleName}: ${e.message}")
        null
    }

    /**
     * Pick the best iTunes result for the given title/artist.
     * Title must match or be contained; artist must match or be contained; prefer exact.
     * Pure helper for unit testing.
     */
    internal fun pickBest(results: List<ITunesTrack>, title: String, artist: String): ITunesTrack? {
        if (results.isEmpty()) return null

        val normTitle = normalizeMatch(title)
        val normArtist = normalizeMatch(artist)

        // Score each result: exact match > contained match > no match
        val scored = results.mapNotNull { track ->
            val t = normalizeMatch(track.trackName)
            val a = normalizeMatch(track.artistName)

            val titleExact = t == normTitle
            val artistExact = a == normArtist
            val titleContains = t.contains(normTitle) || normTitle.contains(t)
            val artistContains = a.contains(normArtist) || normArtist.contains(a)

            when {
                titleExact && artistExact -> 100 // perfect match
                titleExact && artistContains -> 90
                titleContains && artistExact -> 85
                titleContains && artistContains -> 70
                else -> null // no meaningful match
            }?.let { score -> track to score }
        }

        return scored.maxByOrNull { it.second }?.first
    }

    private fun normalizeMatch(s: String): String = s
        .lowercase()
        .replace(Regex("\\(?(official|audio|hd|lyrics|video|live|acoustic|remastered?|extended|edit|version)\\s*\\)?"), "")
        .replace(Regex("[\\p{Punct}&&[^|]]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/** iTunes Search API response DTO. */
@Serializable
private data class ITunesResponse(
    val resultCount: Int = 0,
    val results: List<ITunesTrack> = emptyList()
)

/** Single track result from iTunes Search API. */
@Serializable
internal data class ITunesTrack(
    val trackName: String = "",
    val artistName: String = "",
    val primaryGenreName: String = "",
    // Other fields ignored via ignoreUnknownKeys = true
    val collectionName: String? = null,
    val trackId: Long? = null,
    val artistId: Long? = null
)