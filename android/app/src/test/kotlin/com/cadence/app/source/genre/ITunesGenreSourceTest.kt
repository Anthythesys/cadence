package com.cadence.app.source.genre

import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ITunesGenreSourceTest {

    private val source = ITunesGenreSource(
        client = okhttp3.OkHttpClient(), // not used in pickBest tests
        json = Json { ignoreUnknownKeys = true }
    )

    @Test
    fun `pickBest exact match`() {
        val results = listOf(
            ITunesTrack("Bohemian Rhapsody", "Queen", "Rock"),
            ITunesTrack("Bohemian Rhapsody", "Queen", "Pop"),
            ITunesTrack("We Will Rock You", "Queen", "Rock")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        assertEquals("Rock", best?.primaryGenreName)
    }

    @Test
    fun `pickBest title exact artist contained`() {
        val results = listOf(
            ITunesTrack("Bohemian Rhapsody", "Queen Greatest Hits", "Rock"),
            ITunesTrack("Bohemian Rhapsody", "Queen", "Pop")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        assertEquals("Pop", best?.primaryGenreName)
    }

    @Test
    fun `pickBest title contained artist exact`() {
        val results = listOf(
            ITunesTrack("Bohemian Rhapsody (Official Video)", "Queen", "Rock"),
            ITunesTrack("Bohemian Rhapsody", "Queen", "Pop")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        // "(Official Video)" is stripped, so both are exact matches and the
        // first result wins the tie.
        assertEquals("Rock", best?.primaryGenreName)
    }

    @Test
    fun `pickBest both contained`() {
        val results = listOf(
            ITunesTrack("Bohemian Rhapsody - Official Video", "Queen - Greatest Hits", "Rock"),
            ITunesTrack("We Will Rock You", "Queen", "Classic Rock")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        assertEquals("Rock", best?.primaryGenreName)
    }

    @Test
    fun `pickBest no match returns null`() {
        val results = listOf(
            ITunesTrack("We Will Rock You", "Queen", "Rock"),
            ITunesTrack("Another One Bites the Dust", "Queen", "Rock")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        assertNull(best)
    }

    @Test
    fun `pickBest empty list returns null`() {
        val best = source.pickBest(emptyList(), "Bohemian Rhapsody", "Queen")
        assertNull(best)
    }

    @Test
    fun `pickBest case and punctuation insensitive`() {
        val results = listOf(
            ITunesTrack("BOHEMIAN RHAPSODY (OFFICIAL VIDEO)", "QUEEN", "Rock"),
            ITunesTrack("We Will Rock You", "Queen", "Pop")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        assertEquals("Rock", best?.primaryGenreName)
    }

    @Test
    fun `pickBest prefers exact over contained`() {
        val results = listOf(
            ITunesTrack("Song Title", "Artist Name", "Contained Genre"),
            ITunesTrack("Song Title Extra", "Artist Name", "Exact Genre")
        )
        val best = source.pickBest(results, "Song Title", "Artist Name")
        assertEquals("Contained Genre", best?.primaryGenreName)
    }

    @Test
    fun `normalizeMatch strips suffixes`() {
        // Test via pickBest with suffixes in results
        val results = listOf(
            ITunesTrack("Bohemian Rhapsody (Official Video)", "Queen", "Rock"),
            ITunesTrack("Bohemian Rhapsody - Audio HD", "Queen", "Pop"),
            ITunesTrack("Bohemian Rhapsody Lyrics", "Queen", "Classic Rock")
        )
        val best = source.pickBest(results, "Bohemian Rhapsody", "Queen")
        // First result has (Official Video) stripped, second has - Audio HD stripped
        // Both match exactly after normalization; first one wins
        assertEquals("Rock", best?.primaryGenreName)
    }
}