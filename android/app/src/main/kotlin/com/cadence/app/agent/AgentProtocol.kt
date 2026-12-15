package com.cadence.app.agent

import kotlinx.serialization.Serializable

/**
 * JSON wire protocol for the local agent-control HTTP server.
 *
 * An agent POSTs a JSON command to `http://127.0.0.1:<port>/command` and gets a
 * JSON [AgentResponse] back. All actions are performed on the app's main thread
 * where required (player/UI state); reads that touch repositories run off-main.
 *
 * Commands are intentionally flat and forgiving: unknown/missing optional fields
 * fall back to sensible defaults so an agent can drive the app with minimal JSON.
 */
@Serializable
data class AgentCommand(
    /** Action name, e.g. "play_song", "next", "check_queue". */
    val action: String,
    /** Track id (YouTube id or `spotify:` id) for song-scoped actions. */
    val id: String? = null,
    /** Playlist id or exact name for playlist-scoped actions. */
    val playlist: String? = null,
    /** Free-form query for "search". */
    val query: String? = null,
    /** Seek target in milliseconds for "seek". */
    val positionMs: Long? = null,
    /** Seek target as a fraction 0.0–1.0 for "seek" (used when positionMs is absent). */
    val fraction: Double? = null,
    /** Absolute target position for "move_song". */
    val index: Int? = null,
    /** Track title for play_song / like_song (falls back to the id when absent). */
    val title: String? = null,
    /** Track artist for play_song / like_song. */
    val artist: String? = null,
    /** Artwork URL for play_song. */
    val thumbnailUrl: String? = null,
    /** Generic string payload (unused by most actions). */
    val value: String? = null
)

@Serializable
data class AgentResponse(
    /** True when the command was understood and executed. */
    val ok: Boolean,
    /** Echo of the requested action. */
    val action: String = "",
    /** Human-readable status or error message. */
    val message: String? = null,
    /** Structured result payload, shape depends on [action]. */
    val data: Map<String, String> = emptyMap(),
    /** List result (queue items, playlist songs, search hits), each entry is a JSON object as a string map. */
    val items: List<Map<String, String>> = emptyList()
) {
    companion object {
        fun success(action: String, message: String? = null, data: Map<String, String> = emptyMap(),
                    items: List<Map<String, String>> = emptyList()) =
            AgentResponse(ok = true, action = action, message = message, data = data, items = items)

        fun error(action: String, message: String) =
            AgentResponse(ok = false, action = action, message = message)
    }
}

/** Catalog of supported actions, returned by the "help" command. */
object AgentActions {
    const val HELP = "help"
    const val STATE = "state"

    const val PLAY_SONG = "play_song"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val RESTART = "restart"
    const val SEEK = "seek"
    const val PAUSE = "pause"
    const val RESUME = "resume"

    const val SELECT_PLAYLIST = "select_playlist"
    const val READ_PLAYLIST = "read_playlist"
    const val LIST_PLAYLISTS = "list_playlists"

    const val PLAY_RECOMMENDED = "play_recommended"
    const val PLAY_SPEED_DIAL = "play_speed_dial"
    const val REFRESH_RECOMMENDED = "refresh_recommended"

    const val REMOVE_SONG = "remove_song"
    const val LIKE_SONG = "like_song"
    const val MOVE_SONG = "move_song"
    const val HIDE_SONG = "hide_song"
    const val LIST_HIDDEN = "list_hidden"
    const val PREVIEW_SONG = "preview_song"

    const val CHECK_QUEUE = "check_queue"
    const val SEARCH = "search"
    const val CHECK_UPDATES = "check_updates"

    val ALL = listOf(
        HELP, STATE, PLAY_SONG, NEXT, PREVIOUS, RESTART, SEEK, PAUSE, RESUME,
        SELECT_PLAYLIST, READ_PLAYLIST, LIST_PLAYLISTS,
        PLAY_RECOMMENDED, PLAY_SPEED_DIAL, REFRESH_RECOMMENDED,
        REMOVE_SONG, LIKE_SONG, MOVE_SONG, HIDE_SONG, LIST_HIDDEN, PREVIEW_SONG, CHECK_QUEUE, SEARCH, CHECK_UPDATES
    )
}
