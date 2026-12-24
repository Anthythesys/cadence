package com.cadence.app.ui

import com.cadence.app.config.AppSettings
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pure-logic tests for [SpotifyAuth] helpers that do not need Android or network. */
class SpotifyAuthTest {

    @Test
    fun `code challenge is SHA-256 of the raw verifier per S256`() {
        // S256 = BASE64URL( SHA256( ASCII(code_verifier) ) ) — RFC 7636 §4.2.
        val verifier = "dBjftYE8RgZbKMCj8pW8N0NEoSC0stq7hNc12V5u3zA"
        assertEquals("5GaojuJk9YcnRUX54VSDxxdMoETLr38l0MjmGcYgnTo", SpotifyAuth.codeChallengeFor(verifier))
    }

    @Test
    fun `code challenge is base64url without padding`() {
        val challenge = SpotifyAuth.codeChallengeFor("any-verifier")
        assertEquals(43, challenge.length, "S256 of a 64-byte verifier is always 43 base64url chars")
        assertTrue(challenge.none { it == '=' }, "no padding characters")
    }

    @Test
    fun `effectiveClientId falls back to the baked-in default when the user left it blank`() {
        val settings = AppSettings(spotifyClientId = "")
        assertEquals(SpotifyAuth.DEFAULT_CLIENT_ID, SpotifyAuth.effectiveClientId(settings))
        // A non-blank user value wins.
        assertEquals(
            "user-override",
            SpotifyAuth.effectiveClientId(AppSettings(spotifyClientId = "user-override"))
        )
    }

    @Test
    fun `token freshness requires a timestamp`() {
        // Legacy settings (obtainedAt = 0) are never "fresh", even with a token,
        // so a refresh is attempted first.
        val legacy = AppSettings(spotifyAccessToken = "abc", spotifyTokenObtainedAt = 0)
        assertEquals(false, SpotifyAuth.tokenIsFresh(legacy))
        val fresh = AppSettings(
            spotifyAccessToken = "abc",
            spotifyTokenObtainedAt = System.currentTimeMillis()
        )
        assertEquals(true, SpotifyAuth.tokenIsFresh(fresh))
    }
}
