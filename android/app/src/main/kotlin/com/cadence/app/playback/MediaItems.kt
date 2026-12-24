package com.cadence.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File

/**
 * The one [MediaItem] builder every playback entry point uses.
 *
 * Each call site (Library queue rows, Search hits, Playlists history entries and
 * synthetic playlist rows) used to carry its own near-identical copy of this
 * metadata wiring; they now map their own fields onto this function.
 *
 * @param id Track id: the `app://` authority for online tracks and the mediaId the
 *   service records history from, so it is always set.
 * @param title / artist Metadata strings (callers pass their own fallbacks).
 * @param thumbnailUrl Optional artwork, carried along so the player — and the queue
 *   persistence in CadencePlayerService — keeps cover art across restarts.
 * @param localFile When present the item plays straight from that file (offline,
 *   no stream resolution); otherwise [id] becomes the `app://<id>` URI the player
 *   resolves.
 */
fun buildMediaItem(
    id: String,
    title: String,
    artist: String,
    thumbnailUrl: String?,
    localFile: File? = null,
    /** Playlist provenance, surfaced in the player and carried in MediaMetadata. */
    playlistName: String? = null
): MediaItem {
    val uri: Uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse("app://$id")
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
    // MediaMetadata has no dedicated playlist field; albumTitle carries the
    // provenance through the session without changing playback behaviour.
    playlistName?.takeIf { it.isNotBlank() }?.let { metadata.setAlbumTitle(it) }
    // Null-safe: a missing artwork URI simply leaves the item without one.
    thumbnailUrl?.let { url -> metadata.setArtworkUri(Uri.parse(url)) }
    return MediaItem.Builder()
        .setUri(uri)
        .setMediaId(id)
        .setMediaMetadata(metadata.build())
        .build()
}