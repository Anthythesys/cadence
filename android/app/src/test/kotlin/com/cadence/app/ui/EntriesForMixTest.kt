package com.cadence.app.ui

import com.cadence.app.recommend.ListeningHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [entriesForMix] — pure JVM, no Android/Compose deps.
 */
class EntriesForMixTest {

    private val sampleEntries = listOf(
        ListeningHistory.Entry("track1", 0, 100, "Title 1", "Artist 1", "spotify:track:1"),
        ListeningHistory.Entry("track2", 0, 200, "Title 2", "Artist 2", "youtube:track:2"),
        ListeningHistory.Entry("track3", 5000, 300, "Title 3", "Artist 3", "spotify:track:3"),
        ListeningHistory.Entry("track4", 0, 400, "Title 4", "Artist 4", "youtube:track:4"),
        ListeningHistory.Entry("track5", 8000, 500, "Title 5", "Artist 5", "spotify:track:5"),
        ListeningHistory.Entry("track6", 0, 600, "Title 6", "Artist 6", "youtube:track:6"),
        ListeningHistory.Entry("track7", 10000, 700, "Title 7", "Artist 7", "spotify:track:7"),
        ListeningHistory.Entry("track8", 0, 800, "Title 8", "Artist 8", "youtube:track:8"),
        ListeningHistory.Entry("track9", 12000, 900, "Title 9", "Artist 9", "spotify:track:9"),
        ListeningHistory.Entry("track10", 0, 1000, "Title 10", "Artist 10", "youtube:track:10"),
        ListeningHistory.Entry("track11", 14000, 1100, "Title 11", "Artist 11", "spotify:track:11"),
        ListeningHistory.Entry("track12", 0, 1200, "Title 12", "Artist 12", "youtube:track:12"),
    )

    @Test
    fun `discover_weekly returns all entries`() {
        val result = entriesForMix("discover_weekly", sampleEntries)

        assertEquals(sampleEntries.size, result.size)
        assertEquals("track1", result[0].trackId)
        assertEquals("track12", result[11].trackId)
    }

    @Test
    fun `daily_mix_1 returns first 5 entries`() {
        val result = entriesForMix("daily_mix_1", sampleEntries)

        assertEquals(5, result.size)
        assertEquals("track1", result[0].trackId)
        assertEquals("track5", result[4].trackId)
    }

    @Test
    fun `daily_mix_2 returns entries 6-10`() {
        val result = entriesForMix("daily_mix_2", sampleEntries)

        assertEquals(5, result.size)
        assertEquals("track6", result[0].trackId)
        assertEquals("track10", result[4].trackId)
    }

    @Test
    fun `liked returns the liked entries`() {
        val liked = listOf(
            ListeningHistory.Entry("liked1", 0, 10, "Liked 1", "Artist 1", "spotify:track:liked1"),
            ListeningHistory.Entry("liked2", 0, 20, "Liked 2", "Artist 2", "spotify:track:liked2")
        )

        val result = entriesForMix("liked", sampleEntries, liked = liked)

        assertEquals(liked, result)
        assertEquals(2, result.size)
        assertEquals("liked1", result[0].trackId)
        assertEquals("liked2", result[1].trackId)
    }

    @Test
    fun `liked is not a history slice`() {
        // The "liked" mix is the real liked list, never a history subset: without
        // one it is empty, whatever the history holds (its completedMs values are
        // all 0, which the old heuristic used to fall back from on).
        assertTrue(entriesForMix("liked", sampleEntries).isEmpty())
        assertTrue(entriesForMix("liked", sampleEntries.take(5)).isEmpty())
    }

    @Test
    fun `recommended returns the recommended entries`() {
        val result = entriesForMix("recommended", sampleEntries, recommended = sampleEntries)

        assertEquals(sampleEntries.size, result.size)
        assertEquals("track1", result[0].trackId)
        assertEquals("track12", result[11].trackId)
    }

    @Test
    fun `unknown mixId returns empty list`() {
        val result = entriesForMix("unknown_mix", sampleEntries)

        assertTrue(result.isEmpty())
    }

    @Test
    fun `empty input returns empty for all mix types`() {
        val empty = emptyList<ListeningHistory.Entry>()

        assertTrue(entriesForMix("discover_weekly", empty).isEmpty())
        assertTrue(entriesForMix("daily_mix_1", empty).isEmpty())
        assertTrue(entriesForMix("daily_mix_2", empty).isEmpty())
        assertTrue(entriesForMix("liked", empty).isEmpty())
        assertTrue(entriesForMix("recommended", empty).isEmpty())
        assertTrue(entriesForMix("unknown", empty).isEmpty())
    }

    @Test
    fun `discover_weekly with fewer entries returns all`() {
        val short = sampleEntries.take(5)

        val result = entriesForMix("discover_weekly", short)

        assertEquals(5, result.size)
    }

    @Test
    fun `daily_mix_2 with fewer than 11 entries returns available after drop(5)`() {
        // 8 entries -> drop(5) -> take(5) = 3 entries
        val short = sampleEntries.take(8)

        val result = entriesForMix("daily_mix_2", short)

        assertEquals(3, result.size)
        assertEquals("track6", result[0].trackId)
        assertEquals("track8", result[2].trackId)
    }
}