// TokenProvider glue for Cadence's ported WebView PoToken minter.
// (The minter itself is adapted from Metrolist/Meld, see the potoken package files.)

package com.cadence.app.potoken

import android.content.Context
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind

/**
 * innertubex [TokenProvider] that mints WEB_BOTGUARD PO tokens in a [PoTokenWebView]
 * running the YouTube BotGuard pipeline ([po_token.html]).
 *
 * Safe to construct without an Activity: only the application context is needed, and the
 * WebView is not created until the first token mint. `context.applicationContext` is
 * resolved once up front so the provider stays valid for the process lifetime.
 */
class CadenceTokenProvider(context: Context) : TokenProvider {

    private val generator = PoTokenGenerator(context.applicationContext)

    override val capabilities: TokenProviderCapabilities =
        TokenProviderCapabilities(
            providers = setOf(PoTokenProviderKind.WEB_BOTGUARD),
            usesWebView = true,
        )

    /**
     * [visitorData] doubles as the minter's session key: a changed value forces a fresh
     * streaming-token mint. The minter takes no cookie of its own, so [cookie] is unused.
     */
    override suspend fun getPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? =
        generator.getWebClientPoToken(videoId, visitorData)?.let { token ->
            PoTokenResult(
                playerRequestToken = token.playerRequestPoToken,
                streamingDataToken = token.streamingDataPoToken,
                visitorData = visitorData,
            )
        }

    /**
     * Deliberate no-op: the BotGuard minter is bound to a session (visitor data), which the
     * interface's prewarm does not provide. Prewarming with an empty session would burn a
     * full WebView init and then force a second full init for the real session.
     */
    override suspend fun prewarm(cookie: String?) {
        // no-op, see KDoc
    }

    /** Tears down the minted attestation so the next [getPoToken] recreates the pipeline. */
    override suspend fun invalidateAttestation() {
        generator.invalidateAttestation()
    }

    /** Releases the WebView; idempotent. */
    override suspend fun close() {
        generator.close()
    }
}
