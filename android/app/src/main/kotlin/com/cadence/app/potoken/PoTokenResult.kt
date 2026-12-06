// Adapted from Metrolist/Meld (GPL-3.0), app/src/main/kotlin/com/metrolist/music/utils/potoken/.
// Copyright (c) Metrolist contributors. Licensed under GPL-3.0.

package com.cadence.app.potoken

/**
 * The two PO tokens minted by the WebView BotGuard pipeline: the streaming
 * (integrity) token and the per-video player-request token.
 *
 * [CadenceTokenProvider] maps this onto innertubex's `PoTokenResult` when
 * handing results to `InnerTubeExtractor`.
 */
class PoTokenResult(
    val playerRequestPoToken: String,
    val streamingDataPoToken: String,
)
