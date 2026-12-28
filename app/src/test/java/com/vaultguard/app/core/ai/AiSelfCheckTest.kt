package com.vaultguard.app.core.ai

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiSelfCheckTest {

    private val mb = 1024L * 1024

    private fun evaluate(
        tps: Double = 8.0,
        firstTokenMs: Long = 500L,
        mem: Long = 1500L * mb,
        total: Long = 8192L * mb,
        error: String = "",
        device: String = "device-a",
        model: String = "model-a"
    ): AiSelfCheckProfile = AiSelfCheckEvaluator.evaluate(
        deviceKey = device,
        modelKey = model,
        modelLabel = "Qwen3.5-0.8B-Q4_K_M（512 MB）",
        tokensPerSecond = tps,
        firstTokenMs = firstTokenMs,
        loadMs = 1200L,
        generatedTokens = 40,
        generationMs = 5000L,
        availableMemBytes = mem,
        totalMemBytes = total,
        checkedAt = 1_700_000_000_000L,
        error = error
    )

    @Test
    fun mapsMetricsToFourTiers() {
        assertEquals(AiTier.HIGH, evaluate().tier)
        assertEquals(AiTier.MEDIUM, evaluate(tps = 4.0, firstTokenMs = 1800L, mem = 500L * mb).tier)
        assertEquals(AiTier.LOW, evaluate(tps = 1.5, firstTokenMs = 4000L, mem = 200L * mb).tier)
        // 速度过低、内存余量不足或推理报错都归为不可用
        assertEquals(AiTier.UNAVAILABLE, evaluate(tps = 0.5).tier)
        assertEquals(AiTier.UNAVAILABLE, evaluate(mem = 100L * mb).tier)
        assertEquals(AiTier.UNAVAILABLE, evaluate(firstTokenMs = 7000L).tier)
        val failed = evaluate(error = "模型加载失败")
        assertEquals(AiTier.UNAVAILABLE, failed.tier)
        assertEquals("模型加载失败", failed.error)
        assertTrue(evaluate(tps = 0.5).error.isNotBlank())
    }

    @Test
    fun budgetsPerTier() {
        val high = AiBudget.forTier(AiTier.HIGH)
        assertTrue(high.available)
        assertEquals(220, high.maxTokens)
        assertEquals(25_000L, high.timeoutMs)
        assertEquals(1, high.retries)
        assertEquals(5, high.fewShotCount)
        assertEquals(AiDegradation.NONE, high.degradation)

        val medium = AiBudget.forTier(AiTier.MEDIUM)
        assertTrue(medium.available)
        assertEquals(192, medium.maxTokens)
        assertEquals(35_000L, medium.timeoutMs)
        assertEquals(1, medium.retries)
        assertEquals(3, medium.fewShotCount)
        assertEquals(AiDegradation.TRIM_PROMPT, medium.degradation)

        val low = AiBudget.forTier(AiTier.LOW)
        assertTrue(low.available)
        assertEquals(128, low.maxTokens)
        assertEquals(50_000L, low.timeoutMs)
        assertEquals(0, low.retries)
        assertEquals(1, low.fewShotCount)
        assertEquals(AiDegradation.SINGLE_ATTEMPT, low.degradation)

        val unavailable = AiBudget.forTier(AiTier.UNAVAILABLE)
        assertFalse(unavailable.available)
        assertEquals(0, unavailable.maxTokens)
        assertEquals(0L, unavailable.timeoutMs)
        assertEquals(0, unavailable.retries)
        assertEquals(0, unavailable.fewShotCount)
        assertEquals(AiDegradation.RULE_FALLBACK, unavailable.degradation)

        assertEquals(AiBudget.DEFAULT, high)
        assertEquals(AiBudget.UNAVAILABLE, unavailable)
    }

    @Test
    fun profileInvalidatesOnDeviceOrModelChange() {
        val profile = evaluate()
        assertTrue(profile.matches("device-a", "model-a"))
        assertFalse(profile.matches("device-b", "model-a"))
        assertFalse(profile.matches("device-a", "model-b"))
        assertFalse(profile.matches("device-a", "none"))
        assertFalse(profile.copy(checkedAt = 0L).matches("device-a", "model-a"))
        // 自检为不可用也是有效检测结果（同一设备/模型不反复自动检测）
        val unavailable = AiSelfCheckEvaluator.unavailable(
            deviceKey = "device-a",
            modelKey = "model-a",
            modelLabel = "Qwen3.5-0.8B-Q4_K_M（512 MB）",
            availableMemBytes = 500L * mb,
            totalMemBytes = 8192L * mb,
            checkedAt = 123L,
            error = "内存不足"
        )
        assertTrue(unavailable.matches("device-a", "model-a"))
        assertFalse(unavailable.matches("device-b", "model-a"))
        assertEquals("内存不足", unavailable.error)
        assertEquals(AiTier.UNAVAILABLE, unavailable.budget.tier)
    }

    @Test
    fun estimatesTokensForChineseAndAscii() {
        assertEquals(0, AiSelfCheckEvaluator.estimateTokens(""))
        assertEquals(0, AiSelfCheckEvaluator.estimateTokens("   "))
        assertEquals(4, AiSelfCheckEvaluator.estimateTokens("你好世界"))
        assertEquals(2, AiSelfCheckEvaluator.estimateTokens("abcdefgh"))
        assertEquals(1, AiSelfCheckEvaluator.estimateTokens("a"))
        assertTrue(AiSelfCheckEvaluator.estimateTokens("我用中文从 1 数到 20，数字之间用逗号分隔。") > 10)
    }

    @Test
    fun profileSerializesRoundTrip() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val profile = evaluate().copy(tier = AiTier.MEDIUM, error = "")
        val raw = json.encodeToString(profile)
        val restored = json.decodeFromString<AiSelfCheckProfile>(raw)
        assertEquals(profile, restored)
        assertEquals(AiTier.MEDIUM, restored.tier)
        assertEquals(AiBudget.forTier(AiTier.MEDIUM), restored.budget)
        assertEquals(AiDegradation.TRIM_PROMPT, restored.budget.degradation)
        assertNull(restored.error.ifBlank { null })
    }

    @Test
    fun aiUnavailableReasonCoversStates() {
        assertNotNull(aiUnavailableReason(null, installed = true, checking = true))
        assertEquals("尚未导入本地模型", aiUnavailableReason(null, installed = false, checking = false))
        assertEquals("尚未完成本地 AI 性能自检", aiUnavailableReason(null, installed = true, checking = false))
        val blocked = evaluate(error = "模型加载失败", tps = 0.0)
        assertEquals("模型加载失败", aiUnavailableReason(blocked, installed = true, checking = false))
        val usable = evaluate()
        assertNull(aiUnavailableReason(usable, installed = true, checking = false))
    }
}
