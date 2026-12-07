package com.cadence.app.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser-only tests for [YouTubeSearch]: they run against synthetic InnerTube
 * WEB_REMIX payloads, so no network, Ktor client or Android framework is needed.
 */
class SearchParserTest {

    private fun json(text: String) = Json { ignoreUnknownKeys = true }.parseToJsonElement(text).jsonObject

    /** Verify that playlistId extractor finds browseId/playlistId fields without a videoId. */
    @Test
    fun playlistId_extracts_browseId_from_navigationEndpoint_browseEndpoint_browseId() {
        val playlist = """
        {
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "PL_rO1-7Ml9F7kK3zN8mX7y5W"
            }
          },
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Chill Mix"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Playlist • Chill Vibes"}]}}}
          ]
        }
        """.trimIndent()
        val hit = YouTubeSearch.toHit(json(playlist))
        assertEquals("PL_rO1-7Ml9F7kK3zN8mX7y5W", hit?.id)
        assertEquals("Playlist", hit?.type)
    }

    @Test
    fun playlistId_extracts_playlistId_from_renderer_field() {
        val playlist = """
        {
          "playlistId": "UU8pX7kK3zN8mX7y5W",
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Lofi Beats"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Playlist • Lofi Girl"}]}}}
          ]
        }
        """.trimIndent()
        val hit = YouTubeSearch.toHit(json(playlist))
        assertEquals("UU8pX7kK3zN8mX7y5W", hit?.id)
        assertEquals("Playlist", hit?.type)
    }

    @Test
    fun playlistId_extracts_long_browseId() {
        val playlist = """
        {
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "VLRwO1-7Ml9F7kK3zN8mX7y5W0a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r8s9t0u1v2w3x4y5z"
            }
          },
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Deep Focus"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Playlist • Focus"}]}}}
          ]
        }
        """.trimIndent()
        val hit = YouTubeSearch.toHit(json(playlist))
        assertEquals("VLRwO1-7Ml9F7kK3zN8mX7y5W0a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r8s9t0u1v2w3x4y5z", hit?.id)
        assertEquals("Playlist", hit?.type)
    }

    @Test
    fun playlistId_returns_null_when_neither_browseId_nor_playlistId_is_valid() {
        val invalid = """
        {
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Invalid"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "No ID"}]}}}
          ]
        }
        """.trimIndent()
        assertTrue(YouTubeSearch.toHit(json(invalid)) == null)
    }

    @Test
    fun videoId_takes_precedence_over_playlistId() {
        val mixed = """
        {
          "playlistId": "UU8pX7kK3zN8mX7y5W",
          "playlistItemData": {"videoId": "aaaaaaaaaaa"},
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "PL_rO1-7Ml9F7kK3zN8mX7y5W"
            }
          },
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Video with Playlist ID"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
          ]
        }
        """.trimIndent()
        val hit = YouTubeSearch.toHit(json(mixed))
        assertEquals("aaaaaaaaaaa", hit?.id)
        assertEquals("Song", hit?.type)
    }

    /** Two rows under the real `tabbedSearchResultsRenderer` nesting. */
    private val fixture = """
    {
      "responseContext": {"serviceTrackingParams": []},
      "contents": {
        "tabbedSearchResultsRenderer": {
          "tabs": [
            {
              "tabTitle": {"runs": [{"text": "Songs"}]},
              "selected": true,
              "tabContent": {
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicShelfRenderer": {
                            "title": {"runs": [{"text": "Songs"}]},
                            "contents": [
                              {
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": {"videoId": "aaaaaaaaaaa"},
                                  "flexColumns": [
                                    {"musicResponsiveListItemFlexColumnRenderer": {
                                      "text": {"runs": [{"text": "Song One"}]}
                                    }},
                                    {"musicResponsiveListItemFlexColumnRenderer": {
                                      "text": {"runs": [
                                        {"text": "Artist One"},
                                        {"text": " · "},
                                        {"text": "Album One"}
                                      ]}
                                    }}
                                  ],
                                  "navigationEndpoint": {"watchEndpoint": {"videoId": "aaaaaaaaaaa"}},
                                   "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [
                                     {"url": "http://img/one_1.jpg", "width": 90, "height": 90},
                                     {"url": "http://img/one_6.jpg", "width": 544, "height": 544}
                                   ]}}}
                                }
                              },
                              {
                                "musicResponsiveListItemRenderer": {
                                  "flexColumns": [
                                    {"musicResponsiveListItemFlexColumnRenderer": {
                                      "text": {"runs": [
                                        {"text": "Song Two", "navigationEndpoint": {
                                          "watchEndpoint": {"videoId": "b-bbbbbbbbb"}
                                        }}
                                      ]}
                                    }},
                                    {"musicResponsiveListItemFlexColumnRenderer": {
                                      "text": {"runs": [
                                        {"text": "Artist Two • feat. Guest"},
                                        {"text": " • Album Two"}
                                      ]}
                                    }}
                                  ]
                                }
                              },
                              {
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": {"videoId": "not-a-valid-id"},
                                  "flexColumns": [
                                    {"musicResponsiveListItemFlexColumnRenderer": {
                                      "text": {"runs": [{"text": "Skipped"}]}
                                    }}
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
          ]
        }
      }
    }
    """.trimIndent()

    @Test
    fun `extracts id title and artist from at least two results`() {
        val hits = YouTubeSearch.parseSearchResponse(json(fixture))

        assertEquals(2, hits.size)
        assertEquals(
            listOf(
                SearchHit("aaaaaaaaaaa", "Song One", "Artist One", thumbnailUrl = "http://img/one_6.jpg"),
                SearchHit("b-bbbbbbbbb", "Song Two", "Artist Two")
            ),
            hits
        )
    }

    @Test
    fun `videoId falls back to the run navigation endpoint`() {
        val hits = YouTubeSearch.parseSearchResponse(json(fixture))
        assertEquals("b-bbbbbbbbb", hits[1].id)
    }

    @Test
    fun `parses the non-tabbed sectionListRenderer layout`() {
        val flat = """
        {"contents": {"sectionListRenderer": {"contents": [
          {"musicShelfRenderer": {"contents": [
            {"musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "ccccccccccc"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Flat Title"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Flat Artist"}]}}}
              ]
            }}
          ]}}
        ]}}}
        """.trimIndent()
        assertEquals(
            listOf(SearchHit("ccccccccccc", "Flat Title", "Flat Artist")),
            YouTubeSearch.parseSearchResponse(json(flat))
        )
    }

    @Test
    fun `parses continuation payloads and recursive fallback layouts`() {
        val continuation = """
        {"continuationContents": {"musicShelfContinuation": {"contents": [
          {"musicResponsiveListItemRenderer": {
            "playlistItemData": {"videoId": "ddddddddddd"},
            "flexColumns": [
              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "More One"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "More Artist"}]}}}
            ]
          }}
        ]}}}
        """.trimIndent()
        assertEquals(1, YouTubeSearch.parseSearchResponse(json(continuation)).size)

        // Nesting unknown to every known layout: the bounded recursive scan finds it.
        val exotic = """
        {"someWrapper": {"deeper": {"musicResponsiveListItemRenderer": {
          "playlistItemData": {"videoId": "eeeeeeeeeee"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Deep"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Deep Artist"}]}}}
          ]
        }}}}
        """.trimIndent()
        assertEquals(
            listOf(SearchHit("eeeeeeeeeee", "Deep", "Deep Artist")),
            YouTubeSearch.parseSearchResponse(json(exotic))
        )
    }

    @Test
    fun `duplicate video ids are collapsed keeping first occurrence`() {
        val dup = """
        {"contents": {"sectionListRenderer": {"contents": [
          {"musicShelfRenderer": {"contents": [
            {"musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "fffffffffff"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "First"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
              ]
            }},
            {"musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "fffffffffff"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Second"}]}}}
              ]
            }}
          ]}}
        ]}}}
        """.trimIndent()
        val hits = YouTubeSearch.parseSearchResponse(json(dup))
        assertEquals(1, hits.size)
        assertEquals("First", hits[0].title)
    }

    @Test
    fun `malformed json text yields an empty list and never throws`() {
        assertTrue(YouTubeSearch.parseSearchText("{not json at all").isEmpty())
        assertTrue(YouTubeSearch.parseSearchText("").isEmpty())
        assertTrue(YouTubeSearch.parseSearchText("[]").isEmpty())
        assertTrue(YouTubeSearch.parseSearchText("{\"contents\": 42").isEmpty())
    }

    @Test
    fun `well-formed but unrelated json yields an empty list`() {
        assertTrue(YouTubeSearch.parseSearchResponse(json("""{"errors": ["no results"]}""")).isEmpty())
        assertTrue(YouTubeSearch.parseSearchResponse(json("""{"contents": {}}""")).isEmpty())
        assertTrue(YouTubeSearch.parseSearchResponse(null).isEmpty())
    }

    @Test
    fun `rows without a title or with a bad video id are dropped`() {
        val noTitle = """
        {"musicResponsiveListItemRenderer": {
          "playlistItemData": {"videoId": "ggggggggggg"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": []}}}
          ]
        }}
        """.trimIndent()
        assertTrue(YouTubeSearch.toHit(json(noTitle)) == null)

        val noId = """
        {"musicResponsiveListItemRenderer": {
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Orphan"}]}}}
          ]
        }}
        """.trimIndent()
        assertTrue(YouTubeSearch.toHit(json(noId)) == null)
    }

    @Test
    fun `artist separators are stripped and video ids validated`() {
        assertEquals("Cher", YouTubeSearch.artistText("Cher · Believe (Remastered)"))
        assertEquals("Artist", YouTubeSearch.artistText("Artist • feat. Guest"))
        assertEquals("A", YouTubeSearch.artistText("A - B"))
        assertTrue(YouTubeSearch.isValidVideoId("b-bbbbbbbbb"))
        assertTrue(!YouTubeSearch.isValidVideoId("short"))
        assertTrue(!YouTubeSearch.isValidVideoId("has spaces!!"))
    }

    @Test
    fun `hitType extracts the type token from raw text`() {
        assertEquals("Song", YouTubeSearch.hitType("Song • Artist One"))
        assertEquals("Video", YouTubeSearch.hitType("Video • Artist Two"))
        assertEquals("Playlist", YouTubeSearch.hitType("Playlist • Some Playlist"))
        assertEquals("Album", YouTubeSearch.hitType("Album • Artist Three"))
        assertEquals("Song", YouTubeSearch.hitType("Unknown • Artist")) // unrecognised → default
    }

    @Test
    fun `artistForTyped strips the type token and returns the artist`() {
        assertEquals("Artist One", YouTubeSearch.artistForTyped("Song • Artist One"))
        assertEquals("Artist Two", YouTubeSearch.artistForTyped("Video • Artist Two • Extra"))
        assertEquals("Some Artist", YouTubeSearch.artistForTyped("Playlist • Some Artist"))
        assertEquals("Artist Three", YouTubeSearch.artistForTyped("Album • Artist Three"))
        // No type token: artistText is applied as-is
        assertEquals("Cher", YouTubeSearch.artistForTyped("Cher · Believe (Remastered)"))
    }

    @Test
    fun `thumbnail url uses the largest rendition and is null when absent`() {
        // Inner `musicResponsiveListItemRenderer` objects (as [YouTubeSearch.toHit] consumes).
        val withThumb = """
        {
          "playlistItemData": {"videoId": "thm1thm1thm"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "T"}]}}}
          ],
          "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [
            {"url": "http://img/s.jpg", "width": 90, "height": 90},
            {"url": "http://img/m.jpg", "width": 256, "height": 256},
            {"url": "http://img/l.jpg", "width": 1024, "height": 1024}
          ]}}}
        }
        """.trimIndent()
        val hit = YouTubeSearch.toHit(json(withThumb))
        assertEquals("thm1thm1thm", hit?.id)
        assertEquals("http://img/l.jpg", hit?.thumbnailUrl)

        val noThumb = """
        {
          "playlistItemData": {"videoId": "thm2thm2thm"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "N"}]}}}
          ]
        }
        """.trimIndent()
        assertEquals(null, YouTubeSearch.toHit(json(noThumb))?.thumbnailUrl)

        val emptyThumbs = """
        {
          "playlistItemData": {"videoId": "thm3thm3thm"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "E"}]}}}
          ],
          "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": []}}}
        }
        """.trimIndent()
        assertEquals(null, YouTubeSearch.toHit(json(emptyThumbs))?.thumbnailUrl)
    }
}
