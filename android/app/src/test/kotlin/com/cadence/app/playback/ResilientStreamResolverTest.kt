package com.cadence.app.playback

import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Fake [StreamBackend] that throws on first call then returns success. */
class FailOnceThenSucceedBackend : StreamBackend {
    var callCount = 0
    val lastNonces = mutableListOf<String>()
    val lastExcluded = mutableListOf<Set<String>>()

    override suspend fun resolve(videoId: String, freshNonce: String, excludedClients: Set<String>): StreamBackend.Resolution {
        callCount++
        lastNonces.add(freshNonce)
        lastExcluded.add(excludedClients)
        if (callCount == 1) throw NoPlayableStreamException("simulated first failure")
        return StreamBackend.Resolution(
            url = "https://example.com/stream.mp3",
            client = "WEB_REMIX",
            expiresAtMillis = System.currentTimeMillis() + 86400000L,
            headers = mapOf("X-Test" to "v")
        )
    }

    override suspend fun refreshAfterStreamRejection() {}
}

/** Fake refresher that tracks calls. */
class TrackingRefresher : CredentialRefresher {
    var refreshCalled = false
    override suspend fun refreshAfterStreamRejection() { refreshCalled = true }
}

/** Minimal fake store tracking failed clients per video ID. */
class TrackingStore : ClientFailureStore {
    val data = mutableMapOf<String, MutableSet<String>>()
    override fun failedClients(videoId: String): Set<String> = data.getOrDefault(videoId, emptySet())
    override fun clear(videoId: String) { data.remove(videoId) }
    override fun markFailed(videoId: String, client: String) {
        data.getOrPut(videoId) { mutableSetOf() }.add(client)
    }
}

class ResilientStreamResolverTest {

    @Test
    fun `first attempt fails once then succeeds — refresh called exactly once`() = runTest {
        val backend = FailOnceThenSucceedBackend()
        val refresher = TrackingRefresher()
        val store = TrackingStore()
        val cache = StreamUrlCache(clock = { 0L })
        val resolver = ResilientStreamResolver(backend, refresher, store, cache)

        val result = resolver.resolve("vid")
        when (result) {
            is ResilientStreamResolver.ResolverResult.Success ->
                assertEquals(mapOf("X-Test" to "v"), result.headers, "headers must survive the retry")
            else -> fail("expected Success but got $result")
        }

        assertTrue(refresher.refreshCalled, "refreshAfterStreamRejection should be called after first failure")
        assertEquals(2, backend.callCount, "backend should be called twice (initial + retry)")
        assertFalse(store.failedClients("vid").isNotEmpty(), "failedClients should be cleared for vid")
    }

    @Test
    fun `retry uses a different nonce than the initial attempt`() = runTest {
        val backend = FailOnceThenSucceedBackend()
        val refresher = TrackingRefresher()
        val store = TrackingStore()
        val cache = StreamUrlCache(clock = { 0L })
        var nonceSeq = 0
        val resolver = ResilientStreamResolver(backend, refresher, store, cache).apply {
            nonceGenerator = { (++nonceSeq).toString() }
        }

        resolver.resolve("vid")
        assertEquals(listOf("1", "2"), backend.lastNonces, "nonce should differ between attempts")
    }

    @Test
    fun `two consecutive failures produce Failure and negative cache populated`() = runTest {
        val alwaysFail = AlwaysFailBackend()
        val refresher = TrackingRefresher()
        val store = TrackingStore()
        val cache = StreamUrlCache(clock = { 0L })
        val resolver = ResilientStreamResolver(alwaysFail, refresher, store, cache)

        when (val r1 = resolver.resolve("bad")) {
            is ResilientStreamResolver.ResolverResult.Failure -> Unit
            else -> fail("expected Failure on first call, got $r1")
        }

        // Negative cache should now contain the video ID
        assertTrue(resolver.isNegativelyCached("bad"), "negative cache should record the failed video ID")
        // Immediate second call should short-circuit from negative cache without hitting backend again
        val beforeCalls = alwaysFail.callCount
        when (val r2 = resolver.resolve("bad")) {
            is ResilientStreamResolver.ResolverResult.Failure -> Unit
            else -> fail("expected Failure, got $r2")
        }
        assertEquals(beforeCalls, alwaysFail.callCount, "backend must not be called again while negatively cached")
    }

    @Test
    fun `invalidate clears the negative cache so a failed video can be retried`() = runTest {
        val alwaysFail = AlwaysFailBackend()
        val refresher = TrackingRefresher()
        val store = TrackingStore()
        val cache = StreamUrlCache(clock = { 0L })
        val resolver = ResilientStreamResolver(alwaysFail, refresher, store, cache)

        resolver.resolve("bad")
        assertTrue(resolver.isNegativelyCached("bad"))
        resolver.invalidate("bad")
        assertFalse(resolver.isNegativelyCached("bad"), "invalidate must clear the negative cache")

        // After invalidation the resolver must hit the backend again (the player's
        // error path calls invalidate before re-preparing).
        val beforeCalls = alwaysFail.callCount
        val refreshedBefore = refresher.refreshCalled
        resolver.resolve("bad")
        assertTrue(alwaysFail.callCount > beforeCalls, "backend should be retried after invalidate")
        assertTrue(refresher.refreshCalled || refreshedBefore)
    }

    @Test
    fun `positive cache hit bypasses backend entirely`() = runTest {
        val backend = SucceedingBackend()
        val refresher = TrackingRefresher()
        val store = TrackingStore()
        val cache = StreamUrlCache(clock = { 0L })
        val resolver = ResilientStreamResolver(backend, refresher, store, cache)

        resolver.resolve("cached")
        assertEquals(1, backend.callCount, "first resolution must call backend once")
        val beforeSecond = backend.callCount
        val cached = resolver.resolve("cached")
        assertEquals(beforeSecond, backend.callCount, "second resolution must use cache, not call backend")
        assertTrue(cached is ResilientStreamResolver.ResolverResult.Success)
        assertEquals(mapOf("X-Test" to "v"), cached.headers, "headers must survive a cache hit")
    }

    /** Backend that never fails. */
    private class SucceedingBackend : StreamBackend {
        var callCount = 0
        override suspend fun resolve(videoId: String, freshNonce: String, excludedClients: Set<String>): StreamBackend.Resolution {
            callCount++
            return StreamBackend.Resolution(
                url = "http://x/$videoId", client = "APP", expiresAtMillis = Long.MAX_VALUE,
                headers = mapOf("X-Test" to "v")
            )
        }
        override suspend fun refreshAfterStreamRejection() {}
    }

    /** Backend that always throws. */
    private class AlwaysFailBackend : StreamBackend {
        var callCount = 0
        override suspend fun resolve(videoId: String, freshNonce: String, excludedClients: Set<String>): StreamBackend.Resolution {
            callCount++
            throw NoPlayableStreamException("always fails")
        }
        override suspend fun refreshAfterStreamRejection() {}
    }
}
