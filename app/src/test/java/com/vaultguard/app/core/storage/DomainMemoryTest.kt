package com.vaultguard.app.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainMemoryTest {

    @Test
    fun clearAllClearsEveryRegisteredDomain() {
        val memory = DomainMemory()
        val cleared = mutableListOf<String>()
        memory.register("vault") { cleared.add("vault") }
        memory.register("video-index") { cleared.add("video-index") }
        memory.register("notes") { cleared.add("notes") }
        assertEquals(setOf("vault", "video-index", "notes"), memory.domains().toSet())

        assertTrue(memory.clearAll().isEmpty())
        assertEquals(listOf("vault", "video-index", "notes"), cleared)
    }

    @Test
    fun failingDomainDoesNotBlockOthersAndIsReported() {
        val memory = DomainMemory()
        val cleared = mutableListOf<String>()
        memory.register("vault") { cleared.add("vault") }
        memory.register("broken") { error("清理失败") }
        memory.register("rag") { cleared.add("rag") }

        val failed = memory.clearAll()
        assertEquals(listOf("broken"), failed)
        assertEquals(listOf("vault", "rag"), cleared)
    }

    @Test
    fun registerReplacesExistingCleanerForSameDomain() {
        val memory = DomainMemory()
        val calls = mutableListOf<String>()
        memory.register("notes") { calls.add("old") }
        memory.register("notes") { calls.add("new") }

        assertTrue(memory.clearAll().isEmpty())
        assertEquals(listOf("new"), calls)
        assertEquals(listOf("notes"), memory.domains())
    }
}
