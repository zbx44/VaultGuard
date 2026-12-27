package com.vaultguard.llm

/**
 * 推理参数（按手机内存/速度取舍的默认值）：
 * - nCtx 2048 足够「1 张图 + 简短提示词 + 最多 160 token 输出」，KV 缓存约几十~百兆；
 * - imageMaxTokens 256 限制动态分辨率图片编码后的视觉 token 数，避免低端机编码过慢。
 */
data class LlmConfig(
    val threads: Int = 4,
    val nCtx: Int = 2048,
    val nBatch: Int = 512,
    val imageMaxTokens: Int = 256
)
