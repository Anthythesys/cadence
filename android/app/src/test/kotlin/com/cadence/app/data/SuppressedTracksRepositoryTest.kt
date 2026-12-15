package com.cadence.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json

class SuppressedTracksRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun repo() = SuppressedTracksRepository(
        tmp.newFile("suppressed_tracks.json"),
        Json { ignoreUnknownKeys = true }
    )

    @Test
    fun `suppress blocks auto-queue for the ttl window`() {
        val r = repo()
        val now = 1_000_000L

        r.suppress("yt1", now)

        assertTrue(r.isSuppressed("yt1", now))
        assertEquals(setOf("yt1"), r.suppressedIds(now))
        val later = now + SuppressedTracksRepository.TTL_DAYS * SuppressedTracksRepository.DAY_MS - 1
        assertTrue(r.isSuppressed("yt1", later))
    }

    @Test
    fun `suppression expires after the ttl`() {
        val r = repo()
        val now = 1_000_000L
        r.suppress("yt1", now)

        val after = now + SuppressedTracksRepository.TTL_DAYS * SuppressedTracksRepository.DAY_MS
        assertFalse(r.isSuppressed("yt1", after))
        assertTrue(r.suppressedIds(after).isEmpty())
    }

    @Test
    fun `release makes a track eligible again`() {
        val r = repo()
        r.suppress("yt1")

        r.release("yt1")

        assertFalse(r.isSuppressed("yt1"))
    }

    @Test
    fun `blank ids are never suppressed`() {
        val r = repo()
        r.suppress("")
        assertTrue(r.suppressedIds().isEmpty())
    }

    @Test
    fun `suppressed ids survive a reload from disk`() {
        val file = tmp.newFile("suppressed.json")
        val writer = SuppressedTracksRepository(file, Json { ignoreUnknownKeys = true })
        val reader = SuppressedTracksRepository(file, Json { ignoreUnknownKeys = true })

        writer.suppress("yt9", 1_000_000L)

        assertEquals(setOf("yt9"), reader.suppressedIds(2_000_000L))
    }

    @Test
    fun `clear forgets everything`() {
        val r = repo()
        r.suppress("yt1")
        r.suppress("yt2")

        r.clear()

        assertTrue(r.suppressedIds().isEmpty())
    }
}