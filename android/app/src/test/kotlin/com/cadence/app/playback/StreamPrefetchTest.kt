package com.cadence.app.playback

import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pure-logic tests for [StreamPrefetch.upcomingIndices]. */
class StreamPrefetchTest {

    @kotlin.test.Test
    fun prefetches_the_next_count_items_after_current() {
        // 6 items, current at 1 -> prefetch 2,3,4 (three items).
        assertEquals(listOf(2, 3, 4), StreamPrefetch.upcomingIndices(currentIndex = 1, total = 6, count = 3))
    }

    @kotlin.test.Test
    fun clamps_to_the_end_of_the_timeline() {
        // 6 items, current at 4, want 3 -> only 5 is left (clamped, not 6,7).
        assertEquals(listOf(5), StreamPrefetch.upcomingIndices(currentIndex = 4, total = 6, count = 3))
    }

    @kotlin.test.Test
    fun empty_when_current_is_the_last_item() {
        assertTrue(StreamPrefetch.upcomingIndices(currentIndex = 5, total = 6, count = 3).isEmpty())
    }

    @kotlin.test.Test
    fun empty_when_count_is_zero_or_negative() {
        assertTrue(StreamPrefetch.upcomingIndices(currentIndex = 0, total = 6, count = 0).isEmpty())
        assertTrue(StreamPrefetch.upcomingIndices(currentIndex = 0, total = 6, count = -1).isEmpty())
    }

    @kotlin.test.Test
    fun empty_when_there_are_no_items() {
        assertTrue(StreamPrefetch.upcomingIndices(currentIndex = 0, total = 0, count = 2).isEmpty())
    }

    @kotlin.test.Test
    fun current_before_any_item_yields_all_prefetchable() {
        // currentIndex -1 (no current yet) -> start at 0.
        assertEquals(listOf(0, 1), StreamPrefetch.upcomingIndices(currentIndex = -1, total = 6, count = 2))
    }
}
