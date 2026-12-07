package com.cadence.app.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the playlist-browse parser used by
 * [YouTubeSearch.browsePlaylist].
 */
class PlaylistParserTest {

    @Test
    fun parsePlaylistResponse_extractsTracksFromShelf() {
        val payload = """
            {
              "contents": {
                "musicPlaylistShelfRenderer": {
                  "contents": [
                    {
                      "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "dQw4w9WgXcQ" },
                        "flexColumns": [
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "First Track" } ] }
                            }
                          },
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Some Artist" } ] }
                            }
                          }
                        ]
                      }
                    },
                    {
                      "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "9bZkp7q19f0" },
                        "flexColumns": [
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Second Track" } ] }
                            }
                          },
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Other Artist" } ] }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val hits = YouTubeSearch.parsePlaylistResponse(payload)

        assertEquals(2, hits.size)
        assertEquals("dQw4w9WgXcQ", hits[0].id)
        assertEquals("First Track", hits[0].title)
        assertEquals("Some Artist", hits[0].artist)
        assertEquals("9bZkp7q19f0", hits[1].id)
        assertEquals("Second Track", hits[1].title)
    }

    @Test
    fun parsePlaylistResponse_dedupesAndFallsBackToGenericScan() {
        val payload = """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "musicResponsiveListItemRenderer": {
                        "navigationEndpoint": {
                          "watchEndpoint": { "videoId": "abcdefghijk" }
                        },
                        "flexColumns": [
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Only Track" } ] }
                            }
                          },
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Artist Name" } ] }
                            }
                          }
                        ]
                      }
                    },
                    {
                      "musicResponsiveListItemRenderer": {
                        "navigationEndpoint": {
                          "watchEndpoint": { "videoId": "abcdefghijk" }
                        },
                        "flexColumns": [
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Only Track" } ] }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val hits = YouTubeSearch.parsePlaylistResponse(payload)

        assertEquals(1, hits.size)
        assertEquals("abcdefghijk", hits[0].id)
        assertEquals("Only Track", hits[0].title)
    }

    @Test
    fun parsePlaylistResponse_malformedInputYieldsEmptyList() {
        assertTrue(YouTubeSearch.parsePlaylistResponse("not json at all").isEmpty())
        assertTrue(YouTubeSearch.parsePlaylistResponse("{}").isEmpty())
    }
}
