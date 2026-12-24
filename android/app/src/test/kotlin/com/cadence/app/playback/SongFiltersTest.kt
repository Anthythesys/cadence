package com.cadence.app.playback

import com.cadence.app.source.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongFiltersTest {

    // ── Duration filter ─────────────────────────────────────────────

    @Test
    fun `passesDurationFilter allows unknown duration`() {
        assertTrue(SongFilters.passesDurationFilter(0))
    }

    @Test
    fun `passesDurationFilter allows songs at or under six minutes`() {
        assertTrue(SongFilters.passesDurationFilter(SongFilters.MAX_SONG_DURATION_MS))
        assertTrue(SongFilters.passesDurationFilter(3 * 60 * 1000))
    }

    @Test
    fun `passesDurationFilter rejects songs over six minutes`() {
        assertFalse(SongFilters.passesDurationFilter(SongFilters.MAX_SONG_DURATION_MS + 1))
        assertFalse(SongFilters.passesDurationFilter(90 * 60 * 1000))
    }

    @Test
    fun `filterByDuration drops aggregators from search hits`() {
        val hits = listOf(
            SearchHit(id = "a", title = "Song", artist = "A", durationMs = 3 * 60 * 1000),
            SearchHit(id = "b", title = "Mega Mix", artist = "DJ", durationMs = 90 * 60 * 1000),
            SearchHit(id = "c", title = "Unknown", artist = "U", durationMs = 0)
        )
        val filtered = SongFilters.filterByDuration(hits)
        assertEquals(listOf("a", "c"), filtered.map { it.id })
    }

    // ── Duration parsing from raw column text ───────────────────────

    @Test
    fun `parseDuration reads MM SS and HH MM SS formats`() {
        assertEquals(225_000, com.cadence.app.source.YouTubeSearch.parseDuration("Artist • Album • 3:45"))
        assertEquals(3_661_000, com.cadence.app.source.YouTubeSearch.parseDuration("Video • Host • 1:01:01"))
        assertEquals(45_000, com.cadence.app.source.YouTubeSearch.parseDuration("Artist • 0:45"))
    }

    @Test
    fun `parseDuration returns zero when no duration present`() {
        assertEquals(0, com.cadence.app.source.YouTubeSearch.parseDuration("Artist • Album"))
        assertEquals(0, com.cadence.app.source.YouTubeSearch.parseDuration(""))
    }

    // ── Deduplication ───────────────────────────────────────────────

    @Test
    fun `deduplicate keeps one entry per exact normalized title`() {
        val hits = listOf(
            SearchHit(id = "a", title = "Hello (Official Video)", artist = "Artist"),
            SearchHit(id = "b", title = "Hello", artist = "Artist"),
            SearchHit(id = "c", title = "Other", artist = "Other")
        )
        val deduped = SongFilters.deduplicate(
            hits,
            getTitle = { it.title },
            getArtist = { it.artist }
        )
        assertEquals(2, deduped.size)
        // "Other" survives; exactly one of the two "Hello" variants survives
        assertTrue(deduped.any { it.title == "Other" })
    }

    @Test
    fun `deduplicate prefers the entry that has an artist`() {
        val hits = listOf(
            SearchHit(id = "a", title = "Song", artist = ""),
            SearchHit(id = "b", title = "Song", artist = "Artist")
        )
        val deduped = SongFilters.deduplicate(
            hits,
            getTitle = { it.title },
            getArtist = { it.artist }
        )
        assertEquals(1, deduped.size)
        assertEquals("Artist", deduped.first().artist)
        assertEquals("b", deduped.first().id)
    }

    @Test
    fun `deduplicate merges near-identical titles across groups`() {
        val hits = listOf(
            SearchHit(id = "a", title = "Shape Of You", artist = "Artist"),
            SearchHit(id = "b", title = "Shape Of You (Remastered)", artist = "")
        )
        val deduped = SongFilters.deduplicate(
            hits,
            getTitle = { it.title },
            getArtist = { it.artist }
        )
        assertEquals(1, deduped.size)
        // The entry with the artist wins the merge
        assertEquals("a", deduped.first().id)
    }

    @Test
    fun `deduplicate leaves distinct songs untouched`() {
        val hits = listOf(
            SearchHit(id = "a", title = "First Song", artist = "A"),
            SearchHit(id = "b", title = "Second Song", artist = "B")
        )
        val deduped = SongFilters.deduplicate(
            hits,
            getTitle = { it.title },
            getArtist = { it.artist }
        )
        assertEquals(2, deduped.size)
    }

    @Test
    fun `filterAndDeduplicate applies duration cap before dedupe`() {
        val songs = listOf(
            SongFiltersSong("a", "Hello", "A", 5 * 60 * 1000),
            SongFiltersSong("b", "Hello (Live)", "", 4 * 60 * 1000),
            SongFiltersSong("c", "Aggregator Mix", "DJ", 90 * 60 * 1000)
        )
        val result = SongFilters.filterAndDeduplicate(
            songs,
            getTitle = { it.title },
            getArtist = { it.artist },
            getDuration = { it.durationMs }
        )
        // "Aggregator Mix" is dropped by the duration cap; the two "Hello"
        // variants merge into the one with an artist.
        assertEquals(1, result.size)
        assertEquals("a", result.first().id)
    }

    // ── Similarity ──────────────────────────────────────────────────

    @Test
    fun `titleSimilarity scores identical titles as one`() {
        assertEquals(1.0, SongFilters.titleSimilarity("Hello", "", "Hello", ""), 0.0001)
    }

    @Test
    fun `titleSimilarity scores disjoint titles as zero`() {
        assertEquals(0.0, SongFilters.titleSimilarity("Hello", "", "Goodbye", ""), 0.0001)
    }

    // ── Aggregator detection ────────────────────────────────────────

    @Test
    fun `isAggregatorTitle detects compilations and mixes`() {
        assertTrue(SongFilters.isAggregatorTitle("indie/rock/alternative compilation"))
        assertTrue(SongFilters.isAggregatorTitle("Indie Music Mix"))
        assertTrue(SongFilters.isAggregatorTitle("Best of Rock 2024"))
        assertTrue(SongFilters.isAggregatorTitle("Greatest Hits"))
        assertTrue(SongFilters.isAggregatorTitle("1 Hour Nonstop Lo-Fi"))
        assertTrue(SongFilters.isAggregatorTitle("Full Album"))
        assertTrue(SongFilters.isAggregatorTitle("100 Songs Playlist"))
        assertTrue(SongFilters.isAggregatorTitle("Spotify Pop Hits 2026"))
        assertTrue(SongFilters.isAggregatorTitle("Pop Hits 2026"))
        assertTrue(SongFilters.isAggregatorTitle("2026 Pop Hits"))
        assertTrue(SongFilters.isAggregatorTitle("Dance Hits 2025"))
        assertTrue(SongFilters.isAggregatorTitle("Apple Music Indie Mix"))
    }

    @Test
    fun `isAggregatorTitle detects listicle and artist-list aggregators`() {
        assertTrue(SongFilters.isAggregatorTitle("Top 100 Alternative Rock Songs of the 90s and 2000s"))
        assertTrue(SongFilters.isAggregatorTitle("Best alternative songs 2000"))
        assertTrue(SongFilters.isAggregatorTitle("BEST ALTERNATIVE ROCK 2000s Hinder, Simple Plan, Hoobastank, The Calling, Linkin Park, Creed"))
        assertTrue(SongFilters.isAggregatorTitle("Bollywood New Hit Songs | Hindi Songs | Bollywood Romantic Songs Video Jukebox"))
        assertTrue(SongFilters.isAggregatorTitle("Top 40 Pop Hits"))
        assertTrue(SongFilters.isAggregatorTitle("90s Rock Anthems"))
        assertTrue(SongFilters.isAggregatorTitle("Best New Songs 2025"))
        assertTrue(SongFilters.isAggregatorTitle("Greatest Hits of the 90s"))
        // Curly apostrophes and slashes: "90's - 2000's Alternative/Rock"
        assertTrue(SongFilters.isAggregatorTitle("90\u2019s - 2000\u2019s Alternative/Rock"))
        // Number-led listicles
        assertTrue(SongFilters.isAggregatorTitle("10 Epic Christian Alternative Rock Bands"))
        assertTrue(SongFilters.isAggregatorTitle("10 Christian Alternative Rock Albums Everyone Should Hear!"))
    }

    @Test
    fun `isEpisodeOrPodcast rejects podcasts and episodes`() {
        assertTrue(SongFilters.isEpisodeOrPodcast("Alternative Halloween Songs", "Episode"))
        assertTrue(SongFilters.isEpisodeOrPodcast("Why Sammy Hagar Is Done Being The Van Halen Guy", "Episode"))
        assertTrue(SongFilters.isEpisodeOrPodcast("Pixies: The Band That Changed Alternative Rock", "Episode"))
        assertTrue(SongFilters.isEpisodeOrPodcast("LOUD! An Alternative Music Podcast", "Podcast"))
        assertTrue(SongFilters.isEpisodeOrPodcast("Podcast 20 – Cover Songs Better Than the Original", "Episode"))
        assertTrue(SongFilters.isEpisodeOrPodcast("Ep. 42 - The Story", "Some Channel"))
    }

    @Test
    fun `isEpisodeOrPodcast leaves real songs alone`() {
        assertFalse(SongFilters.isEpisodeOrPodcast("Creep", "Radiohead"))
        assertFalse(SongFilters.isEpisodeOrPodcast("Wonderwall", "Oasis"))
        assertFalse(SongFilters.isEpisodeOrPodcast("The Episode", "Some Band"))
    }

    @Test
    fun `normalizeTitle strips unicode punctuation so eras compare equal`() {
        assertEquals("90s 2000s alternative rock", SongFilters.normalizeTitle("90's - 2000's Alternative/Rock"))
        assertEquals("bohemian rhapsody", SongFilters.normalizeTitle("Bohemian Rhapsody"))
        assertEquals("sweet child o mine", SongFilters.normalizeTitle("Sweet Child O\u2019 Mine"))
    }

    @Test
    fun `isAggregatorTitle leaves real songs alone`() {
        assertFalse(SongFilters.isAggregatorTitle("Bohemian Rhapsody"))
        assertFalse(SongFilters.isAggregatorTitle("Yesterday (Remastered)"))
        assertFalse(SongFilters.isAggregatorTitle("Sweet Child O' Mine"))
        assertFalse(SongFilters.isAggregatorTitle("Best of Both Worlds"))
        assertFalse(SongFilters.isAggregatorTitle("Song 2"))
        assertFalse(SongFilters.isAggregatorTitle("Love Song"))
        assertFalse(SongFilters.isAggregatorTitle("Top of the World"))
        assertFalse(SongFilters.isAggregatorTitle("1979"))
        assertFalse(SongFilters.isAggregatorTitle("Video Killed the Radio Star"))
        assertFalse(SongFilters.isAggregatorTitle("Best I Ever Had"))
        // A hyphenated compound stays one normalized word, so a real song like
        // "Happy in The Alt-Rock '90s" is NOT caught (safe direction).
        assertFalse(SongFilters.isAggregatorTitle("Happy in The Alt-Rock '90s"))
    }

    @Test
    fun `filterAndDeduplicate drops aggregators with unknown duration`() {
        val songs = listOf(
            SongFiltersSong("a", "indie/rock/alternative compilation", "", 0),
            SongFiltersSong("b", "Real Song", "Artist", 0)
        )
        val result = SongFilters.filterAndDeduplicate(
            songs,
            getTitle = { it.title },
            getArtist = { it.artist },
            getDuration = { it.durationMs }
        )
        assertEquals(1, result.size)
        assertEquals("b", result.first().id)
    }

    private data class SongFiltersSong(
        val id: String,
        val title: String,
        val artist: String,
        val durationMs: Int
    )
}