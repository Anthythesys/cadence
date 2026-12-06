package com.cadence.app.data

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pure tests for [LyricsRepository.parseFirstHit] — no network. A synthetic LRCLIB search
 * payload (a JSON array of [LrclibHit]) is fed in; the helper picks the first hit's
 * synced lyrics, falling back to plain, and yields null on any malformed input.
 */
class LyricsRepositoryTest {

    private val repo = LyricsRepository()

    @Test
    fun `parseFirstHit prefers synced lyrics over plain`() {
        val body = """
        [
          {"id":1,"trackName":"Song","artistName":"Art",
           "syncedLyrics":"[00:01] line one\n[00:05] line two","plainLyrics":"line one line two"},
          {"id":2,"trackName":"Other","artistName":"Other","syncedLyrics":null,"plainLyrics":"plain only"}
        ]
        """.trimIndent()
        assertEquals("[00:01] line one\n[00:05] line two", repo.parseFirstHit(body))
    }

    @Test
    fun `parseFirstHit falls back to plain when synced is blank`() {
        val body = """
        [{"id":1,"trackName":"Song","artistName":"Art","syncedLyrics":"","plainLyrics":"plain text"}]
        """.trimIndent()
        assertEquals("plain text", repo.parseFirstHit(body))
    }

    @Test
    fun `parseFirstHit returns null for malformed or empty input`() {
        assertNull(repo.parseFirstHit("not json at all"))
        assertNull(repo.parseFirstHit(""))
        assertNull(repo.parseFirstHit("{\"id\":42}"), "a bare object is not a hits array")
        assertNull(repo.parseFirstHit("[]"), "an empty array has no first hit")
    }
}
