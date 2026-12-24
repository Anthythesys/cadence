package com.cadence.app.source

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * File-backed cache of `YouTubeSearch.search()` results, keyed by normalised query.
 *
 * Search is the expensive/rate-limited operation: discovery compares up to 30
 * queries per refresh and auto-queue adds more, so caching results by query
 * (not just the final mix) means a refresh only hits uncached queries.
 *
 * A negative entry (empty result from a failed/throttled request) is kept for a
 * much shorter TTL so a transient outage recovers quickly without hammering the
 * backend.
 */
@Serializable
private data class SearchCacheFile(
    val version: Int = 1,
    val entries: Map<String, Entry> = emptyMap()
) {
    @Serializable
    data class Entry(
        val hits: List<SearchHit>,
        val cachedAt: Long,
        val failed: Boolean = false
    )
}

class SearchCache(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 7 * 86_400_000L,
    private val failureTtlMs: Long = 60_000L,
    private val maxEntries: Int = 500
) {

    private var entries: Map<String, SearchCacheFile.Entry>? = null

    /** Returns cached hits for [query], or null when absent/expired. */
    @Synchronized
    fun get(query: String): List<SearchHit>? {
        val map = load()
        val e = map[normalize(query)] ?: return null
        val ttl = if (e.failed) failureTtlMs else ttlMs
        if (now() - e.cachedAt >= ttl) return null
        return e.hits
    }

    /** Stores [hits]; an empty list is recorded as a short-lived failure entry. */
    @Synchronized
    fun put(query: String, hits: List<SearchHit>) {
        val map = load().toMutableMap()
        map[normalize(query)] = SearchCacheFile.Entry(
            hits = hits,
            cachedAt = now(),
            failed = hits.isEmpty()
        )
        // Bound the file: drop oldest entries first when over the cap.
        val trimmed = if (map.size > maxEntries) {
            map.entries.sortedByDescending { it.value.cachedAt }
                .take(maxEntries)
                .associate { it.key to it.value }
        } else map
        entries = trimmed
        try {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(SearchCacheFile(version = 1, entries = trimmed)))
        } catch (e: Throwable) {
            // Best-effort: a full disk must not break search.
        }
    }

    /** Clears all cached queries. */
    @Synchronized
    fun clear() {
        entries = emptyMap()
        file.delete()
    }

    private fun load(): Map<String, SearchCacheFile.Entry> {
        entries?.let { return it }
        val loaded = try {
            if (file.exists()) json.decodeFromString<SearchCacheFile>(file.readText()).entries else emptyMap()
        } catch (e: Throwable) {
            emptyMap()
        }
        entries = loaded
        return loaded
    }

    private fun normalize(query: String): String = query.trim().lowercase()
}
