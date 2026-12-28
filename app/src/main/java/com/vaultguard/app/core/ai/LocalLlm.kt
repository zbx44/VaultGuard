package com.vaultguard.app.core.ai

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import com.vaultguard.app.core.media.LlmImagePreparer
import com.vaultguard.llm.LlmClient
import com.vaultguard.llm.LlmConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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

    private data class ModelStamp(val modelLen: Long, val modelMtime: Long, val mmprojLen: Long, val mmprojMtime: Long)

    @Volatile
    private var keyCache: Pair<ModelStamp, String>? = null

    @Volatile
    private var cachedDeviceKey: String? = null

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
        keyCache = null
        Unit
    }

    // ---------------- 本地 AI 性能自检 ----------------

    /** 设备标识：换机、系统大版本或内存规格变化后旧自检档案失效 */
    fun deviceKey(): String {
        cachedDeviceKey?.let { return it }
        val (_, total) = memoryInfo()
        val key = listOf(
            Build.MANUFACTURER,
            Build.MODEL,
            Build.DEVICE,
            Build.HARDWARE,
            "sdk${Build.VERSION.SDK_INT}",
            "mem$total"
        ).joinToString("|")
        cachedDeviceKey = key
        return key
    }

    /** 当前模型版本标识（文件名 + 体积 + 头部哈希）；模型文件更换后旧自检档案失效 */
    fun modelKey(): String {
        val model = modelFile
        val mmproj = mmprojFile
        if (!model.isFile || !mmproj.isFile) {
            keyCache = null
            return "none"
        }
        val stamp = ModelStamp(model.length(), model.lastModified(), mmproj.length(), mmproj.lastModified())
        keyCache?.let { (cachedStamp, key) -> if (cachedStamp == stamp) return key }
        val key = computeModelKey(model, mmproj, stamp)
        keyCache = stamp to key
        return key
    }

    /** 可读的模型版本（标签 + 主模型体积） */
    fun modelLabel(): String {
        val st = status()
        return if (st.installed) "$MODEL_LABEL（${fmtMb(st.modelBytes)}）" else "未安装"
    }

    /** 生成不可用自检档案（加载/推理异常时兜底，保留设备与模型标识避免反复自动检测） */
    fun unavailableProfile(error: String): AiSelfCheckProfile {
        val (avail, total) = memoryInfo()
        return AiSelfCheckEvaluator.unavailable(
            deviceKey = deviceKey(),
            modelKey = modelKey(),
            modelLabel = modelLabel(),
            availableMemBytes = avail,
            totalMemBytes = total,
            checkedAt = System.currentTimeMillis(),
            error = error
        )
    }

    /**
     * 自动测一次本地模型推理能力：
     * 1. 加载模型并记录加载耗时（模型已驻留时很快返回）；
     * 2. 最小 1-token 生成测首 token 延迟（含提示词预填充）；
     * 3. 生成一段固定文本估算 token 数，计算生成速度；
     * 4. 采样模型驻留后的系统可用内存（内存余量）；
     * 5. 交给 [AiSelfCheckEvaluator] 分档（高/中/低/不可用）并映射预算。
     * 任何错误都返回「不可用」档案，不抛出异常（取消除外）。
     */
    suspend fun measurePerformance(): AiSelfCheckProfile = withContext(Dispatchers.IO) {
        val checkedAt = System.currentTimeMillis()
        val (availBefore, totalBefore) = memoryInfo()
        val model = modelFile
        val mmproj = mmprojFile
        if (!model.isFile || !mmproj.isFile) {
            return@withContext AiSelfCheckEvaluator.unavailable(
                deviceKey = deviceKey(),
                modelKey = modelKey(),
                modelLabel = modelLabel(),
                availableMemBytes = availBefore,
                totalMemBytes = totalBefore,
                checkedAt = checkedAt,
                error = "尚未导入本地模型文件"
            )
        }
        try {
            val loadStart = SystemClock.elapsedRealtime()
            client.loadModel(model.absolutePath, mmproj.absolutePath, LlmConfig(), timeoutMs = LOAD_TIMEOUT_MS)
            val loadMs = SystemClock.elapsedRealtime() - loadStart

            // 首 token 延迟：一次只要 1 个 token 的最小生成
            val firstStart = SystemClock.elapsedRealtime()
            client.generateText(FIRST_TOKEN_PROMPT, 1, timeoutMs = BENCHMARK_TIMEOUT_MS)
            val firstTokenMs = (SystemClock.elapsedRealtime() - firstStart).coerceAtLeast(1L)

            // 生成速度：固定提示词生成一段文本，按估算 token 数 / 总耗时（含预填充）计算
            val genStart = SystemClock.elapsedRealtime()
            val raw = client.generateText(SPEED_PROMPT, SPEED_MAX_TOKENS, timeoutMs = BENCHMARK_TIMEOUT_MS)
            val generationMs = (SystemClock.elapsedRealtime() - genStart).coerceAtLeast(1L)
            val tokens = AiSelfCheckEvaluator.estimateTokens(cleanOutput(raw))
            if (tokens <= 0) error("模型没有生成有效内容")

            val (availAfter, totalAfter) = memoryInfo()
            val tps = tokens * 1000.0 / generationMs
            AiSelfCheckEvaluator.evaluate(
                deviceKey = deviceKey(),
                modelKey = modelKey(),
                modelLabel = modelLabel(),
                tokensPerSecond = tps,
                firstTokenMs = firstTokenMs,
                loadMs = loadMs,
                generatedTokens = tokens,
                generationMs = generationMs,
                availableMemBytes = availAfter,
                totalMemBytes = totalAfter,
                checkedAt = checkedAt
            )
        } catch (t: kotlinx.coroutines.TimeoutCancellationException) {
            val (avail, total) = memoryInfo()
            AiSelfCheckEvaluator.unavailable(
                deviceKey = deviceKey(),
                modelKey = modelKey(),
                modelLabel = modelLabel(),
                availableMemBytes = avail,
                totalMemBytes = total,
                checkedAt = checkedAt,
                error = "推理超时，模型响应过慢或不可用"
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val (avail, total) = memoryInfo()
            AiSelfCheckEvaluator.unavailable(
                deviceKey = deviceKey(),
                modelKey = modelKey(),
                modelLabel = modelLabel(),
                availableMemBytes = avail,
                totalMemBytes = total,
                checkedAt = checkedAt,
                error = t.message ?: "本地模型自检失败"
            )
        }
    }

    private fun memoryInfo(): Pair<Long, Long> {
        val mi = ActivityManager.MemoryInfo()
        runCatching {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.getMemoryInfo(mi)
        }
        return mi.availMem to mi.totalMem
    }

    private fun computeModelKey(model: File, mmproj: File, stamp: ModelStamp): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(file: File, limit: Int) {
            runCatching {
                file.inputStream().use { input ->
                    val buf = ByteArray(8192)
                    var left = limit
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size, left))
                        if (n <= 0) break
                        digest.update(buf, 0, n)
                        left -= n
                    }
                }
            }
        }
        feed(model, 256 * 1024)
        feed(mmproj, 64 * 1024)
        val hash = digest.digest().take(6).joinToString("") { String.format(Locale.US, "%02x", it) }
        return "${MODEL_FILE}|${stamp.modelLen}|${stamp.mmprojLen}|$hash"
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

        /** 性能自检测试参数 */
        private const val FIRST_TOKEN_PROMPT = "只输出一个字：好"
        private const val SPEED_PROMPT = "用中文从 1 数到 20，数字之间用逗号分隔，不要解释。"
        private const val SPEED_MAX_TOKENS = 64
        private const val LOAD_TIMEOUT_MS = 240_000L
        private const val BENCHMARK_TIMEOUT_MS = 180_000L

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
