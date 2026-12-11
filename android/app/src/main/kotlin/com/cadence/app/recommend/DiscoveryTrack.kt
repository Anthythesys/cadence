package com.cadence.app.recommend

import kotlinx.serialization.Serializable

/**
 * A single track surfaced by the discovery feature (Discover Weekly, Daily Mixes,
 * "New from your artists").
 *
 * @param id           11-character YouTube video id, as consumed by the stream backend.
 * @param title        Track title.
 * @param artist       Best-effort artist name.
 * @param thumbnailUrl Best-effort thumbnail URL, or null when absent.
 * @param isNew        True when the track came from the "new" side of a mix, false for played.
 * @param genre        Best-effort genre (local catalogue or genre-sourced query tag).
 *                     Null when no genre is known; defaulted so older cache entries and
 *                     callers that only know id/title/artist keep working unchanged.
 */
@Serializable
data class DiscoveryTrack(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val isNew: Boolean,
    val genre: String? = null
) {
    /**
     * Map to a [ListeningHistory.Entry] so the existing mix-tile rendering path works
     * unchanged. Discovery tracks carry no completion progress, so both time fields are 0.
     */
    fun toEntry(): ListeningHistory.Entry = ListeningHistory.Entry(
        trackId = id,
        completedMs = 0,
        timestamp = 0,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl
    )
}
