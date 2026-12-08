package com.cadence.app.data

/**
 * JUnit4 pure tests for [LrcParser] — no network, no Compose, no coroutines.
 * Tests cover: multi-timestamp lines, metadata tags, centisecond/millisecond timestamps,
 * plain-text fallback, ordering, empty/malformed input.
 */
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class LrcParserTest {

    @Test
    fun `parse multi-timestamp lines correctly`() {
        val lrc = """
            [00:01.00] Line one
            [00:05.00] Line two
            [01:10.50] Line three point five
            [02:15.05] Line five hundred ms
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(4, result.size)
        assertEquals(1000L, result[0].ms)
        assertEquals("Line one", result[0].text)
        assertEquals(5000L, result[1].ms)
        assertEquals("Line two", result[1].text)
        assertEquals(70500L, result[2].ms)
        assertEquals("Line three point five", result[2].text)
        assertEquals(135050L, result[3].ms)
        assertEquals("Line five hundred ms", result[3].text)
    }

    @Test
    fun `parse centisecond timestamps`() {
        val lrc = """
            [00:01.00] One hundredth of a second
            [00:02.30] Two point three
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(2, result.size)
        assertEquals(1000L, result[0].ms)      // 1*60000 + 0*1000 + 0*10 = 1000
        assertEquals(2300L, result[1].ms)      // 0*60000 + 2*1000 + 30*10 = 2300
    }

    @Test
    fun `parse millisecond timestamps`() {
        val lrc = """
            [00:01.001] One ms
            [00:02.456] Two point four five six
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(2, result.size)
        assertEquals(1001L, result[0].ms)      // 1*60000 + 0*1000 + 1 = 1001
        assertEquals(2456L, result[1].ms)      // 0*60000 + 2*1000 + 456 = 2456
    }

    @Test
    fun `parse metadata tags are ignored`() {
        val lrc = """
            [ar:Artist Name]
            [ti:Song Title]
            [al:Album Name]
            [length:3:45]
            [00:01.00] Real lyric line
            [00:05.00] Another lyric
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(2, result.size)
        assertEquals("Real lyric line", result[0].text)
        assertEquals("Another lyric", result[1].text)
        assertEquals(1000L, result[0].ms)
        assertEquals(5000L, result[1].ms)
    }

    @Test
    fun `parse plain text fallback`() {
        val lrc = """
            Just some lyrics without timestamps
            On multiple lines
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        // Plain text without timestamps yields empty list from parse()
        // (the caller should use toPlainSync for unsynced output)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `parse empty input returns empty list`() {
        val result = LrcParser.parse("")
        assertTrue(result.isEmpty())
    }

    @Test
    fun `parse null input returns empty list`() {
        val result = LrcParser.parse(null)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `parse blank input returns empty list`() {
        val result = LrcParser.parse("   \n\n  ")
        assertTrue(result.isEmpty())
    }

    @Test
    fun `parse ordering is ascending by timestamp`() {
        val lrc = """
            [00:10.00] Tenth
            [00:01.00] First
            [00:20.00] Twentieth
            [00:05.00] Fifth
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(4, result.size)
        assertEquals("First", result[0].text)
        assertEquals("Fifth", result[1].text)
        assertEquals("Tenth", result[2].text)
        assertEquals("Twentieth", result[3].text)
    }

    @Test
    fun `parse multiple timestamps per line`() {
        val lrc = """
            [00:01.00][00:05.00] Line with two timestamps
            [00:10.00] Single timestamp
        """.trimIndent()

        val result = LrcParser.parse(lrc)

        assertEquals(3, result.size)
        assertEquals("Line with two timestamps", result[0].text)
        assertEquals("Line with two timestamps", result[1].text)
        assertEquals("Single timestamp", result[2].text)
        assertEquals(1000L, result[0].ms)
        assertEquals(5000L, result[1].ms)
        assertEquals(10000L, result[2].ms)
    }

    @Test
    fun `parse handles CRLF line endings`() {
        val lrc = "[00:01.00] Line one\r\n[00:05.00] Line two\r\n"
        val result = LrcParser.parse(lrc)

        assertEquals(2, result.size)
        assertEquals(1000L, result[0].ms)
        assertEquals("Line one", result[0].text)
        assertEquals(5000L, result[1].ms)
        assertEquals("Line two", result[1].text)
    }

    @Test
    fun `toPlainSync converts synced LRC to plain text`() {
        val lrc = "[00:01.00] Hello world\n[00:05.00] How are you"
        val result = LrcParser.toPlainSync(lrc)
        assertEquals("Hello world\nHow are you", result)
    }

    @Test
    fun `toPlainSync empty input`() {
        val result = LrcParser.toPlainSync("")
        assertEquals("", result)
    }

    @Test
    fun `toPlainSync metadata only`() {
        val lrc = "[ar:Artist]\n[ti:Title]"
        val result = LrcParser.toPlainSync(lrc)
        assertEquals("", result)
    }
}