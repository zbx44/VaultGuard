package com.vaultguard.app.core.ai

import com.vaultguard.app.core.model.ItemType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * 图片 → 条目草稿的分步识别流程：
 * 1. 先判定图片类型（账号密码 / 银行卡 / 证件 / 其他备注）；
 * 2. 按类型使用专用字段提示词提取（字段更少、带示例，降低 0.8B 模型串栏概率）；
 * 3. 类型是账号密码且账号为空或与密码相同时，再单独补读“标题 + 账号”；
 * 4. 统一交给 [ItemExtractionParser] 规范化：字段别名、占位值过滤、标题去标签、按域名补网站名。
 *
 * [analyze] 为一次多模态推理（图片字节 + 提示词 + 最大生成 token），便于单元测试注入假实现。
 * [budget] 读取当前本地 AI 预算：单次图片推理沿用预算的超时时间；超时则降级（跳过补读）或报错。
 */
class ItemExtractor(
    private val analyze: suspend (bytes: ByteArray, instruction: String, maxTokens: Int) -> String,
    private val budget: () -> AiBudget = { AiBudget.DEFAULT }
) {
    suspend fun extract(bytes: ByteArray, forcedType: ItemType? = null): ItemExtraction {
        val currentBudget = budget()
        var effectiveType = forcedType ?: classify(bytes, currentBudget)
        var parsed = extractWith(bytes, effectiveType, currentBudget)

        // 分类可能把账号/密码/网站截图误判成“其他备注”：结果很短或带账号线索时，
        // 再用账号提示词识别一次；只有确实读到网站/邮箱/手机号 + 密码才改判，普通便签保持备注。
        if (forcedType == null && effectiveType == ItemType.CUSTOM && parsed.noteMayBeAccountCard()) {
            val asAccount = safeExtractWith(bytes, ItemType.PASSWORD, currentBudget)
            if (asAccount != null && asAccount.looksLikeAccount()) {
                effectiveType = ItemType.PASSWORD
                parsed = asAccount
            }
        }

        // 账号可疑（为空或与密码相同）且不是“其他备注”时，用短提示词只补读标题与账号一次
        val repairType = when (effectiveType) {
            ItemType.PASSWORD -> ItemType.PASSWORD
            null -> parsed.type
            else -> null
        }
        if (repairType == ItemType.PASSWORD && parsed.accountLooksUncertain) {
            val repairRaw = safeCall(
                bytes = bytes,
                instruction = ItemExtractionPrompts.REPAIR_INSTRUCTION,
                maxTokens = ItemExtractionPrompts.REPAIR_MAX_TOKENS,
                timeoutMs = currentBudget.timeoutMs
            )
            parsed = if (repairRaw.isNullOrBlank()) {
                ItemExtractionParser.clearUncertainAccount(parsed)
            } else {
                ItemExtractionParser.applyRepair(parsed, repairRaw)
            }
        }

        // 安全兜底：按账号类型提取，但账号/密码/网址全空且只有备注内容时，视为“其他备注”
        if (parsed.type == ItemType.PASSWORD && parsed.username.isBlank() && parsed.password.isBlank() &&
            parsed.url.isBlank() && parsed.note.isNotBlank()
        ) {
            parsed = parsed.copy(type = ItemType.CUSTOM, username = "", password = "", url = "")
        }
        return parsed
    }

    /** 按指定类型调用提示词并解析；失败/超时向上抛出（界面显示识别失败或按超时降级） */
    private suspend fun extractWith(bytes: ByteArray, type: ItemType?, budget: AiBudget): ItemExtraction {
        val raw = call(
            bytes = bytes,
            instruction = ItemExtractionPrompts.instructionFor(type),
            maxTokens = ItemExtractionPrompts.maxTokensFor(type),
            timeoutMs = budget.timeoutMs
        )
        return ItemExtractionParser.parse(raw, forcedType = type)
    }

    /** 增强步骤（如备注误分类后的账号重读）：失败或超时返回 null，由调用方保留原结果降级 */
    private suspend fun safeExtractWith(bytes: ByteArray, type: ItemType?, budget: AiBudget): ItemExtraction? {
        val raw = safeCall(
            bytes = bytes,
            instruction = ItemExtractionPrompts.instructionFor(type),
            maxTokens = ItemExtractionPrompts.maxTokensFor(type),
            timeoutMs = budget.timeoutMs
        ) ?: return null
        return ItemExtractionParser.parse(raw, forcedType = type)
    }

    private suspend fun classify(bytes: ByteArray, b: AiBudget): ItemType? {
        val raw = safeCall(
            bytes = bytes,
            instruction = ItemExtractionPrompts.CLASSIFY_INSTRUCTION,
            maxTokens = ItemExtractionPrompts.CLASSIFY_MAX_TOKENS,
            timeoutMs = b.timeoutMs
        ) ?: return null
        return ItemExtractionParser.parseType(raw)
    }

    /** 提取步骤失败必须向上抛出（界面显示识别失败）；超时转为可读错误 */
    private suspend fun call(bytes: ByteArray, instruction: String, maxTokens: Int, timeoutMs: Long): String {
        if (timeoutMs <= 0L) return analyze(bytes, instruction, maxTokens)
        return try {
            withTimeout(timeoutMs) { analyze(bytes, instruction, maxTokens) }
        } catch (t: TimeoutCancellationException) {
            throw IllegalStateException("图片识别超时（超过 ${timeoutMs / 1000} 秒），请重试或点击「重新检测」查看本地 AI 状态")
        }
    }

    /** 分类/补读属于增强步骤：超时或出错返回 null，由调用方降级继续 */
    private suspend fun safeCall(bytes: ByteArray, instruction: String, maxTokens: Int, timeoutMs: Long): String? {
        return try {
            if (timeoutMs <= 0L) analyze(bytes, instruction, maxTokens)
            else withTimeout(timeoutMs) { analyze(bytes, instruction, maxTokens) }
        } catch (t: Throwable) {
            if (t is TimeoutCancellationException) return null
            if (t is CancellationException) throw t
            null
        }
    }
}
