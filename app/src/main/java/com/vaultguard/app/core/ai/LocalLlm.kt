package com.vaultguard.app.core.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.vaultguard.app.core.media.LlmImagePreparer
import com.vaultguard.llm.LlmClient
import com.vaultguard.llm.LlmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/** 本地模型安装状态（模型存放在应用私有目录，不随 APK 打包） */
data class LlmModelStatus(
    val installed: Boolean = false,
    val modelBytes: Long = 0L,
    val mmprojBytes: Long = 0L
) {
    val totalBytes: Long get() = modelBytes + mmprojBytes
}

/**
 * 应用侧本地 LLM 门面：
 * - 管理两个模型文件（主模型 GGUF + mmproj 视觉投影）的导入 / 删除 / 状态；
 * - 通过 llmcore 的 [LlmClient] 把推理交给独立 `:llm` 进程，锁定或关闭时释放内存。
 */
class LocalLlm(context: Context) {

    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "llm")
    private val client = LlmClient(appContext)

    private val modelFile: File get() = File(dir, MODEL_FILE)
    private val mmprojFile: File get() = File(dir, MMPROJ_FILE)

    fun status(): LlmModelStatus {
        val model = modelFile.takeIf { it.isFile }?.length() ?: 0L
        val mmproj = mmprojFile.takeIf { it.isFile }?.length() ?: 0L
        return LlmModelStatus(model > 0L && mmproj > 0L, model, mmproj)
    }

    /**
     * 从系统文件选择器（SAF）导入模型文件：按文件名区分主模型与 mmproj，
     * 逐个复制为临时文件 → 校验 GGUF 魔数 → 原子替换。支持只补充其中一个文件。
     */
    suspend fun importModels(uris: List<Uri>, onProgress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            // 替换模型文件前先释放 :llm 进程里的旧模型
            runCatching { client.releaseModel() }

            val targets = LinkedHashMap<File, Uri>()
            for (uri in uris) {
                val name = displayName(uri).lowercase(Locale.ROOT)
                if (!name.endsWith(".gguf")) continue
                if (name.contains("mmproj")) targets[mmprojFile] = uri else targets[modelFile] = uri
            }
            if (targets.isEmpty()) error("请选择 .gguf 模型文件（主模型 + 文件名含 mmproj 的视觉投影文件）")

            for ((target, uri) in targets) {
                val expected = sizeOf(uri)
                val need = expected + 128L * 1024 * 1024
                if (expected > 0 && dir.usableSpace < need) {
                    error("手机剩余空间不足：需要约 ${fmtMb(need)}，当前可用 ${fmtMb(dir.usableSpace)}")
                }
                val part = File(dir, target.name + ".part")
                part.delete()
                try {
                    val declared = expected
                    val stream = appContext.contentResolver.openInputStream(uri)
                        ?: error("无法读取所选文件：${target.name}")
                    stream.use { input ->
                        FileOutputStream(part).use { out ->
                            val buf = ByteArray(1 shl 20)
                            var copied = 0L
                            var lastPermille = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                copied += n
                                val permille = if (declared > 0) ((copied * 1000) / declared).toInt() else 0
                                if (declared > 0 && permille / 50 != lastPermille / 50) {
                                    lastPermille = permille
                                    onProgress("正在导入 ${target.name}… ${permille / 10}%")
                                }
                            }
                            out.flush()
                            runCatching { out.fd.sync() }
                        }
                    }
                    if (!hasGgufMagic(part)) error("${target.name} 不是有效的 GGUF 文件")
                    if (part.length() < 1024L * 1024) error("${target.name} 文件过小，可能不是有效模型")
                    target.delete()
                    if (!part.renameTo(target)) error("写入模型文件失败：${target.name}")
                } catch (t: Throwable) {
                    part.delete()
                    throw t
                }
            }
            val st = status()
            when {
                st.installed -> "本地模型已导入（共 ${fmtMb(st.totalBytes)}）"
                st.modelBytes > 0 -> "已导入主模型，还需导入 mmproj 视觉投影文件（文件名含 mmproj）"
                else -> "已导入视觉投影文件，还需导入主模型 GGUF（如 Qwen3.5-0.8B-Q4_K_M.gguf）"
            }
        }

    /** 对图片字节做一次多模态推理；无模型时抛出带中文原因的异常 */
    suspend fun describeImage(jpegBytes: ByteArray, instruction: String, maxTokens: Int = 200): String =
        withContext(Dispatchers.IO) {
            val model = modelFile
            val mmproj = mmprojFile
            if (!model.isFile || !mmproj.isFile) error("尚未导入本地模型文件，请先到「设置 → 本地 AI 模型」导入")
            val prepared = LlmImagePreparer.prepare(jpegBytes) ?: error("图片预处理失败")
            try {
                client.loadModel(model.absolutePath, mmproj.absolutePath, LlmConfig())
                val prompt = LlmClient.MEDIA_MARKER + "\n" + instruction
                cleanOutput(client.describeImage(prepared, prompt, maxTokens))
            } finally {
                prepared.fill(0)
            }
        }

    /** 纯文本生成（ActionPlan JSON 等）；无模型时抛出带中文原因的异常 */
    suspend fun generateText(prompt: String, maxTokens: Int = 220): String =
        withContext(Dispatchers.IO) {
            val model = modelFile
            val mmproj = mmprojFile
            if (!model.isFile || !mmproj.isFile) error("尚未导入本地模型文件，请先到「设置 → 本地 AI 模型」导入")
            client.loadModel(model.absolutePath, mmproj.absolutePath, LlmConfig())
            cleanOutput(client.generateText(prompt, maxTokens))
        }

    suspend fun releaseMemory() {
        withContext(Dispatchers.IO) { runCatching { client.releaseModel() } }
    }

    suspend fun deleteModels(): Unit = withContext(Dispatchers.IO) {
        runCatching { client.releaseModel() }
        modelFile.delete()
        mmprojFile.delete()
        Unit
    }

    private fun displayName(uri: Uri): String {
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    private fun sizeOf(uri: Uri): Long = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        0L
    }.getOrDefault(0L)

    companion object {
        const val MODEL_FILE = "qwen3.5-0.8b-q4_k_m.gguf"
        const val MMPROJ_FILE = "mmproj-f16.gguf"
        const val MODEL_LABEL = "Qwen3.5-0.8B-Q4_K_M"

        /** 模型文件是否以 GGUF 魔数开头 */
        fun hasGgufMagic(file: File): Boolean = runCatching {
            file.inputStream().use { input ->
                val magic = ByteArray(4)
                if (input.read(magic) != 4) return@use false
                String(magic, Charsets.US_ASCII) == "GGUF"
            }
        }.getOrDefault(false)

        fun fmtMb(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024) String.format(Locale.US, "%.2f GB", mb / 1024.0)
            else String.format(Locale.US, "%.0f MB", mb)
        }

        /** 去掉 <|im_end|> 等特殊 token、思考标签与模型输出里多余的首尾空白 */
        fun cleanOutput(raw: String): String {
            val cut = raw.indexOf("<|im_end|>")
            var body = if (cut >= 0) raw.substring(0, cut) else raw
            body = body.replace(Regex("<\\|[^|>]*\\|>"), "")
            val thinkEnd = body.indexOf("</think>")
            if (thinkEnd >= 0) body = body.substring(thinkEnd + "</think>".length)
            body = body.replace("<think>", "").replace("</think>", "").trim()
            // 跳过模型可能输出的空思考段后紧邻的换行
            return body.trimStart('\n', '\r', ' ')
        }
    }
}
