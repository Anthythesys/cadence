package com.cadence.app.data

import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pure JVM tests for [PlaylistRepository]: each method gets a fresh, unique temp dir
 * (JUnit4 instantiates the class per test), so no network or Android is required.
 */
class PlaylistRepositoryTest {

    private val tmpDir = File(System.getProperty("java.io.tmpdir"), "cadence_p${System.nanoTime()}")
    private fun json(): Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun repo(): PlaylistRepository = PlaylistRepository(tmpDir, json())

    private fun song(id: String = "s1", title: String = "T", artist: String = "A") =
        PlaylistSong(id = id, title = title, artist = artist)

    @Test
    fun `create persists a playlist with id and timestamps`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("Chill", listOf(song("a"), song("b")))

        assertNotNull(p.id)
        val loaded = repo.load()
        assertEquals(1, loaded.size)
        val saved = loaded.single()
        assertEquals(p.id, saved.id)
        assertEquals("Chill", saved.name)
        assertEquals(listOf("a", "b"), saved.songs.map { it.id })
        assertTrue(saved.createdAt > 0L)
        assertTrue(saved.updatedAt >= saved.createdAt)
        assertFalse(saved.isOffline)
    }

    @Test
    fun `create dedupes songs by id keeping the first`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("Dup", listOf(song("x"), song("x", "T2", "A2"), song("y")))

        assertEquals(listOf("x", "y"), p.songs.map { it.id })
        assertEquals("T", p.songs.first { it.id == "x" }.title, "first occurrence wins")
    }

    @Test
    fun `rename updates name and bumps updatedAt`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("Old")
        repo.rename(p.id, "New")

        val loaded = repo.load().single()
        assertEquals("New", loaded.name)
        assertEquals(p.id, loaded.id)
        assertTrue(loaded.updatedAt >= p.updatedAt)
    }

    @Test
    fun `addSong replaces an existing id and appends a new one`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("L", listOf(song("a")))
        repo.addSong(p.id, song("b"))
        repo.addSong(p.id, song("a", "Replaced", "A"))

        val songs = repo.load().single().songs
        assertEquals(listOf("a", "b"), songs.map { it.id }, "no duplicate ids; a replaced in place")
        assertEquals("Replaced", songs.first { it.id == "a" }.title)
    }

    @Test
    fun `removeSong deletes the song by id`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("L", listOf(song("a"), song("b")))
        repo.removeSong(p.id, "a")

        assertEquals(listOf("b"), repo.load().single().songs.map { it.id })
    }

    @Test
    fun `delete removes only the target playlist`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p1 = repo.create("One")
        repo.create("Two")
        assertEquals(2, repo.load().size)

        repo.delete(p1.id)
        val remaining = repo.load()
        assertEquals(1, remaining.size)
        assertTrue(remaining.none { it.id == p1.id })
    }

    @Test
    fun `export then import round-trips into a fresh store`() {
        tmpDir.mkdirs()
        val repo = repo()
        val p = repo.create("Chill", listOf(song("a"), song("b")))
        val exported = repo.exportJson()
        assertTrue(exported.contains(p.id))

        val otherDir = File(System.getProperty("java.io.tmpdir"), "cadence_p2${System.nanoTime()}")
        otherDir.mkdirs()
        val repo2 = PlaylistRepository(otherDir, json())
        val imported = repo2.importJson(exported)

        val round = imported.single()
        assertEquals(p.name, round.name)
        assertEquals(listOf("a", "b"), round.songs.map { it.id })
        assertEquals(repo.load(), repo2.load(), "stores agree after a round-trip")
    }

    @Test
    fun `import validates and dedupes songs by id`() {
        tmpDir.mkdirs()
        val repo = repo()
        repo.create("Seed", listOf(song("a")))

        val text = """
        [
          {"id":"p1","name":"Imported","songs":[{"id":"s1","title":"A","artist":"B"},{"id":"s1","title":"Dup","artist":"C"},{"id":"","title":"Blank","artist":"D"}],"createdAt":1,"updatedAt":1},
          {"id":"p1","name":"DupPlaylist","songs":[],"createdAt":2,"updatedAt":2}
        ]
        """.trimIndent()
        val result = repo.importJson(text)

        // duplicate playlist id p1 collapsed to one; blank song id dropped; s1 deduped
        val imported = result.single { it.id == "p1" }
        assertEquals(listOf("s1"), imported.songs.map { it.id })
        // the store now holds the seed + the imported p1
        val byId = repo.load().associateBy { it.id }
        assertEquals(2, byId.size)
        assertEquals(listOf("s1"), byId["p1"]!!.songs.map { it.id })
    }

    @Test
    fun `create with external id stores provenance and findByExternalId locates it`() {
        tmpDir.mkdirs()
        val repo = repo()
        val created = repo.create(
            name = "Indie Mix",
            songs = listOf(song("a"), song("a")),
            coverUri = "http://img",
            externalId = "PL123456"
        )

        assertEquals("PL123456", created.externalId)
        assertEquals("http://img", created.coverUri)
        assertEquals(1, created.songs.size)
        assertEquals(created.id, repo.findByExternalId("PL123456")?.id)
        assertEquals(null, repo.findByExternalId("PL_UNKNOWN"))
    }

    @Test
    fun `external id survives a reload from disk`() {
        tmpDir.mkdirs()
        val repo = repo()
        repo.create("Imported", listOf(song("a")), externalId = "PL999")

        val reloaded = repo().findByExternalId("PL999")
        assertEquals("Imported", reloaded?.name)
    }

    @Test
    fun `older playlists without external id still load`() {
        tmpDir.mkdirs()
        val repo = repo()
        repo.create("Legacy", listOf(song("a")))

        assertEquals("Legacy", repo.load().single().name)
        assertEquals(null, repo.load().single().externalId)
    }

    @Test
    fun `malformed import returns empty and leaves the store intact`() {
        tmpDir.mkdirs()
        val repo = repo()
        repo.create("Keep", listOf(song("a")))

        assertTrue(repo.importJson("not json at all").isEmpty())
        assertTrue(repo.importJson("{\"id\": 42}").isEmpty(), "a non-array payload is malformed for the list")

        assertEquals(1, repo.load().size, "store must be untouched by a bad import")
        assertEquals("Keep", repo.load().single().name)
    }
}
