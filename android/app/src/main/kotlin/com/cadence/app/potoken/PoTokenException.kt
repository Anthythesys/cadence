// Adapted from Metrolist/Meld (GPL-3.0), app/src/main/kotlin/com/metrolist/music/utils/potoken/.
// Copyright (c) Metrolist contributors. Licensed under GPL-3.0.

package com.cadence.app.potoken

class PoTokenException(message: String) : Exception(message)

// to be thrown if the WebView provided by the system is broken
class BadWebViewException(message: String) : Exception(message)

fun buildExceptionForJsError(error: String): Exception {
    return if (error.contains("SyntaxError"))
        BadWebViewException(error)
    else
        PoTokenException(error)
}
