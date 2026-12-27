package com.cadence.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cadence.app.config.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen in-app Spotify sign-in, rendered as part of the (full-screen) settings
 * screen so the WebView gets real layout height. A [WebView] loads Spotify's
 * authorize page and intercepts the `cadence://spotify-callback` redirect right
 * there — no system-browser round trip, no "Open in Cadence?" prompt.
 *
 * Robustness:
 *  - `loadUrl` is deferred until the WebView is attached to a window (loading
 *    earlier is the classic cause of a blank first paint on some devices).
 *  - A top progress bar (driven by `onProgressChanged`) makes "still loading"
 *    distinguishable from "broken".
 *  - On a load error we surface a fallback to the external browser.
 *
 * [onResult] fires on the main thread with `(success, message)`. [onUseBrowser]
 * falls back to the external-browser PKCE flow (its fresh state/verifier supersede
 * the one started here).
 */
@Composable
fun SpotifyConnectScreen(
    prefs: SharedPreferences,
    scope: CoroutineScope,
    onResult: (success: Boolean, message: String?) -> Unit,
    onUseBrowser: () -> Unit
) {
    // remember runs during composition, i.e. before the WebView is created.
    val pending = remember { SpotifyAuth.newPendingOAuth(prefs) }
    var finished by remember { mutableStateOf(false) }

    // Progress / load-error state fed back from the WebView clients.
    var progress by remember { mutableIntStateOf(0) }
    var hasError by remember { mutableStateOf(false) }

    fun finish(success: Boolean, message: String?) {
        if (finished) return
        finished = true
        onResult(success, message)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sign in to Spotify",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { finish(false, null); onUseBrowser() }) {
                    Text(text = "Use browser instead", style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { finish(false, null) }) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (progress < 100 && !hasError && !finished) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            AndroidView(
                factory = { ctx ->
                    buildSpotifyWebView(
                        ctx,
                        pending,
                        prefs,
                        scope,
                        ::finish,
                        onProgress = { p, done ->
                            progress = p
                            if (done) hasError = false
                        },
                        onError = { hasError = true }
                    )
                },
                onRelease = { it.destroy() },
                // Bounded height instead of full-screen: a smaller viewport rasterizes
                // fewer tiles, which keeps low-end GPUs (e.g. Adreno on a low-RAM phone)
                // under their "tile memory limit" so the page actually draws.
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
            )
        }

        // Overlaid fallback when the page fails to load inside the WebView.
        if (hasError && !finished) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Couldn't load Spotify in-app.",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        text = "Continue in your browser instead.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(12.dp))
                    TextButton(onClick = { finish(false, null); onUseBrowser() }) {
                        Text(text = "Open in browser")
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun buildSpotifyWebView(
    context: Context,
    pending: SpotifyAuth.PendingOAuth,
    prefs: SharedPreferences,
    scope: CoroutineScope,
    finish: (Boolean, String?) -> Unit,
    onProgress: (Int, Boolean) -> Unit,
    onError: () -> Unit
): WebView = WebView(context).apply {
    // A blank/failed WebView must read as white, not the default black.
    setBackgroundColor(Color.WHITE)
    // The device's GPU compositor hits "tile memory limits exceeded, some content
    // may not draw" (seen in logcat) and paints the fully-loaded page black.
    // Forcing a software layer rasterizes on the CPU instead, bypassing the GPU tile
    // allocator. Negligible cost for a one-form login page, and it fixes the black screen.
    setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = false
        allowFileAccess = false
        allowContentAccess = false
        // Let repeated sign-ins reuse cached assets.
        cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
    }

    val clientId = SpotifyAuth.effectiveClientId(SettingsStore.load(prefs))
    val url = SpotifyAuth.buildAuthorizeUrl(clientId, pending)
    var didLoad = false
    Log.d(TAG, "build: client=$clientId url=$url")

    webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            Log.d(TAG, "progress $newProgress")
            onProgress(newProgress, newProgress >= 100)
        }

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            Log.w(TAG, "console[${message.sourceId()}] ${message.message()}")
            return true
        }
    }

    webViewClient = object : WebViewClient() {
        override fun onPageStarted(view: WebView, pageUrl: String, favicon: android.graphics.Bitmap?) {
            Log.d(TAG, "pageStarted $pageUrl")
        }

        override fun onPageFinished(view: WebView, pageUrl: String) {
            Log.d(TAG, "pageFinished $pageUrl title=${view.title}")
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri: Uri = request.url
            Log.d(TAG, "override? $uri")
            if (uri.scheme == "cadence" && uri.host == "spotify-callback") {
                // Interception means we're done with this WebView; kill it so a
                // later retry loads a fresh sign-in page.
                view.destroy()
                val code = uri.getQueryParameter("code")
                val error = uri.getQueryParameter("error")
                when {
                    // State mismatch: the callback did not come from this login attempt.
                    uri.getQueryParameter("state") != pending.state ->
                        finish(false, "Sign-in failed (state mismatch)")

                    code.isNullOrBlank() ->
                        finish(false, error?.let { "Spotify declined: $it" } ?: "Sign-in failed — try again")

                    else -> scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            SpotifyAuth.storeCodeExchange(prefs, code, pending.codeVerifier)
                        }
                        finish(ok, if (ok) null else "Spotify sign-in failed — try again")
                    }
                }
                return true
            }
            return false
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? = null

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            Log.w(TAG, "receivedError mainFrame=${request.isForMainFrame} code=${error.errorCode} ${error.description} url=${request.url}")
            // Only surface top-frame failures; sub-resource errors are common and
            // don't necessarily break the page.
            if (request.isForMainFrame) {
                onError()
            }
        }
    }

    // Defer the load to the next frame (after the view is attached to a window):
    // loading a WebView before it has a window is a known cause of a blank first
    // paint on some devices. `post` runs on the view's handler post-attach.
    post {
        if (!didLoad) {
            didLoad = true
            // `post` runs on the main handler after the view is attached, so the
            // load happens once the WebView has a window.
            Log.d(TAG, "post: loading $url")
            loadUrl(url)
        }
    }
}

private const val TAG = "SpotifyWebView"
