package com.cadence.app.data

/**
 * Artwork that is derivable from a track id alone.
 *
 * A YouTube video id carries its own thumbnail: `hqdefault.jpg` exists for
 * essentially every public video, so rows whose [thumbnailUrl] was never
 * recorded (Speed Dial, Queue, History tracks that came from a mix and were
 * never shown by Search) can still render cover art. Coil falls back to the
 * placeholder when the image 404s, so a missing art is indistinguishable from
 * an unsupported id — both end up as the plain colored circle.
 *
 * Everything here is pure string work: there is no lookup, no prefetch and no
 * IO beyond the image fetch Coil already performs.
 */
object Artwork {

    private const val BASE_URL = "https://i.ytimg.com/vi/"
    private const val SUFFIX = "/hqdefault.jpg"

    /** A plausible YouTube video id: exactly 11 chars of the id alphabet. */
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

    /**
     * The thumbnail URL for [videoId], or null when it is not a plausible
     * YouTube video id — Spotify ids, `app://…` prefixed ids and local file ids
     * are all left alone, so those rows keep their placeholder.
     */
    fun forVideo(videoId: String): String? =
        if (VIDEO_ID.matches(videoId)) "$BASE_URL$videoId$SUFFIX" else null

    /**
     * One resilient artwork chain for a song row, in order of preference:
     *  1. [explicit] — the url the record itself carries,
     *  2. [cacheLookup] — the best sighting in the thumbnail cache,
     *  3. the derivable URL for [id].
     *
     * Returns null only when none applies, which is the caller's cue to draw
     * the placeholder instead of an image.
     */
    fun resolve(
        id: String,
        explicit: String?,
        cacheLookup: (String) -> String?
    ): String? {
        val carried = explicit?.takeIf { it.isNotBlank() }
        if (carried != null) return carried
        val cached = cacheLookup(id)?.takeIf { it.isNotBlank() }
        if (cached != null) return cached
        return forVideo(id)
    }
}