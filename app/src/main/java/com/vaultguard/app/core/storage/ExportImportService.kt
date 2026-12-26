package com.vaultguard.app.core.storage

import android.content.Context
import android.net.Uri
import com.vaultguard.app.core.crypto.VaultFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 导出/导入全程只搬运密文 JSON，不涉及任何明文 */
class ExportImportService {

    suspend fun exportToUri(context: Context, uri: Uri, rawEncryptedJson: String) =
        withContext(Dispatchers.IO) {
            val out = context.contentResolver.openOutputStream(uri)
                ?: error("Unable to open export destination")
            out.use { it.write(rawEncryptedJson.toByteArray(Charsets.UTF_8)) }
        }

    suspend fun readFromUri(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("Unable to open import source")
        input.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** 生成供系统分享面板使用的 .vault 文件（位于应用私有缓存目录） */
    suspend fun createShareFile(context: Context, rawEncryptedJson: String): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "vaultguard-$stamp.vault")
            file.writeText(rawEncryptedJson, Charsets.UTF_8)
            file
        }

    fun parse(raw: String): VaultFile = VaultFile.fromJson(raw.trim())
}
