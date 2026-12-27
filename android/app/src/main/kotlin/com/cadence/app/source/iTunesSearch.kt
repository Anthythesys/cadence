package com.cadence.app.source

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Search source over Apple's free public iTunes Search API.
 *
 * Chosen as the primary Cadence search backend because, unlike YouTube Music
 * (InnerTube is rate-limited) and the Spotify Web API (requires a Premium app
 * owner), it needs no OAuth, no client id, and no subscription, and is
 * generous with limits for a few queries per refresh.
 *
 * Results carry [SearchHit.id] = the iTunes `trackId` (stable, not a playable
 * YouTube video id). The playback backend still streams YouTube, so these
 * hits are used as search/curate input and are re-resolved to YouTube videos
 * by the existing resolver when played.
 *
 * Mirrors [YouTubeSearch]: a concurrency cap, in-flight coalescing per
 * normalised query, a 1s retry, and a short-TTL negative cache entry.
 */
class iTunesSearch(
    private val client: OkHttpClient = defaultClient(),
    /** Optional query cache; CadenceApp injects a file in its private dir. */
    private val cache: SearchCache? = null,
    /** Global cap on simultaneous iTunes searches (avoids hammering the endpoint). */
    private val maxConcurrent: Int = 2,
    private val retryDelayMs: Long = 1_000L,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    private val semaphore = Semaphore(maxConcurrent)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<List<SearchHit>>>()
    private val baseUrl = "https://itunes.apple.com/search"

    /**
     * Search the iTunes Store for up to 50 songs matching [query].
     *
     * Applies, in order: a fresh query cache, in-flight coalescing, a concurrency
     * cap, and one retry with a short delay. Returns an empty list on persistent
     * failure; only coroutine cancellation is rethrown.
     */
    suspend fun search(query: String): List<SearchHit> {
        val key = query.trim().lowercase()
        val cached = cache?.get(key)
        if (cached != null) return cached

        // In-flight dedupe: if another coroutine is already searching this
        // normalised query, await its result instead of firing a second request.
        val existing = inFlight[key]
        if (existing != null) {
            val result = existing.await()
            cache?.put(key, result)
            return result
        }

        val deferred = CompletableDeferred<List<SearchHit>>()
        val registered = inFlight.putIfAbsent(key, deferred)
        if (registered != null) {
            val result = registered.await()
            cache?.put(key, result)
            return result
        }

        try {
            val hits = semaphore.withPermit {
                var hits = fetch(query)
                if (hits.isEmpty()) {
                    delay(retryDelayMs)
                    hits = fetch(query)
                }
                hits
            }
            cache?.put(key, hits)
            deferred.complete(hits)
            return hits
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "iTunes search failed for \"$query\": ${e}")
            val empty = emptyList<SearchHit>()
            cache?.put(key, empty)
            deferred.complete(empty)
            return empty
        } finally {
            inFlight.remove(key)
        }
    }

    private suspend fun fetch(query: String): List<SearchHit> {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("term", query.trim())
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "50")
            .addQueryParameter("country", "US")
            .build()
        val request = Request.Builder().url(url).build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "iTunes returned HTTP ${response.code} for \"$query\"")
                    emptyList()
                } else {
                    parse(response.body?.string().orEmpty())
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "iTunes network error for \"$query\": ${e}")
            emptyList()
        }
    }

    private fun parse(body: String): List<SearchHit> {
        if (body.isBlank()) return emptyList()
        return try {
            val root = json.parseToJsonElement(body)
            if (root !is JsonObject) return emptyList()
            val results = root["results"] as? JsonArray ?: return emptyList()
            results.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val kind = (o["kind"] as? JsonPrimitive)?.contentOrNull ?: ""
                // Keep only real songs; drop albums, music videos and other kinds.
                if (!kind.equals("song", ignoreCase = true)) return@mapNotNull null
                val id = (o["trackId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val title = (o["trackName"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val artist = (o["artistName"] as? JsonPrimitive)?.contentOrNull ?: ""
                val artwork = (o["artworkUrl60"] as? JsonPrimitive)?.contentOrNull
                    ?.replaceFirst("/60x60bb.jpg", "/100x100bb.jpg")
                val durationMs = (o["trackTimeMillis"] as? JsonPrimitive)?.contentOrNull
                    ?.toIntOrNull() ?: 0
                SearchHit(
                    id = id,
                    title = title,
                    artist = artist,
                    thumbnailUrl = artwork,
                    durationMs = durationMs
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "iTunes parse failed: ${e}")
            emptyList()
        }
    }

    companion object {
        private const val TAG = "iTunesSearch"

        private fun defaultClient(): OkHttpClient = OkHttpClient()
    }
}
