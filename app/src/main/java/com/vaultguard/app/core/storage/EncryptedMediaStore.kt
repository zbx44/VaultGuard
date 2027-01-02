package com.vaultguard.app.core.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 私有目录内的媒体密文存储：文件名仅为随机 UUID（可选 .thumb 后缀存视频缩略图密文），
 * 不泄露任何媒体信息。
 */
class EncryptedMediaStore(context: Context) {
    private val root = File(context.filesDir, "vault/media").apply { mkdirs() }
    private val mutex = Mutex()

    /** suffix 为空表示主文件（图片密文 / 视频分块密文），".thumb" 表示缩略图密文 */
    fun fileFor(id: String, suffix: String = ""): File = File(root, "$id$suffix.enc")

    fun rawFile(name: String): File = File(root, name)

    fun usableSpace(): Long = root.usableSpace

    suspend fun write(id: String, sealed: ByteArray, suffix: String = "") = withContext(Dispatchers.IO) {
        mutex.withLock {
            // 清空数据并重置应用后目录可能已被删除，写入前兜底重建
            if (!root.exists()) root.mkdirs()
            val target = fileFor(id, suffix)
            val temp = File(root, "$id$suffix.enc.tmp")
            FileOutputStream(temp).use { out ->
                out.write(sealed)
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                temp.delete()
                error("Failed to write encrypted media atomically")
            }
        }
    }

    suspend fun read(id: String, suffix: String = ""): ByteArray? = withContext(Dispatchers.IO) {
        fileFor(id, suffix).takeIf { it.exists() }?.readBytes()
    }

    /** 删除主文件与缩略图密文 */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            fileFor(id).delete()
            fileFor(id, ".thumb").delete()
        }
    }

    suspend fun purgeAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            root.listFiles()?.forEach { it.delete() }
        }
    }

    /** 把备份包解出的密文文件移入私有目录；文件名做白名单校验，防止路径穿越 */
    suspend fun restoreFile(source: File): Boolean = withContext(Dispatchers.IO) {
        if (!SAFE_NAME.matches(source.name)) return@withContext false
        mutex.withLock {
            val target = File(root, source.name)
            if (source.renameTo(target)) return@withLock true
            runCatching {
                source.inputStream().use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target.length() == source.length()
            }.getOrDefault(false)
        }
    }

    companion object {
        private val SAFE_NAME = Regex("[A-Za-z0-9._-]{1,96}")
    }
}
