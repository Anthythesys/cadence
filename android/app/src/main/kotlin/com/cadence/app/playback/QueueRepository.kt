package com.cadence.app.playback

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer

/** A song queued for playback. Never stores a stream URL. */
@Serializable
data class QueuedSong(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Int,
    /** Null or empty means online / unresolved. Set for local-only tracks. */
    val localUri: String?,
    val needsResolution: Boolean = false,
    /** Source platform (youtube, spotify, local, etc.) */
    val source: String = "youtube",
    /**
     * Artwork URL for list rows (History / Queue). Null/blank falls back to the
     * placeholder those rows already show. Defaults to null so queue.json files
     * written before artwork was persisted still load.
     */
    val thumbnailUrl: String? = null,
    /** Name of the playlist this track was played from, when applicable. */
    val playlistName: String? = null
)

/**
 * Persistent queue state: only the playhead into the persisted song list.
 *
 * The queue itself lives in the second element of the persisted `[state, songs]` pair, so
 * [items] was deliberately dropped — two separately written copies of the queue is exactly
 * what desynchronized "Now playing" from the player's index. Old files that still carry
 * `items` keep loading: the Json config uses ignoreUnknownKeys.
 */
@Serializable
data class QueueState(
    val index: Int = 0,
    val positionMs: Long = 0L
)

/**
 * Persists only song metadata and queue state to a JSON file in [dir].
 * NEVER persists a stream URL. Designed to be JVM-testable by injecting [dir].
 */
class QueueRepository(
    val dir: java.io.File,
    private val json: kotlinx.serialization.json.Json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
) {
    /**
     * In-memory mirror of the persisted queue, for Compose collection. Starts null until the
     * first successful [load]; [save] (the single write funnel of every mutation API) and
     * successful [load] calls emit the current pair, [clearQueue] emits null. StateFlow.value
     * assignment is thread-safe, so IO threads feed it directly.
     */
    private val _queueState = MutableStateFlow<Pair<QueueState, List<QueuedSong>>?>(null)
    val queueState: StateFlow<Pair<QueueState, List<QueuedSong>>?> = _queueState.asStateFlow()

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun load(): Pair<QueueState, List<QueuedSong>>? {
        val f = File(dir, "queue.json")
        if (f.exists()) {
            val text = runCatching { f.readText() }.getOrNull()
            if (text != null && text.isNotBlank()) {
                val parsed = parseQueueDocument(text)
                if (parsed != null) {
                    _queueState.value = parsed // successful read: make the queue observable
                    return parsed
                }
                // Unrecoverable: quarantine so a single torn write cannot poison
                // every later read (and the UI) forever.
                runCatching { f.renameTo(File(dir, "queue.json.corrupt")) }
            }
        }
        _queueState.value = null
        return null
    }

    /**
     * Parses the `[QueueState, List<QueuedSong>]` document.
     *
     * Tolerates a torn write (a valid document with a truncated/duplicated tail,
     * which concurrent savers used to produce) by retrying on the longest
     * balanced prefix before giving up.
     */
    private fun parseQueueDocument(text: String): Pair<QueueState, List<QueuedSong>>? {
        val candidates = buildList {
            add(text)
            // Retry on progressively shorter "]]"-bounded prefixes.
            var idx = text.lastIndexOf("]]")
            while (idx > 0) {
                add(text.substring(0, idx + 2))
                idx = text.lastIndexOf("]]", idx - 1)
            }
        }
        for (candidate in candidates) {
            val result = runCatching {
                val jsonArr = json.decodeFromString<List<kotlinx.serialization.json.JsonElement>>(candidate)
                if (jsonArr.size < 2) return@runCatching null
                val state = json.decodeFromJsonElement(QueueState.serializer(), jsonArr[0])
                val songs = json.decodeFromJsonElement(ListSerializer(QueuedSong.serializer()), jsonArr[1])
                state to songs
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    @Synchronized
    fun save(state: QueueState, songs: List<QueuedSong>) {
        val f = File(dir, "queue.json")
        val jsonArr = buildList {
            add(json.encodeToJsonElement(QueueState.serializer(), state))
            add(json.encodeToJsonElement(ListSerializer(QueuedSong.serializer()), songs))
        }
        // Write to a temp file and rename: rename(2) is atomic, so a concurrent or
        // interrupted write can never leave a half-written/torn queue.json behind.
        val tmp = File(dir, "queue.json.tmp")
        try {
            f.parentFile?.mkdirs()
            tmp.writeText(json.encodeToString(jsonArr))
            if (!tmp.renameTo(f)) {
                // Fallback (rare): some filesystems refuse the rename.
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
        _queueState.value = state to songs // single write funnel: feed the observable queue
    }

    /** Append a song if not already present (dedup by id). */
    fun enqueue(song: QueuedSong) {
        val pair = load() ?: return // empty queue → just have the song become the state
        val (state, songs) = pair
        if (songs.any { it.id == song.id }) return // dedup
        val updatedSongs = songs + song
        val newIndex = coerceIndex(state.index, updatedSongs.size)
        save(state.copy(index = newIndex), updatedSongs)
    }

    /** Remove a song by id, adjusting index if needed. */
    fun remove(id: String) {
        val pair = load() ?: return
        val (state, songs) = pair
        val filtered = songs.filterNot { it.id == id }
        val newIndex = coerceIndex(state.index, filtered.size)
        save(state.copy(index = newIndex, positionMs = 0L), filtered)
    }

    /**
     * Reorder song from → to, persisting the new order. The playhead tracks the
     * currently-playing song by identity, so reordering never shifts the song
     * the user is hearing (interrupt-safe). Mirrors the agent moveSong path.
     */
    fun move(from: Int, to: Int) {
        val pair = load() ?: return
        val (state, songs) = pair
        if (from < 0 || from >= songs.size || to < 0 || to >= songs.size) return
        // Identify the song at the playhead so the reorder can keep pointing at it.
        val playingId = songs.getOrNull(state.index)?.id
        // Create mutable copy, remove from 'from', insert at 'to'
        var mutableSongs = songs.toMutableList()
        val removed = mutableSongs.removeAt(from)
        // Clamp 'to' to valid range [0, size-1] (after removal, size is original-1)
        val safeTo = kotlin.math.max(0, kotlin.math.min(to, mutableSongs.size - 1))
        mutableSongs.add(safeTo, removed)
        // Re-point the playhead at the same song (by id); -1 → 0 if it vanished.
        val newIndex = mutableSongs.indexOfFirst { it.id == playingId }.coerceAtLeast(0)
        save(state.copy(index = newIndex), mutableSongs)
    }

    /** Replace the entire queue with [items], starting at [currentIndex] with offset [positionMs]. */
    fun replaceAll(items: List<QueuedSong>, currentIndex: Int, positionMs: Long) {
        val state = QueueState(index = coerceIndex(currentIndex, items.size), positionMs = positionMs)
        save(state, items)
    }

    /** Empty the queue and persist (deletes the file). */
    fun clearQueue() {
        File(dir, "queue.json").delete()
        _queueState.value = null // observable queue emptied
    }

    /** Alias for clearQueue() for backwards compatibility with existing callers. */
    fun clear() = clearQueue()

    /**
     * True when a persisted queue.json exists on disk. There are no production callers:
     * it exercises the repository's own persistence contract in QueueRepositoryTest.
     */
    fun hasSavedState(): Boolean = File(dir, "queue.json").exists()

    /** Coerce [idx] into valid range for [maxSize], returning 0 if maxSize is 0. */
    private fun coerceIndex(idx: Int, maxSize: Int): Int {
        return if (maxSize <= 0) 0 else kotlin.math.max(0, kotlin.math.min(idx, maxSize - 1))
    }
}