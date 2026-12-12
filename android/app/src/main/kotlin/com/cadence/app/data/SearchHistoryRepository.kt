package com.cadence.app.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A recent search query. Only the raw query text and the time it was searched are
 * persisted — no results, no stream URLs — so a "recent searches" list can render
 * instantly without a network call.
 */
@Serializable
data class SearchHistoryEntry(
    val query: String,
    /** Epoch millis when the query was searched; newest-first ordering uses it. */
    val timestamp: Long = 0L
)

/** On-disk shape of `search_history.json`. */
@Serializable
private data class SearchHistoryFile(
    val version: Int = 1,
    val queries: List<SearchHistoryEntry> = emptyList()
)

/**
 * Persists recent search queries to a JSON file (owned by [file]).
 *
 * Mirrors [LikedSongsRepository] / [DislikedSongsRepository]: blocking IO, no
 * coroutines, an injected [file] + [json] so it is JVM-testable. Callers are
 * expected to move the work off the main thread (Dispatchers.IO).
 *
 * Keys are normalized (trim + lowercase) so "Rock" and " rock " collapse to one
 * entry; the most recent form of the query is kept for display. The list is capped
 * at [MAX_ENTRIES] so it cannot grow without bound.
 */
class SearchHistoryRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    /** Lazily loaded, in-memory key -> entry snapshot, newest first. */
    @Volatile
    private var snapshot: List<SearchHistoryEntry>? = null

    /** All queries, newest first. Empty when nothing is stored. */
    fun entries(): List<SearchHistoryEntry> = snapshot()

    /**
     * Records a query (upserting its display form + timestamp so a re-search moves
     * it to the front). Blank queries are ignored.
     */
    @Synchronized
    fun add(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val key = normalizeKey(trimmed)
        val current = snapshot().toMutableList()
        current.removeAll { normalizeKey(it.query) == key }
        current.add(0, SearchHistoryEntry(query = trimmed, timestamp = System.currentTimeMillis()))
        val capped = current.take(MAX_ENTRIES)
        persist(capped)
    }

    /** Removes one query by its exact display text. */
    @Synchronized
    fun remove(query: String) {
        val key = normalizeKey(query)
        val current = snapshot().filterNot { normalizeKey(it.query) == key }
        persist(current)
    }

    /** Drops every query (deletes the file). */
    @Synchronized
    fun clear() {
        snapshot = emptyList()
        file.delete()
    }

    // ---- in-memory snapshot ----

    @Synchronized
    private fun snapshot(): List<SearchHistoryEntry> {
        snapshot?.let { return it }
        val loaded = decode(readText())
        snapshot = loaded
        return loaded
    }

    private fun persist(entries: List<SearchHistoryEntry>) {
        snapshot = entries
        write(entries)
    }

    // ---- pure helpers (unit-testable without touching the filesystem) ----

    internal fun decode(text: String?): List<SearchHistoryEntry> {
        if (text.isNullOrBlank()) return emptyList()
        val entries: List<SearchHistoryEntry> = try {
            json.decodeFromString<SearchHistoryFile>(text).queries
        } catch (e: Throwable) {
            // Tolerable upgrade path: a bare array of records.
            try {
                json.decodeFromString<List<SearchHistoryEntry>>(text)
            } catch (e2: Throwable) {
                emptyList()
            }
        }
        return entries
            .filter { it.query.isNotBlank() }
            .distinctBy { normalizeKey(it.query) }
            .sortedByDescending { it.timestamp }
            .take(MAX_ENTRIES)
    }

    internal fun encode(entries: List<SearchHistoryEntry>): String =
        json.encodeToString(
            SearchHistoryFile(
                version = 1,
                queries = entries.sortedByDescending { it.timestamp }.take(MAX_ENTRIES)
            )
        )

    // ---- IO ----

    private fun readText(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (e: Throwable) {
        null
    }

    private fun write(entries: List<SearchHistoryEntry>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(encode(entries))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash the UI.
        }
    }

    companion object {
        const val MAX_ENTRIES = 15

        /** Trim + lowercase + collapse internal whitespace so cosmetic differences collapse. */
        fun normalizeKey(query: String): String =
            query.trim().lowercase().replace(Regex("\\s+"), " ")
    }
}
