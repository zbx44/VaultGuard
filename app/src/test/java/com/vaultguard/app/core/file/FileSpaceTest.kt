package com.vaultguard.app.core.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class FileSpaceTest {

    private fun tempRoot(): File = Files.createTempDirectory("vault-files-space").toFile().apply { deleteOnExit() }

    @Test
    fun nonexistentNestedDirIsCreatedBeforeMeasuringSoFirstImportIsNotRejected() {
        // 复现 v1.14.0 首次加密文件失败：vault/files 不存在时 usableSpace 为 0，被误判成手机剩余空间不足
        val root = tempRoot()
        val nested = File(root, "vault/files")
        assertFalse(nested.exists())
        assertEquals(0L, nested.usableSpace) // Java 对不存在的目录返回 0

        val space = FileSpace.usableSpace(nested)
        assertTrue(nested.exists())
        assertTrue(space > 0L)

        assertTrue(FileSpace.hasEnoughSpace(nested, needBytes = 1024L, marginBytes = 32L * 1024 * 1024))
        // 声明空间远大于实际可用空间时仍应判为不足（比如声明 1 PB）
        assertFalse(FileSpace.hasEnoughSpace(nested, needBytes = Long.MAX_VALUE / 2, marginBytes = 0L))
    }

    @Test
    fun unknownNeedOrMissingAncestorsDoNotBlockImport() {
        val root = tempRoot()
        val dir = File(root, "a/b/c")
        assertTrue(FileSpace.hasEnoughSpace(dir, needBytes = 0L, marginBytes = 1024L))
        assertTrue(FileSpace.hasEnoughSpace(dir, needBytes = -1L, marginBytes = 1024L))
        // 目录被成功创建后必然能测到空间，不会出现「有目录却测成 0」的误拦截
        assertTrue(FileSpace.usableSpace(dir) > 0L)
        assertTrue(dir.exists())
        assertTrue(FileSpace.hasEnoughSpace(dir, needBytes = 1L, marginBytes = 0L))
    }

    @Test
    fun noSpaceErrorsAreDetectedThroughCauseChain() {
        assertTrue(FileSpace.isNoSpaceError(IOException("write failed: No space left on device")))
        assertTrue(FileSpace.isNoSpaceError(RuntimeException("加密失败", IOException("ENOSPC"))))
        assertFalse(FileSpace.isNoSpaceError(IOException("Permission denied")))
        assertFalse(FileSpace.isNoSpaceError(IllegalStateException()))
        assertFalse(FileSpace.isNoSpaceError(null))
    }
}
