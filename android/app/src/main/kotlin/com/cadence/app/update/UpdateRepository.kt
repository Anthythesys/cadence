package com.cadence.app.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** One asset attached to a GitHub release (only `browser_download_url` and `size` are used). */
@Serializable
data class GitHubAsset(
    val name: String? = null,
    val browser_download_url: String? = null,
    val size: Long? = null
)

/** The subset of a GitHub release object this feature reads (`/releases/latest`). */
@Serializable
data class GitHubRelease(
    val tag_name: String? = null,
    val name: String? = null,
    val body: String? = null,
    val assets: List<GitHubAsset> = emptyList(),
    val draft: Boolean? = null,
    val prerelease: Boolean? = null
)

/**
 * An available update, ready to be offered to the user.
 *
 * @param tagName   Normalized tag without the leading `v` (`0.1-alpha`).
 * @param title     Release name, falling back to the tag.
 * @param notes     Markdown release notes, blank when GitHub has none.
 * @param apkUrl    Direct download URL of the release's first `.apk` asset.
 * @param sizeBytes Asset size as reported by GitHub, when present.
 */
@Serializable
data class UpdateInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long?
)

/** Progress snapshot handed to the download callback. */
data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val fraction: Float?
) {
    companion object {
        fun of(downloaded: Long, total: Long?): UpdateDownloadProgress {
            val fraction = if (total != null && total > 0) {
                (downloaded.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
            } else {
                null
            }
            return UpdateDownloadProgress(downloaded, total, fraction)
        }
    }
}

/** Thrown by [UpdateRepository.downloadApk]'s peers when the HTTP layer rejects us. */
class UpdateDownloadException(message: String) : Exception(message)

/**
 * Checks GitHub for newer Cadence releases, downloads the APK and hands it to the system
 * installer through a `FileProvider`.
 *
 * **No new dependencies**: plain [OkHttpClient] (as `LyricsRepository`/`DownloadRepository`
 * do) and `kotlinx.serialization` for the small GitHub payloads. Every failure mode —
 * offline, HTTP 403/429 rate limiting, no releases at all, no `.apk` asset, junk tag names —
 * degrades to `null` (or `false`) instead of throwing, so the update path can never crash or
 * spam the UI.
 *
 * The check result is cached: no more than one call every [CHECK_INTERVAL_MS] (6 h), and the
 * last offered release is persisted so the banner survives a process restart until the user
 * dismisses it.
 *
 * @param context Application context — used for prefs, the cache dir and the install intent.
 * @param client  Injectable HTTP client (defaults to a client with the 10 s timeouts the
 *                public GitHub API needs; unit tests inject a stub).
 * @param json    Lenient JSON decoder, ignoring unknown GitHub keys.
 */
class UpdateRepository(
    private val context: Context,
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    private val prefs: SharedPreferences
        get() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * `versionName` of the running build (e.g. `0.1.0`) — the update baseline.
     *
     * Read from the package manager rather than `BuildConfig` (AGP 8 keeps the generated
     * `BuildConfig` class off by default and adding a gradle flag is out of scope here);
     * the value falls back to the manifest default when the lookup fails.
     */
    val installedVersion: String by lazy {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: FALLBACK_VERSION
    }

    // --- Release checking -------------------------------------------------------------

    /**
     * Polls `repos/Anthythesys/cadence/releases/latest` and returns the release when it is
     * newer than the installed [installedVersion].
     *
     * Returns null when: there is no connectivity, the check is throttled and nothing newer
     * was cached, GitHub rate-limits (403/429), the repo has no releases, no asset is an
     * `.apk`, the tag cannot be parsed, or the latest release is not actually newer.
     *
     * @param force Skips the 6 h throttle (manual "Check for updates"); still respects
     *              connectivity and rate limits.
     */
    suspend fun check(force: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
        if (!isOnline(context)) return@withContext loadPendingRelease()

        if (!force && !shouldCheckNow(lastCheckMs())) {
            return@withContext loadPendingRelease()
        }

        val fetched = try {
            fetchLatestRelease()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "release check failed: ${e.message}")
            null
        }

        // Always stamp the timestamp, even on a rate-limited response, so a throttled or
        // failed app instance does not hammer the unauthenticated API on the next launch.
        recordCheck()

        when (fetched) {
            null -> loadPendingRelease()
            else -> {
                if (UpdateVersion.isUpdateAvailable(fetched.tagName, installedVersion)) {
                    storePendingRelease(fetched)
                    fetched
                } else {
                    clearPendingRelease()
                    null
                }
            }
        }
    }

    /** Raw HTTP + JSON step, separated so [check] can own the caching policy. */
    private fun fetchLatestRelease(): UpdateInfo? {
        val request = Request.Builder()
            .url(RELEASES_LATEST_URL)
            // The GitHub REST API wants a versioned media type; without it some responses
            // are served in the deprecated default format.
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        client.newCall(request).execute().use { response ->
            // Unauthenticated clients are limited to 60 requests/hour per IP; 403 (and the
            // older "rate limit exceeded" 403s) plus 429 must degrade quietly.
            if (response.code == 403 || response.code == 429) {
                Log.w(TAG, "GitHub rate limit reached (HTTP ${response.code}) — skipping")
                return null
            }
            // A repo without any published release answers 404 here.
            if (response.code == 404) {
                Log.i(TAG, "no releases published yet")
                return null
            }
            if (!response.isSuccessful) {
                Log.w(TAG, "release check HTTP ${response.code}")
                return null
            }
            val body = response.body.string()
            return parseLatestRelease(body, json, installedVersion)
        }
    }

    /** The release currently cached in prefs, if any (used to redraw the banner). */
    fun loadPendingRelease(): UpdateInfo? {
        val raw = prefs.getString(KEY_PENDING_RELEASE, null) ?: return null
        return try {
            json.decodeFromString<UpdateInfo>(raw)
        } catch (e: Throwable) {
            null
        }
    }

    // --- Download + install -----------------------------------------------------------

    /** Directory APKs are staged in: `cacheDir/updates`. */
    fun updatesDir(): File = File(context.cacheDir, DIR_UPDATES).apply { mkdirs() }

    /** Staged APK path for [tagName]. */
    fun apkFile(tagName: String): File = File(updatesDir(), "cadence-${UpdateVersion.normalize(tagName)}.apk")

    /**
     * Streams the APK at [url] into [targetFile] (via a `.part` file renamed on success) and
     * reports (downloadedBytes, totalBytes) through [onProgress].
     *
     * @return the same [targetFile] when the download completed, null on any HTTP or I/O
     *         failure. Total bytes come from `Content-Length` and may be unknown (-1) when
     *         GitHub answers chunked.
     */
    suspend fun downloadApk(
        url: String,
        targetFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): File? = withContext(Dispatchers.IO) {
        val downloaded = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw UpdateDownloadException("HTTP ${response.code}")
                }
                val body = response.body
                val total = body.contentLength().takeIf { it > 0 }
                targetFile.parentFile?.mkdirs()
                val part = File(targetFile.parentFile, "${targetFile.name}.part")
                var written = 0L
                var reported = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            written += read
                            if (written - reported >= PROGRESS_STEP_BYTES) {
                                reported = written
                                onProgress(written, total)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(written, total)
                if (!part.renameTo(targetFile)) {
                    part.copyTo(targetFile, overwrite = true)
                    part.delete()
                }
                if (!targetFile.exists() || targetFile.length() == 0L) {
                    throw UpdateDownloadException("no bytes written")
                }
                targetFile
            }
        }.getOrElse {
            Log.w(TAG, "APK download failed:", it)
            targetFile.delete()
            null
        }
        // Keep the last good APK per tag; older tags' files only waste cache space.
        if (downloaded != null) {
            pruneOldApks(keep = targetFile)
        }
        downloaded
    }

    /**
     * Builds the installer [Intent] for [file], exposing it through the
     * `${applicationId}.fileprovider` authority declared in the manifest.
     *
     * Callers start it with `startActivity`; [launchInstall] adds the task flag needed when
     * the intent is fired from a non-Activity context.
     */
    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority(), file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Starts the system package installer for [file]. Returns false when no app can handle it. */
    fun launchInstall(file: File): Boolean {
        val intent = installIntent(file)
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "no installer available: ${e.message}")
            false
        }
    }

    /**
     * True when Cadence may install APKs from outside the Play Store.
     *
     * On API 26+ (our minSdk) this is a special permission granted per-source in
     * system settings — no runtime permission dialog exists for it. Without it the
     * system installer silently refuses the handoff after the APK has downloaded,
     * which looks to the user like a download stuck near 100%.
     */
    fun canInstallUnknownApps(): Boolean =
        try {
            context.packageManager.canRequestPackageInstalls()
        } catch (e: Throwable) {
            Log.w(TAG, "could not read install permission: ${e.message}")
            false
        }

    /**
     * Opens the system "Install unknown apps" screen for Cadence so the user can grant
     * the permission. Fired from an Application context, hence NEW_TASK.
     */
    fun launchInstallPermissionSettings(): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "no install-permission settings available: ${e.message}")
            false
        }
    }

    private fun fileProviderAuthority(): String = "${context.packageName}.fileprovider"

    // --- Throttle / prompt bookkeeping ------------------------------------------------

    /** Epoch millis of the last *attempted* check, 0 when never checked. */
    fun lastCheckMs(): Long = prefs.getLong(KEY_LAST_CHECK, 0L)

    /** Tag of the release the user has already been prompted about (null when none). */
    fun promptedTag(): String? = prefs.getString(KEY_SEEN_TAG, null)

    /** Records a check attempt for the 6 h throttle. */
    fun recordCheck() {
        prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    /** Remembers [tag] as prompted, so the user is asked about it only once. */
    fun markPrompted(tag: String) {
        prefs.edit().putString(KEY_SEEN_TAG, UpdateVersion.normalize(tag)).apply()
    }

    /** True when a *newer* release is waiting and has not been dismissed for this tag yet. */
    fun shouldPromptFor(info: UpdateInfo): Boolean {
        val seen = promptedTag() ?: return true
        return UpdateVersion.normalize(info.tagName) != seen
    }

    private fun storePendingRelease(info: UpdateInfo) {
        prefs.edit().putString(KEY_PENDING_RELEASE, json.encodeToString<UpdateInfo>(info)).apply()
    }

    private fun clearPendingRelease() {
        prefs.edit().remove(KEY_PENDING_RELEASE).apply()
    }

    // Keep staged APKs of superseded tags from filling the cache partition.
    private fun pruneOldApks(keep: File) {
        runCatching {
            updatesDir().listFiles()?.forEach { file ->
                if (file != keep) file.delete()
            }
        }
    }

    companion object {
        private const val TAG = "CadenceUpdate"
        private const val RELEASES_LATEST_URL =
            "https://api.github.com/repos/Anthythesys/cadence/releases/latest"
        private const val PREFS_NAME = "com.cadence.app.prefs"
        const val KEY_LAST_CHECK: String = "update_last_check_ms"
        const val KEY_SEEN_TAG: String = "update_seen_tag"
        private const val KEY_PENDING_RELEASE = "update_pending_release"
        private const val DIR_UPDATES = "updates"
        private const val USER_AGENT = "Cadence/1.0 (Android)"
        private const val PROGRESS_STEP_BYTES = 256L * 1024

        /** One network check per 6 hours; manual checks pass `force = true` instead. */
        const val CHECK_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L

        /** True when the device currently has an internet-capable network. */
        fun isOnline(context: Context): Boolean {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = manager.activeNetwork ?: return false
            val capabilities = manager.getNetworkCapabilities(network) ?: return false
            return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        /** Pure throttle test: true when a check is due (never checked, or interval elapsed). */
        fun shouldCheckNow(
            lastCheckMs: Long,
            nowMs: Long = System.currentTimeMillis(),
            intervalMs: Long = CHECK_INTERVAL_MS
        ): Boolean = lastCheckMs <= 0L || nowMs - lastCheckMs >= intervalMs

        /** Version assumed when the package-info lookup fails (never offered as an update). */
        private const val FALLBACK_VERSION = "0.0.0"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}

/**
 * Parses a `/releases/latest` payload into an [UpdateInfo] when it offers something newer
 * than [installedVersion].
 *
 * Pure function (no Android types, no I/O) so it can be unit-tested with a synthetic
 * fixture. Returns null for drafts, missing tags, missing `.apk` assets, unparseable tags
 * or releases that are not newer than the installed build.
 */
fun parseLatestRelease(
    payload: String,
    json: Json,
    installedVersion: String
): UpdateInfo? {
    val release = try {
        json.decodeFromString<GitHubRelease>(payload)
    } catch (e: Throwable) {
        return null
    }
    val tag = release.tag_name?.trim().orEmpty()
    if (tag.isEmpty()) return null
    val apk = pickApkAsset(release.assets) ?: return null
    val url = apk.browser_download_url?.trim().orEmpty()
    if (url.isEmpty()) return null
    if (!UpdateVersion.isUpdateAvailable(tag, installedVersion)) return null

    return UpdateInfo(
        tagName = UpdateVersion.normalize(tag),
        title = release.name?.trim()?.takeIf { it.isNotEmpty() } ?: tag,
        notes = release.body.orEmpty(),
        apkUrl = url,
        sizeBytes = apk.size
    )
}

/** First asset whose name or URL ends in `.apk` (case-insensitive); null when there is none. */
fun pickApkAsset(assets: List<GitHubAsset>): GitHubAsset? = assets.firstOrNull { asset ->
    val name = asset.name?.lowercase().orEmpty()
    val url = asset.browser_download_url?.lowercase().orEmpty()
    name.endsWith(".apk") || url.endsWith(".apk")
}