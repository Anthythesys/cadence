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
        val state = QueueState(index = 0, positionMs = 0L)
        repo.save(state, listOf(song))

        val raw = File(tmpDir, "queue.json").readText()
        assertFalse(raw.contains("\"streamUrl\""), "must not persist streamUrl in JSON")
        assertFalse(raw.contains("\"url\""), "must not persist any url field in JSON")
        assertTrue(raw.contains("\"needsResolution\":true"), "needsResolution must be persisted as true for online items")
        // The persisted queue lives only in the songs array — the state must not keep a
        // second copy, which is what desynced the index from the list.
        assertFalse(raw.contains("\"items\""), "queue state must not persist a duplicate items list")
        // The observable queue starts empty and is fed by the single write funnel (save).
        assertEquals(null, QueueRepository(tmpDir, json()).queueState.value, "flow starts null until the first save/load")
        assertEquals(state to listOf(song), repo.queueState.value, "save must emit the new pair")
    }

    @Test
    fun `load restores songs and sets needsResolution = true for online items`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "yt2", title = "Rst", artist = "A", durationMs = 120000, localUri = null, needsResolution = true)
        val state = QueueState(index = 0, positionMs = 5000L)
        repo.save(state, listOf(song))

        val loaded = repo.load()
        assertTrue(loaded != null, "load must return a result for saved file")
        val (restoredState, restoredSongs) = loaded
        assertEquals(1, restoredSongs.size)
        assertEquals("yt2", restoredSongs[0].id)
        // After save+reload the needsResolution flag mirrors what was stored
        assertTrue(restoredSongs[0].needsResolution, "online item should still need resolution after reload")
        assertEquals(5000L, restoredState.positionMs)

        // replaceAll (what every play button uses) must round-trip the very list it was
        // given, unchanged in order, with the index/offset it was called with.
        val playlist = listOf(
            QueuedSong(id = "yt3", title = "T3", artist = "A", durationMs = 1000, localUri = null, needsResolution = true),
            QueuedSong(id = "yt4", title = "T4", artist = "A", durationMs = 2000, localUri = null, needsResolution = true)
        )
        repo.replaceAll(playlist, 1, 250L)
        val reloaded = repo.load()
        assertTrue(reloaded != null, "replaceAll must leave a loadable file")
        val (replacedState, replacedSongs) = reloaded
        assertEquals(playlist, replacedSongs, "persisted list must equal the played list, in order")
        assertEquals(1, replacedState.index)
        assertEquals(250L, replacedState.positionMs)

        // Files written before QueueState.items was removed carry that extra array;
        // ignoreUnknownKeys must keep them loadable.
        File(tmpDir, "queue.json").writeText(
            """
            [{"items":[{"id":"legacy","title":"Old","artist":"A","durationMs":1000,"localUri":null,"needsResolution":true,"source":"youtube"}],"index":0,"positionMs":0},
             [{"id":"legacy","title":"Old","artist":"A","durationMs":1000,"localUri":null,"needsResolution":true,"source":"youtube"}]]
            """.trimIndent()
        )
        val legacy = repo.load()
        assertTrue(legacy != null, "legacy files with an items array must still load")
        val (legacyState, legacySongs) = legacy
        assertEquals("legacy", legacySongs[0].id)
        assertEquals(0, legacyState.index)
        // A successful load emits into the observable queue (the tab's render source).
        assertEquals(legacy, repo.queueState.value, "load must emit the loaded pair into the flow")
    }

    @Test
    fun `load recovers from a torn write instead of throwing`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "yt1", title = "T", artist = "A", durationMs = 0, localUri = null, needsResolution = true)
        repo.save(QueueState(index = 0, positionMs = 0L), listOf(song))

        // Simulate the interleaved write the old non-atomic save() could produce.
        val raw = File(tmpDir, "queue.json").readText()
        File(tmpDir, "queue.json").writeText(raw + "esolution\":true}]]")

        val loaded = repo.load()
        assertEquals(1, loaded?.second?.size, "the leading complete document must still load")
        assertEquals("yt1", loaded?.second?.first()?.id)
    }

    @Test
    fun `load quarantines an unparseable queue file`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        repo.save(QueueState(index = 0, positionMs = 0L), listOf(QueuedSong("yt1", "T", "A", 0, null, true)))
        File(tmpDir, "queue.json").writeText("{not json at all]]")

        // Must not throw, and must leave a recoverable state for the next save.
        assertEquals(null, repo.load())
        assertTrue(File(tmpDir, "queue.json.corrupt").exists(), "the bad file is quarantined")
    }

    @Test
    fun `clear deletes the persistent file`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val song = QueuedSong(id = "del", title = "X", artist = "B", durationMs = 60000, localUri = null, needsResolution = true)
        repo.save(QueueState(), listOf(song))
        assertTrue(repo.hasSavedState())
        repo.clear()
        assertFalse(repo.hasSavedState())
        assertEquals(null, repo.queueState.value, "clear must emit null into the flow")
    }

    @Test
    fun `load on empty dir returns null`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        assertEquals(null, repo.load())
        assertEquals(null, repo.queueState.value, "empty dir: flow stays null after a failed load")
    }

    @Test
    fun `move keeps the playhead on the playing song when reordering before it`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val songs = listOf(
            QueuedSong(id = "a", title = "A", artist = "A", durationMs = 0, localUri = null, needsResolution = true),
            QueuedSong(id = "b", title = "B", artist = "B", durationMs = 0, localUri = null, needsResolution = true),
            QueuedSong(id = "c", title = "C", artist = "C", durationMs = 0, localUri = null, needsResolution = true)
        )
        repo.save(QueueState(index = 1, positionMs = 0L), songs) // playhead on b

        // Drag c (index 2) to the front. The playhead must stay on b, not drift to a.
        repo.move(2, 0)
        val loaded = repo.load()
        assertTrue(loaded != null, "move must leave a loadable file")
        val (state, reordered) = loaded
        assertEquals(listOf("c", "a", "b"), reordered.map { it.id }, "c moved to the front")
        assertEquals(2, state.index, "playhead must follow the playing song b, not drift to a")
        assertEquals("b", reordered[state.index].id, "the song at the playhead must still be the one that was playing")
    }

    @Test
    fun `move follows the playing song when it is the item being moved`() {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        val repo = QueueRepository(tmpDir, json())
        val songs = listOf(
            QueuedSong(id = "a", title = "A", artist = "A", durationMs = 0, localUri = null, needsResolution = true),
            QueuedSong(id = "b", title = "B", artist = "B", durationMs = 0, localUri = null, needsResolution = true),
            QueuedSong(id = "c", title = "C", artist = "C", durationMs = 0, localUri = null, needsResolution = true)
        )
        repo.save(QueueState(index = 1, positionMs = 0L), songs) // playhead on b

        // Drag b itself to the front. The playhead must follow b to its new slot.
        repo.move(1, 0)
        val loaded = repo.load()
        assertTrue(loaded != null, "move must leave a loadable file")
        val (state, reordered) = loaded
        assertEquals(listOf("b", "a", "c"), reordered.map { it.id }, "b moved to the front")
        assertEquals(0, state.index, "playhead must follow b to its new position 0")
        assertEquals("b", reordered[state.index].id)
    }
}

private fun File.deleteRecursively() {
    if (!exists()) return
    listFiles()?.forEach { it.deleteRecursively() }
    delete()
}
