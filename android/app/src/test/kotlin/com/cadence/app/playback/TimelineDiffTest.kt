package com.cadence.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineDiffTest {

    @Test
    fun `single removal is suppressed`() {
        val previous = setOf("a", "b", "c")
        val current = setOf("a", "c")
        assertEquals(setOf("b"), TimelineDiff.removedIds(previous, current))
    }

    @Test
    fun `first timeline snapshot suppresses nothing`() {
        assertTrue(TimelineDiff.removedIds(null, setOf("a", "b")).isEmpty())
    }

    @Test
    fun `queue replacement suppresses nothing even when shorter`() {
        // Playing a search result replaces a 20-song queue with 3 different songs.
        val previous = (1..20).map { "old$it" }.toSet()
        val current = setOf("new1", "new2", "new3")
        assertTrue(TimelineDiff.removedIds(previous, current).isEmpty())
    }

    @Test
    fun `clear queue suppresses nothing`() {
        val previous = (1..15).map { "s$it" }.toSet()
        assertTrue(TimelineDiff.removedIds(previous, emptySet()).isEmpty())
    }

    @Test
    fun `auto-queue append suppresses nothing`() {
        val previous = setOf("a", "b")
        val current = setOf("a", "b", "c", "d")
        assertTrue(TimelineDiff.removedIds(previous, current).isEmpty())
    }

    @Test
    fun `reorder suppresses nothing`() {
        val previous = setOf("a", "b", "c")
        assertTrue(TimelineDiff.removedIds(previous, previous).isEmpty())
    }

    @Test
    fun `mass removal above threshold suppresses nothing`() {
        val previous = (1..10).map { "s$it" }.toSet()
        val current = setOf("s1", "s2")
        assertTrue(TimelineDiff.removedIds(previous, current).isEmpty())
    }

    @Test
    fun `partial replacement with one new id suppresses nothing`() {
        val previous = setOf("a", "b", "c")
        val current = setOf("a", "c", "d")
        assertTrue(TimelineDiff.removedIds(previous, current).isEmpty())
    }
}