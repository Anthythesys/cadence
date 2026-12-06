package com.cadence.app.playback

import java.io.File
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
    val needsResolution: Boolean = false
)

/** Persistent queue state. */
@Serializable
data class QueueState(
    val items: List<QueuedSong>,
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
    @Suppress("UNCHECKED_CAST")
    fun load(): Pair<QueueState, List<QueuedSong>>? {
        val f = File(dir, "queue.json")
        if (!f.exists()) return null
        val text = f.readText()
        // The file stores [QueueState, List<QueuedSong>] as a JSON array
        val jsonArr = json.decodeFromString<List<kotlinx.serialization.json.JsonElement>>(text)
        if (jsonArr.size < 2) return null
        val state = json.decodeFromJsonElement(QueueState.serializer(), jsonArr[0])
        val songs = json.decodeFromJsonElement(ListSerializer(QueuedSong.serializer()), jsonArr[1])
        return state to songs
    }

    fun save(state: QueueState, songs: List<QueuedSong>) {
        val f = File(dir, "queue.json")
        val jsonArr = buildList {
            add(json.encodeToJsonElement(QueueState.serializer(), state))
            add(json.encodeToJsonElement(ListSerializer(QueuedSong.serializer()), songs))
        }
        f.writeText(json.encodeToString(jsonArr))
    }

    fun clear() {
        File(dir, "queue.json").delete()
    }

    fun hasSavedState(): Boolean = File(dir, "queue.json").exists()
}
