package com.cadence.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json

class LikedSongsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun repo() = LikedSongsRepository(
        tmp.newFile("liked_songs.json"),
        Json { ignoreUnknownKeys = true }
    )

    @Test
    fun `likedIds emits after a like so other screens update`() {
        val r = repo()
        assertTrue(r.likedIds.value.isEmpty())

        r.toggle("yt1", "Title", "Artist")

        val ids = r.likedIds.value
        assertTrue("yt1" in ids)
        assertTrue(r.isLiked("yt1"))
    }

    @Test
    fun `likedIds emits after an unlike`() {
        val r = repo()
        r.toggle("yt1", "Title", "Artist")
        r.toggle("yt1", "Title", "Artist")

        assertFalse("yt1" in r.likedIds.value)
        assertFalse(r.isLiked("yt1"))
    }

    @Test
    fun `sync reloads ids written by another instance`() {
        val file = tmp.newFile("liked.json")
        val writer = LikedSongsRepository(file, Json { ignoreUnknownKeys = true })
        val reader = LikedSongsRepository(file, Json { ignoreUnknownKeys = true })

        writer.toggle("yt9", "T", "A")

        assertTrue(reader.likedIds.value.isEmpty())
        reader.sync()
        assertEquals(setOf("yt9"), reader.likedIds.value)
    }

    @Test
    fun `clear empties the emitted set`() {
        val r = repo()
        r.toggle("yt1", "Title", "Artist")
        r.clear()
        assertTrue(r.likedIds.value.isEmpty())
    }
}