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
     * Score a candidate track: history genre weight plus listening-preference boosts.
     *
     * Deterministic additive scoring (all values are Ints, no randomness):
     * - history genre weight: the count of history entries in the track's genre ([genreWeights]),
     *   0 when the track's artist has no genre mapping or the genre has no history.
     * - [PREFERRED_GENRE_BOOST] when the track's genre is one of the user's preferred genres.
     * - [PREFERRED_ARTIST_BOOST] when the track's artist is one of the user's preferred artists.
     *
     * With no preferences supplied the result is exactly the historical genre weight,
     * so callers that do not model preferences are unaffected.
     */
    fun score(
        track: SpotifyTrack,
        artistToGenre: Map<String, String>,
        genreWeights: Map<String, Int>,
        preferredArtists: List<String> = emptyList(),
        preferredGenres: List<String> = emptyList()
    ): Int {
        val genre = artistToGenre[track.artist]
        val historyWeight = if (genre != null) genreWeights[genre] ?: 0 else 0
        val genreBoost = if (genre != null && preferredGenres.contains(genre)) {
            PREFERRED_GENRE_BOOST
        } else {
            0
        }
        val artistBoost = if (isPreferredArtist(track.artist, preferredArtists)) {
            PREFERRED_ARTIST_BOOST
        } else {
            0
        }
        return historyWeight + genreBoost + artistBoost
    }

    /**
     * Return top [limit] tracks by score (descending), stable order for ties.
     * Empty history → empty list. Unknown-genre tracks score 0 and appear last.
     *
     * Preference-free overload: behaves exactly like scoring with no preferences.
     */
    fun recommend(
        tracks: List<SpotifyTrack>,
        historyArtists: List<String>,
        artistToGenre: Map<String, String>,
        limit: Int = 10
    ): List<SpotifyTrack> =
        recommend(tracks, historyArtists, artistToGenre, emptyList(), emptyList(), limit)

    /**
     * Preference-aware variant of [recommend].
     *
     * Same ordering rules as [recommend], but each track's score additionally gains
     * [PREFERRED_GENRE_BOOST] / [PREFERRED_ARTIST_BOOST] when it matches the user's
     * preferences (see [score]). Preference lists are compared normalized in place:
     * call [normalizePreferences] before passing user input so "Daft Punk" and
     * "daft punk " match. Ties keep the caller's original order, and the result stays
     * deterministic because boosts are fixed constants.
     *
     * Returns an empty list when there is neither history-derived genre weight nor any
     * preference that could match (identical to [recommend] with no preferences supplied).
     */
    fun recommend(
        tracks: List<SpotifyTrack>,
        historyArtists: List<String>,
        artistToGenre: Map<String, String>,
        preferredArtists: List<String>,
        preferredGenres: List<String>,
        limit: Int
    ): List<SpotifyTrack> {
        if (historyArtists.isEmpty() || tracks.isEmpty()) return emptyList()

        val weights = genreWeights(historyArtists, artistToGenre)
        if (weights.isEmpty() && preferredArtists.all { it.isEmpty() } && preferredGenres.all { it.isEmpty() }) {
            return emptyList()
        }

        val scored = tracks.mapIndexed { index, track ->
            TrackScore(
                track,
                score(track, artistToGenre, weights, preferredArtists, preferredGenres),
                index
            )
        }.toMutableList()

        scored.sortWith(compareByDescending<TrackScore> { it.score }.thenBy { it.originalIndex })
        return scored.take(limit).map { it.track }
    }

    companion object {
        /** Fixed score bonus for a track whose genre is in the preferred-genre list. */
        const val PREFERRED_GENRE_BOOST = 5

        /** Fixed score bonus for a track whose artist is in the preferred-artist list. */
        const val PREFERRED_ARTIST_BOOST = 10

        /**
         * Deterministic preference match for an artist name (case-insensitive, trimmed).
         * [preferredArtists] must already be normalized (see [normalizePreferences]).
         * A blank or empty preference list never matches.
         */
        fun isPreferredArtist(artist: String?, preferredArtists: List<String>): Boolean {
            if (preferredArtists.isEmpty() || artist.isNullOrBlank()) return false
            val normalized = artist.trim().lowercase()
            if (normalized.isEmpty()) return false
            return preferredArtists.any { it.isNotEmpty() && (it == normalized || normalized.contains(it)) }
        }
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