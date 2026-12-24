package com.cadence.app.ui

import com.cadence.app.config.AppSettings
import com.cadence.app.config.SettingsStore
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

object SpotifyAuth {
    const val SPOTIFY_REDIRECT_URI = "cadence://spotify-callback"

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
        val clientId = settings.spotifyClientId
        val refreshToken = settings.spotifyRefreshToken
        if (clientId.isBlank() || refreshToken.isBlank()) return null
        return try {
            val body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .build()
            val request = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(body)
                .build()
            OkHttpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val token = JSONObject(response.body?.string().orEmpty()).getString("access_token")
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
     */
    fun storeCodeExchange(
        prefs: android.content.SharedPreferences,
        code: String,
        codeVerifier: String
    ): Boolean {
        val settings = SettingsStore.load(prefs)
        val clientId = settings.spotifyClientId
        if (clientId.isBlank()) return false
        return try {
            val body = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", SPOTIFY_REDIRECT_URI)
                .add("client_id", clientId)
                .add("code_verifier", codeVerifier)
                .build()
            val request = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(body)
                .build()
            OkHttpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val json = JSONObject(response.body?.string().orEmpty())
                val access = json.getString("access_token")
                val refresh = if (json.has("refresh_token")) json.getString("refresh_token") else settings.spotifyRefreshToken
                val now = System.currentTimeMillis()
                SettingsStore.save(
                    prefs.edit(),
                    settings.copy(
                        spotifyAccessToken = access,
                        spotifyRefreshToken = refresh,
                        spotifyTokenObtainedAt = now
                    )
                )
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}