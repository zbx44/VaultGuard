package com.vaultguard.llm

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 本地多模态 LLM 客户端（可被多个应用复用：只需依赖 llmcore 模块 + 打包 libvaultllm.so）。
 *
 * 使用方式：
 * ```
 * val client = LlmClient(context)
 * client.loadModel(modelPath, mmprojPath)   // 幂等，已加载同参数时立即返回
 * val text = client.describeImage(jpegBytes, prompt)
 * client.close()
 * ```
 * 模型推理发生在应用私有的 `:llm` 进程，客户端断开/进程回收即释放模型内存。
 */
class LlmClient(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var serviceMessenger: Messenger? = null
    private var connection: ServiceConnection? = null
    private var pendingConnector: CancellableContinuation<Messenger>? = null
    private var closed = false

    /** 加载（或复用）模型；返回后模型已就绪 */
    suspend fun loadModel(
        modelPath: String,
        mmprojPath: String,
        config: LlmConfig = LlmConfig(),
        timeoutMs: Long = 240_000L
    ): Unit = withTimeout(timeoutMs) {
        acquireModel(modelPath, mmprojPath, config)
        Unit
    }

    /** 对单张图片执行一次多模态推理，prompt 必须包含 `<__media__>` 标记 */
    suspend fun describeImage(
        jpeg: ByteArray,
        prompt: String,
        maxTokens: Int = 160,
        timeoutMs: Long = 240_000L
    ): String = withTimeout(timeoutMs) {
        val reply = request(timeoutMs) { m ->
            Message.obtain(null, LlmService.MSG_DESCRIBE).apply {
                replyTo = m
                data = Bundle().apply {
                    putByteArray(LlmService.KEY_IMAGE, jpeg)
                    putString(LlmService.KEY_PROMPT, prompt)
                    putInt(LlmService.KEY_MAX_TOKENS, maxTokens)
                }
            }
        }
        if (!reply.getBoolean(LlmService.KEY_OK, false)) {
            throw IllegalStateException(reply.getString(LlmService.KEY_ERROR) ?: "本地模型推理失败")
        }
        reply.getString(LlmService.KEY_TEXT).orEmpty()
    }

    /**
     * 纯文本生成（如 ActionPlan JSON 输出）；模型需先通过 [loadModel] 加载。
     */
    suspend fun generateText(
        prompt: String,
        maxTokens: Int = 256,
        timeoutMs: Long = 120_000L
    ): String = withTimeout(timeoutMs) {
        val reply = request(timeoutMs) { m ->
            Message.obtain(null, LlmService.MSG_GENERATE).apply {
                replyTo = m
                data = Bundle().apply {
                    putString(LlmService.KEY_PROMPT, prompt)
                    putInt(LlmService.KEY_MAX_TOKENS, maxTokens)
                }
            }
        }
        if (!reply.getBoolean(LlmService.KEY_OK, false)) {
            throw IllegalStateException(reply.getString(LlmService.KEY_ERROR) ?: "本地模型文本生成失败")
        }
        reply.getString(LlmService.KEY_TEXT).orEmpty()
    }

    /** 仅上传加载请求（供 describe 前保证就绪） */
    private suspend fun acquireModel(modelPath: String, mmprojPath: String, config: LlmConfig) {
        val reply = request(180_000L) { m ->
            Message.obtain(null, LlmService.MSG_LOAD).apply {
                replyTo = m
                data = Bundle().apply {
                    putString(LlmService.KEY_MODEL_PATH, modelPath)
                    putString(LlmService.KEY_MMPROJ_PATH, mmprojPath)
                    putInt(LlmService.KEY_THREADS, config.threads)
                    putInt(LlmService.KEY_N_CTX, config.nCtx)
                    putInt(LlmService.KEY_N_BATCH, config.nBatch)
                    putInt(LlmService.KEY_IMAGE_MAX_TOKENS, config.imageMaxTokens)
                }
            }
        }
        if (!reply.getBoolean(LlmService.KEY_OK, false)) {
            throw IllegalStateException(reply.getString(LlmService.KEY_ERROR) ?: "本地模型加载失败")
        }
    }

    suspend fun isModelLoaded(): Boolean = withTimeout(5_000L) {
        val reply = request(5_000L) { m ->
            Message.obtain(null, LlmService.MSG_STATUS).apply { replyTo = m }
        }
        reply.getBoolean(LlmService.KEY_LOADED, false)
    }

    /** 释放模型内存（服务保留绑定，下次调用会重新加载） */
    suspend fun releaseModel(timeoutMs: Long = 10_000L): Unit = withTimeout(timeoutMs) {
        request(timeoutMs) { m ->
            Message.obtain(null, LlmService.MSG_RELEASE).apply { replyTo = m }
        }
        Unit
    }

    /** 绑定 `:llm` 进程服务（幂等） */
    private suspend fun messenger(): Messenger {
        serviceMessenger?.let { return it }
        return suspendCancellableCoroutine { cont ->
            mainHandler.post {
                if (closed) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("客户端已关闭"))
                    return@post
                }
                try {
                    pendingConnector = cont
                    ensureBound()
                    val m = serviceMessenger
                    if (m != null) {
                        pendingConnector = null
                        if (cont.isActive) cont.resume(m)
                    }
                } catch (t: Throwable) {
                    pendingConnector = null
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        }
    }

    private fun ensureBound() {
        if (connection != null) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val m = Messenger(service)
                serviceMessenger = m
                pendingConnector?.let { c ->
                    pendingConnector = null
                    if (c.isActive) c.resume(m)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                serviceMessenger = null
            }
        }
        val ok = appContext.bindService(
            Intent(appContext, LlmService::class.java),
            conn,
            Context.BIND_AUTO_CREATE
        )
        if (!ok) throw IllegalStateException("无法启动本地模型服务")
        connection = conn
    }

    private suspend fun request(
        timeoutMs: Long,
        build: (Messenger) -> Message
    ): Bundle {
        val m = messenger()
        return withTimeout(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { reply ->
                    if (cont.isActive) cont.resume(reply.data ?: Bundle.EMPTY)
                    true
                })
                val msg = build(replyMessenger)
                try {
                    m.send(msg)
                } catch (_: RemoteException) {
                    serviceMessenger = null
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("本地模型服务已断开"))
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        mainHandler.post {
            serviceMessenger = null
            pendingConnector?.let { if (it.isActive) it.cancel() }
            pendingConnector = null
            connection?.let { runCatching { appContext.unbindService(it) } }
            connection = null
        }
    }

    companion object {
        /** 多模态提示词中的图片占位标记（与 llama.cpp mtmd 默认标记一致） */
        const val MEDIA_MARKER = "<__media__>"
    }
}
