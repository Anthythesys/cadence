package com.cadence.app.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cadence.app.CadenceApp

/** How far a download has got, for the banner's progress text. */
private fun progressLabel(state: UpdateUiState): String {
    val progress = state.progress ?: return ""
    val total = progress.totalBytes
    val fraction = progress.fraction
    return when {
        fraction != null -> "Downloading ${(fraction * 100).toInt()}%"
        total != null -> "Downloading ${formatBytes(progress.downloadedBytes)} / ${formatBytes(total)}"
        else -> "Downloading ${formatBytes(progress.downloadedBytes)}"
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes.toDouble() / 1024
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return String.format("%.1f %s", value, units[unit])
}

/**
 * Bottom-of-screen banner offering a newer Cadence release.
 *
 * Renders nothing unless [UpdateUiState.visible] — an update was found, it is newer than the
 * installed build and this tag has not been dismissed. All actions flow through
 * [UpdateChecker] (check → download → install → dismiss), and every failure mode is surfaced
 * as a short line instead of a crash.
 *
 * Preferred integration (two lines, no state plumbing):
 * ```
 * UpdateBanner(app = app, modifier = Modifier.fillMaxWidth().padding(8.dp))
 * ```
 *
 * @param state     State to render; defaults to the [UpdateChecker] singleton so dropping the
 *                  parameter in is enough.
 * @param onDownload Called for the Download / retry action.
 * @param onInstall  Called once the APK has been staged.
 * @param onDismiss  Called for the "Not now" action.
 */
@Composable
fun UpdateBanner(
    state: UpdateUiState = UpdateChecker.state,
    modifier: Modifier = Modifier,
    onDownload: () -> Unit = {},
    onInstall: () -> Unit = {},
    onDismiss: () -> Unit = {}
) {
    if (!state.visible) return
    val info = state.info ?: return

    ElevatedCard(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                text = "Update available — ${info.tagName}",
                style = MaterialTheme.typography.titleMedium
            )
            if (info.title.isNotBlank() && info.title != info.tagName) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state.progress != null) {
                Text(
                    text = progressLabel(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val fraction = state.progress.fraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            } else if (state.error != null) {
                Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (info.notes.isNotBlank()) {
                Text(
                    text = info.notes.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        .take(120),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) { Text("Not now") }
                if (state.downloadedFile != null) {
                    TextButton(onClick = onInstall, enabled = !state.installing) {
                        Text(if (state.installing) "Opening…" else "Install")
                    }
                } else {
                    TextButton(onClick = onDownload) {
                        Text(if (state.progress != null) "Downloading…" else "Download")
                    }
                }
            }
        }
    }
}

/**
 * Zero-plumbing variant of [UpdateBanner] wired straight to the [UpdateChecker] singleton.
 *
 * Drop this at the bottom of the Home tab (or anywhere in the app); the banner only appears
 * when a newer release exists.
 */
@Composable
fun UpdateBanner(app: CadenceApp, modifier: Modifier = Modifier) {
    UpdateBanner(
        state = UpdateChecker.state,
        modifier = modifier,
        onDownload = { UpdateChecker.download(app) },
        onInstall = { UpdateChecker.install(app) },
        onDismiss = { UpdateChecker.dismiss() }
    )
}