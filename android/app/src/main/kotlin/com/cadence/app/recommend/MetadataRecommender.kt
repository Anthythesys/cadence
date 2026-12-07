package com.cadence.app.recommend

import com.cadence.app.source.spotify.SpotifyTrack
import kotlin.collections.sortWith
import kotlin.comparisons.compareByDescending

/**
 * Pure, dependency-free metadata-aware recommender.
 * No network, no Android framework — deterministic JVM logic.
 * Uses artist ID → genre mapping + library artist name → ID map to score candidate tracks.
 */
class MetadataRecommender {

    /**
     * Build artist name → genre map from:
     * - [artistGenresById]: artistId → genre (from Spotify API)
     * - [libraryArtistsByName]: artist name → artistId (from local library tracks that have artistId)
     * Unknown artists are omitted (no entry in result).
     */
    fun artistToGenre(
        artistGenresById: Map<String, String>,
        libraryArtistsByName: Map<String, String>
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        libraryArtistsByName.forEach { (artistName, artistId) ->
            artistGenresById[artistId]?.let { genre ->
                result[artistName] = genre
            }
        }
        return result
    }

    /**
     * Count how many history entries fall into each genre.
     * [historyArtists]: list of artist NAMES from listening history (may contain duplicates).
     * [artistToGenre]: artist name → genre (from artistToGenre()).
     * Returns genre → count. Artists without genre mapping are ignored.
     */
    fun genreWeights(
        historyArtists: List<String>,
        artistToGenre: Map<String, String>
    ): Map<String, Int> {
        val weights = mutableMapOf<String, Int>()
        historyArtists.forEach { artistName ->
            artistToGenre[artistName]?.let { genre ->
                weights[genre] = (weights[genre] ?: 0) + 1
            }
        }
        return weights.toMap()
    }

    /**
     * Score a candidate track based on genre match.
     * Returns the weight of the track's genre (0 if no genre or no match).
     */
    fun score(
        track: SpotifyTrack,
        artistToGenre: Map<String, String>,
        genreWeights: Map<String, Int>
    ): Int {
        val genre = artistToGenre[track.artist]
        return if (genre != null) genreWeights[genre] ?: 0 else 0
    }

    /**
     * Return top [limit] tracks by score (descending), stable order for ties.
     * Empty history → empty list. Unknown-genre tracks score 0 and appear last.
     */
    fun recommend(
        tracks: List<SpotifyTrack>,
        historyArtists: List<String>,
        artistToGenre: Map<String, String>,
        limit: Int = 10
    ): List<SpotifyTrack> {
        if (historyArtists.isEmpty() || tracks.isEmpty()) return emptyList()

        val weights = genreWeights(historyArtists, artistToGenre)
        if (weights.isEmpty()) return emptyList()

        val scored = tracks.mapIndexed { index, track ->
            TrackScore(track, score(track, artistToGenre, weights), index)
        }.toMutableList()

        scored.sortWith(compareByDescending<TrackScore> { it.score }.thenBy { it.originalIndex })
        return scored.take(limit).map { it.track }
    }

    /**
     * Convert recommended tracks into ListeningHistory.Entry for SmartMixTile reuse.
     * Preserves trackId, title, artist, thumbnailUrl; uses 0 completedMs and current timestamp.
     */
    fun mixEntries(tracks: List<SpotifyTrack>): List<ListeningHistory.Entry> {
        val now = System.currentTimeMillis()
        return tracks.map { track ->
            ListeningHistory.Entry(
                trackId = track.id,
                completedMs = 0,
                timestamp = now,
                title = track.title,
                artist = track.artist,
                thumbnailUrl = track.thumbnailUrl
            )
        }
    }

    private data class TrackScore(
        val track: SpotifyTrack,
        val score: Int,
        val originalIndex: Int
    )
}