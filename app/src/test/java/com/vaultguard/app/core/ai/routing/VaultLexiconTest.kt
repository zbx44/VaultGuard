package com.vaultguard.app.core.ai.routing

import com.vaultguard.app.core.ai.chat.ChatIntentRouter
import com.vaultguard.app.core.ai.tools.ToolDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.19.0 统一词表：结构完整性、无重复、与三路由口径一致 */
class VaultLexiconTest {

    @Test
    fun everyDomainHasUniqueSignals() {
        assertEquals(ToolDomain.values().toSet(), VaultLexicon.domainSignals.keys)
        VaultLexicon.domainSignals.forEach { (domain, words) ->
            assertTrue("$domain 应有信号词", words.isNotEmpty())
            assertEquals("$domain 信号词不应重复", words.size, words.distinct().size)
            assertTrue("$domain 信号词不应为空串", words.none { it.isBlank() })
        }
    }

    @Test
    fun sharedObjectsAreDeclaredOnce() {
        assertEquals(VaultLexicon.vaultObjects.size, VaultLexicon.vaultObjects.distinct().size)
        // 各域名词与域信号里的名词一致（同一份定义）
        assertTrue(VaultLexicon.vaultObjects.containsAll(VaultLexicon.ACCOUNT_NOUNS))
        assertTrue(VaultLexicon.vaultObjects.containsAll(VaultLexicon.MEDIA_NOUNS))
        assertTrue(VaultLexicon.vaultObjects.containsAll(VaultLexicon.NOTE_NOUNS))
        assertTrue(VaultLexicon.vaultObjects.containsAll(VaultLexicon.FILE_NOUNS))
        assertTrue(VaultLexicon.vaultObjects.containsAll(VaultLexicon.RAG_NOUNS))
    }

    @Test
    fun specialTriggersIncludeNoteCreatePhrases() {
        assertTrue(VaultLexicon.specialTriggers.containsAll(VaultLexicon.NOTE_CREATE_PHRASES))
        assertEquals(VaultLexicon.specialTriggers.size, VaultLexicon.specialTriggers.distinct().size)
    }

    @Test
    fun rulePlannerWordsComeFromUnifiedVocabulary() {
        assertTrue(VaultLexicon.ruleAccountWords.all { word ->
            word in VaultLexicon.ACCOUNT_NOUNS || word in VaultLexicon.ACCOUNT_CLUES
        })
        assertTrue(VaultLexicon.ruleMediaWords.all { it in VaultLexicon.MEDIA_NOUNS })
        val coreWrites = listOf("修改", "删除", "清空", "移除", "导出", "备份", "新增", "添加", "保存")
        assertTrue(coreWrites.all { it in VaultLexicon.ruleBlockWords })
        assertTrue(coreWrites.all { it in VaultLexicon.writeActions })
        assertTrue("打开" in VaultLexicon.ruleBlockWords && "打开" in VaultLexicon.strongActions)
    }

    @Test
    fun strongAndQuestionWordsDoNotOverlap() {
        assertTrue(VaultLexicon.strongActions.none { it in VaultLexicon.questionWords })
        assertTrue(VaultLexicon.questionWords.isNotEmpty())
        assertTrue(VaultLexicon.strongActions.isNotEmpty())
    }

    @Test
    fun maskedCompoundsDoNotTriggerVaultOperations() {
        (VaultLexicon.objectCompoundExclusions + VaultLexicon.actionCompoundExclusions).forEach { word ->
            assertFalse("「$word」不应被当成保险箱操作", ChatIntentRouter.isVaultOperation("${word}是什么"))
        }
    }
}
