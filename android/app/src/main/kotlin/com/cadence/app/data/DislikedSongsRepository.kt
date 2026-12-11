package com.cadence.app.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A song the user disliked (thumbs-down) from the player. Only metadata is
 * persisted — never a stream URL — so a "Disliked songs" list can render later
 * without a network call.
 *
 * The [id] is the media id of the item that was playing when disliked; it may be
 * null for local/unsourced tracks.
 */
@Serializable
data class DislikedSong(
    val id: String? = null,
    val title: String,
    val artist: String,
    /** Epoch millis when the track was disliked, newest-first ordering uses it. */
    val timestamp: Long = 0L
)

/** On-disk shape of `disliked_songs.json`. */
@Serializable
private data class DislikedSongsFile(
    val version: Int = 1,
    val songs: List<DislikedSong> = emptyList()
)

/**
 * Persists the disliked-song set to a JSON file (owned by [file]).
 *
 * Mirrors [LikedSongsRepository] and [GenreCatalog]: blocking IO, no coroutines,
 * an injected [file] + [json] so it is JVM-testable. Callers are expected to move
 * the work off the main thread (Dispatchers.IO).
 *
 * The key for every lookup is `title|artist` normalized exactly like
 * [GenreCatalog.normalizeKey] (lowercase, trim, collapse whitespace, strip
 * punctuation/suffix noise). [isDisliked] is a pure map lookup against a lazily
 * loaded in-memory snapshot so the discovery agent can call it per candidate
 * without touching disk; the snapshot is refreshed on every write and a @Volatile
 * reference keeps concurrent callers safe.
 */
class DislikedSongsRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    /** Lazily loaded, in-memory key -> entry snapshot. Refreshed on every write. */
    @Volatile
    private var snapshot: Map<String, DislikedSong>? = null

    /** True when the title/artist pair is currently disliked. Fast map lookup. */
    fun isDisliked(title: String, artist: String): Boolean =
        snapshot().containsKey(normalizeKey(title, artist))

    /**
     * Marks the title/artist pair as disliked (upserting its metadata/timestamp so
     * a re-dislike refreshes "recently disliked" ordering).
     *
     * Returns the resulting state: `true` (now disliked) when the entry is present.
     */
    @Synchronized
    fun add(title: String, artist: String, id: String? = null): Boolean {
        val key = normalizeKey(title, artist)
        val current = snapshot().toMutableMap()
        current[key] = DislikedSong(
            id = id,
            title = title,
            artist = artist,
            timestamp = System.currentTimeMillis()
        )
        persist(current)
        return true
    }

    /**
     * Removes the title/artist pair if disliked. No-op (and no write) when it is
     * already gone.
     *
     * Returns the resulting state: `false` (no longer disliked).
     */
    @Synchronized
    fun remove(title: String, artist: String): Boolean {
        val key = normalizeKey(title, artist)
        val current = snapshot().toMutableMap()
        val removed = current.remove(key) != null
        if (removed) persist(current)
        return removed
    }

    /** All disliked songs, newest dislike first. Empty when nothing is stored. */
    fun entries(): List<DislikedSong> =
        snapshot().values.sortedByDescending { it.timestamp }

    /** Drops every disliked song (deletes the file). */
    @Synchronized
    fun clear() {
        snapshot = emptyMap()
        file.delete()
    }

    // ---- in-memory snapshot ----

    @Synchronized
    private fun snapshot(): Map<String, DislikedSong> {
        snapshot?.let { return it }
        val loaded = decode(readText())
        snapshot = loaded
        return loaded
    }

    private fun persist(entries: Map<String, DislikedSong>) {
        snapshot = entries
        write(entries)
    }

    // ---- pure helpers (unit-testable without touching the filesystem) ----

    internal fun decode(text: String?): Map<String, DislikedSong> {
        if (text.isNullOrBlank()) return emptyMap()
        val songs: List<DislikedSong> = try {
            json.decodeFromString<DislikedSongsFile>(text).songs
        } catch (e: Throwable) {
            // Tolerable upgrade path: a bare array of records.
            try {
                json.decodeFromString<List<DislikedSong>>(text)
            } catch (e2: Throwable) {
                emptyList()
            }
        }
        return songs.associateBy { normalizeKey(it.title, it.artist) }
    }

    internal fun encode(songs: Map<String, DislikedSong>): String {
        val content = songs.values.sortedByDescending { it.timestamp }
        return json.encodeToString(DislikedSongsFile(version = 1, songs = content))
    }

    // ---- IO ----

    private fun readText(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (e: Throwable) {
        null
    }

    private fun write(entries: Map<String, DislikedSong>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(encode(entries))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
    }

    companion object {
        /**
         * Normalize a title|artist pair into a lookup key, mirroring
         * [com.cadence.app.source.genre.GenreCatalog.normalizeKey] exactly:
         * - lowercase
         * - collapse whitespace
         * - strip punctuation
         * - strip common suffixes like "(official video)", "audio", "hd", "lyrics",
         *   "official audio", "official video"
         */
        fun normalizeKey(title: String, artist: String): String {
            fun normalize(s: String): String = s
                .lowercase()
                .replace(Regex("\\(?(official|audio|hd|lyrics|video|live|acoustic|remastered?|extended|edit|version)\\s*\\)?"), "")
                .replace(Regex("[\\p{Punct}&&[^|]]"), "") // strip punctuation except | (not in input anyway)
                .replace(Regex("\\s+"), " ")
                .trim()

            return "${normalize(title)}|${normalize(artist)}"
        }
    }
}
