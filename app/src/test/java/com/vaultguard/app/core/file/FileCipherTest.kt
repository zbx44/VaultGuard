package com.vaultguard.app.core.file

import com.vaultguard.app.core.model.FileFulltextIndex
import com.vaultguard.app.core.model.FileIndex
import com.vaultguard.app.core.model.FileMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileCipherTest {

    private val vmk = ByteArray(32) { (it + 1).toByte() }
    private val otherVmk = ByteArray(32) { (it + 33).toByte() }

    private val sampleMeta = FileMeta(
        id = "f-1",
        name = "2026预算表.xlsx",
        folder = "工作/财务",
        mime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        size = 18_432L,
        addedAt = 1000L,
        updatedAt = 2000L
    )

    @Test
    fun sealAndOpenIndexRoundTripWithoutPlaintextOnDisk() {
        val index = FileIndex(files = listOf(sampleMeta))
        val sealed = FileCipher.sealIndex(vmk, index)
        assertFalse("密文不应包含文件名明文", sealed.contains("预算表"))
        assertFalse("密文不应包含文件夹明文", sealed.contains("财务"))
        assertFalse("密文不应包含 JSON 字段名", sealed.contains("files"))

        val opened = FileCipher.openIndex(vmk, sealed)
        assertNotNull(opened)
        assertEquals(index, opened)

        // 随机 IV：同一清单两次加密结果不同
        assertTrue(sealed != FileCipher.sealIndex(vmk, index))
    }

    @Test
    fun trashedFileMetaSurvivesRoundTrip() {
        val trashed = sampleMeta.copy(deletedAt = 5000L)
        val index = FileIndex(files = listOf(trashed))
        val opened = FileCipher.openIndex(vmk, FileCipher.sealIndex(vmk, index))
        assertEquals(index, opened)
        assertTrue(opened!!.files.single().isTrashed)
    }

    @Test
    fun aiDigestFieldsSurviveEncryptedIndexRoundTrip() {
        val withDigest = sampleMeta.copy(
            aiSummary = "差旅住宿与报销标准汇总",
            aiTags = listOf("财务", "报销"),
            aiSummaryAt = 3000L,
            aiModel = "Qwen3.5-0.8B-Q4_K_M"
        )
        val index = FileIndex(files = listOf(withDigest))
        val sealed = FileCipher.sealIndex(vmk, index)
        assertFalse("密文不应包含 AI 摘要明文", sealed.contains("差旅住宿"))
        assertFalse("密文不应包含 AI 标签明文", sealed.contains("报销"))
        val opened = FileCipher.openIndex(vmk, sealed)
        assertNotNull(opened)
        assertEquals(withDigest, opened!!.files.single())
    }

    @Test
    fun wrongKeyOrTamperingFailsClosed() {
        val sealed = FileCipher.sealIndex(vmk, FileIndex(files = listOf(sampleMeta)))
        assertNull("密钥不匹配必须失败", FileCipher.openIndex(otherVmk, sealed))

        // 篡改密文中的一个字符
        val marker = "\"ciphertext\":\""
        val at = sealed.indexOf(marker)
        assertTrue("密文信封应包含 ciphertext 字段", at >= 0)
        val pos = at + marker.length
        val replacement = if (sealed[pos] == 'A') 'B' else 'A'
        val tampered = sealed.substring(0, pos) + replacement + sealed.substring(pos + 1)
        assertNull(FileCipher.openIndex(vmk, tampered))
        assertNull(FileCipher.openIndex(vmk, "不是 JSON"))
        assertNull(FileCipher.openIndex(vmk, ""))
    }

    @Test
    fun sealAndOpenFulltextRoundTrip() {
        val metas = listOf(
            sampleMeta,
            FileMeta(id = "f-2", name = "旅行清单.md", folder = "个人", updatedAt = 3000L)
        )
        val index = FileSearch.build(metas, now = 10L)
        assertEquals(FileSearch.INDEX_VERSION, index.version)
        assertTrue(index.postings.isNotEmpty())

        val sealed = FileCipher.sealFulltext(vmk, index)
        assertFalse(sealed.contains("预算"))
        assertFalse(sealed.contains("旅行"))
        assertFalse(sealed.contains("\"postings\""))

        val opened = FileCipher.openFulltext(vmk, sealed)
        assertEquals(index, opened)
        assertEquals(listOf("f-1"), FileSearch.search(opened!!, "预算").map { it.fileId })
        assertNull(FileCipher.openFulltext(otherVmk, sealed))
    }

    @Test
    fun indexAndFulltextCiphertextsCannotBeSwapped() {
        val sealedIndex = FileCipher.sealIndex(vmk, FileIndex(files = listOf(sampleMeta)))
        val sealedFulltext = FileCipher.sealFulltext(vmk, FileFulltextIndex(updatedAt = 1L))
        // AAD 不同：清单密文不能当全文索引解密，反之亦然
        assertNull(FileCipher.openFulltext(vmk, sealedIndex))
        assertNull(FileCipher.openIndex(vmk, sealedFulltext))
        // 与笔记域密文也不互通
        val noteSealed = com.vaultguard.app.core.note.NoteCipher.sealIndex(
            vmk,
            com.vaultguard.app.core.model.NoteIndex()
        )
        assertNull(FileCipher.openIndex(vmk, noteSealed))
    }

    @Test
    fun emptyIndexesRoundTrip() {
        val index = FileIndex()
        assertEquals(index, FileCipher.openIndex(vmk, FileCipher.sealIndex(vmk, index)))
        val ft = FileFulltextIndex()
        assertEquals(ft, FileCipher.openFulltext(vmk, FileCipher.sealFulltext(vmk, ft)))
    }
}
