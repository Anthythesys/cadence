package com.cadence.app.playback

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamUrlCacheTest {

    /** Clock that advances by 1 ms per tick; useful for controlling TTL without real delays. */
    class ManualClock : () -> Long {
        private var t = 0L
        override fun invoke(): Long = t
        fun tick(ms: Long = 1L) { t += ms }
    }

    @Test
    fun `entry returned while within TTL`() {
        val clock = ManualClock()
        val cache = StreamUrlCache(clock = clock)
        cache.put("k", "url1", "clientA", expiresAtMillis = 999_999L)
        val entry = cache.get("k")
        assertEquals("url1", entry?.url)
    }

    @Test
    fun `expired entry is removed and get returns null`() {
        val clock = ManualClock()
        // ttlMinutes = 0 means TTL = 0 ms; anything inserted is expired immediately after insertion
        val cache = StreamUrlCache(ttlMinutes = 0, clock = clock)
        cache.put("k", "url1", "clientA", expiresAtMillis = 0L)
        assertNull(cache.get("k"), "immediately expired entry should return null")
    }

    @Test
    fun `maxEntries eviction drops oldest entry`() {
        val clock = ManualClock()
        val cache = StreamUrlCache(maxEntries = 3, clock = clock)
        cache.put("a", "url-a", "c", 0L)
        cache.put("b", "url-b", "c", 0L)
        cache.put("c", "url-c", "c", 0L)
        assertEquals(3, cache.size())
        cache.put("d", "url-d", "c", 0L)
        assertEquals(3, cache.size(), "should stay at maxEntries")
        assertNull(cache.get("a"), "oldest entry 'a' should have been evicted")
        assertEquals("url-d", cache.get("d")?.url)
    }

    @Test
    fun `invalidate removes an entry`() {
        val cache = StreamUrlCache()
        cache.put("x", "u-x", "c", 0L)
        cache.invalidate("x")
        assertNull(cache.get("x"))
    }

    @Test
    fun `clear empties the entire cache`() {
        val cache = StreamUrlCache()
        repeat(10) { i -> cache.put("v$i", "u-$i", "c", 0L) }
        assertEquals(10, cache.size())
        cache.clear()
        assertEquals(0, cache.size())
        assertTrue((0 until 10).all { i -> cache.get("v$i") == null })
    }
}
