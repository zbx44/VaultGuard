package com.vaultguard.app.core.file

import com.vaultguard.app.core.crypto.VideoCrypto
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * 文件内容加密（v1.12 文件域）：
 * 直接复用已验证的 SYV1 分块 AES-256-GCM 格式（[VideoCrypto]，不改动其格式与代码），
 * 以 "file:<fileId>" 作为分块 AAD 中的 id 命名空间：
 * - 文件密文与视频密文即使随机 ID 相同也无法互相解密（AAD 不一致）；
 * - 支持大文件流式加密与按需随机读取，内存占用恒定（默认 1 MiB 一块）；
 * - 密文文件只包含头部与分块，看不到原文件名、类型或明文内容。
 */
object FileCrypto {
    const val CHUNK_SIZE = VideoCrypto.DEFAULT_CHUNK_SIZE

    /** 传给 SYV1 的命名空间化 ID：与视频（原样 UUID）和缩略图等用途隔离 */
    fun aadId(fileId: String): String = "file:$fileId"

    fun encryptToFile(
        vmk: ByteArray,
        fileId: String,
        input: InputStream,
        target: File,
        chunkSize: Int = CHUNK_SIZE
    ): VideoCrypto.Meta = VideoCrypto.encryptToFile(vmk, aadId(fileId), input, target, chunkSize)

    fun openReader(file: File, vmk: ByteArray, fileId: String): VideoCrypto.Reader =
        VideoCrypto.openReader(file, vmk, aadId(fileId))

    fun decryptToStream(file: File, vmk: ByteArray, fileId: String, out: OutputStream) =
        VideoCrypto.decryptToStream(file, vmk, aadId(fileId), out)
}
