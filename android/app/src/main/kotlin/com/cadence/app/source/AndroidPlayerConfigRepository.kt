// Adapted from Metrolist/Meld (GPL-3.0): AndroidPlayerConfigRepository and the
// withEmbeddedConfigFallback extension in InnerTubeXPlayer.kt.
// SharedPreferences-backed innertubex PlayerConfigRepository so anonymous
// playback can fetch the remote Faraday/Zemer-style player-config table.

package com.cadence.app.source

import android.content.Context
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.extraction.PlayerConfig
import com.metrolist.innertubex.extraction.YtConfigParser

/**
 * [PlayerConfigRepository] persisted in SharedPreferences so the remote
 * player-config table survives process death.
 *
 * `sourceUrl` points at the Zemer-cipher config table consumed by
 * [com.metrolist.innertubex.cipher.RemotePlayerConfigStore]; the store validates the
 * URL against its allowlist and falls back to [defaultSourceUrl] when the configured
 * URL is not on it. The application context is used so the file lives with the app
 * and cannot outlive the process via an activity reference.
 */
class AndroidPlayerConfigRepository(context: Context) : PlayerConfigRepository {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override val enabled: Boolean = true
    override val sourceUrl: String = PLAYER_CONFIG_URL
    override val defaultSourceUrl: String = PLAYER_CONFIG_URL

    override var cachedJson: String
        get() = preferences.getString("json", "").orEmpty()
        set(value) = preferences.edit().putString("json", value).apply()

    override var cachedAtMs: Long
        get() = preferences.getLong("cached_at_ms", 0L)
        set(value) = preferences.edit().putLong("cached_at_ms", value).apply()

    override var cachedSourceUrl: String
        get() = preferences.getString("source_url", "").orEmpty()
        set(value) = preferences.edit().putString("source_url", value).apply()

    override var cachedEtag: String
        get() = preferences.getString("etag", "").orEmpty()
        set(value) = preferences.edit().putString("etag", value).apply()

    private companion object {
        const val PREFS_NAME = "innertubex_player_config"

        const val PLAYER_CONFIG_URL =
            "https://raw.githubusercontent.com/ZemerTeam/zemer-cipher/master/library/src/main/assets/player_configs.json"
    }
}

/**
 * Wraps a [YtConfigParser] so that when [YtConfigParser.fetchConfig] fails to parse the
 * watch page ([IllegalStateException], e.g. an unparseable player-script URL), the embed
 * page is tried once instead of surfacing the failure. [YtConfigParser.fetchEmbeddedConfig]
 * is untouched, so an explicit embedded fetch never recurses into the fallback.
 */
internal fun YtConfigParser.withEmbeddedConfigFallback(): YtConfigParser =
    object : YtConfigParser by this {
        override suspend fun fetchConfig(
            videoId: String,
            useLoginCookies: Boolean,
        ): PlayerConfig =
            try {
                this@withEmbeddedConfigFallback.fetchConfig(videoId, useLoginCookies)
            } catch (_: IllegalStateException) {
                this@withEmbeddedConfigFallback.fetchEmbeddedConfig(videoId, useLoginCookies = false)
            }
    }
