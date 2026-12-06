package com.cadence.app.playback

import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueRepositoryTest {

    private val tmpDir = File(java.io.File(System.getProperty("java.io.tmpdir")), "cadence_qtest_${System.nanoTime()}")

    private fun json(): Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `save persists songs and queue state without stream URL fields`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "yt1", title = "T", artist = "A", durationMs = 180000, localUri = null, needsResolution = true)
        val state = QueueState(items = listOf(song), index = 0, positionMs = 0L)
        repo.save(state, listOf(song))

        val raw = File(tmpDir, "queue.json").readText()
        assertFalse(raw.contains("\"streamUrl\""), "must not persist streamUrl in JSON")
        assertFalse(raw.contains("\"url\""), "must not persist any url field in JSON")
        assertTrue(raw.contains("\"needsResolution\":true"), "needsResolution must be persisted as true for online items")
    }

    @Test
    fun `load restores songs and sets needsResolution = true for online items`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "yt2", title = "Rst", artist = "A", durationMs = 120000, localUri = null, needsResolution = true)
        val state = QueueState(items = listOf(song), index = 0, positionMs = 5000L)
        repo.save(state, listOf(song))

        val loaded = repo.load()
        assertTrue(loaded != null, "load must return a result for saved file")
        val (restoredState, restoredSongs) = loaded!!
        assertEquals(1, restoredSongs.size)
        assertEquals("yt2", restoredSongs[0].id)
        // After save+reload the needsResolution flag mirrors what was stored
        assertTrue(restoredSongs[0].needsResolution, "online item should still need resolution after reload")
        assertEquals(5000L, restoredState.positionMs)
    }

    @Test
    fun `clear deletes the persistent file`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "del", title = "X", artist = "B", durationMs = 60000, localUri = null, needsResolution = true)
        repo.save(QueueState(listOf(song)), listOf(song))
        assertTrue(repo.hasSavedState())
        repo.clear()
        assertFalse(repo.hasSavedState())
    }

    @Test
    fun `load on empty dir returns null`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        assertEquals(null, repo.load())
    }
}

private fun File.deleteRecursively() {
    if (!exists()) return
    listFiles()?.forEach { it.deleteRecursively() }
    delete()
}
