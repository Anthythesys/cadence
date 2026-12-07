package com.cadence.app.source.spotify

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A Spotify track as stored in a Cadence playlist (id is a Spotify id, resolved on play). */
data class SpotifyTrack(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val artistId: String? = null
)

/** A Spotify playlist with its tracks. */
data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val tracks: List<SpotifyTrack>,
    val thumbnailUrl: String? = null
)

/**
 * Minimal Spotify Web API client (free accounts; no GMS). Uses Ktor exactly like
 * [com.cadence.app.source.YouTubeSearch] — no extra dependencies. Never throws
 * except on coroutine cancellation.
 */
class SpotifyApi(
    private val httpClient: HttpClient = defaultHttpClient()
) {
    suspend fun likedTracks(token: String): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        try {
            val text = httpClient.get("https://api.spotify.com/v1/me/tracks") {
                header("Authorization", "Bearer $token")
                url { parameters.append("limit", "50") }
            }.bodyAsText()
            parseLikedTracks(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyList()
        }
    }

    suspend fun playlists(token: String): List<SpotifyPlaylist> = withContext(Dispatchers.IO) {
        try {
            val text = httpClient.get("https://api.spotify.com/v1/me/playlists") {
                header("Authorization", "Bearer $token")
                url { parameters.append("limit", "50") }
            }.bodyAsText()
            val root = json.parseToJsonElement(text).jsonObject
            val items = root["items"] as? JsonArray ?: return@withContext emptyList()
            items.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = obj.string("id") ?: return@mapNotNull null
                val name = obj.string("name") ?: return@mapNotNull null
                val art = firstImageUrl(obj)
                SpotifyPlaylist(id, name, emptyList(), art)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyList()
        }
    }

    suspend fun playlistTracks(token: String, playlistId: String): List<SpotifyTrack> =
        withContext(Dispatchers.IO) {
            try {
                val text = httpClient.get("https://api.spotify.com/v1/playlists/$playlistId/tracks") {
                    header("Authorization", "Bearer $token")
                    url { parameters.append("limit", "50") }
                }.bodyAsText()
                parsePlaylistTracks(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
        }

    suspend fun artistGenres(token: String, artistIds: Set<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (artistIds.isEmpty()) return@withContext emptyMap()
            try {
                val text = httpClient.get("https://api.spotify.com/v1/artists") {
                    header("Authorization", "Bearer $token")
                    url { parameters.append("ids", artistIds.take(50).joinToString(",")) }
                }.bodyAsText()
                parseGenres(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyMap()
            }
        }

    internal fun parseLikedTracks(jsonString: String): List<SpotifyTrack> = try {
        val root = json.parseToJsonElement(jsonString).jsonObject
        val items = root["items"] as? JsonArray ?: return emptyList()
        items.mapNotNull { element ->
            trackFrom((element as? JsonObject ?: return@mapNotNull null)["track"] as? JsonObject)
        }
    } catch (e: Throwable) {
        emptyList()
    }

    internal fun parsePlaylistTracks(jsonString: String): List<SpotifyTrack> = try {
        val root = json.parseToJsonElement(jsonString).jsonObject
        val items = root["items"] as? JsonArray ?: return emptyList()
        items.mapNotNull { element -> trackFrom(element as? JsonObject) }
    } catch (e: Throwable) {
        emptyList()
    }

    internal fun parseGenres(jsonString: String): Map<String, String> = try {
        val root = json.parseToJsonElement(jsonString).jsonObject
        val artists = root["artists"] as? JsonArray ?: return emptyMap()
        artists.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.string("id") ?: return@mapNotNull null
            val genre = (obj["genres"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content
            if (genre.isNullOrBlank()) null else id to genre
        }.toMap()
    } catch (e: Throwable) {
        emptyMap()
    }

    private fun trackFrom(obj: JsonObject?): SpotifyTrack? {
        if (obj == null) return null
        val id = obj.string("id") ?: return null
        val title = obj.string("name") ?: return null
        val artistObj = (obj["artists"] as? JsonArray)?.firstOrNull()?.jsonObject
        val artist = artistObj?.string("name") ?: "Unknown"
        val artistId = artistObj?.string("id")
        return SpotifyTrack(id, title, artist, firstImageUrl(obj), artistId)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.content

    private fun firstImageUrl(obj: JsonObject): String? {
        val albumImages = (obj["album"] as? JsonObject)?.get("images") as? JsonArray
        val images = albumImages ?: obj["images"] as? JsonArray ?: return null
        return images.firstOrNull()?.let { (it as? JsonObject)?.string("url") }
    }

    companion object {
        internal val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            followRedirects = true
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true }) }
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                requestTimeoutMillis = 30_000
            }
        }
    }
}
