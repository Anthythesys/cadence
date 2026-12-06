package com.cadence.app.data

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * A locally downloaded audio track plus its index metadata.
 *
 * @param id          Stable track id (matches [PlaylistSong.id]); the on-disk file is `<id>.m4a`.
 * @param title       Display title at download time.
 * @param artist      Display artist at download time.
 * @param thumbnailUrl Optional thumbnail URL captured at download time.
 * @param fileName    The concrete file name on disk (typically `<id>.m4a`).
 * @param bytes       Downloaded size in bytes.
 * @param downloadedAt Milliseconds epoch when the download completed.
 */
@Serializable
data class DownloadedSong(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val fileName: String,
    val bytes: Long,
    val downloadedAt: Long
)

/**
 * Downloads and indexes locally-saved audio.
 *
 * Audio files live in [filesDir] as `<id>.m4a` (written atomically via a `.part`
 * temp file that is renamed on success). A JSON index, `downloads.json`, lives in
 * [indexDir] so the pure index logic is JVM-testable by injecting both dirs, the
 * [client] and [json].
 *
 * The search layer does not know a direct audio URL at search time. Callers (the
 * UI/player) first resolve the track with [com.cadence.app.playback.ResilientStreamResolver],
 * then feed the returned `url` and `headers` into [download]. This keeps the network
 * request isolated so the JSON index can be unit-tested without any traffic.
 *
 * @param filesDir Where `<id>.m4a` audio files are stored (typically
 *                 `context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)`).
 * @param indexDir Where `downloads.json` is stored (typically `File(fileDir, "downloads")`).
 */
class DownloadRepository(
    val filesDir: File,
    val indexDir: File,
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    private val indexFile: File get() = File(indexDir, FILE_NAME)

    /** Returns every indexed download. Empty when the index is absent or malformed. */
    fun load(): List<DownloadedSong> {
        if (!indexFile.exists()) return emptyList()
        return try {
            json.decodeFromString<List<DownloadedSong>>(indexFile.readText())
        } catch (e: Throwable) {
            emptyList()
        }
    }

    /**
     * Downloads [audioUrl] (with [headers]) for [song] into [filesDir] and records it in the index.
     *
     * The body is streamed to a `.part` temp file and atomically renamed to `<id>.m4a`.
     * Returns the [DownloadedSong] on success, or `null` when the request fails, the server
     * errors, or writing the file fails. Never throws; only coroutine cancellation propagates.
     *
     * @param onProgress Optional callback invoked periodically with (downloadedBytes, totalBytes).
     *                   Default is a no-op so existing callers (and unit tests) don't need to change.
     */
    suspend fun download(
        song: PlaylistSong,
        audioUrl: String,
        headers: Map<String, String>,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): DownloadedSong? = withContext(Dispatchers.IO) {
        val entry = runCatching {
            val request = okhttp3.Request.Builder()
                .url(audioUrl)
                // googlevideo throttles clients without a recognised User-Agent;
                // the player uses the same one (CadencePlayerService).
                .header("User-Agent", USER_AGENT)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            val response = client.newCall(request).execute()
            try {
                if (!response.isSuccessful) {
                    return@runCatching null
                }
                val body = response.body
                if (body == null) {
                    return@runCatching null
                }
                val contentLength = body.contentLength()
                filesDir.mkdirs()
                val target = File(filesDir, "${song.id}.m4a")
                val part = File(filesDir, "${song.id}.m4a.part")

                val inputStream = body.byteStream()
                val outputStream = java.io.FileOutputStream(part)
                val buffer = ByteArray(64 * 1024)
                var bytesWritten: Long = 0
                var lastReported: Long = 0
                var read: Int
                while (inputStream.read(buffer).also { read = it } != -1) {
                    outputStream.write(buffer, 0, read)
                    bytesWritten += read
                    // Report progress roughly every 1 MB (delta-based: an exact
                    // modulo check would essentially never fire on network reads)
                    if (bytesWritten - lastReported >= 1024 * 1024) {
                        lastReported = bytesWritten
                        onProgress(bytesWritten, contentLength)
                    }
                }
                outputStream.flush()
                outputStream.close()
                inputStream.close()
                onProgress(bytesWritten, contentLength)
                outputStream.flush()
                outputStream.close()
                inputStream.close()

                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                }
                part.delete()

                DownloadedSong(
                    id = song.id,
                    title = song.title,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    fileName = target.name,
                    bytes = target.length(),
                    downloadedAt = System.currentTimeMillis()
                )
            } finally {
                response.close()
            }
        }.getOrNull()

        if (entry != null) {
            val current = load().filterNot { it.id == entry.id }
            saveIndex(current + entry)
            // Final progress callback with total bytes
            onProgress(entry.bytes, entry.bytes)
        }
        entry
    }

    /** Absolute path of the stored file for [id], or null when it is not present on disk. */
    fun localPath(id: String): String? = File(filesDir, "$id.m4a").takeIf { it.exists() }?.absolutePath

    /** True when [id]'s audio file exists on disk. */
    fun isDownloaded(id: String): Boolean = File(filesDir, "$id.m4a").exists()

    /**
     * Deletes the stored file and index entry for [id].
     *
     * @return true when an audio file was present and removed, false otherwise.
     */
    fun delete(id: String): Boolean {
        val target = File(filesDir, "$id.m4a")
        val fileExisted = target.exists()
        if (fileExisted) target.delete()
        val current = load()
        val filtered = current.filterNot { it.id == id }
        if (filtered.size != current.size) saveIndex(filtered)
        return fileExisted
    }

    /** Persists [list] as the full download index. */
    fun saveIndex(list: List<DownloadedSong>) {
        indexDir.mkdirs()
        indexFile.writeText(json.encodeToString<List<DownloadedSong>>(list))
    }

    private companion object {
        const val FILE_NAME = "downloads.json"
        private const val TAG = "CadenceDL"
        private const val USER_AGENT = "Cadence/1.0"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .build()
    }
}
