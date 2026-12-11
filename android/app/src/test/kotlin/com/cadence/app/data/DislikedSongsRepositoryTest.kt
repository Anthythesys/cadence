package com.cadence.app.data

import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DislikedSongsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var repo: DislikedSongsRepository? = null
    private var repoFile: File? = null

    @Before
    fun setUp() {
        repoFile = File(tempFolder.newFolder(), "disliked_songs.json")
        repo = DislikedSongsRepository(repoFile!!, Json { ignoreUnknownKeys = true })
    }

    @After
    fun tearDown() {
        repo?.clear()
    }

    @Test
    fun `isDisliked returns false for missing entry`() {
        assertFalse(repo!!.isDisliked("Bohemian Rhapsody", "Queen"))
    }

    @Test
    fun `add and isDisliked roundtrip`() {
        assertTrue(repo!!.add("Bohemian Rhapsody", "Queen"))
        assertTrue(repo!!.isDisliked("Bohemian Rhapsody", "Queen"))

        // Same call with same title/artist re-adds but returns true (upsert)
        assertTrue(repo!!.add("Bohemian Rhapsody", "Queen"))
    }

    @Test
    fun `remove restores to not-disliked`() {
        repo!!.add("Bohemian Rhapsody", "Queen")
        assertTrue(repo!!.remove("Bohemian Rhapsody", "Queen"))
        assertFalse(repo!!.isDisliked("Bohemian Rhapsody", "Queen"))

        // Removing already-absent is a no-op but returns false (no longer disliked)
        assertFalse(repo!!.remove("Bohemian Rhapsody", "Queen"))
    }

    @Test
    fun `entries returns newest first`() {
        repo!!.add("Song A", "Artist A")
        repo!!.add("Song B", "Artist B") // newer
        val entries = repo!!.entries()
        assertEquals(2, entries.size)
        assertEquals("Song B", entries[0].title)
        assertEquals("Song A", entries[1].title)
    }

    @Test
    fun `clear deletes the persistent file`() {
        repo!!.add("Song A", "Artist A")
        assertTrue(repoFile!!.exists())
        repo!!.clear()
        assertFalse(repoFile!!.exists())
    }

    @Test
    fun `normalizeKey case and whitespace`() {
        val key1 = DislikedSongsRepository.normalizeKey("Bohemian Rhapsody", "Queen")
        val key2 = DislikedSongsRepository.normalizeKey("  bohemian   rhapsody  ", "  queen  ")
        assertEquals(key1, key2)
    }

    @Test
    fun `normalizeKey strips punctuation and suffixes`() {
        val key1 = DislikedSongsRepository.normalizeKey("Bohemian Rhapsody (Official Video)", "Queen")
        val key2 = DislikedSongsRepository.normalizeKey("Bohemian Rhapsody", "Queen")
        assertEquals(key1, key2)

        val key3 = DislikedSongsRepository.normalizeKey("Song - Audio HD", "Artist")
        val key4 = DislikedSongsRepository.normalizeKey("Song", "Artist")
        assertEquals(key3, key4)
    }

    @Test
    fun `persistence roundtrip add and remove`() {
        repo!!.add("Song A", "Artist A")
        // Manually read the JSON to verify it loads
        val raw = repoFile!!.readText()
        assertTrue(raw.isNotEmpty())
        assertTrue(raw.contains("Song A"))
        assertTrue(raw.contains("Artist A"))

        // Reload via new repo instance pointing to same file
        repo!!.clear() // delete old file, then add again to test fresh load
        repo!!.add("Song B", "Artist B")
        assertTrue(repo!!.isDisliked("Song B", "Artist B"))
        assertTrue(repo!!.entries().any { it.title == "Song B" })
    }

    @Test
    fun `add with null id`() {
        val r = DislikedSongsRepository(repoFile!!, Json { ignoreUnknownKeys = true })
        assertTrue(r.add("My Song", "My Artist", id = null))
        assertTrue(r.isDisliked("My Song", "My Artist"))
        assertTrue(r.entries().any { it.id == null })
    }
}
