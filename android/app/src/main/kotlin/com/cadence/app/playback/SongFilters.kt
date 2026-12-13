package com.cadence.app.playback

import com.cadence.app.source.SearchHit
import com.cadence.app.recommend.DiscoveryTrack
import com.cadence.app.data.PlaylistSong
import com.cadence.app.playback.QueuedSong
import com.cadence.app.data.LikedSong
import com.cadence.app.recommend.ListeningHistory

/**
 * Shared song filtering utilities.
 *
 * Centralizes the cross-cutting rules so every song pipeline (search, discovery,
 * playlist, queue, history, liked/disliked) applies the same constraints without
 * duplicating logic.
 */
object SongFilters {

    /** Maximum allowed song duration: 6 minutes (360,000 ms). */
    const val MAX_SONG_DURATION_MS = 6 * 60 * 1000

    /**
     * Normalizes a title for duplicate detection:
     * - lowercase
     * - collapse whitespace
     * - strip punctuation
     * - strip common suffixes like "(official video)", "audio", "hd", "lyrics", etc.
     */
    fun normalizeTitle(title: String): String = title
        .lowercase()
        .replace(Regex("\\(?(official|audio|hd|lyrics|video|live|acoustic|remastered?|extended|edit|version)\\s*\\)?"), "")
        .replace(Regex("[\\p{Punct}&&[^|]]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Normalizes an artist string for duplicate detection.
     */
    fun normalizeArtist(artist: String): String = artist
        .lowercase()
        .replace(Regex("[\\p{Punct}&&[^|]]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Normalized title key for deduping: "normTitle|normArtist".
     */
    fun titleKey(title: String, artist: String): String =
        "${normalizeTitle(title)}|${normalizeArtist(artist)}"

    /**
     * Fuzzy title similarity (0.0–1.0).
     *
     * Uses a simple token-overlap Jaccard index on normalized words.
     * This is intentionally cheap; no Levenshtein/DP required.
     */
    fun titleSimilarity(aTitle: String, aArtist: String, bTitle: String, bArtist: String): Double {
        val aTokens = normalizeTitle(aTitle).split(" ").filter { it.isNotBlank() }.toSet()
        val bTokens = normalizeTitle(bTitle).split(" ").filter { it.isNotBlank() }.toSet()
        if (aTokens.isEmpty() && bTokens.isEmpty()) return 1.0
        if (aTokens.isEmpty() || bTokens.isEmpty()) return 0.0
        val intersection = aTokens.intersect(bTokens).size
        val union = aTokens.union(bTokens).size
        return intersection.toDouble() / union
    }

    /**
     * Patterns that mark a result as a song aggregator rather than a real track.
     * A compilation / mix / "best of" video is often returned for genre queries;
     * duration is frequently absent (0), so the length cap alone cannot catch it.
     *
     * Applied to a normalized title (lowercase, punctuation stripped, common
     * suffixes removed). Word boundaries keep short markers from matching inside
     * unrelated words.
     */
    private val AGGREGATOR_PATTERNS = listOf(
        Regex("\\bcompilations?\\b"),
        Regex("\\bmixtapes?\\b"),
        Regex("\\bmegamixes\\b|\\bmegamix\\b"),
        Regex("\\bmixes\\b|\\bmix\\b"),
        Regex("\\bnonstop\\b|\\bnon stop\\b"),
        Regex("\\bcontinuous\\b"),
        Regex("\\bfull albums?\\b|\\bcomplete albums?\\b"),
        Regex("\\bbest of\\b.*\\b(?:19|20)\\d{2}\\b"), // "Best of Rock 2024" but not "Best of Both Worlds"
        Regex("\\bgreatest hits\\b"),
        Regex("\\btop hits\\b"),
        Regex("\\bhits?\\b.*\\b(?:19|20)\\d{2}\\b"), // "Pop Hits 2026", "Dance Hits 2025"
        Regex("\\b(?:19|20)\\d{2}\\b.*\\bhits?\\b"), // "2026 Pop Hits"
        Regex("\\b(?:spotify|apple music|amazon music|youtube music|deezer|tidal)\\b.*\\b(?:hits|mix|compilation|playlist|20\\d{2})\\b"), // brand-curated compilations
        Regex("\\banthology\\b"),
        Regex("\\bplaylists?\\b"),
        Regex("\\bdj sets?\\b|\\bdj mixes\\b|\\bdj mix\\b"),
        Regex("\\b\\d{1,2}\\s*hours?\\b"),          // "1 hour", "2 hrs"
        Regex("\\b\\d{2,4}\\s*songs?\\b")           // "100 songs"
    )

    /**
     * True when [title] looks like an aggregator/compilation (a mix, "best of",
     * full album, multi-hour compilation, etc.) rather than a single song.
     */
    fun isAggregatorTitle(title: String): Boolean {
        val normalized = normalizeTitle(title)
        if (normalized.isBlank()) return false
        return AGGREGATOR_PATTERNS.any { it.containsMatchIn(normalized) }
    }

    /**
     * Drops aggregator/compilation entries from [tracks] by title.
     */
    fun <T> filterAggregators(tracks: List<T>, getTitle: (T) -> String): List<T> =
        tracks.filterNot { isAggregatorTitle(getTitle(it)) }

    /**
     * Checks if a song passes the duration filter.
     *
     * @param durationMs Song duration in milliseconds. 0 = unknown (always passes).
     * @return true if duration <= MAX_SONG_DURATION_MS or unknown.
     */
    fun passesDurationFilter(durationMs: Int): Boolean =
        durationMs == 0 || durationMs <= MAX_SONG_DURATION_MS

    /**
     * Filters a list of tracks by the duration cap, dropping entries that exceed it.
     */
    @JvmName("filterSearchHitsByDuration")
    fun filterByDuration(tracks: List<SearchHit>): List<SearchHit> =
        tracks.filter { it.durationMs == 0 || it.durationMs <= MAX_SONG_DURATION_MS }

    @JvmName("filterDiscoveryTracksByDuration")
    fun filterByDuration(tracks: List<DiscoveryTrack>): List<DiscoveryTrack> =
        tracks // DiscoveryTrack has no duration; filter at source (SearchHit)

    @JvmName("filterPlaylistSongsByDuration")
    fun filterByDuration(tracks: List<PlaylistSong>): List<PlaylistSong> =
        tracks.filter { it.durationMs == 0 || it.durationMs <= MAX_SONG_DURATION_MS }

    @JvmName("filterQueuedSongsByDuration")
    fun filterByDuration(tracks: List<QueuedSong>): List<QueuedSong> =
        tracks.filter { it.durationMs == 0 || it.durationMs <= MAX_SONG_DURATION_MS }

    @JvmName("filterLikedSongsByDuration")
    fun filterByDuration(tracks: List<LikedSong>): List<LikedSong> = tracks // no duration

    /**
     * Deduplicates a list of tracks by near-equal titles.
     *
     * Strategy:
     * 1. Group by normalized title key (normTitle|normArtist).
     * 2. Within each group, prefer the entry that has a non-blank artist.
     * 3. If multiple have artists, keep the first (stable).
     * 4. Cross-group fuzzy merge: if two groups have >= 95% title similarity
     *    (token Jaccard), merge them, again preferring the one with an artist.
     *
     * This is a best-effort single pass: O(n) for the exact-key dedupe + O(k^2)
     * for the fuzzy merge where k is the number of exact-key groups (typically small).
     */
    fun <T> deduplicate(
        tracks: List<T>,
        getTitle: (T) -> String,
        getArtist: (T) -> String,
        getDuration: (T) -> Int = { 0 },
        similarityThreshold: Double = 0.95
    ): List<T> {
        if (tracks.isEmpty()) return tracks

        // Step 1: exact normalized key dedupe (title|artist)
        val exactGroups = mutableMapOf<String, MutableList<T>>()
        for (t in tracks) {
            val key = titleKey(getTitle(t), getArtist(t))
            exactGroups.getOrPut(key) { mutableListOf() }.add(t)
        }

        // Pick one representative per exact group: prefer non-blank artist
        val reps = mutableListOf<T>()
        for (group in exactGroups.values) {
            val withArtist = group.firstOrNull { getArtist(it).isNotBlank() }
            reps += (withArtist ?: group.first())
        }

        // Step 2: fuzzy cross-group merge (95% token Jaccard)
        // We iterate reps and build a new list, merging if similar to an existing kept track
        val kept = mutableListOf<T>()
        for (candidate in reps) {
            var merged = false
            for (i in kept.indices) {
                val existing = kept[i]
                val sim = titleSimilarity(
                    getTitle(candidate), getArtist(candidate),
                    getTitle(existing), getArtist(existing)
                )
                if (sim >= similarityThreshold) {
                    // Merge: prefer the one with an artist; if both have artists, keep existing (stable)
                    val candArtist = getArtist(candidate).isNotBlank()
                    val existArtist = getArtist(existing).isNotBlank()
                    if (candArtist && !existArtist) {
                        kept[i] = candidate
                    }
                    merged = true
                    break
                }
            }
            if (!merged) kept += candidate
        }

        return kept
    }

    /**
     * Combined filter: drops aggregators, then applies the duration cap and dedupe.
     */
    fun <T> filterAndDeduplicate(
        tracks: List<T>,
        getTitle: (T) -> String,
        getArtist: (T) -> String,
        getDuration: (T) -> Int,
        similarityThreshold: Double = 0.95
    ): List<T> {
        val withoutAggregators = filterAggregators(tracks, getTitle)
        val durationFiltered = withoutAggregators.filter { passesDurationFilter(getDuration(it)) }
        return deduplicate(durationFiltered, getTitle, getArtist, getDuration, similarityThreshold)
    }
}