package com.cadence.app.source.spotify

import com.cadence.app.source.spotify.SpotifyApi.Companion.json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [SpotifyApi] internal JSON parsing functions.
 * Verifies additive artistId field parsing without breaking existing behavior.
 */
class SpotifyTrackParsingTest {

    private val api = SpotifyApi()

    // ── parseLikedTracks ──

    @Test
    fun `parseLikedTracks extracts artistId when present in artists array`() {
        val jsonString = """
        {
          "items": [
            {
              "track": {
                "id": "track1",
                "name": "Test Track",
                "artists": [{ "id": "artist1", "name": "Test Artist" }],
                "album": { "images": [{ "url": "http://example.com/img.jpg" }] }
              }
            }
          ]
        }
        """.trimIndent()

        val tracks = api.parseLikedTracks(jsonString)

        assertEquals(1, tracks.size)
        assertEquals("track1", tracks[0].id)
        assertEquals("Test Track", tracks[0].title)
        assertEquals("Test Artist", tracks[0].artist)
        assertEquals("artist1", tracks[0].artistId)
        assertEquals("http://example.com/img.jpg", tracks[0].thumbnailUrl)
    }

    @Test
    fun `parseLikedTracks handles missing artistId gracefully (backward compat)`() {
        val jsonString = """
        {
          "items": [
            {
              "track": {
                "id": "track1",
                "name": "Test Track",
                "artists": [{ "name": "Test Artist" }],
                "album": { "images": [{ "url": "http://example.com/img.jpg" }] }
              }
            }
          ]
        }
        """.trimIndent()

        val tracks = api.parseLikedTracks(jsonString)

        assertEquals(1, tracks.size)
        assertEquals("track1", tracks[0].id)
        assertEquals("Test Artist", tracks[0].artist)
        assertNull(tracks[0].artistId)
    }

    @Test
    fun `parseLikedTracks handles empty artists array`() {
        val jsonString = """
        {
          "items": [
            {
              "track": {
                "id": "track1",
                "name": "Test Track",
                "artists": [],
                "album": { "images": [{ "url": "http://example.com/img.jpg" }] }
              }
            }
          ]
        }
        """.trimIndent()

        val tracks = api.parseLikedTracks(jsonString)

        assertEquals(1, tracks.size)
        assertEquals("Unknown", tracks[0].artist)
        assertNull(tracks[0].artistId)
    }

    @Test
    fun `parseLikedTracks returns empty list for malformed JSON`() {
        assertTrue(api.parseLikedTracks("not json").isEmpty())
        assertTrue(api.parseLikedTracks("{}").isEmpty())
        assertTrue(api.parseLikedTracks("""{"items": "not an array"}""").isEmpty())
    }

    // ── parsePlaylistTracks ──

    @Test
    fun `parsePlaylistTracks extracts artistId when present`() {
        val jsonString = """
        {
          "items": [
            {
              "id": "playlistTrack1",
              "name": "Playlist Track",
              "artists": [{ "id": "artist2", "name": "Playlist Artist" }],
              "album": { "images": [{ "url": "http://example.com/img2.jpg" }] }
            }
          ]
        }
        """.trimIndent()

        val tracks = api.parsePlaylistTracks(jsonString)

        assertEquals(1, tracks.size)
        assertEquals("playlistTrack1", tracks[0].id)
        assertEquals("Playlist Track", tracks[0].title)
        assertEquals("Playlist Artist", tracks[0].artist)
        assertEquals("artist2", tracks[0].artistId)
        assertEquals("http://example.com/img2.jpg", tracks[0].thumbnailUrl)
    }

    @Test
    fun `parsePlaylistTracks handles missing artistId (backward compat)`() {
        val jsonString = """
        {
          "items": [
            {
              "id": "playlistTrack1",
              "name": "Playlist Track",
              "artists": [{ "name": "Playlist Artist" }],
              "album": { "images": [{ "url": "http://example.com/img2.jpg" }] }
            }
          ]
        }
        """.trimIndent()

        val tracks = api.parsePlaylistTracks(jsonString)

        assertEquals(1, tracks.size)
        assertEquals("Playlist Artist", tracks[0].artist)
        assertNull(tracks[0].artistId)
    }

    @Test
    fun `parsePlaylistTracks returns empty list for malformed JSON`() {
        assertTrue(api.parsePlaylistTracks("not json").isEmpty())
        assertTrue(api.parsePlaylistTracks("{}").isEmpty())
    }

    // ── parseGenres (unchanged, but verify it still works) ──

    @Test
    fun `parseGenres extracts first genre per artist`() {
        val jsonString = """
        {
          "artists": [
            { "id": "artist1", "genres": ["pop", "dance-pop"] },
            { "id": "artist2", "genres": ["rock"] },
            { "id": "artist3", "genres": [] }
          ]
        }
        """.trimIndent()

        val genres = api.parseGenres(jsonString)

        assertEquals(2, genres.size)
        assertEquals("pop", genres["artist1"])
        assertEquals("rock", genres["artist2"])
        assertTrue(!genres.containsKey("artist3"))
    }

    @Test
    fun `parseGenres handles missing genres array`() {
        val jsonString = """
        {
          "artists": [
            { "id": "artist1" }
          ]
        }
        """.trimIndent()

        val genres = api.parseGenres(jsonString)

        assertTrue(genres.isEmpty())
    }
}