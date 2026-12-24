package com.cadence.app.data

import kotlinx.serialization.Serializable

/**
 * A song stored in a [Playlist]. Metadata only — never a stream URL.
 *
 * @param id           Stable track id (YouTube video id). Used to dedupe within a playlist.
 * @param title        Display title.
 * @param artist       Display artist name.
 * @param thumbnailUrl Optional thumbnail URL (best effort; may be null for older data).
 * @param durationMs   Duration in milliseconds, 0 when unknown.
 * @param localUri     Non-null for local-only tracks; null for online tracks.
 * @param genre        Optional genre tag (e.g., "Rock", "Pop", from Spotify).
 * @param source        Source identifier: "youtube" for YouTube tracks, "spotify" for Spotify tracks.
 */
@Serializable
data class PlaylistSong(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationMs: Int = 0,
    val localUri: String? = null,
    val genre: String? = null,
    val source: String = "youtube"
)

/**
 * A user playlist, persisted as JSON by [PlaylistRepository].
 *
 * @param id        Stable playlist id (a UUID).
 * @param name      User-visible playlist name.
 * @param songs      Songs in display order; deduped by [PlaylistSong.id].
 * @param createdAt  Milliseconds epoch when the playlist was created.
 * @param updatedAt  Milliseconds epoch of the last mutation.
 * @param isOffline True when the playlist is meant to play only from local files.
 */
@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val songs: List<PlaylistSong>,
    val createdAt: Long,
    val updatedAt: Long,
    val isOffline: Boolean = false,
    val coverUri: String? = null,
    val pinned: Boolean = false,
    /** YouTube Music browseId when this playlist was imported from search. */
    val externalId: String? = null
)
