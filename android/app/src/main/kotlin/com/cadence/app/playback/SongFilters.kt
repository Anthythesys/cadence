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
     * - strip punctuation, INCLUDING Unicode (curly quotes, en/em dashes, ...)
     *   so "90's" and "90s" normalize identically
     * - strip punctuation, INCLUDING Unicode (curly quotes, en/em dashes) so
     *   "90's" and "90s" normalize identically
     * - strip common suffixes like "(official video)", "audio", "hd", "lyrics", etc.
     */
    fun normalizeTitle(title: String): String = title
        .lowercase()
        .replace(Regex("\\(?(official|audio|hd|lyrics|video|live|acoustic|remastered?|extended|edit|version)\\s*\\)?"), "")
        // Slashes separate genres in playlist titles ("Alternative/Rock"), so they
        // become spaces; a hyphenated real song ("Alt-Rock") stays a single word.
        .replace(Regex("[/\\\\]"), " ")
        .replace(Regex("[^\\p{L}\\p{N}\\s|]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Normalizes an artist string for duplicate detection.
     */
    fun normalizeArtist(artist: String): String = artist
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}\\s|]"), "")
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
        // ── Explicit compilation / playlist framing ─────────────────
        Regex("\\bcompilations?\\b"),
        Regex("\\bmegamix\\b"),
        Regex("\\bmixtapes?\\b"),
        Regex("\\bmix(?:es)?\\b"),
        Regex("\\bnonstop\\b|\\bnon[- ]stop\\b"),
        Regex("\\bcontinuous\\b"),
        Regex("\\bfull albums?\\b|\\bcomplete albums?\\b|\\bentire albums?\\b"),
        Regex("\\b(complete|full|entire)\\s+discograph"),
        Regex("\\bgreatest hits\\b"),
        Regex("\\btop hits\\b"),
        Regex("\\bjukebox\\b"),
        Regex("\\bplaylists?\\b"),
        Regex("\\bcollection\\b"),
        Regex("\\banthology\\b"),
        Regex("\\bmedley\\b"),

        // ── "Best/top ... songs|hits|tracks" listicle framing ───────
        Regex("\\bbest\\b.*\\b(songs?|hits?|tracks|collection|mix|playlist|anthems|bangers)\\b"),
        Regex("\\bbest of\\b.*\\b(19|20)\\d{2}\\b"),
        Regex("\\btop\\s*\\d+\\b"),
        Regex("\\b\\d{1,4}\\s+best\\b"),
        Regex("\\b(songs?|hits?|anthems|bangers?)\\s+of\\s+(the\\s+)?(\\d{2}s?|\\d{4}s?)\\b"),
        Regex("\\b\\d{1,3}\\s+[a-z'\\- ]{0,40}\\b(bands?|albums?|artists?|tracks|anthems|runs)\\b"),

        // ── Decade + genre/hits framing ("90s Rock", "2000s Hits") ──
        Regex("\\b(?:\\d{2}|\\d{4})s\\b.*\\b(hits|songs|anthems|rock|pop|rap|indie|alternative|dance|edm|country|jazz|classical|metal|punk|bollywood|hindi)\\b"),
        Regex("\\b(hits|songs|anthems|rock|pop|rap|indie|alternative|dance|edm|country|jazz|classical|metal|punk|bollywood|hindi)\\b.*\\b(?:\\d{2}|\\d{4})s\\b"),
        Regex("\\b(hits|songs|anthems)\\b.*\\b(new|latest|all time|greatest)\\b"),

        // ── Brand-curated + era markers ─────────────────────────────
        Regex("\\b(spotify|apple music|amazon music|youtube music|deezer|tidal|soundcloud)\\b"),
        Regex("\\b(19|20)\\d{2}\\b.*\\bhits?\\b"),
        Regex("\\bhits?\\b.*\\b(19|20)\\d{2}\\b"),
        Regex("\\b(19|20)\\d{2}\\s+(rock|pop|rap|indie|alternative|dance|edm|hits|songs|anthems|mix)\\b"),
        Regex("\\b\\d{1,2}\\s*hours?\\b"),
        Regex("\\b\\d{2,4}\\s*songs?\\b")
    )

    /**
     * True when [title] looks like an aggregator/compilation (a mix, "best of",
     * full album, multi-hour compilation, or an artist-listicle) rather than a
     * single song.
     *
     * The comma rule catches the "Artist A, Artist B, Artist C ..." form, which is
     * the strongest structural signal and needs no keywords at all.
     */
    fun isAggregatorTitle(title: String): Boolean {
        val normalized = normalizeTitle(title)
        if (normalized.isBlank()) return false
        if (AGGREGATOR_PATTERNS.any { it.containsMatchIn(normalized) }) return true
        // A comma-separated artist list is a playlist header, never a song title.
        return title.count { it == ',' } >= 3
    }

    /**
     * Podcasts and episodes are not music tracks. YouTube Music commonly tags
     * them as "Episode" or "Podcast" in the artist column with no duration, so
     * the length cap and title-only aggregator filter both miss them.
     */
    private val EPISODE_PATTERNS = listOf(
        Regex("\\b(podcast|podcasts)\\b"),
        Regex("\\bepisodes?\\s*#?\\d{1,3}\\b"),
        Regex("\\bep\\.?\\s*\\d{1,3}\\b")
    )

    /** True when [title] or [artist] identifies a podcast/episode rather than a song. */
    fun isEpisodeOrPodcast(title: String, artist: String = ""): Boolean {
        val normTitle = normalizeTitle(title)
        val normArtist = normalizeTitle(artist)
        if (normArtist == "episode" || normArtist == "podcast") return true
        return EPISODE_PATTERNS.any { it.containsMatchIn(normTitle) || it.containsMatchIn(normArtist) }
    }

    /** True when [title]/[artist] is an aggregator or a podcast/episode. */
    fun isNonMusic(title: String, artist: String = ""): Boolean =
        isAggregatorTitle(title) || isEpisodeOrPodcast(title, artist)

    /**
     * Drops aggregator/compilation and podcast entries from [tracks].
     */
    fun <T> filterAggregators(
        tracks: List<T>,
        getTitle: (T) -> String,
        getArtist: (T) -> String = { "" }
    ): List<T> = tracks.filterNot { isNonMusic(getTitle(it), getArtist(it)) }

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
        val withoutAggregators = filterAggregators(tracks, getTitle, getArtist)
        val durationFiltered = withoutAggregators.filter { passesDurationFilter(getDuration(it)) }
        return deduplicate(durationFiltered, getTitle, getArtist, getDuration, similarityThreshold)
    }
}