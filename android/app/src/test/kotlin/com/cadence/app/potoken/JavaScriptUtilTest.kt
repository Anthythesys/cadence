package com.cadence.app.potoken

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the ported BotGuard wire-format helpers in
 * [com.cadence.app.potoken.parseChallengeData] and friends (JavaScriptUtil.kt): challenge parsing, integrity-token parsing,
 * the YouTube base64 variant, and Uint8Array embedding. Pure logic — no network,
 * WebView or Android framework involved.
 */
class JavaScriptUtilTest {

    private fun json(text: String) = Json.parseToJsonElement(text)

    // -- stringToU8 / u8ToBase64 --

    @Test
    fun stringToU8EmbedsDecimalBytes() {
        assertEquals("new Uint8Array([97,98,99])", stringToU8("abc"))
        assertEquals("new Uint8Array([])", stringToU8(""))
    }

    @Test
    fun u8ToBase64UsesYouTubeVariantAlphabet() {
        // "97,98,99" is bytes "abc" -> standard base64 "YWJj" (no + or /, so identical).
        assertEquals("YWJj", u8ToBase64("97,98,99"))

        // Bytes that force '+' and '/' characters in standard base64:
        // FB BF 00 -> "+78A" -> they must come back as '-' / '_' in the YouTube variant.
        val bytes = byteArrayOf(0xFB.toByte(), 0xBF.toByte(), 0x00)
        val expected = java.util.Base64.getEncoder()
            .encodeToString(bytes)
            .replace("+", "-")
            .replace("/", "_")
        val commaJoined = bytes.joinToString(",") { it.toUByte().toString() }
        assertEquals(expected, u8ToBase64(commaJoined))
        // sanity: the fixture really exercises the substituted alphabet
        assertTrue("fixture should map a '+' char", expected.contains("-"))
    }

    @Test
    fun parseIntegrityTokenDataDecodesTokenAndTtl() {
        val (u8, ttlSeconds) = parseIntegrityTokenData("""[ "YWJj", 7200 ]""")
        assertEquals("new Uint8Array([97,98,99])", u8)
        assertEquals(7200L, ttlSeconds)
    }

    // -- parseChallengeData --

    private val challengeArray =
        """["mid-1", null, null, "hash-3", "prog-4", "global-5", null, "blob-7"]"""

    @Test
    fun parseChallengeDataPlainPath() {
        val out = json(parseChallengeData("""[ $challengeArray, null ]"""))
        assertChallengeFields(out, safe = null, trusted = null)
    }

    @Test
    fun parseChallengeDataExtractsWrappedScriptAndUrlValues() {
        val wrapped = """["mid-1", ["https://script.example/s.js"], ["https://res.example/r"], "hash-3", "prog-4", "global-5", null, "blob-7"]"""
        val out = json(parseChallengeData("""[ $wrapped, null ]"""))
        val interpreter = out.jsonObject["interpreterJavascript"]!!.jsonObject
        assertEquals("https://script.example/s.js", interpreter["privateDoNotAccessOrElseSafeScriptWrappedValue"]!!.jsonPrimitive.content)
        assertEquals("https://res.example/r", interpreter["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"]!!.jsonPrimitive.content)
        assertChallengeFields(out, safe = "https://script.example/s.js", trusted = "https://res.example/r")
    }

    @Test
    fun parseChallengeDataDescrambledPath() {
        val scrambled = scrambleToYouTubeBase64(challengeArray)
        val out = json(parseChallengeData("""[ [ ], "$scrambled" ]"""))
        assertChallengeFields(out, safe = null, trusted = null)
    }

    private fun assertChallengeFields(out: kotlinx.serialization.json.JsonElement, safe: String?, trusted: String?) {
        val obj = out.jsonObject
        assertEquals("mid-1", obj["messageId"]!!.jsonPrimitive.content)
        assertEquals("hash-3", obj["interpreterHash"]!!.jsonPrimitive.content)
        assertEquals("prog-4", obj["program"]!!.jsonPrimitive.content)
        assertEquals("global-5", obj["globalName"]!!.jsonPrimitive.content)
        assertEquals("blob-7", obj["clientExperimentsStateBlob"]!!.jsonPrimitive.content)
        val interpreter = obj["interpreterJavascript"]!!.jsonObject
        if (safe == null) {
            assertEquals(JsonNull, interpreter["privateDoNotAccessOrElseSafeScriptWrappedValue"])
        } else {
            assertEquals(safe, interpreter["privateDoNotAccessOrElseSafeScriptWrappedValue"]!!.jsonPrimitive.content)
        }
        if (trusted == null) {
            assertEquals(JsonNull, interpreter["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"])
        } else {
            assertEquals(trusted, interpreter["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"]!!.jsonPrimitive.content)
        }
    }

    /**
     * Inverts [parseChallengeData]'s descramble: base64-decode, add 97 to every byte,
     * then encode back in the YouTube base64 variant ('+'->'-', '/'->'_' '='->'.').
     */
    private fun scrambleToYouTubeBase64(originalJson: String): String {
        val scrambledBytes = originalJson.toByteArray().map { (it - 97).toByte() }.toByteArray()
        return java.util.Base64.getEncoder()
            .encodeToString(scrambledBytes)
            .replace("+", "-")
            .replace("/", "_")
            .replace("=", ".")
    }
}
