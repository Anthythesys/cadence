package com.cadence.app.playback

/**
 * Resolves video streams with retry logic, negative caching, and credential refresh.
 *
 * Algorithm:
 * 1. Return a cached unexpired URL if present.
 * 2. Call [backend.resolve] with a fresh nonce and current excluded clients.
 * 3. On [NoPlayableStreamException]: call
 *    [clientFailureStore.clear], then [credentialRefresher.refreshAfterStreamRejection],
 *    then retry once with a NEW nonce and NO excluded clients.
 * 4. On success: cache the URL and return [ResolverResult.Success].
 * 5. On second failure: return [ResolverResult.Failure].
 *
 * A short-lived in-memory negative cache records recently-failed video IDs (TTL 60 s);
 * it is invalidated whenever credentials are refreshed.
 *
 * All dependencies are injectable for unit testing — this class does not depend on
 * any Android framework types.
 */
class ResilientStreamResolver(
    private val backend: StreamBackend,
    private val credentialRefresher: CredentialRefresher,
    private val clientFailureStore: ClientFailureStore,
    private val urlCache: StreamUrlCache,
    negativeCacheTtlMillis: Long = 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
    internal var nonceGenerator: () -> String = { java.util.UUID.randomUUID().toString() },
    /** Optional native (Blood) policy implementation; null = pure Kotlin policy. */
    private val nativeDelegate: BloodResolverBridge? = null
) {
    // Negative cache: videoId -> timestamp when it was marked failed
    private val negativeCache = mutableMapOf<String, Long>()
    private val negativeTtlMillis = negativeCacheTtlMillis

    init {
        // Invalidate negative cache eagerly so the resolver starts clean
        invalidateAllNegativeCache()
    }

    /** Resolve a stream URL for [videoId]. */
    suspend fun resolve(videoId: String): ResolverResult {
        // 1. Return a cached positive entry if it still exists
        val cached = urlCache.get(videoId)
        if (cached != null) {
            return ResolverResult.Success(
                cached.url,
                source = "cache",
                expiresAtMillis = cached.expiresAtMillis,
                headers = cached.headers,
                loudnessDb = cached.loudnessDb
            )
        }

        // 2. Native (Blood) policy: it owns the negative cache, the retry and
        //    the credential refresh. Falls through to the Kotlin policy when
        //    the feature flag is off.
        if (nativeDelegate != null) {
            return resolveNative(videoId)
        }

        // 3. Honour the negative cache for repeated immediate failures
        if (isNegativelyCached(videoId)) {
            return ResolverResult.Failure("Recently failed; retry later")
        }

        // 4. First attempt with current excluded clients
        val excluded = clientFailureStore.failedClients(videoId)
        return tryFirstResolve(videoId, nonceGenerator(), excluded)
    }

    /**
     * Resolve through the native (Blood) policy when it is enabled.
     *
     * The Blood core owns the retry/refresh/negative-cache state machine; the
     * Kotlin policy above stays as the fallback (and as the default, since the
     * native path is behind a feature flag that is OFF by default).
     */
    private suspend fun resolveNative(videoId: String): ResolverResult {
        val delegate = nativeDelegate ?: return ResolverResult.Failure("native_unavailable")
        return when (val result = delegate.resolve(videoId)) {
            is ResolverResult.Success -> {
                // Keep the shared Kotlin URL cache warm so a later flag flip
                // (or a native failure) still finds the URL without a network hit.
                urlCache.put(
                    videoId,
                    result.url,
                    result.source,
                    result.expiresAtMillis,
                    result.headers,
                    result.loudnessDb
                )
                result
            }
            is ResolverResult.Failure -> result
        }
    }

    private suspend fun tryFirstResolve(
        videoId: String,
        nonce: String,
        excluded: Set<String>
    ): ResolverResult {
        return try {
            val resolution = backend.resolve(videoId, nonce, excluded)
            urlCache.put(videoId, resolution.url, resolution.client, resolution.expiresAtMillis, resolution.headers, resolution.loudnessDb)
            ResolverResult.Success(
                resolution.url,
                source = resolution.client,
                expiresAtMillis = resolution.expiresAtMillis,
                headers = resolution.headers,
                loudnessDb = resolution.loudnessDb
            )
        } catch (e: NoPlayableStreamException) {
            handleFirstFailure(videoId)
        }
    }

    /** First-failure path: clear stale tracking, refresh creds, retry ONCE without exclusions. */
    private suspend fun handleFirstFailure(videoId: String): ResolverResult {
        clientFailureStore.clear(videoId)
        credentialRefresher.refreshAfterStreamRejection()
        invalidateAllNegativeCache() // refresh invalidates negative cache per contract

        return try {
            val retryNonce = nonceGenerator()
            val resolution = backend.resolve(videoId, retryNonce, emptySet())
            urlCache.put(videoId, resolution.url, resolution.client, resolution.expiresAtMillis, resolution.headers, resolution.loudnessDb)
            ResolverResult.Success(
                resolution.url,
                source = "retry-$resolution.client",
                expiresAtMillis = resolution.expiresAtMillis,
                headers = resolution.headers,
                loudnessDb = resolution.loudnessDb
            )
        } catch (e: NoPlayableStreamException) {
            // Second failure — record negative cache and report
            // Invalidate any positive cache entry before recording negative cache
            urlCache.invalidate(videoId)
            negativeCache[videoId] = clock()
            ResolverResult.Failure(e.reason)
        }
    }

    /** Public accessor for negative-cache hit testing. */
    internal fun isNegativelyCached(videoId: String): Boolean =
        (negativeCache[videoId] ?: 0L).let { ts -> ts > 0L && clock() - ts < negativeTtlMillis }

    /** Public API to drop both positive and negative caches for a video ID. */
    fun invalidate(videoId: String) {
        urlCache.invalidate(videoId)
        negativeCache.remove(videoId)
    }

    private fun invalidateAllNegativeCache() {
        negativeCache.clear()
    }

    /** Result type returned by [resolve]. */
    sealed class ResolverResult {
        data class Success(
            val url: String,
            val source: String,
            val expiresAtMillis: Long,
            val headers: Map<String, String> = emptyMap(),
            val loudnessDb: Double? = null
        ) : ResolverResult()

        data class Failure(val reason: String) : ResolverResult()
    }
}
