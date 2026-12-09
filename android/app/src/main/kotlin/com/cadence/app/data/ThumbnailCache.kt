package com.cadence.app.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** On-disk shape of `thumbnail_cache.json`. */
@Serializable
private data class ThumbnailCacheFile(
    val version: Int = 1,
    val thumbnails: Map<String, String> = emptyMap()
)

/**
 * Remembers a thumbnail URL for every song id the app has ever seen (owned by [file]).
 *
 * Songs can enter the queue through paths that never show a thumbnail of their own —
 * Speed Dial, Recommended, mixes, a restored queue — so their artwork would be lost
 * once the originating screen is gone. This cache keeps a "best sighting" per id so
 * those rows can still render cover art, and offline too.
 *
 * Mirrors the other tiny file-backed repos ([LikedSongsRepository], [QueueRepository]):
 * blocking IO, no coroutines, an injected [file] + [json] so it is JVM-testable.
 * Callers are expected to move the work off the main thread (Dispatchers.IO).
 */
class ThumbnailCache(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    /** Cached artwork URL for [id], or null when it was never seen. */
    fun get(id: String): String? = entries()[id]

    /** Cached artwork URL for every remembered id. Blank entries are never stored. */
    fun entries(): Map<String, String> = decode(readText())

    /** Remembers [url] for [id] and persists it. No-op (and no write) for a blank url. */
    fun put(id: String, url: String) {
        if (url.isBlank()) return
        putAll(mapOf(id to url))
    }

    /**
     * Remembers every (id -> url) pair and persists the whole set in one write.
     * Existing sightings win only when the new url is blank, so a re-search refreshes
     * the entry. No-op (and no write) when nothing usable is given.
     */
    fun putAll(pairs: Map<String, String>) {
        val usable = pairs.filterValues { it.isNotBlank() }
        if (usable.isEmpty()) return
        val current = entries()
        val merged = LinkedHashMap(current)
        merged.putAll(usable)
        write(merged)
    }

    /** Drops every remembered thumbnail (deletes the file). */
    fun clear() {
        file.delete()
    }

    // ---- pure helpers (unit-testable without touching the filesystem) ----

    internal fun decode(text: String?): Map<String, String> {
        if (text.isNullOrBlank()) return emptyMap()
        val stored: Map<String, String> = try {
            json.decodeFromString<ThumbnailCacheFile>(text).thumbnails
        } catch (e: Throwable) {
            // Tolerable upgrade path: a bare id -> url object.
            try {
                json.decodeFromString<Map<String, String>>(text)
            } catch (e2: Throwable) {
                emptyMap()
            }
        }
        // Defensive: a hand-edited file may carry blank values.
        return stored.filterValues { it.isNotBlank() }
    }

    internal fun encode(thumbnails: Map<String, String>): String =
        json.encodeToString(ThumbnailCacheFile(version = 1, thumbnails = thumbnails))

    // ---- IO ----

    private fun readText(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (e: Throwable) {
        null
    }

    private fun write(thumbnails: Map<String, String>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(encode(thumbnails))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not break cover art.
        }
    }
}