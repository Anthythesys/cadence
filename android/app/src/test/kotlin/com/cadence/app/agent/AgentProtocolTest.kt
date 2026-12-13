package com.cadence.app.agent

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `command deserializes minimal action`() {
        val cmd = json.decodeFromString<AgentCommand>("""{"action":"next"}""")
        assertEquals("next", cmd.action)
        assertEquals(null, cmd.id)
    }

    @Test
    fun `command deserializes full play_song payload`() {
        val cmd = json.decodeFromString<AgentCommand>(
            """{"action":"play_song","id":"abc","title":"Song","artist":"Artist","thumbnailUrl":"http://img"}"""
        )
        assertEquals("play_song", cmd.action)
        assertEquals("abc", cmd.id)
        assertEquals("Song", cmd.title)
        assertEquals("Artist", cmd.artist)
        assertEquals("http://img", cmd.thumbnailUrl)
    }

    @Test
    fun `command ignores unknown fields`() {
        val cmd = json.decodeFromString<AgentCommand>(
            """{"action":"seek","positionMs":12345,"unknown":"ignored"}"""
        )
        assertEquals("seek", cmd.action)
        assertEquals(12345L, cmd.positionMs)
    }

    @Test
    fun `response success serializes with items`() {
        val response = AgentResponse.success(
            "check_queue", "2 songs",
            data = mapOf("index" to "0"),
            items = listOf(mapOf("id" to "a", "title" to "Song A"))
        )
        val text = json.encodeToString(response)
        val back = json.decodeFromString<AgentResponse>(text)
        assertTrue(back.ok)
        assertEquals("check_queue", back.action)
        assertEquals("0", back.data["index"])
        assertEquals("Song A", back.items[0]["title"])
    }

    @Test
    fun `response error serializes`() {
        val response = AgentResponse.error("bad", "need id")
        val back = json.decodeFromString<AgentResponse>(json.encodeToString(response))
        assertFalse(back.ok)
        assertEquals("need id", back.message)
    }

    @Test
    fun `action catalog contains all documented actions`() {
        assertTrue(AgentActions.ALL.contains(AgentActions.PLAY_SONG))
        assertTrue(AgentActions.ALL.contains(AgentActions.CHECK_QUEUE))
        assertTrue(AgentActions.ALL.contains(AgentActions.LIKE_SONG))
        assertTrue(AgentActions.ALL.contains(AgentActions.REFRESH_RECOMMENDED))
        assertTrue(AgentActions.ALL.contains(AgentActions.SELECT_PLAYLIST))
    }
}
