package com.cadence.app.playback

import java.util.LinkedHashMap

/**
 * In-memory cached URL store with TTL eviction and a max size.
 *
 * URLs are NEVER written to disk; only metadata/queue state is persisted elsewhere.
 * Default max entries: 500. Default TTL: 10 minutes (600_000 ms).
 */
class StreamUrlCache(
    private val maxEntries: Int = 500,
    ttlMinutes: Long = 10,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val data = LinkedHashMap<String, CachedEntry>()
    // Positive-cache TTL in ms; exposed for the native resolver's cacheTtlMs.
    internal val ttlMillis = ttlMinutes * 60 * 1000L

    /** Get an unexpired cached value, or null. */
    fun get(videoId: String): CachedUrl? {
        val entry = data[videoId] ?: return null
        if (entry.expiryMs.compareTo(clock()) <= 0) {
            data.remove(videoId)
            return null
        }
        return entry.toCachedUrl()
    }

    /** Insert (or update) a cached URL; evicts oldest on overflow. */
    fun put(
        videoId: String,
        url: String,
        client: String,
        expiresAtMillis: Long,
        headers: Map<String, String> = emptyMap(),
        loudnessDb: Double? = null
    ) {
        data[videoId] = CachedEntry(url, client, expiresAtMillis, headers, loudnessDb, clock(), ttlMillis)
        while (data.size > maxEntries) {
            val firstKey = data.keys.iterator().next()
            data.remove(firstKey)
        }
    }

    /** Remove a single video ID from the cache. */
    fun invalidate(videoId: String) {
        data.remove(videoId)
    }

    /** Clear every entry. */
    fun clear() {
        data.clear()
    }

    /** Read-only size for testing / diagnostics. */
    internal fun size(): Int = data.size

    private data class CachedEntry(
        val url: String,
        val client: String,
        val expiresAtMillis: Long,
        val headers: Map<String, String>,
        val loudnessDb: Double?,
        val createdAtMs: Long,
        val ttlMillis: Long
    ) {
        val expiryMs = createdAtMs + ttlMillis
        fun toCachedUrl() = CachedUrl(url, client, expiresAtMillis, headers, loudnessDb)
    }
}

/** A single resolved stream URL together with metadata. */
data class CachedUrl(
    val url: String,
    val client: String,
    val expiresAtMillis: Long,
    val headers: Map<String, String> = emptyMap(),
    val loudnessDb: Double? = null
)
