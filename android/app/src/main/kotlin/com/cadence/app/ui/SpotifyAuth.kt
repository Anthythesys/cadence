package com.cadence.app.ui

import android.net.Uri
import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

object SpotifyAuth {
    const val SPOTIFY_REDIRECT_URI = "cadence://spotify-callback"

    /**
     * Baked-in Spotify app (public value, shipped inside the APK). Users can
     * override it in Settings, but the default means the connect flow needs
     * zero user configuration: tap Connect, log in in the in-app window, done.
     */
    const val DEFAULT_CLIENT_ID = "83d1024afe264fca8c156da38e778c3b"

    /** The client id actually in use: user override from settings, else [DEFAULT_CLIENT_ID]. */
    fun effectiveClientId(settings: AppSettings): String =
        settings.spotifyClientId.ifBlank { DEFAULT_CLIENT_ID }

    /** Spotify access tokens live exactly one hour; refresh 5 minutes early. */
    private val TOKEN_TTL_MS = TimeUnit.HOURS.toMillis(1) - TimeUnit.MINUTES.toMillis(5)

    /** True when [settings] has a token that is fresh enough to use as-is. */
    fun tokenIsFresh(settings: AppSettings): Boolean =
        settings.spotifyAccessToken.isNotBlank() &&
            settings.spotifyTokenObtainedAt > 0 &&
            System.currentTimeMillis() - settings.spotifyTokenObtainedAt < TOKEN_TTL_MS

    /**
     * Returns a usable access token, refreshing via the PKCE refresh token when the
     * stored access token is missing or older than [TOKEN_TTL_MS]. The renewed token
     * is persisted to [prefs] immediately. Returns null when no client id / refresh
     * token is on file or the refresh grant fails.
     */
    fun ensureAccessToken(prefs: android.content.SharedPreferences): String? {
        var settings = SettingsStore.load(prefs)
        if (tokenIsFresh(settings)) return settings.spotifyAccessToken
        val refreshToken = settings.spotifyRefreshToken
        if (refreshToken.isBlank()) return null
        return try {
            val body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", effectiveClientId(settings))
                .build()
            val request = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(body)
                .build()
            OkHttpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val token = JSONObject(response.body.string().orEmpty()).getString("access_token")
                val updated = settings.copy(
                    spotifyAccessToken = token,
                    spotifyTokenObtainedAt = System.currentTimeMillis()
                )
                SettingsStore.save(prefs.edit(), updated)
                token
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Exchanges an authorization-code callback token for access/refresh tokens and
     * persists them to [prefs]. Returns true on success. Runs on the calling thread.
     * Uses the user's override client id when present, else the baked-in default.
     */
    fun storeCodeExchange(
        prefs: android.content.SharedPreferences,
        code: String,
        codeVerifier: String
    ): Boolean {
        val settings = SettingsStore.load(prefs)
        return try {
            val body = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", SPOTIFY_REDIRECT_URI)
                .add("client_id", effectiveClientId(settings))
                .add("code_verifier", codeVerifier)
                .build()
            val request = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(body)
                .build()
            OkHttpClient().newCall(request).execute().use { response ->
                val body = response.body.string().orEmpty()
                if (!response.isSuccessful) {
                    android.util.Log.e(
                        "SpotifyAuth",
                        "code exchange HTTP ${response.code}: ${body.take(200)}"
                    )
                    return false
                }
                val json = JSONObject(body)
                val access = json.getString("access_token")
                val hadRefresh = json.has("refresh_token")
                val refresh = if (hadRefresh) json.getString("refresh_token") else settings.spotifyRefreshToken
                val now = System.currentTimeMillis()
                SettingsStore.save(
                    prefs.edit(),
                    settings.copy(
                        spotifyAccessToken = access,
                        spotifyRefreshToken = refresh,
                        spotifyTokenObtainedAt = now
                    )
                )
                android.util.Log.i(
                    "SpotifyAuth",
                    "code exchange ok: access=${access.length}c refresh_returned=$hadRefresh refresh_stored=${refresh.isNotBlank()}"
                )
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    // ── PKCE helpers (shared by the in-app WebView dialog and the browser fallback) ──

    /** One pending PKCE login attempt; state/verifier are persisted so the callback can verify them. */
    data class PendingOAuth(val state: String, val codeVerifier: String)

    /** Generates + persists a fresh PKCE state/verifier pair (same prefs keys as MainActivity). */
    fun newPendingOAuth(prefs: android.content.SharedPreferences): PendingOAuth {
        val random = Random()
        val state = (0..15).map { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
        val verifierBytes = ByteArray(64)
        random.nextBytes(verifierBytes)
        val codeVerifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        prefs.edit()
            .putString("spotify_oauth_state", state)
            .putString("spotify_oauth_verifier", codeVerifier)
            .apply()
        return PendingOAuth(state, codeVerifier)
    }

    /** S256 code challenge for a PKCE verifier (base64url, no padding). */
    fun codeChallengeFor(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    /** The Spotify authorize URL for an in-app or browser PKCE login. */
    fun buildAuthorizeUrl(clientId: String, pending: PendingOAuth): String = buildString {
        append("https://accounts.spotify.com/authorize?response_type=code")
        append("&client_id=").append(Uri.encode(clientId))
        append("&redirect_uri=").append(Uri.encode(SPOTIFY_REDIRECT_URI))
        append("&state=").append(Uri.encode(pending.state))
        append("&scope=user-library-read%20playlist-read-private%20playlist-read-collaborative")
        append("&code_challenge=").append(Uri.encode(codeChallengeFor(pending.codeVerifier)))
        append("&code_challenge_method=S256")
    }
}
