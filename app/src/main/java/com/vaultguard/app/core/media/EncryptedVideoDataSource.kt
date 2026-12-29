package com.vaultguard.app.core.media

import android.media.MediaDataSource
import com.vaultguard.app.core.crypto.VideoCrypto
import java.io.File
import java.io.IOException

/**
 * 给 MediaMetadataRetriever 等系统媒体组件使用的只读随机访问数据源：
 * 按偏移直接读取 SYV1 分块密文并按需解密，全程不产生明文临时文件。
 *
 * 主要用于从「已加密入库的视频」回填首帧缩略图（如旧版本导入的 m3u8 视频），
 * 也用于 UC 导入完成后的缩略图生成。读取/校验失败时按 EOF 处理，由调用方回退占位图。
 */
class EncryptedVideoDataSource(
    file: File,
    id: String,
    key: ByteArray
) : MediaDataSource() {

    private val reader: VideoCrypto.Reader = VideoCrypto.openReader(file, key, id)
    private val size: Long = reader.size

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position < 0 || position >= size) return -1
        return try {
            reader.read(position, buffer, offset, length)
        } catch (_: IOException) {
            -1
        } catch (_: Throwable) {
            -1
        }
    }

    override fun getSize(): Long = size

    @Synchronized
    override fun close() {
        runCatching { reader.close() }
    }
}
