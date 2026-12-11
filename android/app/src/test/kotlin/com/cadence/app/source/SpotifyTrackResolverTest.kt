package com.cadence.app.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [SpotifyTrackResolver]: no network, no Android framework,
 * no mocking frameworks — just a fake search lambda and deterministic assertions.
 */
class SpotifyTrackResolverTest {

    // --- cacheKey / normalize ---

    @Test
    fun `cacheKey normalizes title and artist with pipe separator`() {
        val key = SpotifyTrackResolver.cacheKey("Hello World", "Artist Name")
        assertEquals("hello world|artist name", key)
    }

    @Test
    fun `cacheKey collapses whitespace and strips punctuation`() {
        val key = SpotifyTrackResolver.cacheKey("  Hello!!!  World...  ", "  Artist@@@Name  ")
        assertEquals("hello world|artist name", key)
    }

    @Test
    fun `cacheKey handles diacritics-lite normalization`() {
        // No ICU; we just strip non-alphanumeric except space
        val key = SpotifyTrackResolver.cacheKey("Café", "Beyoncé")
        assertEquals("cafe|beyonce", key)
    }

    // --- normalize ---

    @Test
    fun `normalize lowercases and collapses whitespace`() {
        assertEquals("hello world", SpotifyTrackResolver.normalize("  HELLO   WORLD  "))
    }

    @Test
    fun `normalize strips punctuation`() {
        assertEquals("hello world", SpotifyTrackResolver.normalize("Hello!!! World..."))
    }

    @Test
    fun `normalize strips diacritics-lite`() {
        assertEquals("cafe", SpotifyTrackResolver.normalize("Café"))
        assertEquals("aaaaaa", SpotifyTrackResolver.normalize("àáâãäå"))
    }

    // --- isValidVideoId ---

    @Test
    fun `isValidVideoId accepts valid 11-char ids`() {
        assertTrue(SpotifyTrackResolver.isValidVideoId("dQw4w9WgXcQ"))
        assertTrue(SpotifyTrackResolver.isValidVideoId("aaaaaaaaaaa"))
        assertTrue(SpotifyTrackResolver.isValidVideoId("b-bbbbbbbbb"))
        assertTrue(SpotifyTrackResolver.isValidVideoId("c_ccccccccc"))
        assertTrue(SpotifyTrackResolver.isValidVideoId("ABCDEFGHIJK"))
        assertTrue(SpotifyTrackResolver.isValidVideoId("0123456789A"))
    }

    @Test
    fun `isValidVideoId rejects invalid ids`() {
        assertTrue(!SpotifyTrackResolver.isValidVideoId("short"))
        assertTrue(!SpotifyTrackResolver.isValidVideoId("has spaces!!"))
        assertTrue(!SpotifyTrackResolver.isValidVideoId("toolongstring"))
        assertTrue(!SpotifyTrackResolver.isValidVideoId("invalid@char"))
        assertTrue(!SpotifyTrackResolver.isValidVideoId(""))
        assertTrue(!SpotifyTrackResolver.isValidVideoId("aaaaaaaaaa")) // 10 chars
        assertTrue(!SpotifyTrackResolver.isValidVideoId("aaaaaaaaaaaa")) // 12 chars
    }

    // --- pickBestHit ---

    private fun hit(
        id: String,
        title: String,
        artist: String,
        type: String = "Song",
    ): SearchHit = SearchHit(id, title, artist, type = type)

    @Test
    fun `pickBestHit returns null for empty list`() {
        assertNull(SpotifyTrackResolver.pickBestHit(emptyList(), "title", "artist"))
    }

    @Test
    fun `pickBestHit prefers Song type over other types`() {
        val hits = listOf(
            hit("11111111111", "Other Title", "Other Artist", "Video"),
            hit("22222222222", "Exact Title", "Exact Artist", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Exact Title", "Exact Artist")
        assertEquals("22222222222", best?.id)
    }

    @Test
    fun `pickBestHit falls back to non-Song-or-Video when no Song-or-Video hits exist`() {
        val hits = listOf(
            hit("11111111111", "Close Title", "Close Artist", "Playlist"),
            hit("22222222222", "Exact Title", "Exact Artist", "Album"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Exact Title", "Exact Artist")
        assertEquals("22222222222", best?.id)
    }

    @Test
    fun `pickBestHit scores by title token overlap`() {
        val hits = listOf(
            hit("11111111111", "Completely Different", "Artist", "Song"),
            hit("22222222222", "Hello World", "Artist", "Song"),
            hit("33333333333", "Hello There", "Artist", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Hello World", "Artist")
        assertEquals("22222222222", best?.id)
    }

    @Test
    fun `pickBestHit uses artist match as tiebreak`() {
        val hits = listOf(
            hit("11111111111", "Hello World", "Wrong Artist", "Song"),
            hit("22222222222", "Hello World", "Right Artist", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Hello World", "Right Artist")
        assertEquals("22222222222", best?.id)
    }

    @Test
    fun `pickBestHit is deterministic first wins on full tie`() {
        val hits = listOf(
            hit("11111111111", "Hello World", "Artist", "Song"),
            hit("22222222222", "Hello World", "Artist", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Hello World", "Artist")
        assertEquals("11111111111", best?.id)
    }

    @Test
    fun `pickBestHit handles case-insensitive matching via normalize`() {
        val hits = listOf(
            hit("11111111111", "HELLO WORLD", "ARTIST", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "hello world", "artist")
        assertEquals("11111111111", best?.id)
    }

    @Test
    fun `pickBestHit ignores punctuation differences via normalize`() {
        val hits = listOf(
            hit("11111111111", "Hello World", "Artist", "Song"),
        )
        val best = SpotifyTrackResolver.pickBestHit(hits, "Hello!!! World...", "Artist!!!")
        assertEquals("11111111111", best?.id)
    }

    // --- resolveVideoId (integration with fake search) ---

    @Test
    fun `resolveVideoId returns cached result on second call`() = runBlocking {
        var callCount = 0
        val fakeSearch: suspend (String) -> List<SearchHit> = { callCount++; listOf(hit("11111111111", "Title", "Artist")) }
        val resolver = SpotifyTrackResolver(fakeSearch)

        val first = resolver.resolveVideoId("Title", "Artist")
        val second = resolver.resolveVideoId("Title", "Artist")

        assertEquals("11111111111", first)
        assertEquals("11111111111", second)
        assertEquals(1, callCount) // Search only called once
    }

    @Test
    fun `resolveVideoId does NOT cache negative results`() = runBlocking {
        var callCount = 0
        val fakeSearch: suspend (String) -> List<SearchHit> = { callCount++; emptyList() }
        val resolver = SpotifyTrackResolver(fakeSearch)

        val first = resolver.resolveVideoId("Unknown", "Track")
        val second = resolver.resolveVideoId("Unknown", "Track")

        assertNull(first)
        assertNull(second)
        assertEquals(2, callCount) // Search called both times (not cached)
    }

    @Test
    fun `resolveVideoId returns null when search returns no valid hits`() = runBlocking {
        val fakeSearch: suspend (String) -> List<SearchHit> = { listOf(hit("invalid", "Title", "Artist")) } // invalid video id
        val resolver = SpotifyTrackResolver(fakeSearch)

        val result = resolver.resolveVideoId("Title", "Artist")
        assertNull(result)
    }

    @Test
    fun `resolveVideoId rethrows CancellationException`() = runBlocking {
        val fakeSearch: suspend (String) -> List<SearchHit> = { throw CancellationException("cancelled") }
        val resolver = SpotifyTrackResolver(fakeSearch)

        var thrown = false
        try {
            resolver.resolveVideoId("Title", "Artist")
        } catch (e: CancellationException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun `resolveVideoId returns null on generic search failure`() = runBlocking {
        val fakeSearch: suspend (String) -> List<SearchHit> = { throw RuntimeException("network error") }
        val resolver = SpotifyTrackResolver(fakeSearch)

        val result = resolver.resolveVideoId("Title", "Artist")
        assertNull(result)
    }

    @Test
    fun `resolveVideoId picks best hit from multiple search results`() = runBlocking {
        val fakeSearch: suspend (String) -> List<SearchHit> = {
            listOf(
                hit("11111111111", "Wrong Title", "Artist", "Song"),
                hit("22222222222", "Correct Title", "Artist", "Song"),
                hit("33333333333", "Another Title", "Artist", "Video"),
            )
        }
        val resolver = SpotifyTrackResolver(fakeSearch)

        val result = resolver.resolveVideoId("Correct Title", "Artist")
        assertEquals("22222222222", result)
    }
}