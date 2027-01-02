package com.vaultguard.app.core.storage

import android.content.Context
import com.vaultguard.app.core.crypto.VaultFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** 私有目录内的原子密文文件存储：先写临时文件并 fsync，再原子替换，避免断电损坏 */
class VaultStore(context: Context) {
    private val root = File(context.filesDir, "vault").apply { mkdirs() }
    /** 保险箱私有目录（审计日志等辅助密文文件也存放于此） */
    val rootDir: File get() = root
    private val mainFile = File(root, "vault.enc.json")
    private val backupFile = File(root, "vault.enc.bak")
    private val tempFile = File(root, "vault.enc.tmp")
    private val mutex = Mutex()

    fun exists(): Boolean = mainFile.exists()

    suspend fun read(): VaultFile? = withContext(Dispatchers.IO) {
        if (!mainFile.exists()) null else VaultFile.fromJson(mainFile.readText(Charsets.UTF_8))
    }

    suspend fun write(file: VaultFile) = writeRaw(VaultFile.toJson(file))

    suspend fun writeRaw(raw: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!root.exists()) root.mkdirs()
            tempFile.delete()
            FileOutputStream(tempFile).use { out ->
                out.write(raw.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (mainFile.exists()) {
                runCatching { mainFile.copyTo(backupFile, overwrite = true) }
            }
            if (!tempFile.renameTo(mainFile)) {
                tempFile.delete()
                error("Failed to replace vault file atomically")
            }
        }
    }

    suspend fun readRaw(): String? = withContext(Dispatchers.IO) {
        if (!mainFile.exists()) null else mainFile.readText(Charsets.UTF_8)
    }
}
