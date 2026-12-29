package com.vaultguard.app.core.ai

import kotlinx.serialization.Serializable
import java.util.Locale

/** 本地 AI 性能档位：高 / 中 / 低 / 不可用 */
@Serializable
enum class AiTier(val label: String) {
    HIGH("高"),
    MEDIUM("中"),
    LOW("低"),
    UNAVAILABLE("不可用")
}

/** 降级策略：从完整能力逐级降级到规则兜底 */
@Serializable
enum class AiDegradation(val label: String) {
    NONE("完整能力：完整 few-shot，失败允许重试"),
    TRIM_PROMPT("精简提示：减少 few-shot 与输出长度，允许重试"),
    SINGLE_ATTEMPT("单次尝试：仅保留最少示例，失败直接走规则兜底"),
    RULE_FALLBACK("规则兜底：关闭 AI 入口，仅保留手动入口")
}

/**
 * 本地 AI 执行预算：按性能自检档位映射，ActionPlanner 读取该预算执行推理。
 * - maxTokens：单次生成的最大 token 数；
 * - timeoutMs：单次推理超时；
 * - retries：解析/调用失败后的重试次数（0 表示只尝试一次）；
 * - fewShotCount：提示词中携带的 few-shot 示例数量；
 * - degradation：对应的降级策略说明。
 */
@Serializable
data class AiBudget(
    val tier: AiTier = AiTier.HIGH,
    val maxTokens: Int = 96,
    val timeoutMs: Long = 25_000L,
    val retries: Int = 1,
    val fewShotCount: Int = 4,
    val degradation: AiDegradation = AiDegradation.NONE
) {
    /** 是否可用；不可用档位关闭 AI 入口，ActionPlanner 直接走规则兜底 */
    val available: Boolean get() = tier != AiTier.UNAVAILABLE

    companion object {
        fun forTier(tier: AiTier): AiBudget = when (tier) {
            AiTier.HIGH -> AiBudget(
                tier = tier,
                // 规划器只输出一行指令（约 8~15 token），96 足够且能避免模型跑题后长时间生成
                maxTokens = 96,
                timeoutMs = 25_000L,
                retries = 1,
                fewShotCount = 4,
                degradation = AiDegradation.NONE
            )
            AiTier.MEDIUM -> AiBudget(
                tier = tier,
                maxTokens = 80,
                timeoutMs = 35_000L,
                retries = 1,
                fewShotCount = 2,
                degradation = AiDegradation.TRIM_PROMPT
            )
            AiTier.LOW -> AiBudget(
                tier = tier,
                maxTokens = 64,
                timeoutMs = 50_000L,
                retries = 0,
                fewShotCount = 1,
                degradation = AiDegradation.SINGLE_ATTEMPT
            )
            AiTier.UNAVAILABLE -> AiBudget(
                tier = tier,
                maxTokens = 0,
                timeoutMs = 0L,
                retries = 0,
                fewShotCount = 0,
                degradation = AiDegradation.RULE_FALLBACK
            )
        }

        /** 默认预算（完整能力），与自检功能引入前的行为保持一致 */
        val DEFAULT: AiBudget = forTier(AiTier.HIGH)
        val UNAVAILABLE: AiBudget = forTier(AiTier.UNAVAILABLE)
    }
}

/** 本地 AI 性能自检档案：VMK 加密保存，按设备 + 模型版本失效 */
@Serializable
data class AiSelfCheckProfile(
    val deviceKey: String = "",
    val modelKey: String = "",
    val modelLabel: String = "",
    val tier: AiTier = AiTier.UNAVAILABLE,
    val tokensPerSecond: Double = 0.0,
    val firstTokenMs: Long = 0L,
    val loadMs: Long = 0L,
    val generatedTokens: Int = 0,
    val generationMs: Long = 0L,
    val availableMemBytes: Long = 0L,
    val totalMemBytes: Long = 0L,
    val checkedAt: Long = 0L,
    val error: String = ""
) {
    val budget: AiBudget get() = AiBudget.forTier(tier)

    /** 是否仍适用于当前设备与当前模型版本 */
    fun matches(deviceKey: String, modelKey: String): Boolean =
        checkedAt > 0L && modelKey != "none" && this.deviceKey == deviceKey && this.modelKey == modelKey
}

/** 自检指标评估与预算计算（纯逻辑，便于单元测试） */
object AiSelfCheckEvaluator {
    const val HIGH_MIN_TPS = 6.0
    const val HIGH_MAX_FIRST_TOKEN_MS = 1_000L
    const val HIGH_MIN_MEMORY_BYTES = 700L * 1024 * 1024

    const val MEDIUM_MIN_TPS = 3.0
    const val MEDIUM_MAX_FIRST_TOKEN_MS = 2_500L
    const val MEDIUM_MIN_MEMORY_BYTES = 350L * 1024 * 1024

    const val LOW_MIN_TPS = 1.0
    const val LOW_MAX_FIRST_TOKEN_MS = 6_000L
    const val LOW_MIN_MEMORY_BYTES = 150L * 1024 * 1024

    /**
     * 根据自检指标计算档位：
     * - 加载/推理出错、速度或首 token 无有效值 → 不可用；
     * - 同时满足速度、首 token 延迟、内存余量门槛才进入对应档位，否则降档，最低门槛以下不可用。
     */
    fun evaluate(
        deviceKey: String,
        modelKey: String,
        modelLabel: String,
        tokensPerSecond: Double,
        firstTokenMs: Long,
        loadMs: Long,
        generatedTokens: Int,
        generationMs: Long,
        availableMemBytes: Long,
        totalMemBytes: Long,
        checkedAt: Long,
        error: String = ""
    ): AiSelfCheckProfile {
        val tier = when {
            error.isNotBlank() || tokensPerSecond <= 0.0 || firstTokenMs <= 0L -> AiTier.UNAVAILABLE
            tokensPerSecond >= HIGH_MIN_TPS && firstTokenMs <= HIGH_MAX_FIRST_TOKEN_MS &&
                availableMemBytes >= HIGH_MIN_MEMORY_BYTES -> AiTier.HIGH
            tokensPerSecond >= MEDIUM_MIN_TPS && firstTokenMs <= MEDIUM_MAX_FIRST_TOKEN_MS &&
                availableMemBytes >= MEDIUM_MIN_MEMORY_BYTES -> AiTier.MEDIUM
            tokensPerSecond >= LOW_MIN_TPS && firstTokenMs <= LOW_MAX_FIRST_TOKEN_MS &&
                availableMemBytes >= LOW_MIN_MEMORY_BYTES -> AiTier.LOW
            else -> AiTier.UNAVAILABLE
        }
        val reason = when {
            error.isNotBlank() -> error
            tier != AiTier.UNAVAILABLE -> ""
            tokensPerSecond <= 0.0 || firstTokenMs <= 0L -> "未测得有效的推理性能"
            else -> "推理性能低于最低门槛（${String.format(Locale.US, "%.1f", tokensPerSecond)} token/s，" +
                "首 token ${firstTokenMs} ms，内存余量 ${availableMemBytes / (1024 * 1024)} MB）"
        }
        return AiSelfCheckProfile(
            deviceKey = deviceKey,
            modelKey = modelKey,
            modelLabel = modelLabel,
            tier = tier,
            tokensPerSecond = if (tokensPerSecond.isFinite() && tokensPerSecond > 0.0) tokensPerSecond else 0.0,
            firstTokenMs = firstTokenMs.coerceAtLeast(0L),
            loadMs = loadMs.coerceAtLeast(0L),
            generatedTokens = generatedTokens.coerceAtLeast(0),
            generationMs = generationMs.coerceAtLeast(0L),
            availableMemBytes = availableMemBytes.coerceAtLeast(0L),
            totalMemBytes = totalMemBytes.coerceAtLeast(0L),
            checkedAt = checkedAt,
            error = reason
        )
    }

    /** 自检失败（未安装模型 / 加载失败 / 推理异常）时生成的不可用档案 */
    fun unavailable(
        deviceKey: String,
        modelKey: String,
        modelLabel: String,
        availableMemBytes: Long,
        totalMemBytes: Long,
        checkedAt: Long,
        error: String
    ): AiSelfCheckProfile = AiSelfCheckProfile(
        deviceKey = deviceKey,
        modelKey = modelKey,
        modelLabel = modelLabel,
        tier = AiTier.UNAVAILABLE,
        availableMemBytes = availableMemBytes.coerceAtLeast(0L),
        totalMemBytes = totalMemBytes.coerceAtLeast(0L),
        checkedAt = checkedAt,
        error = error
    )

    /**
     * 估算生成文本的 token 数（模型接口只返回文本，无精确 token 计数）：
     * CJK 字符按 1 token/字，其余字符按 4 字符/token 向上取整。
     */
    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            val code = ch.code
            if (code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF ||
                code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
            ) {
                cjk++
            } else {
                other++
            }
        }
        return maxOf(1, cjk + (other + 3) / 4)
    }
}

/** 运行时预算状态：容器持有；解锁时加载加密档案，自检完成后更新，锁定时重置 */
class AiBudgetState {
    @Volatile
    var budget: AiBudget = AiBudget.UNAVAILABLE
        private set

    @Volatile
    var profile: AiSelfCheckProfile? = null
        private set

    fun applyProfile(profile: AiSelfCheckProfile?) {
        this.profile = profile
        this.budget = profile?.budget ?: AiBudget.UNAVAILABLE
    }

    fun update(profile: AiSelfCheckProfile) = applyProfile(profile)

    fun reset() = applyProfile(null)
}

/** 本地 AI 不可用原因（供聊天页与设置页展示）；可用时返回 null */
fun aiUnavailableReason(profile: AiSelfCheckProfile?, installed: Boolean, checking: Boolean): String? = when {
    checking && profile == null -> "正在检测本地 AI 性能…"
    !installed -> "尚未导入本地模型"
    profile == null -> "尚未完成本地 AI 性能自检"
    !profile.budget.available -> profile.error.ifBlank { "性能自检结果为不可用" }
    else -> null
}
