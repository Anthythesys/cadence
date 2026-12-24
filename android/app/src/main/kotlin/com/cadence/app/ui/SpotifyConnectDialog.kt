package com.cadence.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cadence.app.config.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen in-app Spotify sign-in: a [WebView] that loads Spotify's authorize
 * page and intercepts the `cadence://spotify-callback` redirect right there — no
 * system-browser round trip, no "Open in Cadence?" prompt.
 *
 * [onResult] fires on the main thread with `(success, message)`; the caller
 * dismisses the dialog and shows a snackbar. [onUseBrowser] falls back to the
 * external-browser PKCE flow (its fresh state/verifier supersede this one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyConnectDialog(
    prefs: SharedPreferences,
    scope: CoroutineScope,
    onResult: (success: Boolean, message: String?) -> Unit,
    onUseBrowser: () -> Unit
) {
    // remember runs during composition, i.e. before the WebView is created.
    val pending = remember { SpotifyAuth.newPendingOAuth(prefs) }
    var finished by remember { mutableStateOf(false) }

    fun finish(success: Boolean, message: String?) {
        if (finished) return
        finished = true
        onResult(success, message)
    }

    Dialog(
        onDismissRequest = { finish(false, null) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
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
                        contentDescription = "Cancel",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            AndroidView(
                factory = { ctx -> buildSpotifyWebView(ctx, pending, prefs, scope, ::finish) },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun buildSpotifyWebView(
    context: Context,
    pending: SpotifyAuth.PendingOAuth,
    prefs: SharedPreferences,
    scope: CoroutineScope,
    finish: (Boolean, String?) -> Unit
): WebView = WebView(context).apply {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
    }
    val clientId = SpotifyAuth.effectiveClientId(SettingsStore.load(prefs))
    loadUrl(SpotifyAuth.buildAuthorizeUrl(clientId, pending))

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri: Uri = request.url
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
    }
}
