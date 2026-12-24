package com.cadence.app.data

import com.cadence.app.source.SearchHit
import com.cadence.app.source.spotify.SpotifyTrack
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.*

/** Unit tests for [PlaylistRepository.upsertSpotify] — re-sync must not duplicate. */
class SpotifyUpsertTest {

    private val tmpDir = File(System.getProperty("java.io.tmpdir"), "cadence_spotify_upsert_test_${System.nanoTime()}")
    private fun repo() = PlaylistRepository(tmpDir, Json { ignoreUnknownKeys = true; encodeDefaults = true })

    private fun track(id: String, artistId: String? = null) =
        SpotifyTrack(id, id, "Artist", null, artistId)

    @Test
    fun `upsert with unknown externalId creates the playlist`() {
        val r = repo()
        val created = r.upsertSpotify("My Mix", "spotify:PL1", tracks = listOf(track("a"), track("b")))
        assertEquals("spotify:PL1", created.externalId)
        assertEquals(2, created.songs.size)
        assertEquals(created.id, r.findByExternalId("spotify:PL1")?.id)
    }

    @Test
    fun `upsert with same externalId updates in place instead of duplicating`() {
        val r = repo()
        r.upsertSpotify("My Mix", "spotify:PL1", tracks = listOf(track("a")))
        val before = r.load()
        val updated = r.upsertSpotify(
            name = "My Mix v2",
            externalId = "spotify:PL1",
            tracks = listOf(track("b"), track("c")),
            artistGenres = emptyMap()
        )
        val after = r.load()
        // No new playlist: count unchanged, external id still unique.
        assertEquals(before.size, after.size)
        assertEquals(1, after.count { it.externalId == "spotify:PL1" })
        // Same local playlist object id was updated, with new name/songs.
        assertEquals(before.single { it.externalId == "spotify:PL1" }.id, updated.id)
        assertEquals("My Mix v2", updated.name)
        assertEquals(listOf("b", "c"), updated.songs.map { it.id })
        // updatedAt advanced.
        assertTrue(updated.updatedAt >= before.single { it.externalId == "spotify:PL1" }.updatedAt)
    }

    @Test
    fun `upsert maps genres from artistId through artistGenres`() {
        val r = repo()
        val created = r.upsertSpotify(
            name = "Rock",
            externalId = "spotify:PL2",
            tracks = listOf(track("x", artistId = "artist42"), track("y")),
            artistGenres = mapOf("artist42" to "rock")
        )
        assertEquals("rock", created.songs.single { it.id == "x" }.genre)
        assertNull(created.songs.single { it.id == "y" }.genre)
        // Songs are local spotify-source songs, not raw ids.
        assertEquals("spotify", created.songs.single { it.id == "x" }.source)
    }

    @Test
    fun `upsert without externalId always creates a fresh playlist`() {
        val r = repo()
        val a = r.upsertSpotify("No Id", null, tracks = listOf(track("a")))
        val b = r.upsertSpotify("No Id", null, tracks = listOf(track("b")))
        assertNotEquals(a.id, b.id)
    }

    @Test
    fun `importSpotify still works and delegates without externalId`() {
        val r = repo()
        val p = r.importSpotify("Legacy Import", tracks = emptyList())
        assertEquals("Legacy Import", p.name)
        assertNull(p.externalId)
    }

    @Test
    fun `upsert is durable across repository reload`() {
        val first = repo()
        first.upsertSpotify("Mix", "spotify:PL9", tracks = listOf(track("a")))
        // Simulates a process restart: fresh repository over the same file.
        val reloaded = repo()
        assertEquals(1, reloaded.findByExternalId("spotify:PL9")?.songs?.size)
    }

    // Resolver persistence lives in its own test file.
}

/** SpotifyTrackResolver persistent cache: misses search, hits do not. */
class SpotifyTrackResolverCacheTest {

    private val tmpDir = File(System.getProperty("java.io.tmpdir"), "cadence_resolver_cache_test_${System.nanoTime()}")
    private val cacheFile = File(tmpDir, "cache.json")

    /** Fake search that counts calls and returns one valid song hit. */
    private class CountingSearch : (suspend (String) -> List<SearchHit>) {
        var calls = 0
        override suspend fun invoke(query: String): List<SearchHit> {
            calls++
            return listOf(SearchHit("abcdefghijk", "Hit Title", "Hit Artist", null, "Song", 210_000))
        }
    }

    @Test
    fun `second resolver instance reuses the persisted video id without re-searching`() = runTest {
        val search = CountingSearch()
        val first = com.cadence.app.source.SpotifyTrackResolver(search, cacheFile)
        val id1 = first.resolveVideoId("Some Song", "Some Artist")
        assertNotNull(id1)
        assertEquals(1, search.calls)
        assertTrue(cacheFile.exists(), "cache file should be written after a positive resolve")

        // Fresh instance (same as a cold app start): must hit the file, not YouTube.
        val second = com.cadence.app.source.SpotifyTrackResolver(search, cacheFile)
        val id2 = second.resolveVideoId("Some Song", "Some Artist")
        assertEquals(id1, id2)
        assertEquals(1, search.calls, "persisted match must not trigger another search")
    }

    @Test
    fun `corrupt cache file is ignored and search still works`() = runTest {
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeText("this is {not json")
        val search = CountingSearch()
        val resolver = com.cadence.app.source.SpotifyTrackResolver(search, cacheFile)
        assertNotNull(resolver.resolveVideoId("Other Song", "Other Artist"))
        assertEquals(1, search.calls)
        // After the successful resolve the corrupt file was overwritten with valid JSON.
        val reloaded = com.cadence.app.source.SpotifyTrackResolver(search, cacheFile)
        reloaded.resolveVideoId("Other Song", "Other Artist")
        assertEquals(1, search.calls, "rewritten cache must be readable")
    }

    @Test
    fun `null cacheFile keeps the resolver functional`() = runTest {
        val search = CountingSearch()
        val resolver = com.cadence.app.source.SpotifyTrackResolver(search, null)
        assertNotNull(resolver.resolveVideoId("A", "B"))
        assertNotNull(resolver.resolveVideoId("A", "B")) // in-memory positive cache still works
        assertEquals(1, search.calls)
    }
}
