package com.vaultguard.app.core.file

import java.io.File

/**
 * 文件导入前的剩余空间检测与错误归类：
 * - [File.usableSpace] 对不存在的目录会返回 0（新装应用首次导入文件时 vault/files 尚未创建），
 *   直接拿它判断会把可用空间误判为 0，导致明明剩余几十 GB 却提示「手机剩余空间不足」；
 *   这里先确保目录存在，再逐级回退到已存在的上级目录；
 * - 所有目录都测不到时返回 0，由调用方跳过预检，交给实际写入失败来兜底，避免误拦截；
 * - 写入过程中抛出 ENOSPC / No space left 时按空间不足归类，而不是笼统的读取/写入失败。
 */
object FileSpace {

    /** 确保目录存在并返回自身 */
    fun ensureDir(dir: File): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** 目录所在分区的可用字节数；检测不到（<= 0）时返回 0 表示未知 */
    fun usableSpace(dir: File): Long {
        var cur: File? = ensureDir(dir)
        while (cur != null) {
            if (cur.exists()) {
                val space = cur.usableSpace
                if (space > 0L) return space
            }
            cur = cur.parentFile
        }
        return 0L
    }

    /** 空间未知时返回 true（不做误判），已知空间时要求留出 [marginBytes] 余量 */
    fun hasEnoughSpace(dir: File, needBytes: Long, marginBytes: Long = 0L): Boolean {
        if (needBytes <= 0L) return true
        val usable = usableSpace(dir)
        if (usable <= 0L) return true
        return usable >= needBytes + marginBytes
    }

    /** 是否为磁盘写满导致的失败（ENOSPC / No space left on device），沿异常链向上查找 */
    fun isNoSpaceError(t: Throwable?): Boolean {
        var cur = t
        var depth = 0
        while (cur != null && depth < 6) {
            val msg = cur.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space left", ignoreCase = true)
            ) return true
            cur = cur.cause
            depth++
        }
        return false
    }
}
