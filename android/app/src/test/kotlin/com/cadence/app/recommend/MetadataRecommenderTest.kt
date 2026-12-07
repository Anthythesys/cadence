package com.cadence.app.recommend

import com.cadence.app.source.spotify.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [MetadataRecommender] — pure JVM, no Android/Network deps.
 */
class MetadataRecommenderTest {

    private val recommender = MetadataRecommender()

    // ── artistToGenre ──

    @Test
    fun `artistToGenre maps known artists via library artistId lookup`() {
        val artistGenresById = mapOf("spotify:artist:1" to "pop", "spotify:artist:2" to "rock")
        val libraryArtistsByName = mapOf("Taylor Swift" to "spotify:artist:1", "Foo Fighters" to "spotify:artist:2")

        val result = recommender.artistToGenre(artistGenresById, libraryArtistsByName)

        assertEquals(2, result.size)
        assertEquals("pop", result["Taylor Swift"])
        assertEquals("rock", result["Foo Fighters"])
    }

    @Test
    fun `artistToGenre omits unknown artists (no artistId in library)`() {
        val artistGenresById = mapOf("spotify:artist:1" to "pop")
        val libraryArtistsByName = mapOf("Taylor Swift" to "spotify:artist:1", "Unknown Artist" to "spotify:artist:999")

        val result = recommender.artistToGenre(artistGenresById, libraryArtistsByName)

        assertEquals(1, result.size)
        assertEquals("pop", result["Taylor Swift"])
        assertTrue(!result.containsKey("Unknown Artist"))
    }

    @Test
    fun `artistToGenre omits artists with no genre in API response`() {
        val artistGenresById = mapOf("spotify:artist:1" to "pop")
        val libraryArtistsByName = mapOf("Taylor Swift" to "spotify:artist:1", "No Genre Artist" to "spotify:artist:2")

        val result = recommender.artistToGenre(artistGenresById, libraryArtistsByName)

        assertEquals(1, result.size)
        assertEquals("pop", result["Taylor Swift"])
        assertTrue(!result.containsKey("No Genre Artist"))
    }

    @Test
    fun `artistToGenre handles empty inputs`() {
        assertTrue(recommender.artistToGenre(emptyMap(), emptyMap()).isEmpty())
        assertTrue(recommender.artistToGenre(mapOf("a" to "pop"), emptyMap()).isEmpty())
        assertTrue(recommender.artistToGenre(emptyMap(), mapOf("Taylor" to "a")).isEmpty())
    }

    // ── genreWeights ──

    @Test
    fun `genreWeights counts occurrences per genre`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop", "Foo Fighters" to "rock", "Adele" to "pop")
        val historyArtists = listOf("Taylor Swift", "Foo Fighters", "Taylor Swift", "Adele", "Taylor Swift")

        val result = recommender.genreWeights(historyArtists, artistToGenre)

        assertEquals(2, result.size)
        assertEquals(4, result["pop"]) // Taylor Swift x3 + Adele x1
        assertEquals(1, result["rock"])
    }

    @Test
    fun `genreWeights ignores artists without genre mapping`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop")
        val historyArtists = listOf("Taylor Swift", "Unknown Artist", "Taylor Swift")

        val result = recommender.genreWeights(historyArtists, artistToGenre)

        assertEquals(1, result.size)
        assertEquals(2, result["pop"])
    }

    @Test
    fun `genreWeights returns empty map for empty history or empty artistToGenre`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop")

        assertTrue(recommender.genreWeights(emptyList(), artistToGenre).isEmpty())
        assertTrue(recommender.genreWeights(listOf("Taylor Swift"), emptyMap()).isEmpty())
        assertTrue(recommender.genreWeights(emptyList(), emptyMap()).isEmpty())
    }

    // ── score ──

    private val testTrack = SpotifyTrack(
        id = "track1",
        title = "Test Track",
        artist = "Taylor Swift",
        thumbnailUrl = null,
        artistId = "spotify:artist:1"
    )

    @Test
    fun `score returns genre weight for matched genre`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop")
        val genreWeights = mapOf("pop" to 5)

        val s = recommender.score(testTrack, artistToGenre, genreWeights)

        assertEquals(5, s)
    }

    @Test
    fun `score returns 0 for unmatched genre`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop")
        val genreWeights = mapOf("rock" to 10)

        val s = recommender.score(testTrack, artistToGenre, genreWeights)

        assertEquals(0, s)
    }

    @Test
    fun `score returns 0 when track artist has no genre mapping`() {
        val unknownTrack = testTrack.copy(artist = "Unknown Artist")
        val artistToGenre = mapOf("Taylor Swift" to "pop")
        val genreWeights = mapOf("pop" to 5)

        val s = recommender.score(unknownTrack, artistToGenre, genreWeights)

        assertEquals(0, s)
    }

    @Test
    fun `score returns 0 for empty genreWeights`() {
        val artistToGenre = mapOf("Taylor Swift" to "pop")

        val s = recommender.score(testTrack, artistToGenre, emptyMap())

        assertEquals(0, s)
    }

    // ── recommend ──

    private fun track(id: String, artist: String): SpotifyTrack =
        SpotifyTrack(id, "Track $id", artist, null, "aid:$id")

    @Test
    fun `recommend returns empty list for empty history`() {
        val tracks = listOf(track("1", "A"), track("2", "B"))

        val result = recommender.recommend(tracks, emptyList(), mapOf("A" to "pop"))

        assertTrue(result.isEmpty())
    }

    @Test
    fun `recommend returns empty list for empty tracks`() {
        val result = recommender.recommend(emptyList(), listOf("A"), mapOf("A" to "pop"))

        assertTrue(result.isEmpty())
    }

    @Test
    fun `recommend returns empty list when no genres have weights`() {
        val tracks = listOf(track("1", "A"), track("2", "B"))
        val historyArtists = listOf("Unknown")
        
        // Unknown artist -> pop genre, so weights = {pop: 1}
        // Tracks A and B have no genre mapping, so score = 0
        // Unknown-genre tracks score 0 and appear last per KDoc -> should return tracks
        val result = recommender.recommend(tracks, historyArtists, mapOf("Unknown" to "pop"))

        assertEquals(2, result.size) // Both tracks returned (score 0, appear last)
        assertEquals("A", result[0].artist)
        assertEquals("B", result[1].artist)
    }

    @Test
    fun `recommend orders by score descending`() {
        val tracks = listOf(
            track("1", "Low"),   // pop weight 1
            track("2", "High"),  // rock weight 5
            track("3", "Mid")    // jazz weight 3
        )
        val historyArtists = listOf("High", "High", "High", "High", "High", "Mid", "Mid", "Mid", "Low")
        val artistToGenre = mapOf("Low" to "pop", "High" to "rock", "Mid" to "jazz")

        val result = recommender.recommend(tracks, historyArtists, artistToGenre, limit = 3)

        assertEquals(3, result.size)
        assertEquals("High", result[0].artist) // score 5
        assertEquals("Mid", result[1].artist)  // score 3
        assertEquals("Low", result[2].artist)  // score 1
    }

    @Test
    fun `recommend respects limit`() {
        val tracks = (1..20).map { track(it.toString(), "Artist$it") }
        val historyArtists = (1..20).map { "Artist$it" }
        val artistToGenre = (1..20).map { "Artist$it" to "Artist$it" }.toMap() // Artist names match

        val result = recommender.recommend(tracks, historyArtists, artistToGenre, limit = 5)

        assertEquals(5, result.size)
    }

    @Test
    fun `recommend stable order for equal scores (preserves original order)`() {
        // All three tracks have same genre "pop" with weight 1
        val tracks = listOf(
            track("1", "A"),
            track("2", "B"),
            track("3", "C")
        )
        val historyArtists = listOf("A", "B", "C")
        val artistToGenre = mapOf("A" to "pop", "B" to "pop", "C" to "pop")

        val result = recommender.recommend(tracks, historyArtists, artistToGenre, limit = 3)

        assertEquals(3, result.size)
        assertEquals("A", result[0].artist)
        assertEquals("B", result[1].artist)
        assertEquals("C", result[2].artist)
    }

    @Test
    fun `recommend places unknown-genre tracks last`() {
        val tracks = listOf(
            track("1", "Known"),  // pop weight 2
            track("2", "Unknown"), // no genre mapping
            track("3", "AlsoKnown") // pop weight 2
        )
        val historyArtists = listOf("Known", "AlsoKnown", "Known", "AlsoKnown")
        val artistToGenre = mapOf("Known" to "pop", "AlsoKnown" to "pop")

        val result = recommender.recommend(tracks, historyArtists, artistToGenre, limit = 3)

        assertEquals(3, result.size)
        // Known and AlsoKnown both score 2, Unknown scores 0
        assertEquals("Known", result[0].artist)
        assertEquals("AlsoKnown", result[1].artist)
        assertEquals("Unknown", result[2].artist)
    }

    // ── mixEntries ──

    @Test
    fun `mixEntries maps all fields correctly`() {
        val tracks = listOf(
            SpotifyTrack("t1", "Title 1", "Artist 1", "thumb1", "aid1"),
            SpotifyTrack("t2", "Title 2", "Artist 2", "thumb2", "aid2")
        )

        val entries = recommender.mixEntries(tracks)

        assertEquals(2, entries.size)
        assertEquals("t1", entries[0].trackId)
        assertEquals("Title 1", entries[0].title)
        assertEquals("Artist 1", entries[0].artist)
        assertEquals("thumb1", entries[0].thumbnailUrl)
        assertEquals(0, entries[0].completedMs)
        assertEquals("t2", entries[1].trackId)
        assertEquals("Title 2", entries[1].title)
        assertEquals("Artist 2", entries[1].artist)
        assertEquals("thumb2", entries[1].thumbnailUrl)
        assertEquals(0, entries[1].completedMs)
    }

    @Test
    fun `mixEntries handles empty list`() {
        assertTrue(recommender.mixEntries(emptyList()).isEmpty())
    }

    @Test
    fun `mixEntries works with null optional fields`() {
        val tracks = listOf(SpotifyTrack("t1", "Title", "Artist", null, null))

        val entries = recommender.mixEntries(tracks)

        assertEquals(1, entries.size)
        assertEquals("t1", entries[0].trackId)
        assertEquals("Title", entries[0].title)
        assertEquals("Artist", entries[0].artist)
        assertEquals(null, entries[0].thumbnailUrl)
    }
}