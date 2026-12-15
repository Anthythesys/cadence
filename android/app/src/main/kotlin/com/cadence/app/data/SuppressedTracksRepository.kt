package com.cadence.app.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Tracks the user deliberately removed from the queue, so auto-queue does not
 * immediately put them back.
 *
 * Removing a song from the queue is not the same as disliking it: the user simply
 * does not want to hear it *right now*. Auto-queue sources from history and
 * playlists, so without this a removed song reappears within seconds. Entries
 * expire after [TTL_DAYS], after which the track is eligible again.
 */
@Serializable
data class SuppressedTrack(
    val id: String,
    /** Epoch millis when the track was removed from the queue. */
    val removedAt: Long
)

/** On-disk shape of `suppressed_tracks.json`. */
@Serializable
private data class SuppressedTracksFile(
    val version: Int = 1,
    val tracks: List<SuppressedTrack> = emptyList()
)

/**
 * Persists the removed-from-queue set to a JSON file (owned by [file]).
 *
 * Mirrors the other small file-backed repos: blocking IO, no coroutines, an
 * injected [file] + [json] so it is JVM-testable. Expired entries are dropped on
 * every write, so the file self-cleans and the in-memory snapshot stays bounded.
 */
class SuppressedTracksRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    companion object {
        /** A removed track is not re-queued for this long. */
        const val TTL_DAYS = 7
        const val DAY_MS = 86_400_000L
    }

    @Volatile
    private var snapshot: Map<String, Long>? = null

    /** Ids that were removed recently and must not be auto-queued again. */
    fun suppressedIds(now: Long = System.currentTimeMillis()): Set<String> {
        val current = entries(now)
        val ids = current.keys.toSet()
        snapshot = current
        return ids
    }

    /** True when [id] was removed from the queue within the TTL window. */
    fun isSuppressed(id: String, now: Long = System.currentTimeMillis()): Boolean {
        if (id.isBlank()) return false
        return entries(now).containsKey(id)
    }

    /** Records [id] as removed, upserting its timestamp. */
    fun suppress(id: String, now: Long = System.currentTimeMillis()) {
        if (id.isBlank()) return
        val current = entries(now).toMutableMap()
        if (current[id] == now) return
        current[id] = now
        snapshot = current
        write(current)
    }

    /** Forgets [id], making it eligible for auto-queue again. */
    fun release(id: String) {
        val current = snapshot?.toMutableMap() ?: return
        if (current.remove(id) == null) return
        snapshot = current
        write(current)
    }

    /** Clears every entry (used by tests and "Reset auto-queue memory"). */
    fun clear() {
        snapshot = emptyMap()
        file.delete()
    }

    private fun entries(now: Long): Map<String, Long> {
        val loaded = snapshot ?: run {
            val read = try {
                if (file.exists()) {
                    json.decodeFromString<SuppressedTracksFile>(file.readText()).tracks
                } else null
            } catch (e: Throwable) {
                null
            }
            read?.associate { it.id to it.removedAt }.also { snapshot = it }
        } ?: return emptyMap()
        val live = loaded.filterValues { removedAt -> now - removedAt < TTL_DAYS * DAY_MS }
        if (live.size != loaded.size) snapshot = live
        return live
    }

    private fun write(tracks: Map<String, Long>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(
                json.encodeToString(
                    SuppressedTracksFile(
                        version = 1,
                        tracks = tracks.entries
                            .sortedByDescending { it.value }
                            .map { SuppressedTrack(it.key, it.value) }
                    )
                )
            )
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
    }
}