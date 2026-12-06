package com.cadence.app.source

import com.cadence.app.playback.ClientFailureStore
import com.cadence.app.playback.CredentialRefresher
import com.cadence.app.playback.NoPlayableStreamException
import com.cadence.app.playback.StreamBackend
import com.cadence.app.potoken.CadenceTokenProvider
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import android.content.Context
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.hours

/**
 * Real InnerTube backend built on `com.github.MetrolistGroup:innertubex`.
 *
 * Wiring (v0.5.2):
 * ```
 * HttpClient(OkHttp)
 *   ├── InnerTube(httpClient)                      // InnerTube HTTP surface
 *   ├── RemotePlayerConfigStore(httpClient, repo)  // player config table (repo is
 *   │   AndroidPlayerConfigRepository on-device, disabled on the JVM test path)
 *   ├── YouTubeCipherService(httpClient, store)    // n-sig / EJS solving
 *   ├── YtConfigParserImpl(client, tube, store)    // wrapped in
 *   │   withEmbeddedConfigFallback()
 *   └── InnerTubeExtractor(configParser, cipherService, innerTube)
 * ```
 *
 * The extractor is built lazily on the first [resolve] so constructing this class
 * stays cheap. An Android [Context] may be supplied to enable WebView PO-token
 * minting: [tokenProvider] becomes a [CadenceTokenProvider] (WEB_BOTGUARD) and is
 * handed to `InnerTubeExtractor`, which then mints BotGuard tokens for clients
 * that demand them. Constructed without a context (e.g. from JVM tests) the
 * extractor falls back to innertubex's `UnavailableTokenProvider`, so no WebView
 * / PO-token provider is required on that path. Anonymous use only: no login
 * cookies are ever attached.
 *
 * Thread safety: a single-user app, so the lazily built extractor is guarded by a
 * [Mutex] and the failure map is a [ConcurrentHashMap] (its accessors are
 * non-suspend, per [ClientFailureStore]).
 */
class YouTubeMusicBackend(
    context: Context? = null,
    private val nonceProvider: () -> String = { generateClientPlaybackNonce() },
    private val failureTtlMillis: Long = DEFAULT_FAILURE_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) : StreamBackend, CredentialRefresher, ClientFailureStore, AutoCloseable {

    /**
     * WebView PO-token provider (WEB_BOTGUARD), built only when an Android [Context]
     * is supplied. `null` keeps the extractor on innertubex's default
     * `UnavailableTokenProvider` (pure-JVM construction path).
     */
    private val tokenProvider: TokenProvider? = context?.let { CadenceTokenProvider(it) }

    /**
     * Player-config table source for [RemotePlayerConfigStore]: a
     * SharedPreferences-backed [AndroidPlayerConfigRepository] when a [Context] is
     * supplied, and [PlayerConfigRepository.disabled] otherwise so the pure-JVM
     * (test) path never touches the preferences file or performs remote fetches.
     */
    private val playerConfigRepository: PlayerConfigRepository =
        context?.let { AndroidPlayerConfigRepository(it) } ?: PlayerConfigRepository.disabled()

    private val clients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    private val buildLock = Mutex()

    @Volatile
    private var httpClient: HttpClient? = null

    @Volatile
    private var innerTube: InnerTube? = null

    @Volatile
    private var cipherService: YouTubeCipherService? = null

    @Volatile
    private var extractor: InnerTubeExtractor? = null

    @Volatile
    private var closed = false

    // Fire-and-forget teardown scope for the (suspend, main-thread-hopping) WebView
    // provider close; [close] itself is synchronous and must never block a main-Looper
    // wait on itself.
    private val providerCloseScope = CoroutineScope(Dispatchers.Main)

    /** Creates the client graph on first use; safe to call concurrently. */
    private suspend fun requireExtractor(): InnerTubeExtractor {
        extractor?.let { if (!closed) return it }
        return buildLock.withLock {
            if (closed) throw NoPlayableStreamException("backend closed")
            extractor?.let { return it }
            val client = HttpClient(OkHttp) {
                followRedirects = true
                // InnerTube.player() / search() post typed bodies (PlayerBody,
                // SearchBody). Without ContentNegotiation Ktor cannot serialize them
                // ("Fail to prepare request body for sending"), which surfaces as a
                // NETWORK extraction failure and endless buffering.
                install(ContentNegotiation) { json(kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }) }
                install(HttpTimeout) {
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                    connectTimeoutMillis = CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = SOCKET_TIMEOUT_MS
                }
            }
            val tube = InnerTube(client)
            // Remote player configs come from the Zemer/Faraday config table when a
            // context is available (see [playerConfigRepository]); anonymous
            // watch-page resolution still works when the store is off.
            val configStore = RemotePlayerConfigStore(client, playerConfigRepository)
            val cipher = YouTubeCipherService(client, configStore)
            // When watch-page config parsing fails (IllegalStateException) the parser
            // falls back to the embed page; see withEmbeddedConfigFallback.
            val configParser = YtConfigParserImpl(client, tube, configStore).withEmbeddedConfigFallback()
            // With a context supplied, the extractor can mint WEB_BOTGUARD PO tokens;
            // otherwise `tokenProvider` is null and the secondary constructor falls back
            // to UnavailableTokenProvider.
            val built = InnerTubeExtractor(
                configParser = configParser,
                cipherService = cipher,
                innerTube = tube,
                tokenProvider = tokenProvider,
            )
            httpClient = client
            innerTube = tube
            cipherService = cipher
            extractor = built
            built
        }
    }

    // -- StreamBackend --

    override suspend fun resolve(
        videoId: String,
        freshNonce: String,
        excludedClients: Set<String>
    ): StreamBackend.Resolution = withContext(Dispatchers.IO) {
        val active = requireExtractor()
        // innertubex only appends `cpn=` when the nonce is a 16-char CPN; the resolver
        // may hand us a UUID, so normalise while still honouring a caller-supplied CPN.
        val nonce = freshNonce.takeIf(::isValidCpn) ?: nonceProvider()
        val mergedExclusions = excludedClients + failedClients(videoId)
        val result = try {
            active.extract(
                videoId = videoId,
                hints = ContentHints(wantVideo = false),
                excludedClients = mergedExclusions,
                audioQuality = AudioQuality.HIGH,
                clientPlaybackNonce = nonce
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamResolveException) {
            markFailedClients(videoId, e)
            throw NoPlayableStreamException(e.reason.name.lowercase())
        } catch (e: Exception) {
            throw NoPlayableStreamException("extraction_failed")
        }
        if (result == null) throw NoPlayableStreamException(NO_STREAM_REASON)
        // A SABR hit is returned as a "sabr://" handle that needs the library's SABR
        // transport; Media3 cannot play it, so reject it here rather than hand back a
        // URL that is guaranteed to fail downstream. HLS manifests are left alone.
        if (result.audioUrl.startsWith("sabr", ignoreCase = true)) {
            markFailed(videoId, result.clientName)
            throw NoPlayableStreamException(SABR_REASON)
        }
        toResolution(result)
    }

    private fun toResolution(stream: ExtractedStream): StreamBackend.Resolution {
        val now = clock()
        val expiresAtMillis = stream.expiresAt
            // Leave a margin so a URL is never handed out right at its expiry.
            ?.let { it.toEpochMilliseconds() - EXPIRY_SAFETY_MILLIS }
            ?.coerceAtLeast(now + MIN_TTL_MILLIS)
            ?: (now + DEFAULT_URL_TTL_MILLIS)
        return StreamBackend.Resolution(
            url = stream.audioUrl,
            client = stream.clientName,
            expiresAtMillis = expiresAtMillis,
            // Carried through to the resolver/cache so the player attaches the
            // client's required request headers (User-Agent/Referer/...) to fetches.
            headers = stream.headers,
            // Per-stream loudness (if the extractor found it) drives ReplayGain-lite
            // normalization in CadencePlayerService; null disables it for the item.
            loudnessDb = stream.loudnessDb
        )
    }

    // -- CredentialRefresher --

    /**
     * Innertubex exposes real refresh hooks, so no instance recreation is needed:
     * - `InnerTube.fetchFreshVisitorData()` rotates the anonymous session identity.
     * - `YouTubeCipherService.refreshAfterStreamRejection()` drops stale player/EJS
     *   solver caches that survive a YouTube-side rejection, and (delegating to the
     *   [RemotePlayerConfigStore]) force-refreshes the player-config table. The store
     *   refresh is a safe no-op when the repository is disabled or the URL is not on
     *   the store's allowlist.
     * - The token provider's attestation is torn down so the next mint recreates the
     *   BotGuard pipeline against the fresh session (the old one may be rejected).
     * Failed clients are cleared so the next attempt may retry every client.
     */
    override suspend fun refreshAfterStreamRejection() {
        clients.clear()
        val tube = innerTube ?: return
        val cipher = cipherService ?: return
        withContext(Dispatchers.IO) {
            try {
                tube.fetchFreshVisitorData()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A failed visitor-data rotation must not abort the resolver's retry.
            }
            try {
                cipher.refreshAfterStreamRejection()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
            val provider = tokenProvider
            if (provider != null) {
                try {
                    provider.invalidateAttestation()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // A failed attestation reset must not abort the resolver's retry.
                }
            }
        }
    }

    // -- ClientFailureStore --

    override fun failedClients(videoId: String): Set<String> {
        val entries = clients[videoId] ?: return emptySet()
        val now = clock()
        val live = HashSet<String>(entries.size)
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (client, markedAt) = iterator.next()
            if (now - markedAt < failureTtlMillis) live += client else iterator.remove()
        }
        if (live.isEmpty()) clients.remove(videoId, entries)
        return live
    }

    override fun clear(videoId: String) {
        clients.remove(videoId)
    }

    override fun markFailed(videoId: String, client: String) {
        if (client.isBlank()) return
        clients.getOrPut(videoId) { ConcurrentHashMap() }[client] = clock()
    }

    /**
     * Mark the clients the extractor reported as tried-and-rejected. Diagnostics
     * carry per-attempt outcomes; only non-successful attempts are excluded so a
     * client that merely timed out once is retried after the TTL.
     */
    private fun markFailedClients(videoId: String, error: StreamResolveException) {
        val attempts = error.diagnostics?.attempts ?: return
        for (attempt in attempts) {
            val client = attempt.clientName
            if (client.isBlank()) continue
            if (attempt.outcome.equals("success", ignoreCase = true)) continue
            markFailed(videoId, client)
        }
    }

    // -- lifecycle --

    /** Releases the OkHttp dispatcher/thread pool. Idempotent. */
    override fun close() {
        if (closed) return
        closed = true
        val tube = innerTube
        val client = httpClient
        extractor = null
        cipherService = null
        innerTube = null
        httpClient = null
        clients.clear()
        runCatching { tube?.close() }
        runCatching { client?.close() }
        // Best-effort WebView teardown: close() is suspend and hops to the main thread,
        // so run it fire-and-forget on a dedicated scope instead of blocking close().
        if (tokenProvider != null) {
            providerCloseScope.launch { runCatching { tokenProvider?.close() } }
        }
    }

    companion object {
        /** Matches `PlaybackNonceKt.CPN_ALPHABET` expectations: 16 url-safe chars. */
        private const val CPN_LENGTH = 16

        /** Negative client-failure TTL, aligned with the resolver's 60 s negative cache. */
        private const val DEFAULT_FAILURE_TTL_MS = 60_000L

        /** Applied when a stream carries no `expire` parameter (HLS / SABR endpoints). */
        private val DEFAULT_URL_TTL_MILLIS = 1.hours.inWholeMilliseconds

        private const val EXPIRY_SAFETY_MILLIS = 60_000L
        private const val MIN_TTL_MILLIS = 60_000L
        private const val NO_STREAM_REASON = "no_playable_stream"
        private const val SABR_REASON = "sabr_unsupported"

        private const val REQUEST_TIMEOUT_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val SOCKET_TIMEOUT_MS = 30_000L

        internal fun isValidCpn(value: String): Boolean =
            value.length == CPN_LENGTH && value.all {
                it.isLetterOrDigit() || it == '-' || it == '_'
            }
    }
}
