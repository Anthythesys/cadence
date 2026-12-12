package com.cadence.app.update

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cadence.app.CadenceApp
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * UI state of the in-app update flow, owned by the [UpdateChecker] singleton.
 *
 * [visible] is what the banner renders: an update was found, it is actually newer, the APK is
 * known and the user has not dismissed *this* tag yet.
 */
data class UpdateUiState(
    val info: UpdateInfo? = null,
    val updateAvailable: Boolean = false,
    val checking: Boolean = false,
    val progress: UpdateDownloadProgress? = null,
    val downloadedFile: File? = null,
    val installing: Boolean = false,
    val error: String? = null,
    val dismissedTag: String? = null,
    val lastCheckedAtMs: Long = 0L
) {
    /** True when the banner should be on screen. */
    val visible: Boolean
        get() = info != null && updateAvailable && UpdateVersion.normalize(info.tagName) != dismissedTag

    /** True while the APK is being written to disk. */
    val downloading: Boolean get() = progress != null
}

/**
 * Process-wide owner of the update flow: release checks (silent on startup, manual on
 * demand), APK download progress and the hand-off to the system installer.
 *
 * The state is a plain [mutableStateOf] data class, so any composable reading
 * [UpdateChecker.state] recomposes on change — no ViewModel, no CompositionLocal, no
 * dependency on the Settings screen.
 *
 * Everything degrades silently: a rate-limited, offline or failed check just leaves the state
 * untouched (or records a short-lived [UpdateUiState.error]) and never throws.
 *
 * Integration from `MainActivity` (see the handoff report):
 * ```
 * UpdateChecker.checkOnStartup(app)   // once, e.g. in onCreate
 * UpdateBanner(app = app, modifier = Modifier.fillMaxWidth().padding(8.dp))  // bottom of Home
 * ```
 */
object UpdateChecker {

    /** Compose-readable state; assign via the [UpdateChecker] actions only. */
    var state: UpdateUiState by mutableStateOf(UpdateUiState())
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var startupDone = false
    @Volatile private var checkInFlight = false

    /** Action to resume once the user grants "install unknown apps" in system settings. */
    private enum class PendingAction { DOWNLOAD, INSTALL }

    @Volatile private var pendingActionAfterPermission: PendingAction? = null

    /**
     * Gates an update action on the "install unknown apps" permission.
     *
     * Without it the APK downloads fine but the system installer silently refuses the
     * handoff, which looks like a download stuck near 100%. On API 26+ this is a special
     * per-source permission with no runtime dialog, so we open the system settings screen
     * for Cadence and remember the action to resume when the user returns.
     */
    private fun ensureInstallPermission(app: CadenceApp, action: PendingAction): Boolean {
        val repo = app.updateRepository
        if (repo.canInstallUnknownApps()) return true
        pendingActionAfterPermission = action
        state = state.copy(
            error = "Grant 'Install unknown apps' permission for Cadence to install updates"
        )
        if (!repo.launchInstallPermissionSettings()) {
            state = state.copy(
                error = "Enable 'Install unknown apps' for Cadence in Android settings"
            )
        }
        return false
    }

    /**
     * Call from MainActivity on ON_RESUME. If the user just granted the install
     * permission we resume the action they were trying to perform.
     */
    fun onResume(app: CadenceApp) {
        val action = pendingActionAfterPermission ?: return
        if (!app.updateRepository.canInstallUnknownApps()) return
        pendingActionAfterPermission = null
        state = state.copy(error = null)
        when (action) {
            PendingAction.DOWNLOAD -> download(app)
            PendingAction.INSTALL -> install(app)
        }
    }

    /**
     * Silent startup check: restores the cached release (so the banner reappears after a
     * process restart until dismissed) and polls GitHub at most once per 6 h.
     * Idempotent — safe to call from both `CadenceApp.onCreate` and `MainActivity.onCreate`.
     */
    fun checkOnStartup(app: CadenceApp) {
        restore(app)
        if (startupDone) return
        startupDone = true
        launchCheck(app, force = false)
    }

    /** Manual "Check for updates": bypasses the 6 h throttle but not the rate limit. */
    fun checkNow(app: CadenceApp) = launchCheck(app, force = true)

    /** Downloads the pending release's APK, reporting progress into the state. */
    fun download(app: CadenceApp) {
        val info = state.info ?: return
        if (state.progress != null) return
        // Gate BEFORE fetching any bytes: without the install permission the download
        // succeeds but the installer handoff fails, leaving the user stuck at 99%.
        if (!ensureInstallPermission(app, PendingAction.DOWNLOAD)) return
        scope.launch {
            state = state.copy(
                progress = UpdateDownloadProgress.of(0, info.sizeBytes),
                error = null,
                downloadedFile = null
            )
            val repo = app.updateRepository
            val target = repo.apkFile(info.tagName)
            val file = repo.downloadApk(info.apkUrl, target) { downloaded, total ->
                state = state.copy(progress = UpdateDownloadProgress.of(downloaded, total))
            }
            if (file == null) {
                state = state.copy(progress = null, error = "Download failed — try again later")
            } else {
                state = state.copy(progress = null, downloadedFile = file)
            }
        }
    }

    /** Hands the downloaded APK to the system package installer. */
    fun install(app: CadenceApp) {
        val info = state.info ?: return
        // Defense in depth: the permission may have been revoked since the download.
        // Must run before dismiss() below, otherwise the banner is hidden for this tag.
        if (!ensureInstallPermission(app, PendingAction.INSTALL)) return
        val file = state.downloadedFile ?: app.updateRepository.apkFile(info.tagName)
        if (!file.exists()) {
            // Nothing staged yet: fetch it first, then the Install button becomes available.
            download(app)
            return
        }
        state = state.copy(installing = true, error = null)
        // Mark this tag as prompted BEFORE the installer takes over: after the
        // reinstall the app restarts with the same versionName and would otherwise
        // offer the very release it just installed all over again.
        dismiss()
        val started = app.updateRepository.launchInstall(file)
        state = if (started) {
            state.copy(installing = false)
        } else {
            state.copy(installing = false, error = "Could not open the system installer")
        }
    }

    /**
     * Hides the banner for this tag and persists the tag, so the user is prompted about the
     * same release only once.
     */
    fun dismiss() {
        val tag = state.info?.tagName ?: return
        state = state.copy(dismissedTag = UpdateVersion.normalize(tag))
        attachedApp?.let { app ->
            runCatching { app.updateRepository.markPrompted(tag) }
        }
    }

    /** Clears a transient error message (e.g. after the user acknowledged a toast). */
    fun clearError() {
        state = state.copy(error = null)
    }

    /** App instance attached by the last [launchCheck] / [restore], used by [dismiss]. */
    private var attachedApp: CadenceApp? = null

    /** Forgets the dismissed tag — used by tests and the "Check for updates" retry path. */
    fun reset() {
        state = UpdateUiState()
        startupDone = false
        checkInFlight = false
        pendingActionAfterPermission = null
    }

    private fun launchCheck(app: CadenceApp, force: Boolean) {
        if (checkInFlight && !force) return
        attachedApp = app
        checkInFlight = true
        state = state.copy(checking = true, error = null)
        scope.launch {
            try {
                val info = app.updateRepository.check(force = force)
                state = state.copy(
                    info = info,
                    updateAvailable = info?.let {
                        UpdateVersion.isUpdateAvailable(it.tagName, app.updateRepository.installedVersion)
                    } ?: false,
                    checking = false,
                    lastCheckedAtMs = System.currentTimeMillis(),
                    error = null
                )
            } finally {
                checkInFlight = false
            }
        }
    }

    /**
     * Re-reads the release cached in prefs so the banner reappears immediately after a process
     * restart (until it is dismissed). No network access.
     */
    private fun restore(app: CadenceApp) {
        attachedApp = app
        val pending = runCatching { app.updateRepository.loadPendingRelease() }.getOrNull() ?: return
        val newer = runCatching {
            UpdateVersion.isUpdateAvailable(pending.tagName, app.updateRepository.installedVersion)
        }.getOrDefault(false)
        val seen = runCatching { app.updateRepository.promptedTag() }.getOrNull()
        if (newer && state.info?.tagName != pending.tagName) {
            state = state.copy(
                info = pending,
                updateAvailable = true,
                dismissedTag = seen ?: state.dismissedTag
            )
        }
    }
}