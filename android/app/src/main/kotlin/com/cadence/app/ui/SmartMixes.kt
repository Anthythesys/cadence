package com.cadence.app.ui

import com.cadence.app.recommend.ListeningHistory

/**
 * The history-entry subset behind the smart mix [mixId] — one slicer shared by the
 * Home and Playlists tabs, so both always show the same slices:
 *  - "discover_weekly" — the most recent 10,
 *  - "daily_mix_1" — the most recent 5,
 *  - "daily_mix_2" — entries 6-10,
 *  - "liked" — [liked], the real LikedSongsRepository contents,
 *  - "recommended" — [recommended] passed through,
 *  - anything else — empty.
 *
 * "liked" is deliberately NOT a history slice: every `completedMs` on this device's
 * history is 0, so the old `completedMs > 0` heuristic (with its "fall back to all
 * history") reported unliked tracks as Liked. The mix is the liked list itself,
 * already mapped to entries (blank ids dropped) by the caller.
 */
internal fun entriesForMix(
    mixId: String,
    history: List<ListeningHistory.Entry>,
    liked: List<ListeningHistory.Entry> = emptyList(),
    recommended: List<ListeningHistory.Entry> = emptyList()
): List<ListeningHistory.Entry> =
    when (mixId) {
        "discover_weekly" -> history.take(10)
        "daily_mix_1" -> history.take(5)
        "daily_mix_2" -> history.drop(5).take(5)
        "liked" -> liked
        "recommended" -> recommended
        else -> emptyList()
    }

/**
 * `m:ss` duration text shared by every duration label (queue rows, playlist rows)
 * and the sleep-timer countdown.
 */
internal fun mmSs(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}