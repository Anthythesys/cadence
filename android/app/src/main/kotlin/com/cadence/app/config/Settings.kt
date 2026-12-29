package com.cadence.app.config

import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * App-wide customization knobs persisted to SharedPreferences as a JSON blob.
 *
 * Exposes both individual getters/setters and bulk [load]/[save] helpers.
 */
@Serializable
data class AppSettings(
    val maxConsecutiveErrors: Int = 3,
    // Real consumer: playback/StreamUrlCache takes this as a constructor arg
    // (CadenceApp builds the cache — wire settings.streamCacheTtlMinutes there).
    val streamCacheTtlMinutes: Int = 10,
    val autoQueueEnabled: Boolean = true,
    val queueLookahead: Int = 5,
    val audioQuality: String = "high",
    // --- New player/UX settings (all defaulted so old pref blobs load cleanly) ---
    val themeMode: String = "system",        // "system" | "light" | "dark"
    val normalizeVolume: Boolean = true,
    val lyricsEnabled: Boolean = true,
    // --- Spotify integration (defaults keep old JSON loadable) ---
    val spotifyClientId: String = "",
    val spotifyAccessToken: String = "",
    /** PKCE refresh token — lets the app silently renew [spotifyAccessToken] (1 h lifetime). */
    val spotifyRefreshToken: String = "",
    /** Epoch millis of the last successful token exchange/refresh; 0 = unknown/legacy. */
    val spotifyTokenObtainedAt: Long = 0L,
    // --- Listening preferences (defaulted so existing pref blobs load unchanged) ---
    val preferredArtists: List<String> = emptyList(),
    val preferredGenres: List<String> = emptyList(),
    // --- Appearance override ---
    // "#RRGGBB" hex of a user-picked secondary colour, or null to keep the theme default.
    // Null by default so older pref blobs (which never wrote the key) load unchanged.
    val secondaryColorHex: String? = null,
    // --- Automation (agent control API) ---
    // OFF by default: while on, the app opens a loopback HTTP port that a local
    // agent can drive with JSON. Left on by default the port is unauthenticated
    // control of playback + the updater for any app on the device, and it is the
    // pattern Play Protect flags as potentially harmful.
    val agentApiEnabled: Boolean = false,
    // Shared secret for the agent API. Empty means "generate one" (shown in
    // Settings next to the toggle); requests must send it as X-Cadence-Token.
    val agentApiToken: String = "",
    // --- Experimental native resolver (Blood) ---
    // OFF by default; when enabled on arm64 / API 28+, the retry/refresh policy
    // runs in libcadence_resolver_jni.so instead of ResilientStreamResolver.kt.
    val useBloodResolver: Boolean = false,
    // --- Playback performance ---
    // Number of upcoming online tracks whose stream URL is pre-resolved (warmed
    // into StreamUrlCache) while the current one plays, so item transitions are
    // a cache hit instead of a fresh Innertube round-trip. 0 disables prefetch.
    // Defaults to 2: enough to make the next hand-off instant, small enough to
    // keep bandwidth and rate-limit pressure bounded.
    val streamPrefetchCount: Int = 2
)

private const val KEY_SETTINGS = "com.cadence.app.settings"
// encodeDefaults=true so every setting (including the new ones) is written explicitly
// into the blob; missing keys on load still fall back to the data-class defaults.
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/**
 * SharedPreferences-backed store for [AppSettings].
 * Calls [load()] to read current values and [save(settings)] to persist changes.
 */
object SettingsStore {
    fun load(prefs: SharedPreferences): AppSettings =
        prefs.getString(KEY_SETTINGS, null)?.let { json.decodeFromString<AppSettings>(it) }
            ?: AppSettings()

    fun save(prefs: SharedPreferences.Editor, settings: AppSettings) {
        // Apply within save so a bare `save(prefs.edit(), …)` (e.g. the Spotify token
        // exchange) actually persists: a SharedPreferences.Editor whose changes are
        // never applied/committed is silently lost, which previously dropped the
        // freshly-exchanged access/refresh tokens.
        prefs.putString(KEY_SETTINGS, json.encodeToString(settings)).apply()
    }
}

/**
 * Normalize a user-entered preference token: trim and lowercase so "  Daft Punk " and
 * "daft punk" compare equal. Blank tokens are dropped and duplicates removed (first wins).
 * Keeps the persisted list stable and deterministic.
 */
fun normalizePreference(raw: String): String = raw.trim().lowercase()

/** Normalize a whole preference list: trim/lowercase, drop blanks, de-duplicate, keep order. */
fun normalizePreferences(values: List<String>): List<String> =
    values.map { normalizePreference(it) }.filter { it.isNotEmpty() }.distinct()
