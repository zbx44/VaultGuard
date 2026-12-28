package com.vaultguard.llm

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import java.util.concurrent.Executors

/**
 * 本地 LLM 推理服务，运行在独立 `:llm` 进程。
 *
 * 设计目的：
 * 1) 模型常驻内存（~0.7GB）与主进程隔离，进程被系统回收或调用 [MSG_RELEASE] 即释放；
 * 2) 通过 Messenger + Bundle 提供稳定 IPC，调用方只需依赖 llmcore 模块；
 * 3) 所有请求单线程串行，native 侧只需单实例模型。
 */
class LlmService : Service() {

    private val executor = Executors.newSingleThreadExecutor()
    private var loadedModel: String? = null
    private var loadedMmproj: String? = null
    private var loadedKey: String? = null

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        dispatch(msg)
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        executor.execute {
            runCatching { LlmNative.nativeRelease() }
        }
        executor.shutdown()
        super.onDestroy()
    }

    private fun dispatch(msg: Message) {
        val replyTo = msg.replyTo
        val what = msg.what
        val data = msg.data ?: Bundle.EMPTY
        try {
            executor.execute {
                val out = Bundle()
                try {
                    when (what) {
                        MSG_LOAD -> handleLoad(data, out)
                        MSG_DESCRIBE -> handleDescribe(data, out)
                        MSG_GENERATE -> handleGenerate(data, out)
                        MSG_RELEASE -> {
                            LlmNative.nativeRelease()
                            loadedModel = null
                            loadedMmproj = null
                            loadedKey = null
                            out.putBoolean(KEY_OK, true)
                        }
                        MSG_STATUS -> {
                            out.putBoolean(KEY_OK, true)
                            out.putBoolean(KEY_LOADED, LlmNative.nativeIsLoaded())
                            out.putString(KEY_LOADED_KEY, loadedKey)
                        }
                        else -> {
                            out.putBoolean(KEY_OK, false)
                            out.putString(KEY_ERROR, "未知请求")
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "handle $what failed", t)
                    out.putBoolean(KEY_OK, false)
                    out.putString(KEY_ERROR, t.message ?: "本地模型执行失败")
                }
                if (replyTo != null) {
                    try {
                        replyTo.send(Message.obtain(null, what).also { it.data = out })
                    } catch (_: RemoteException) {
                    }
                }
            }
        } catch (_: Throwable) {
            // 线程池已关闭（服务正在销毁）
        }
    }

    private fun handleLoad(data: Bundle, out: Bundle) {
        val modelPath = data.getString(KEY_MODEL_PATH) ?: error("缺少模型路径")
        val mmprojPath = data.getString(KEY_MMPROJ_PATH) ?: error("缺少视觉投影文件路径")
        val key = "$modelPath|$mmprojPath|${data.getInt(KEY_THREADS)}|${data.getInt(KEY_N_CTX)}|" +
            "${data.getInt(KEY_N_BATCH)}|${data.getInt(KEY_IMAGE_MAX_TOKENS)}"
        if (LlmNative.nativeIsLoaded() && loadedKey == key) {
            out.putBoolean(KEY_OK, true)
            out.putBoolean(KEY_LOADED, true)
            return
        }
        LlmNative.nativeRelease()
        val rc = LlmNative.nativeLoad(
            modelPath,
            mmprojPath,
            data.getInt(KEY_THREADS),
            data.getInt(KEY_N_CTX),
            data.getInt(KEY_N_BATCH),
            data.getInt(KEY_IMAGE_MAX_TOKENS)
        )
        if (rc != 0) {
            val detail = LlmNative.nativeLastError()
            val msg = when (rc) {
                -1 -> "模型文件无法读取或格式不受支持"
                -2 -> "内存不足，无法创建模型上下文"
                -3 -> "视觉投影文件（mmproj）无法加载"
                else -> "模型初始化失败"
            }
            error(if (detail.isBlank()) msg else "$msg：$detail")
        }
        loadedModel = modelPath
        loadedMmproj = mmprojPath
        loadedKey = key
        out.putBoolean(KEY_OK, true)
        out.putBoolean(KEY_LOADED, true)
    }

    private fun handleDescribe(data: Bundle, out: Bundle) {
        if (!LlmNative.nativeIsLoaded()) error("模型尚未加载")
        val image = data.getByteArray(KEY_IMAGE) ?: error("缺少图片数据")
        val prompt = data.getString(KEY_PROMPT) ?: "<__media__>"
        val maxTokens = data.getInt(KEY_MAX_TOKENS, 160)
        val text = LlmNative.nativeDescribe(image, prompt, maxTokens)
            ?: error(LlmNative.nativeLastError().ifBlank { "本地模型推理失败" })
        out.putBoolean(KEY_OK, true)
        out.putString(KEY_TEXT, text)
    }

    private fun handleGenerate(data: Bundle, out: Bundle) {
        if (!LlmNative.nativeIsLoaded()) error("模型尚未加载")
        val prompt = data.getString(KEY_PROMPT) ?: error("缺少提示词")
        val maxTokens = data.getInt(KEY_MAX_TOKENS, 256)
        val text = LlmNative.nativeGenerate(prompt, maxTokens)
            ?: error(LlmNative.nativeLastError().ifBlank { "本地模型推理失败" })
        out.putBoolean(KEY_OK, true)
        out.putString(KEY_TEXT, text)
    }

    companion object {
        private const val TAG = "LlmService"

        const val MSG_LOAD = 1
        const val MSG_DESCRIBE = 2
        const val MSG_RELEASE = 3
        const val MSG_STATUS = 4
        const val MSG_GENERATE = 5

        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_TEXT = "text"
        const val KEY_LOADED = "loaded"
        const val KEY_LOADED_KEY = "loadedKey"
        const val KEY_MODEL_PATH = "modelPath"
        const val KEY_MMPROJ_PATH = "mmprojPath"
        const val KEY_THREADS = "threads"
        const val KEY_N_CTX = "nCtx"
        const val KEY_N_BATCH = "nBatch"
        const val KEY_IMAGE_MAX_TOKENS = "imageMaxTokens"
        const val KEY_IMAGE = "image"
        const val KEY_PROMPT = "prompt"
        const val KEY_MAX_TOKENS = "maxTokens"
    }
}
