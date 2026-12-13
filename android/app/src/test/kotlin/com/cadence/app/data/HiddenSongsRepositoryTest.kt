package com.cadence.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json

class HiddenSongsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun repo() = HiddenSongsRepository(
        tmp.newFile("hidden_songs.json"),
        Json { ignoreUnknownKeys = true }
    )

    @Test
    fun `hide blocks the track for the requested days`() {
        val r = repo()
        val now = 1_000_000L

        r.hide("yt1", days = 3, now = now)

        assertTrue(r.isHidden("yt1") { now })
        assertTrue("yt1" in r.hiddenIds { now })
        assertEquals(setOf("yt1"), r.hiddenIds { now + HiddenSongsRepository.DAY_MS })
    }

    @Test
    fun `track returns after the hide expires`() {
        val r = repo()
        val now = 1_000_000L
        r.hide("yt1", days = 3, now = now)

        val after = now + 3 * HiddenSongsRepository.DAY_MS
        assertFalse(r.isHidden("yt1") { after })
        assertTrue(r.hiddenIds { after }.isEmpty())
    }

    @Test
    fun `expired entries are dropped on the next write`() {
        val r = repo()
        val now = 1_000_000L
        r.hide("yt1", days = 3, now = now)
        r.hide("yt2", days = 3, now = now) // triggers a rewrite

        r.hide("yt3", days = 3, now = now + 10 * HiddenSongsRepository.DAY_MS)

        // yt1/yt2 have long expired, so only the fresh one remains.
        assertEquals(setOf("yt3"), r.hiddenIds { now + 10 * HiddenSongsRepository.DAY_MS })
    }

    @Test
    fun `hide is idempotent for the same window and re-hiding extends it`() {
        val r = repo()
        val now = 1_000_000L

        r.hide("yt1", days = 3, now = now)
        r.hide("yt1", days = 3, now = now)
        r.hide("yt1", days = 3, now = now + HiddenSongsRepository.DAY_MS)

        val justBeforeExpiry = now + 4 * HiddenSongsRepository.DAY_MS - 1
        assertTrue(r.isHidden("yt1") { justBeforeExpiry })
        val atExpiry = now + 4 * HiddenSongsRepository.DAY_MS
        assertFalse(r.isHidden("yt1") { atExpiry })
    }

    @Test
    fun `clear removes every hide`() {
        val r = repo()
        r.hide("yt1")
        r.hide("yt2")

        r.clear()

        assertTrue(r.hiddenIds().isEmpty())
    }

    @Test
    fun `blank ids are never hidden`() {
        val r = repo()
        r.hide("")
        assertTrue(r.hiddenIds().isEmpty())
    }

    @Test
    fun `hidden ids survive a reload from disk`() {
        val file = tmp.newFile("hidden.json")
        val writer = HiddenSongsRepository(file, Json { ignoreUnknownKeys = true })
        val reader = HiddenSongsRepository(file, Json { ignoreUnknownKeys = true })

        writer.hide("yt9", days = 3, now = 1_000_000L)

        assertEquals(setOf("yt9"), reader.hiddenIds { 2_000_000L })
    }
}