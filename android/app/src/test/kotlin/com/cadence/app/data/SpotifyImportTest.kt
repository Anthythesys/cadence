package com.cadence.app.data

import com.cadence.app.source.spotify.SpotifyTrack
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import java.io.File

/**
 * Unit tests for [PlaylistRepository.spotifySongsToLocal] — pure mapping logic,
 * no network or Android required.
 */
class SpotifyImportTest {

    private val tmpDir = File(System.getProperty("java.io.tmpdir"), "cadence_spotify_import_test_${System.nanoTime()}")
    private fun repo(): PlaylistRepository = PlaylistRepository(tmpDir, Json { ignoreUnknownKeys = true; encodeDefaults = true })

    private fun track(
        id: String = "t1",
        title: String = "Song",
        artist: String = "Artist",
        thumbnailUrl: String? = "https://example.com/art.jpg",
        artistId: String? = null
    ): SpotifyTrack = SpotifyTrack(id, title, artist, thumbnailUrl, artistId)

    @Test
    fun `maps track fields and sets source to spotify`() {
        val tracks = listOf(track("s1", "Title", "Artist", "https://img.jpg"))
        val result = repo().spotifySongsToLocal(tracks, emptyMap())

        assertEquals(1, result.size)
        val song = result.single()
        assertEquals("s1", song.id)
        assertEquals("Title", song.title)
        assertEquals("Artist", song.artist)
        assertEquals("https://img.jpg", song.thumbnailUrl)
        assertEquals(0, song.durationMs)
        assertNull(song.localUri)
        assertEquals("spotify", song.source)
    }

    @Test
    fun `genre is null when artistGenres map is empty`() {
        val tracks = listOf(track("s1", "Title", "Artist"))
        val result = repo().spotifySongsToLocal(tracks, emptyMap())

        assertNull(result.single().genre)
    }

    @Test
    fun `genre is mapped from artistId when artistGenres provides it`() {
        // SpotifyTrack carries artistId; when a matching entry exists in artistGenres,
        // the song is tagged with that genre so recommendations/sorting can use it.
        val tracks = listOf(track("s1", "Title", "Artist", "https://img.jpg", artistId = "someArtistId"))
        val artistGenres = mapOf("someArtistId" to "pop")
        val result = repo().spotifySongsToLocal(tracks, artistGenres)

        assertEquals("pop", result.single().genre)
    }

    @Test
    fun `genre is null when artistId has no entry in artistGenres`() {
        val tracks = listOf(track("s1", "Title", "Artist", "https://img.jpg", artistId = "missingId"))
        val result = repo().spotifySongsToLocal(tracks, mapOf("otherId" to "rock"))

        assertNull(result.single().genre, "no genre entry for the track's artistId")
    }

    @Test
    fun `multiple tracks are mapped independently`() {
        val tracks = listOf(
            track("t1", "One", "Artist A"),
            track("t2", "Two", "Artist B"),
            track("t3", "Three", "Artist C")
        )
        val result = repo().spotifySongsToLocal(tracks, emptyMap())

        assertEquals(3, result.size)
        assertEquals(listOf("t1", "t2", "t3"), result.map { it.id })
    }

    @Test
    fun `handles null thumbnailUrl gracefully`() {
        val tracks = listOf(track("t1", "Title", "Artist", null))
        val result = repo().spotifySongsToLocal(tracks, emptyMap())

        assertNull(result.single().thumbnailUrl)
    }
}