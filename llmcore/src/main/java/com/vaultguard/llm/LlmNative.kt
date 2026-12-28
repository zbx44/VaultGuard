package com.vaultguard.llm

/**
 * JNI 桥接（libvaultllm.so）：封装 llama.cpp + mtmd 多模态推理。
 * 只在 :llm 进程的 LlmService 中调用，所有 native 方法串行执行。
 */
internal object LlmNative {
    init {
        System.loadLibrary("vaultllm")
    }

    /** 加载语言模型与 mmproj 视觉投影；返回 0 成功，负数为错误码 */
    external fun nativeLoad(
        modelPath: String,
        mmprojPath: String,
        nThreads: Int,
        nCtx: Int,
        nBatch: Int,
        imageMaxTokens: Int
    ): Int

    external fun nativeIsLoaded(): Boolean

    external fun nativeRelease()

    /** 单图推理；prompt 必须包含 <__media__> 标记；失败返回 null（原因见 nativeLastError） */
    external fun nativeDescribe(jpeg: ByteArray, prompt: String, maxTokens: Int): String?

    /** 纯文本生成（ActionPlan 等结构化输出）；失败返回 null（原因见 nativeLastError） */
    external fun nativeGenerate(prompt: String, maxTokens: Int): String?

    external fun nativeLastError(): String
}
