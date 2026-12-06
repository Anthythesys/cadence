package com.cadence.app.data

import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Index-only JVM tests for [DownloadRepository]. The networked [DownloadRepository.download]
 * path is not exercised here; instead a fake audio file is written straight into the injected
 * [filesDir] to verify the file/index bookkeeping without any traffic.
 */
class DownloadRepositoryTest {

    private val filesDir = File(System.getProperty("java.io.tmpdir"), "cadence_dfiles${System.nanoTime()}")
    private val indexDir = File(System.getProperty("java.io.tmpdir"), "cadence_dindex${System.nanoTime()}")
    private fun json(): Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun repo(): DownloadRepository = DownloadRepository(filesDir, indexDir, json = json())

    @Test
    fun `load returns empty when the index file is absent`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        assertTrue(repo().load().isEmpty())
    }

    @Test
    fun `isDownloaded is false when no file exists`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        assertFalse(repo().isDownloaded("abc"))
    }

    @Test
    fun `localPath is null when no file exists`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        assertNull(repo().localPath("abc"))
    }

    @Test
    fun `delete on a missing file returns false`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        assertFalse(repo().delete("nope"))
    }

    @Test
    fun `localPath and isDownloaded reflect an existing file on disk`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        val repo = repo()
        val f = File(filesDir, "xyz.m4a")
        f.writeText("fake-audio-bytes")

        assertTrue(repo.isDownloaded("xyz"))
        val path = repo.localPath("xyz")
        assertNotNull(path)
        assertEquals(f.absolutePath, path)
        // The index was not touched by a direct file write, so it stays empty.
        assertTrue(repo.load().isEmpty())
    }

    @Test
    fun `delete removes a stored file and its index entry`() {
        filesDir.mkdirs()
        indexDir.mkdirs()
        val repo = repo()
        File(filesDir, "del.m4a").writeText("data")

        // Seed an index entry for the file so delete also clears it.
        repo.saveIndex(
            listOf(
                DownloadedSong(
                    id = "del", title = "T", artist = "A",
                    fileName = "del.m4a", bytes = 4L, downloadedAt = 1L
                )
            )
        )
        assertEquals(1, repo.load().size)

        assertTrue(repo.delete("del"))
        assertFalse(repo.isDownloaded("del"))
        assertNull(repo.localPath("del"))
        assertTrue(repo.load().isEmpty(), "index entry must be removed on delete")
    }
}
