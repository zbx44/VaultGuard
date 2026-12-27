package com.vaultguard.app.core.media

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.vaultguard.app.core.crypto.VideoCrypto
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * 给 Media3 ExoPlayer 用的解密数据源：直接读取分块加密的视频密文，
 * 只解密播放器当前需要的分块（由 VideoCrypto.Reader 内部缓存最近一块），
 * 全程不产生任何明文临时文件。
 *
 * 密钥在 open() 时从内存会话取用；保险箱锁定后 VMK 会被清零，
 * 后续解密自然失败，从而无法继续播放。
 */
class VideoDataSource(
    private val file: File,
    private val id: String,
    private val keyProvider: () -> ByteArray
) : DataSource {

    private var reader: VideoCrypto.Reader? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        // 本地解密数据源不需要网络/传输统计
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        val opened = try {
            VideoCrypto.openReader(file, keyProvider(), id)
        } catch (t: Throwable) {
            throw IOException("无法打开加密视频：${t.message ?: t.javaClass.simpleName}", t)
        }
        val total = opened.size
        val start = dataSpec.position
        val length = dataSpec.length
        if (start < 0 || start > total) {
            opened.close()
            throw IOException("视频读取位置越界")
        }
        reader = opened
        uri = dataSpec.uri
        position = start
        remaining = if (length == -1L) total - start else minOf(length, total - start)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L) return -1
        val target = reader ?: throw IOException("视频数据源已关闭")
        val want = minOf(length.toLong(), remaining).toInt()
        val n = try {
            target.read(position, buffer, offset, want)
        } catch (e: GeneralSecurityException) {
            throw IOException("视频密文校验失败", e)
        } catch (e: IOException) {
            throw e
        } catch (t: Throwable) {
            throw IOException("读取加密视频失败", t)
        }
        if (n <= 0) return -1
        position += n
        remaining -= n
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reader?.close()
        reader = null
        uri = null
        position = 0L
        remaining = 0L
    }
}
