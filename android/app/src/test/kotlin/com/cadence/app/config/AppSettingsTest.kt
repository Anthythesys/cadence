package com.cadence.app.config

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `agent api is off and tokenless by default`() {
        val s = AppSettings()
        assertFalse(s.agentApiEnabled)
        assertEquals("", s.agentApiToken)
    }

    @Test
    fun `older pref blobs without agent keys still load`() {
        // A settings blob written before the automation setting existed.
        val legacy = """{"maxConsecutiveErrors":4,"themeMode":"dark","autoQueueEnabled":true}"""

        val loaded = json.decodeFromString<AppSettings>(legacy)

        assertFalse(loaded.agentApiEnabled)
        assertEquals("", loaded.agentApiToken)
        // Unrelated settings survive.
        assertEquals("dark", loaded.themeMode)
    }

    @Test
    fun `agent api settings round trip`() {
        val s = AppSettings(agentApiEnabled = true, agentApiToken = "abc123")

        val back = json.decodeFromString<AppSettings>(json.encodeToString(s))

        assertTrue(back.agentApiEnabled)
        assertEquals("abc123", back.agentApiToken)
    }
}