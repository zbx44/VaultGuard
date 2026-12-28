package com.vaultguard.app.core.ai.chat

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun storedMessagesRoundTripAsJson() {
        val messages = ChatHistoryFile(
            listOf(
                StoredChatMessage(1, true, "找 GitHub 账号", "REPLY", 1000L, hasImage = false),
                StoredChatMessage(2, false, "已保存到「个人信息」：微信（账号密码，已加密）", "EXECUTED", 2000L)
            )
        )
        val encoded = json.encodeToString(ChatHistoryFile.serializer(), messages)
        val decoded = json.decodeFromString(ChatHistoryFile.serializer(), encoded)
        assertEquals(messages, decoded)
        assertEquals(2, decoded.messages.size)
        assertEquals("EXECUTED", decoded.messages[1].kind)
    }

    @Test
    fun oldFileWithMissingFieldsCanBeRead() {
        val decoded = json.decodeFromString(
            ChatHistoryFile.serializer(),
            """{"messages":[{"id":1,"fromUser":true,"text":"你好"}]}"""
        )
        assertEquals(1, decoded.messages.size)
        assertEquals("REPLY", decoded.messages[0].kind)
        assertEquals(0L, decoded.messages[0].timestamp)
        assertFalse(decoded.messages[0].hasImage)
    }

    @Test
    fun imageFlagIsPersisted() {
        val msg = StoredChatMessage(5, true, "把这个加到个人信息", hasImage = true, timestamp = 9L)
        val text = json.encodeToString(StoredChatMessage.serializer(), msg)
        assertTrue(text.contains("\"hasImage\":true"))
        assertEquals(msg, json.decodeFromString(StoredChatMessage.serializer(), text))
    }
}
