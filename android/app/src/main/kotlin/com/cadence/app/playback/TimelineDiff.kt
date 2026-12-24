package com.cadence.app.playback

/**
 * Decides which track ids, if any, were *deliberately removed* from the player
 * timeline between [previous] and [current].
 *
 * Media3 has no "item removed" callback, so we diff snapshots in
 * onTimelineChanged. A shrink alone is NOT a removal: starting a song from
 * search, opening a playlist, or clearing the queue all replace the timeline
 * via setMediaItems/clearMediaItems. Misclassifying those as removals
 * suppressions every song in the old queue, eventually starving auto-queue.
 *
 * Only a pure deletion (no newly added ids, at most [maxRemoved] ids gone)
 * counts as an explicit removal worth suppressing.
 */
internal object TimelineDiff {

    const val MAX_REMOVED = 2

    fun removedIds(
        previous: Set<String>?,
        current: Set<String>,
        maxRemoved: Int = MAX_REMOVED
    ): Set<String> {
        if (previous == null) return emptySet()
        val added = current - previous
        if (added.isNotEmpty()) return emptySet()
        val removed = previous - current
        if (removed.isEmpty() || removed.size > maxRemoved) return emptySet()
        return removed
    }
}
