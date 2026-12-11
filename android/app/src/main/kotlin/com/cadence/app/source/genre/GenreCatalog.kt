package com.cadence.app.source.genre

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule

/**
 * Tiny file-backed JSON catalogue in filesDir/genre_catalog.json keyed by normalized
 * `title|artist` (lowercase, collapse whitespace, strip punctuation, strip
 * "(official video)", "audio", "hd" etc.).
 *
 * Record: `genre: String`, `source: String` ("itunes"/"audio"/"manual"),
 * `confidence: Float` (0..1), `timestamp: Long`.
 *
 * Mirrors [LikedSongsRepository]: blocking IO, no coroutines, an injected [file] + [json]
 * so it is JVM-testable. Callers are expected to move the work off the main thread
 * (Dispatchers.IO).
 */
class GenreCatalog(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {

    /**
     * Get the genre for a track, if cached.
     * Returns null when no entry exists (including manual overrides which are stored with source="manual").
     */
    fun get(title: String, artist: String): CatalogEntry? {
        val key = normalizeKey(title, artist)
        return decode(readText())[key]
    }

    /**
     * Put a genre entry. If a manual override already exists for this key, it is never overwritten.
     * Manual entries have highest priority and are preserved forever.
     */
    fun put(title: String, artist: String, genre: String, source: String, confidence: Float) {
        val key = normalizeKey(title, artist)
        val current = decode(readText())
        val existing = current[key]
        if (existing != null && existing.source == "manual") {
            // Manual overrides are never overwritten
            return
        }
        val entry = CatalogEntry(
            genre = genre,
            source = source,
            confidence = confidence.coerceIn(0f, 1f),
            timestamp = System.currentTimeMillis()
        )
        write(current + (key to entry))
    }

    /**
     * Manually set a genre for a track. This creates a manual override with confidence=1.0
     * that can never be overwritten by automatic lookups (iTunes, audio classifier, etc.).
     */
    fun manual(title: String, artist: String, genre: String) {
        put(title, artist, genre, "manual", 1.0f)
    }

    /** Returns a snapshot of all entries for backfill/inspection. */
    fun entries(): Map<String, CatalogEntry> = decode(readText())

    /** Drops every entry (deletes the file). */
    fun clear() {
        file.delete()
    }

    // ---- pure helpers (unit-testable without touching the filesystem) ----

    internal fun decode(text: String?): Map<String, CatalogEntry> {
        if (text.isNullOrBlank()) return emptyMap()
        return try {
            json.decodeFromString<CatalogFile>(text).entries
        } catch (e: Throwable) {
            // Tolerable upgrade path: a bare map of records.
            try {
                json.decodeFromString<Map<String, CatalogEntry>>(text)
            } catch (e2: Throwable) {
                emptyMap()
            }
        }
    }

    internal fun encode(entries: Map<String, CatalogEntry>): String {
        val content = entries.toSortedMap() // stable ordering for diffs
        return json.encodeToString(CatalogFile(version = 1, entries = content))
    }

    // ---- IO ----

    private fun readText(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (e: Throwable) {
        null
    }

    private fun write(entries: Map<String, CatalogEntry>) {
        try {
            file.parentFile?.mkdirs()
            file.writeText(encode(entries))
        } catch (e: Throwable) {
            // Persistence is best-effort: a full disk must not crash playback.
        }
    }

    companion object {
        /**
         * Normalize a title|artist pair into a lookup key:
         * - lowercase
         * - collapse whitespace
         * - strip punctuation
         * - strip common suffixes like "(official video)", "audio", "hd", "lyrics", "official audio", "official video"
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

/** On-disk shape of `genre_catalog.json`. */
@Serializable
private data class CatalogFile(
    val version: Int = 1,
    val entries: Map<String, CatalogEntry> = emptyMap()
)

/** A single catalogue entry. */
@Serializable
data class CatalogEntry(
    val genre: String,
    val source: String,       // "itunes" | "audio" | "manual"
    val confidence: Float,    // 0..1
    val timestamp: Long       // epoch millis
)