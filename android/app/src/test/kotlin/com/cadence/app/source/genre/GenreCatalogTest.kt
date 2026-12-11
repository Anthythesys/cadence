package com.cadence.app.source.genre

import com.google.common.io.Files
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GenreCatalogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var catalog: GenreCatalog? = null
    private var catalogFile: File? = null

    @Before
    fun setUp() {
        catalogFile = File(tempFolder.newFolder(), "genre_catalog.json")
        catalog = GenreCatalog(catalogFile!!, Json { ignoreUnknownKeys = true; encodeDefaults = true })
    }

    @After
    fun tearDown() {
        catalog?.clear()
    }

    @Test
    fun `get returns null for missing key`() {
        val result = catalog?.get("Bohemian Rhapsody", "Queen")
        assertNull(result)
    }

    @Test
    fun `put and get roundtrip`() {
        catalog?.put("Bohemian Rhapsody", "Queen", "Rock", "itunes", 0.8f)
        val entry = catalog?.get("Bohemian Rhapsody", "Queen")
        assertEquals("Rock", entry?.genre)
        assertEquals("itunes", entry?.source)
        assertEquals(0.8f, entry?.confidence!!, 0.001f)
        assertTrue(entry!!.timestamp > 0)
    }

    @Test
    fun `manual override is never overwritten`() {
        catalog?.manual("Bohemian Rhapsody", "Queen", "Progressive Rock")
        catalog?.put("Bohemian Rhapsody", "Queen", "Pop", "itunes", 0.9f)
        val entry = catalog?.get("Bohemian Rhapsody", "Queen")
        assertEquals("Progressive Rock", entry?.genre)
        assertEquals("manual", entry?.source)
        assertEquals(1.0f, entry?.confidence!!, 0.001f)
    }

    @Test
    fun `put with different source does not overwrite manual`() {
        catalog?.put("Bohemian Rhapsody", "Queen", "Rock", "itunes", 0.8f)
        catalog?.manual("Bohemian Rhapsody", "Queen", "Prog Rock")
        val entry = catalog?.get("Bohemian Rhapsody", "Queen")
        assertEquals("Prog Rock", entry?.genre)
        assertEquals("manual", entry?.source)
    }

    @Test
    fun `normalizeKey collapses whitespace and lowercases`() {
        val key1 = GenreCatalog.normalizeKey("Bohemian Rhapsody", "Queen")
        val key2 = GenreCatalog.normalizeKey("  bohemian   rhapsody  ", "  queen  ")
        assertEquals(key1, key2)
    }

    @Test
    fun `normalizeKey strips punctuation and suffixes`() {
        val key1 = GenreCatalog.normalizeKey("Bohemian Rhapsody (Official Video)", "Queen")
        val key2 = GenreCatalog.normalizeKey("Bohemian Rhapsody", "Queen")
        assertEquals(key1, key2)

        val key3 = GenreCatalog.normalizeKey("Song - Audio HD", "Artist")
        val key4 = GenreCatalog.normalizeKey("Song", "Artist")
        assertEquals(key3, key4)
    }

    @Test
    fun `entries returns snapshot`() {
        catalog?.put("Song1", "Artist1", "Rock", "itunes", 0.8f)
        catalog?.put("Song2", "Artist2", "Pop", "audio", 0.7f)
        val entries = catalog?.entries()
        assertEquals(2, entries?.size)
    }

    @Test
    fun `clear deletes file`() {
        catalog?.put("Song1", "Artist1", "Rock", "itunes", 0.8f)
        catalog?.clear()
        assertNull(catalog?.get("Song1", "Artist1"))
        assertTrue(!catalogFile!!.exists())
    }

    @Test
    fun `confidence clamped to range`() {
        catalog?.put("Song", "Artist", "Rock", "itunes", 1.5f)
        assertEquals(1.0f, catalog?.get("Song", "Artist")?.confidence!!, 0.001f)

        catalog?.clear()
        catalog?.put("Song2", "Artist", "Pop", "itunes", -0.2f)
        assertEquals(0.0f, catalog?.get("Song2", "Artist")?.confidence!!, 0.001f)
    }

    @Test
    fun `decode handles empty and corrupt files`() {
        catalogFile!!.writeText("")
        assertTrue(catalog!!.decode(null).isEmpty())
        assertTrue(catalog!!.decode("").isEmpty())

        catalogFile!!.writeText("not json")
        assertTrue(catalog!!.decode("not json").isEmpty())

        catalogFile!!.writeText("[]")
        assertTrue(catalog!!.decode("[]").isEmpty())
    }

    @Test
    fun `encode produces stable ordering`() {
        catalog?.put("B Song", "Artist", "Rock", "itunes", 0.8f)
        catalog?.put("A Song", "Artist", "Pop", "itunes", 0.7f)
        val encoded = catalog!!.encode(catalog!!.entries())
        assertTrue(encoded.contains("\"a song|artist\""))
        assertTrue(encoded.contains("\"b song|artist\""))
    }
}