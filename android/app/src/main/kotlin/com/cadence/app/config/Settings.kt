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
    val modelTemperature: Float = 0.8f,
    val noveltyWeight: Float = 0.25f,
    val freshnessWeight: Float = 0.25f,
    val diversityWeight: Float = 0.25f,
    val maxConsecutiveErrors: Int = 3,
    val resolutionRetryCount: Int = 2,
    val streamCacheTtlMinutes: Int = 10,
    val autoQueueEnabled: Boolean = true,
    val queueLookahead: Int = 5,
    val audioQuality: String = "high",
    val localFirst: Boolean = false,
    val enableLockScreenControls: Boolean = true,
    // --- New player/UX settings (all defaulted so old pref blobs load cleanly) ---
    val themeMode: String = "system",        // "system" | "light" | "dark"
    val sleepTimerMinutes: Int = 0,          // 0 = off
    val gaplessPlayback: Boolean = true,
    val normalizeVolume: Boolean = true,
    val lyricsEnabled: Boolean = true,
    val downloadWifiOnly: Boolean = true,
    // --- Spotify integration (defaults keep old JSON loadable) ---
    val spotifyClientId: String = "",
    val spotifyAccessToken: String = "",
    // --- Listening preferences (defaulted so existing pref blobs load unchanged) ---
    val preferredArtists: List<String> = emptyList(),
    val preferredGenres: List<String> = emptyList()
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
        prefs.putString(KEY_SETTINGS, json.encodeToString(settings))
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
