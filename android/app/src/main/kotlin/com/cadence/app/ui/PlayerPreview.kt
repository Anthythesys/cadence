package com.cadence.app.ui

import android.net.Uri

/**
 * A song the player can *show* without starting it.
 *
 * Tapping a cover opens the player as a read-only preview of that track: its
 * metadata renders normally, likes/dislikes still work, and the transport
 * controls stay bound to the song that is actually playing.
 */
data class PlayerPreview(
    val id: String,
    val title: String,
    val artist: String,
    val artworkUri: Uri? = null,
    /** Optional duration in ms; unknown (0/null) hides the time labels. */
    val durationMs: Long? = null,
    /** Where the preview came from, e.g. "queue" — surfaced in the UI. */
    val source: String? = null
)