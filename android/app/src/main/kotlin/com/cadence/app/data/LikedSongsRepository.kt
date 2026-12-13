package com.cadence.app.data

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A song the user hearted from the player. Only metadata is persisted — never a
 * stream URL — so a "Liked songs" list can render later without a network call.
 */
@Serializable
data class LikedSong(
    val id: String,
    val title: String,
    val artist: String,
    /** Null/blank means "no artwork"; rows fall back to a placeholder. */
    val thumbnailUrl: String? = null,
    /** Epoch millis when the track was liked, newest-first ordering uses it. */
    val timestamp: Long = 0L
)

/** On-disk shape of `liked_songs.json`. */
@Serializable
private data class LikedSongsFile(
    val version: Int = 1,
    val songs: List<LikedSong> = emptyList()
)

/**
 * Persists the liked-song set to a JSON file (owned by [file]).
 *
 * Mirrors the other tiny file-backed repos ([QueueRepository], [PlaylistRepository]):
 * blocking IO, no coroutines, an injected [file] + [json] so it is JVM-testable.
 * Callers are expected to move the work off the main thread (Dispatchers.IO).
 */
class LikedSongsRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    /**
     * Live set of liked ids.
     *
     * Likes can be written from several places (queue swipe, player, agent API) and
     * each screen used to read the file ONCE, so a like made elsewhere never showed
     * up until the tab was reopened. Emitting after every mutation fixes that.
     */
    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    /** (Re)reads the file into [likedIds]; cheap, safe to call from any thread. */
    fun sync() {
        _likedIds.value = entries().mapTo(LinkedHashSet()) { it.id }
    }

    /** All liked songs, newest like first. Empty when nothing is stored. */
    fun entries(): List<LikedSong> =
        decode(readText())

    /** Ids of every liked song — the cheap check the player needs on startup. */
    fun ids(): Set<String> = entries().mapTo(LinkedHashSet()) { it.id }

    fun isLiked(id: String): Boolean = entries().any { it.id == id }

    /**
     * Flips the like state of [id] and persists the new set.
     *
     * Returns the resulting state (`true` = now liked). Liking again upserts the
     * stored metadata/timestamp so a re-like refreshes "recently liked" ordering.
     */
    fun toggle(
        id: String,
        title: String,
        artist: String,
        thumbnailUrl: String? = null,
        timestamp: Long = System.currentTimeMillis()
    ): Boolean {
        val current = entries()
        val currentStamp = timestamp
        return if (current.any { it.id == id }) {
            remove(id)
            false
        } else {
            val entry = LikedSong(
                id = id,
                title = title,
                artist = artist,
                thumbnailUrl = thumbnailUrl?.takeIf { it.isNotBlank() },
                timestamp = currentStamp
            )
            write(current + entry)
            sync()
            true
        }
    }

    /** Removes [id] if present. No-op (and no write) when it is already gone. */
    fun remove(id: String) {
        val current = entries()
        if (current.none { it.id == id }) return
        write(current.filterNot { it.id == id })
        sync()
    }

    /** Drops every liked song (deletes the file). */
    fun clear() {
        file.delete()
        _likedIds.value = emptySet()
    }

    // ---- pure helpers (unit-testable without touching the filesystem) ----

    internal fun decode(text: String?): List<LikedSong> {
        if (text.isNullOrBlank()) return emptyList()
        val songs: List<LikedSong> = try {
            json.decodeFromString<LikedSongsFile>(text).songs
        } catch (e: Throwable) {
            // Tolerable upgrade path: a bare array of records.
            try {
                json.decodeFromString<List<LikedSong>>(text)
            } catch (e2: Throwable) {
                emptyList()
            }
        }
        return songs.sortedByDescending { it.timestamp }
    }

    internal fun encode(songs: List<LikedSong>): String {
        val content = songs.sortedByDescending { it.timestamp }
        return json.encodeToString(LikedSongsFile(version = 1, songs = content))
    }

    // ---- IO ----

    private fun readText(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (e: Throwable) {
        null
    }

    private fun write(songs: List<LikedSong>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(encode(songs))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
    }
}