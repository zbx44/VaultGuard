package com.vaultguard.app.core.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** 私有目录内的图片密文文件存储，文件名仅为随机 UUID，不泄露任何图片信息 */
class EncryptedMediaStore(context: Context) {
    private val root = File(context.filesDir, "vault/media").apply { mkdirs() }
    private val mutex = Mutex()

    private fun file(id: String): File = File(root, "$id.enc")

    suspend fun write(id: String, sealed: ByteArray) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = file(id)
            val temp = File(root, "$id.tmp")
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

    suspend fun read(id: String): ByteArray? = withContext(Dispatchers.IO) {
        file(id).takeIf { it.exists() }?.readBytes()
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { file(id).delete() }
    }

    suspend fun purgeAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            root.listFiles()?.forEach { it.delete() }
        }
    }
}
