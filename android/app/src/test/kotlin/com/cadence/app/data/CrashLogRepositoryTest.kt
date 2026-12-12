package com.cadence.app.data

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CrashLogRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newRepo(clock: () -> Long = { 1_700_000_000_000L }): Pair<CrashLogRepository, File> {
        val file = File(tempFolder.newFolder(), "crash_log.txt")
        return CrashLogRepository(file, clock) to file
    }

    @Test
    fun `read empty initially`() {
        val (repo) = newRepo()
        assertEquals("", repo.read())
    }

    @Test
    fun `append writes class name message and stack trace`() {
        val (repo) = newRepo()
        repo.append(Thread("worker"), IllegalStateException("boom"))
        val log = repo.read()
        assertTrue(log.contains("worker"), log)
        assertTrue(log.contains("IllegalStateException"), log)
        assertTrue(log.contains("boom"), log)
        assertTrue(log.contains("\tat "), log) // real stack frames were written
        assertTrue(log.contains("CrashLogRepositoryTest"), log)
    }

    @Test
    fun `multiple appends accumulate newest last`() {
        val (repo) = newRepo()
        repo.append(Thread("t1"), RuntimeException("first"))
        repo.append(Thread("t2"), RuntimeException("second"))
        val log = repo.read()
        assertTrue(log.contains("first"), log)
        assertTrue(log.contains("second"), log)
        assertTrue(log.contains("t1"), log)
        assertTrue(log.contains("t2"), log)
        assertTrue(log.indexOf("first") < log.indexOf("second"), log)
    }

    @Test
    fun `append includes cause chain`() {
        val (repo) = newRepo()
        val cause = IllegalArgumentException("root cause")
        repo.append(Thread("t"), IllegalStateException("outer", cause))
        val log = repo.read()
        assertTrue(log.contains("root cause"), log)
        assertTrue(log.contains("Caused by"), log)
    }

    @Test
    fun `clear drops the log`() {
        val (repo) = newRepo()
        repo.append(Thread("t"), RuntimeException("boom"))
        assertTrue(repo.read().isNotEmpty())
        repo.clear()
        assertEquals("", repo.read())
    }

    @Test
    fun `cap keeps the tail and respects the limit`() {
        val text = "0123456789".repeat(20) // 200 ASCII bytes
        val capped = CrashLogRepository.cap(text, 50)
        assertEquals(50, capped.length)
        assertEquals(text.takeLast(50), capped)
        assertTrue(capped.toByteArray(Charsets.UTF_8).size <= 50)
        assertEquals("abc", CrashLogRepository.cap("abc", 10))
        assertEquals("", CrashLogRepository.cap("abc", 0))
    }

    @Test
    fun `cap never splits a multibyte character`() {
        val text = "a€".repeat(10) // 3 bytes per pair
        val capped = CrashLogRepository.cap(text, 10)
        assertTrue(capped.toByteArray(Charsets.UTF_8).size <= 10)
        assertTrue(!capped.contains("\uFFFD"), capped)
    }

    @Test
    fun `append caps the file at MAX_BYTES`() {
        val (repo, file) = newRepo()
        val filler = "x".repeat(2000)
        repeat(50) { repo.append(Thread("t$it"), RuntimeException("message-$it: $filler")) }
        val text = repo.read()
        assertTrue(file.length() <= CrashLogRepository.MAX_BYTES, "${file.length()}")
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= CrashLogRepository.MAX_BYTES)
        assertTrue(text.contains("message-49"), text.takeLast(200))
    }

    @Test
    fun `clock injection produces the supplied timestamp`() {
        val (repo) = newRepo(clock = { 1_234_567_890_123L })
        repo.append(Thread("clocked"), RuntimeException("timed"))
        val log = repo.read()
        assertTrue(log.contains("timestamp=1234567890123"), log)
        assertTrue(log.contains("2009-02-13 23:31:30.123"), log)
    }
}
