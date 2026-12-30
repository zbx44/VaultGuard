package com.vaultguard.app.core.note

import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteFulltextIndex
import com.vaultguard.app.core.model.NoteIndex
import com.vaultguard.app.core.model.NoteMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteCipherTest {

    private val vmk = ByteArray(32) { (it + 1).toByte() }
    private val otherVmk = ByteArray(32) { (it + 33).toByte() }

    private val sampleNote = Note(
        id = "note-1",
        title = "周三复盘",
        content = "讨论了排期调整，下周三前完成。",
        tags = listOf("工作", "复盘"),
        createdAt = 1000L,
        updatedAt = 2000L
    )

    @Test
    fun sealAndOpenNoteRoundTripWithoutPlaintextOnDisk() {
        val sealed = NoteCipher.sealNote(vmk, sampleNote)
        assertFalse("密文不应包含标题明文", sealed.contains("周三复盘"))
        assertFalse("密文不应包含正文明文", sealed.contains("排期调整"))
        assertFalse("密文不应包含标签明文", sealed.contains("复盘"))

        val opened = NoteCipher.openNote(vmk, sampleNote.id, sealed)
        assertNotNull(opened)
        assertEquals(sampleNote, opened)

        // 随机 IV：同一明文两次加密结果不同
        val sealedAgain = NoteCipher.sealNote(vmk, sampleNote)
        assertTrue(sealed != sealedAgain)
    }

    @Test
    fun noteFieldsIncludingTrashTimestampSurviveRoundTrip() {
        val trashed = sampleNote.copy(deletedAt = 5000L)
        val opened = NoteCipher.openNote(vmk, trashed.id, NoteCipher.sealNote(vmk, trashed))
        assertEquals(trashed, opened)
        assertTrue(opened!!.isTrashed)
    }

    @Test
    fun wrongKeyOrWrongNoteIdOrTamperingFailsClosed() {
        val sealed = NoteCipher.sealNote(vmk, sampleNote)
        assertNull("密钥不匹配必须失败", NoteCipher.openNote(otherVmk, sampleNote.id, sealed))
        assertNull("AAD 绑定的 noteId 不匹配必须失败", NoteCipher.openNote(vmk, "note-2", sealed))

        // 篡改密文中的一个字符
        val marker = "\"ciphertext\":\""
        val at = sealed.indexOf(marker)
        assertTrue("密文信封应包含 ciphertext 字段", at >= 0)
        val pos = at + marker.length
        val replacement = if (sealed[pos] == 'A') 'B' else 'A'
        val tampered = sealed.substring(0, pos) + replacement + sealed.substring(pos + 1)
        assertNull(NoteCipher.openNote(vmk, sampleNote.id, tampered))
        assertNull(NoteCipher.openNote(vmk, sampleNote.id, "不是 JSON"))
    }

    @Test
    fun sealAndOpenIndexRoundTrip() {
        val index = NoteIndex(
            notes = listOf(
                NoteMeta(
                    id = "note-1",
                    title = "周三复盘",
                    tags = listOf("工作"),
                    createdAt = 1000L,
                    updatedAt = 2000L,
                    charCount = 16,
                    preview = "讨论了排期调整"
                )
            )
        )
        val sealed = NoteCipher.sealIndex(vmk, index)
        assertFalse(sealed.contains("周三复盘"))
        assertEquals(index, NoteCipher.openIndex(vmk, sealed))
        assertNull(NoteCipher.openIndex(otherVmk, sealed))
        // 索引密文不能挪作笔记正文解密
        assertNull(NoteCipher.openNote(vmk, "note-1", sealed))
    }

    @Test
    fun sealAndOpenFulltextRoundTrip() {
        val index = NoteFulltext.build(listOf(sampleNote), now = 10L)
        val sealed = NoteCipher.sealFulltext(vmk, index)
        assertFalse(sealed.contains("排期"))
        val opened = NoteCipher.openFulltext(vmk, sealed)
        assertEquals(index, opened)
        assertTrue(NoteFulltext.search(opened!!, "排期").any { it.noteId == "note-1" })
        assertNull(NoteCipher.openFulltext(otherVmk, sealed))
        assertNull(NoteCipher.openIndex(vmk, sealed))
    }

    @Test
    fun emptyIndexesRoundTrip() {
        val index = NoteIndex()
        assertEquals(index, NoteCipher.openIndex(vmk, NoteCipher.sealIndex(vmk, index)))
        val ft = NoteFulltextIndex()
        assertEquals(ft, NoteCipher.openFulltext(vmk, NoteCipher.sealFulltext(vmk, ft)))
    }
}
