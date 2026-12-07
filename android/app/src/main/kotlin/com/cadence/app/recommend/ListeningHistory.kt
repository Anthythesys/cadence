package com.cadence.app.recommend

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Records played/skipped track IDs with timestamps to a JSON file.
 * Supports JVM testing via injection of [historyFile].
 *
 * Each entry stores [trackId], [completedMs] and a wall-clock [timestamp].
 */
class ListeningHistory(
    private val historyFile: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    @Serializable
    data class Entry(
        val trackId: String,
        val completedMs: Long,
        val timestamp: Long,
        val title: String? = null,
        val artist: String? = null,
        val thumbnailUrl: String? = null
    )

    /**
     * Record a play or skip event for [trackId]. [title]/[artist]/[thumbnailUrl] are optional
     * (entries recorded by older builds deserialize with them null).
     */
    fun record(trackId: String, completedMs: Long, title: String? = null, artist: String? = null, thumbnailUrl: String? = null) {
        val entries = loadEntries()
        entries.add(
            Entry(
                trackId = trackId,
                completedMs = completedMs,
                timestamp = System.currentTimeMillis(),
                title = title,
                artist = artist,
                thumbnailUrl = thumbnailUrl
            )
        )
        historyFile.writeText(json.encodeToString(entries))
    }

    /** Retrieve the last [n] unique track IDs in recency order. */
    fun recent(n: Int): IntArray {
        val entries = loadEntries()
        val seen = mutableSetOf<String>()
        val result = mutableListOf<Int>()
        for (entry in entries.asReversed()) {
            if (entry.trackId !in seen) {
                seen.add(entry.trackId)
                entry.trackId.toIntOrNull()?.let { result.add(it) }
            }
            if (result.size >= n) break
        }
        return result.toIntArray()
    }

    /** Hook called when a skip penalty should be applied (no-op by default). */
    open fun applySkipPenalty() { /* override for settings integration */ }

    /**
     * The last [n] unique entries in recency order (newest first), including the
     * raw string [ListeningHistory.Entry.trackId] so online (non-numeric) YouTube
     * track ids are visible — unlike [recent], which is ranker-oriented and
     * numeric-only.
     */
    fun recentEntries(n: Int): List<Entry> {
        val entries = loadEntries()
        val seen = mutableSetOf<String>()
        val result = mutableListOf<Entry>()
        for (entry in entries.asReversed()) {
            if (entry.trackId !in seen) {
                seen.add(entry.trackId)
                result.add(entry)
            }
            if (result.size >= n) break
        }
        return result
    }

    /** Remove all recorded entries. */
    fun clear() {
        historyFile.delete()
    }

    private fun loadEntries(): MutableList<Entry> {
        if (!historyFile.exists()) return mutableListOf()
        return try {
            json.decodeFromString<List<Entry>>(historyFile.readText()).toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }
}
