package com.cadence.app.data

import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchHistoryRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var repo: SearchHistoryRepository? = null
    private var repoFile: File? = null

    @Before
    fun setUp() {
        repoFile = File(tempFolder.newFolder(), "search_history.json")
        repo = SearchHistoryRepository(repoFile!!, Json { ignoreUnknownKeys = true })
    }

    @After
    fun tearDown() {
        repo?.clear()
    }

    @Test
    fun `entries empty initially`() {
        assertTrue(repo!!.entries().isEmpty())
    }

    @Test
    fun `add records query and roundtrips`() {
        repo!!.add("Bohemian Rhapsody")
        val entries = repo!!.entries()
        assertEquals(1, entries.size)
        assertEquals("Bohemian Rhapsody", entries.first().query)
    }

    @Test
    fun `add ignores blank queries`() {
        repo!!.add("   ")
        assertTrue(repo!!.entries().isEmpty())
    }

    @Test
    fun `add deduplicates case and whitespace and moves to front`() {
        repo!!.add("rock")
        repo!!.add("jazz")
        repo!!.add("  ROCK  ") // same normalized key, newest display form wins
        val entries = repo!!.entries()
        assertEquals(2, entries.size)
        assertEquals("ROCK", entries.first().query)
        assertEquals("jazz", entries[1].query)
    }

    @Test
    fun `remove deletes a query`() {
        repo!!.add("rock")
        repo!!.add("jazz")
        repo!!.remove("ROCK")
        val entries = repo!!.entries()
        assertEquals(1, entries.size)
        assertEquals("jazz", entries.first().query)
    }

    @Test
    fun `clear drops every query`() {
        repo!!.add("rock")
        repo!!.add("jazz")
        repo!!.clear()
        assertTrue(repo!!.entries().isEmpty())
    }

    @Test
    fun `entries capped at max`() {
        repeat(SearchHistoryRepository.MAX_ENTRIES + 5) { repo!!.add("query $it") }
        assertEquals(SearchHistoryRepository.MAX_ENTRIES, repo!!.entries().size)
    }

    @Test
    fun `persists across instances`() {
        repo!!.add("Daft Punk")
        val fresh = SearchHistoryRepository(repoFile!!, Json { ignoreUnknownKeys = true })
        assertEquals("Daft Punk", fresh.entries().first().query)
    }

    @Test
    fun `decode tolerates bare array and malformed text`() {
        assertTrue(repo!!.decode("[{\"query\":\"rock\",\"timestamp\":1}]").size == 1)
        assertTrue(repo!!.decode("not json").isEmpty())
        assertTrue(repo!!.decode(null).isEmpty())
    }

    @Test
    fun `normalizeKey collapses case and whitespace`() {
        assertEquals("rock music", SearchHistoryRepository.normalizeKey("  Rock  Music  "))
    }
}
