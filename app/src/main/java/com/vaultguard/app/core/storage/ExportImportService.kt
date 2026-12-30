package com.vaultguard.app.core.storage

import android.content.Context
import android.net.Uri
import com.vaultguard.app.core.crypto.VaultFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 一次导出的内容：
 *  - 没有视频、没有笔记、没有文件且图片较小时是旧版单 JSON（图片密文以 base64 放在 mediaArchives 中），保持与旧备份完全兼容；
 *  - 含视频 / 笔记 / 文件时是 ZIP 容器：vault.json + 原始加密媒体文件（media/）、加密笔记文件（notes/）
 *    以及加密文件密文与只含有效项的清单（files/），全程流式拷贝，不会把大视频或大文件读进内存。
 */
class BackupPayload(
    val vaultJson: String,
    val mediaFiles: List<File>,
    val noteFiles: List<File> = emptyList(),
    /** 加密文件密文（vault/files/<id>.enc） */
    val fileFiles: List<File> = emptyList(),
    /** 只含有效文件的加密清单（写入 ZIP 的 files/files-index.enc.json）；为空表示备份里没有文件 */
    val fileManifest: String? = null,
    val asZip: Boolean = false
)

/** 读取到的备份内容；Archive 的 tempDir 中存放解包出的密文文件（校验密码通过后才会移入保险箱） */
sealed interface BackupContent {
    data class LegacyJson(val vault: VaultFile) : BackupContent
    data class Archive(val vault: VaultFile, val tempDir: File) : BackupContent
}

/** 导出/导入全程只搬运密文，不涉及任何明文 */
class ExportImportService {

    suspend fun exportToUri(context: Context, uri: Uri, payload: BackupPayload) =
        withContext(Dispatchers.IO) {
            val out = context.contentResolver.openOutputStream(uri)
                ?: error("Unable to open export destination")
            out.use { writeBackup(it, payload) }
        }

    /** 生成供系统分享面板使用的 .vault 文件（位于应用私有缓存目录） */
    suspend fun createShareFile(context: Context, payload: BackupPayload): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "vaultguard-$stamp.vault")
            file.outputStream().use { writeBackup(it, payload) }
            file
        }

    fun parse(raw: String): VaultFile = VaultFile.fromJson(raw.trim())

    private fun writeBackup(out: OutputStream, payload: BackupPayload) {
        if (!payload.asZip) {
            out.write(payload.vaultJson.toByteArray(Charsets.UTF_8))
            out.flush()
            return
        }
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(VAULT_JSON_ENTRY))
        zip.write(payload.vaultJson.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        val buffer = ByteArray(128 * 1024)
        writeFiles(zip, MEDIA_DIR_PREFIX, payload.mediaFiles, buffer)
        writeFiles(zip, NOTES_DIR_PREFIX, payload.noteFiles, buffer)
        // 文件清单是文件名的唯一来源，必须先于密文写入（导入端按文件名白名单解包）
        payload.fileManifest?.let { manifest ->
            zip.putNextEntry(ZipEntry(FILES_DIR_PREFIX + FILES_MANIFEST_NAME))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        writeFiles(zip, FILES_DIR_PREFIX, payload.fileFiles, buffer)
        zip.finish()
        out.flush()
    }

    private fun writeFiles(zip: ZipOutputStream, prefix: String, files: List<File>, buffer: ByteArray) {
        for (file in files) {
            if (!file.exists() || !SAFE_FILE_NAME.matches(file.name)) continue
            zip.putNextEntry(ZipEntry(prefix + file.name))
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    zip.write(buffer, 0, n)
                }
            }
            zip.closeEntry()
        }
    }

    /**
     * 自动识别备份格式：ZIP（PK 开头）或旧版 JSON。
     * ZIP 中的媒体文件解到 tempDir；文件名为白名单校验，防止路径穿越。
     */
    suspend fun readBackup(context: Context, uri: Uri, tempDir: File): BackupContent =
        withContext(Dispatchers.IO) {
            val raw = context.contentResolver.openInputStream(uri) ?: error("Unable to open import source")
            BufferedInputStream(raw).use { input ->
                input.mark(16)
                val magic = ByteArray(4)
                val read = input.read(magic)
                input.reset()
                val isZip = read == 4 &&
                    magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() &&
                    magic[2] == 3.toByte() && magic[3] == 4.toByte()
                if (!isZip) {
                    val text = input.readBytes().toString(Charsets.UTF_8)
                    return@withContext BackupContent.LegacyJson(parse(text))
                }
                tempDir.mkdirs()
                var vaultJson: String? = null
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        if (!entry.isDirectory) {
                            when {
                                name == VAULT_JSON_ENTRY -> {
                                    vaultJson = readTextLimited(zip, MAX_VAULT_JSON_BYTES)
                                }
                                name.startsWith(MEDIA_DIR_PREFIX) -> {
                                    extractEntry(zip, tempDir, MEDIA_SUBDIR, name)
                                }
                                name.startsWith(NOTES_DIR_PREFIX) -> {
                                    extractEntry(zip, tempDir, NOTES_SUBDIR, name)
                                }
                                name.startsWith(FILES_DIR_PREFIX) -> {
                                    extractEntry(zip, tempDir, FILES_SUBDIR, name)
                                }
                            }
                        }
                        zip.closeEntry()
                    }
                }
                val json = vaultJson ?: error("备份包缺少 vault.json")
                BackupContent.Archive(parse(json), tempDir)
            }
        }

    /** 把 zip 条目流式解到 tempDir/<subDir>/ 下；文件名白名单校验防止路径穿越 */
    private fun extractEntry(zip: ZipInputStream, tempDir: File, subDir: String, entryName: String) {
        val fileName = entryName.substringAfterLast('/')
        if (!SAFE_FILE_NAME.matches(fileName)) return
        val dir = File(tempDir, subDir).apply { mkdirs() }
        val target = File(dir, fileName)
        target.outputStream().use { out -> zip.copyTo(out, 128 * 1024) }
    }

    private fun readTextLimited(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) error("vault.json 超出大小限制")
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }

    companion object {
        private const val VAULT_JSON_ENTRY = "vault.json"
        private const val MEDIA_DIR_PREFIX = "media/"
        private const val NOTES_DIR_PREFIX = "notes/"
        private const val FILES_DIR_PREFIX = "files/"
        private const val FILES_MANIFEST_NAME = "files-index.enc.json"
        /** 备份解包后的子目录名（与 ZIP 条目前缀对应） */
        const val MEDIA_SUBDIR = "media"
        const val NOTES_SUBDIR = "notes"
        const val FILES_SUBDIR = "files"
        private const val MAX_VAULT_JSON_BYTES = 64 * 1024 * 1024
        private val SAFE_FILE_NAME = Regex("[A-Za-z0-9._-]{1,96}")
    }
}
