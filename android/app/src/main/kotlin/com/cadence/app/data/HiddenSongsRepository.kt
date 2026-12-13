package com.cadence.app.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A song temporarily hidden from recommendations.
 *
 * Unlike a dislike (permanent), a hidden track simply stops being recommended
 * until [hiddenUntil]; after that it returns to the normal pool automatically.
 */
@Serializable
data class HiddenSong(
    val id: String,
    /** Epoch millis after which the track is recommended again. */
    val hiddenUntil: Long,
    /** Epoch millis when the hide was created, for diagnostics. */
    val timestamp: Long = 0L
)

/** On-disk shape of `hidden_songs.json`. */
@Serializable
private data class HiddenSongsFile(
    val version: Int = 1,
    val songs: List<HiddenSong> = emptyList()
)

/**
 * Persists the temporarily-hidden track set to a JSON file (owned by [file]).
 *
 * Mirrors [LikedSongsRepository]: blocking IO, no coroutines, an injected [file]
 * + [json] so it is JVM-testable. Callers are expected to move the work off the
 * main thread (Dispatchers.IO).
 *
 * Expired entries are dropped on every write, so the file also self-cleans. The
 * in-memory snapshot is refreshed on every write, keeping [hiddenIds] correct for
 * concurrent callers (the discovery agent queries it per candidate).
 */
class HiddenSongsRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    /** Default hide duration: 3 days. */
    companion object {
        const val HIDE_DAYS = 3
        const val DAY_MS = 86_400_000L
    }

    @Volatile
    private var snapshot: List<HiddenSong>? = null

    /** Currently-hidden entries (expired ones are dropped). */
    private fun entries(now: () -> Long = System::currentTimeMillis): List<HiddenSong> {
        val current = snapshot() ?: return emptyList()
        return current.filter { it.hiddenUntil > now() }
    }

    /** Ids that must not be recommended right now. */
    fun hiddenIds(now: () -> Long = System::currentTimeMillis): Set<String> {
        val ids = entries(now).mapTo(LinkedHashSet()) { it.id }
        snapshot = entries(now)
        return ids
    }

    /** True when [id] is still hidden. */
    fun isHidden(id: String, now: () -> Long = System::currentTimeMillis): Boolean {
        if (id.isBlank()) return false
        return entries(now).any { it.id == id }
    }

    /** Hides [id] for [days] (default 3), upserting an existing entry. */
    fun hide(id: String, days: Int = HIDE_DAYS, now: Long = System.currentTimeMillis()) {
        if (id.isBlank()) return
        val until = now + days.coerceAtLeast(1) * DAY_MS
        val current = entries { now }
        if (current.any { it.id == id && it.hiddenUntil == until }) return
        val updated = current.filterNot { it.id == id } + HiddenSong(id = id, hiddenUntil = until, timestamp = now)
        snapshot = updated
        write(updated)
    }

    /** Clears every hide (used by tests and a future "unhide" action). */
    fun clear() {
        snapshot = emptyList()
        file.delete()
    }

    private fun snapshot(): List<HiddenSong>? {
        snapshot?.let { return it }
        val loaded = try {
            if (file.exists()) json.decodeFromString<HiddenSongsFile>(file.readText()).songs else null
        } catch (e: Throwable) {
            null
        }
        snapshot = loaded
        return loaded
    }

    private fun write(songs: List<HiddenSong>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(HiddenSongsFile(version = 1, songs = songs)))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
    }
}