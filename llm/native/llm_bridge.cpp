// VaultGuard 本地多模态 LLM JNI 桥接（llama.cpp + mtmd）
// 同一时刻只保留一个模型实例；所有导出函数串行执行，供 :llm 进程内的单线程服务调用。
#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "VaultLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct LlmState {
    llama_model * model = nullptr;
    llama_context * lctx = nullptr;
    const llama_vocab * vocab = nullptr;
    mtmd_context * mctx = nullptr;
    llama_sampler * smpl = nullptr;
    llama_batch_ext * batch = nullptr;
    int n_batch = 512;
    std::string last_error;
};

LlmState g;
std::mutex g_mu;

void quiet_log(ggml_log_level level, const char * text, void * /*user_data*/) {
    if (level >= GGML_LOG_LEVEL_ERROR) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", text);
    }
}

void release_locked() {
    if (g.batch) { llama_batch_ext_free(g.batch); g.batch = nullptr; }
    if (g.smpl) { llama_sampler_free(g.smpl); g.smpl = nullptr; }
    if (g.mctx) { mtmd_free(g.mctx); g.mctx = nullptr; }
    if (g.lctx) { llama_free(g.lctx); g.lctx = nullptr; }
    if (g.model) { llama_model_free(g.model); g.model = nullptr; }
    g.vocab = nullptr;
    g.n_batch = 512;
}

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

jstring to_jstring(JNIEnv * env, const std::string & s) {
    return env->NewStringUTF(s.c_str());
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_vaultguard_llm_LlmNative_nativeLoad(
        JNIEnv * env, jclass, jstring jModelPath, jstring jMmprojPath,
        jint nThreads, jint nCtx, jint nBatch, jint imageMaxTokens) {
    std::lock_guard<std::mutex> lock(g_mu);
    release_locked();
    g.last_error.clear();

    const std::string model_path = jstr(env, jModelPath);
    const std::string mmproj_path = jstr(env, jMmprojPath);
    const int threads = nThreads > 0 ? nThreads : 4;
    const int n_ctx = nCtx > 0 ? nCtx : 2048;
    const int n_batch = nBatch > 0 ? nBatch : 512;

    llama_log_set(quiet_log, nullptr);
    mtmd_log_set(quiet_log, nullptr);
    llama_backend_init();

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    g.model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!g.model) {
        g.last_error = "无法加载 GGUF 模型文件";
        LOGE("%s", g.last_error.c_str());
        return -1;
    }
    g.vocab = llama_model_get_vocab(g.model);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t) n_ctx;
    cparams.n_batch = (uint32_t) n_batch;
    cparams.n_ubatch = (uint32_t) n_batch;
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;
    cparams.no_perf = true;
    g.lctx = llama_init_from_model(g.model, cparams);
    if (!g.lctx) {
        g.last_error = "无法创建 llama 上下文（内存不足？）";
        LOGE("%s", g.last_error.c_str());
        release_locked();
        return -2;
    }
    g.n_batch = n_batch;

    mtmd_context_params tparams = mtmd_context_params_default();
    tparams.use_gpu = false;
    tparams.print_timings = false;
    tparams.n_threads = threads;
    tparams.image_max_tokens = imageMaxTokens;
    tparams.warmup = false;
    g.mctx = mtmd_init_from_file(mmproj_path.c_str(), g.model, tparams);
    if (!g.mctx) {
        g.last_error = "无法加载 mmproj 视觉投影文件";
        LOGE("%s", g.last_error.c_str());
        release_locked();
        return -3;
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    g.smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(g.smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(g.vocab), 64, 1.05f, 0.0f, 0.0f));
    llama_sampler_chain_add(g.smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(g.smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(g.smpl, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(g.smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    g.batch = llama_batch_ext_init(g.lctx);
    if (!g.batch) {
        g.last_error = "无法创建推理 batch";
        release_locked();
        return -4;
    }

    LOGI("model loaded, n_ctx=%d n_batch=%d threads=%d", n_ctx, n_batch, threads);
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_com_vaultguard_llm_LlmNative_nativeIsLoaded(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mu);
    return (g.model && g.lctx && g.mctx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_vaultguard_llm_LlmNative_nativeRelease(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mu);
    release_locked();
    LOGI("model released");
}

// 对单张 JPEG 图片执行「提示词 + 图片 -> 文本」推理；prompt 必须包含 <__media__> 标记。
// 成功返回文本（可能为空串），失败返回 null 并设置 lastError。
JNIEXPORT jstring JNICALL
Java_com_vaultguard_llm_LlmNative_nativeDescribe(
        JNIEnv * env, jclass, jbyteArray jImage, jstring jPrompt, jint maxTokens) {
    std::lock_guard<std::mutex> lock(g_mu);
    g.last_error.clear();
    if (!g.model || !g.lctx || !g.mctx) {
        g.last_error = "模型尚未加载";
        return nullptr;
    }
    const std::string user_text = jstr(env, jPrompt);
    if (user_text.find(mtmd_default_marker()) == std::string::npos) {
        g.last_error = "提示词缺少图片标记";
        return nullptr;
    }
    // Qwen3.5 对话模板（非思考模式）：
    // <|im_start|>user\n<__media__>\n指令<|im_end|>\n<|im_start|>assistant\n thinking\n\n</think>\n\n
    const std::string prompt =
            "<|im_start|>user\n" + user_text + "<|im_end|>\n" +
            "<|im_start|>assistant\n thinking\n\n</think>\n\n";
    const jsize len = env->GetArrayLength(jImage);
    if (len <= 0) {
        g.last_error = "图片数据为空";
        return nullptr;
    }
    std::vector<unsigned char> bytes((size_t) len);
    env->GetByteArrayRegion(jImage, 0, len, reinterpret_cast<jbyte *>(bytes.data()));

    llama_memory_clear(llama_get_memory(g.lctx), true);
    llama_sampler_reset(g.smpl);

    mtmd_helper_init_opt hopts = mtmd_helper_init_opt_default();
    mtmd_helper_bitmap_wrapper wrap = mtmd_helper_bitmap_init_from_buf(
            g.mctx, bytes.data(), bytes.size(), false, hopts);
    if (!wrap.bitmap) {
        g.last_error = "图片解码失败";
        return nullptr;
    }
    mtmd_bitmap * bmp = wrap.bitmap;

    const mtmd_bitmap * bitmaps[1] = { bmp };
    mtmd_input_text text{};
    text.text = prompt.c_str();
    text.text_len = prompt.size();
    text.add_special = true;
    text.parse_special = true;

    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    int32_t rc = mtmd_tokenize(g.mctx, chunks, &text, bitmaps, 1);
    mtmd_bitmap_free(bmp);
    if (rc != 0) {
        mtmd_input_chunks_free(chunks);
        g.last_error = "提示词/图片分词失败（" + std::to_string(rc) + "）";
        return nullptr;
    }

    llama_pos n_past = 0;
    rc = mtmd_helper_eval_chunks(g.mctx, g.lctx, chunks, 0, 0, g.n_batch, true, &n_past);
    mtmd_input_chunks_free(chunks);
    if (rc != 0) {
        g.last_error = "图片预填充失败（" + std::to_string(rc) + "）";
        return nullptr;
    }

    std::string out;
    const int limit = maxTokens > 0 ? maxTokens : 160;
    for (int i = 0; i < limit; ++i) {
        const llama_token tok = llama_sampler_sample(g.smpl, g.lctx, -1);
        if (llama_vocab_is_eog(g.vocab, tok)) break;
        char buf[256];
        const int n = llama_token_to_piece(g.vocab, tok, buf, sizeof(buf), 0, true);
        if (n > 0) out.append(buf, (size_t) n);
        if (out.find("<|im_end|>") != std::string::npos) break;

        llama_batch_ext_clear(g.batch);
        const int32_t idx = llama_batch_ext_add_token(g.batch, 0, tok);
        if (idx < 0) break;
        const llama_pos pos = n_past;
        llama_batch_ext_set_pos(g.batch, idx, &pos);
        llama_batch_ext_set_output_logits(g.batch, idx, true);
        if (llama_process(g.lctx, LLAMA_PROCESS_TYPE_DECODE, g.batch) != 0) {
            g.last_error = "生成阶段解码失败";
            break;
        }
        n_past++;
    }
    return to_jstring(env, out);
}

// 纯文本生成（无图片）：按 Qwen3.5 非思考对话模板包装 prompt 后生成；成功返回文本，失败返回 null。
JNIEXPORT jstring JNICALL
Java_com_vaultguard_llm_LlmNative_nativeGenerate(
        JNIEnv * env, jclass, jstring jPrompt, jint maxTokens) {
    std::lock_guard<std::mutex> lock(g_mu);
    g.last_error.clear();
    if (!g.model || !g.lctx) {
        g.last_error = "模型尚未加载";
        return nullptr;
    }
    const std::string user_text = jstr(env, jPrompt);
    const std::string prompt =
            "<|im_start|>user\n" + user_text + "<|im_end|>\n" +
            "<|im_start|>assistant\n thinking\n\n</think>\n\n";

    std::vector<llama_token> tokens(prompt.size() + 32);
    int32_t n = llama_tokenize(g.vocab, prompt.c_str(), (int32_t) prompt.size(),
                               tokens.data(), (int32_t) tokens.size(), true, true);
    if (n < 0) {
        tokens.resize((size_t) (-n));
        n = llama_tokenize(g.vocab, prompt.c_str(), (int32_t) prompt.size(),
                           tokens.data(), (int32_t) tokens.size(), true, true);
    }
    if (n <= 0) {
        g.last_error = "提示词分词失败";
        return nullptr;
    }
    tokens.resize((size_t) n);

    llama_memory_clear(llama_get_memory(g.lctx), true);
    llama_sampler_reset(g.smpl);
    if (!g.batch) g.batch = llama_batch_ext_init(g.lctx);
    if (!g.batch) {
        g.last_error = "无法创建推理 batch";
        return nullptr;
    }

    const int chunk_limit = g.n_batch > 0 ? g.n_batch : 512;
    llama_pos n_past = 0;
    for (int32_t off = 0; off < n; off += chunk_limit) {
        const int32_t cnt = std::min(chunk_limit, n - off);
        llama_batch_ext_clear(g.batch);
        for (int32_t i = 0; i < cnt; ++i) {
            const int32_t idx = llama_batch_ext_add_token(g.batch, 0, tokens[(size_t) (off + i)]);
            if (idx < 0) {
                g.last_error = "提示词批处理失败";
                return nullptr;
            }
            const llama_pos pos = n_past + i;
            llama_batch_ext_set_pos(g.batch, idx, &pos);
            llama_batch_ext_set_output_logits(g.batch, idx, i == cnt - 1);
        }
        if (llama_process(g.lctx, LLAMA_PROCESS_TYPE_DECODE, g.batch) != 0) {
            g.last_error = "提示词预填充失败（上下文可能过长）";
            return nullptr;
        }
        n_past += cnt;
    }

    std::string out;
    const int limit = maxTokens > 0 ? maxTokens : 256;
    for (int i = 0; i < limit; ++i) {
        const llama_token tok = llama_sampler_sample(g.smpl, g.lctx, -1);
        if (llama_vocab_is_eog(g.vocab, tok)) break;
        char buf[256];
        const int k = llama_token_to_piece(g.vocab, tok, buf, sizeof(buf), 0, true);
        if (k > 0) out.append(buf, (size_t) k);
        if (out.find("<|im_end|>") != std::string::npos) break;

        llama_batch_ext_clear(g.batch);
        const int32_t idx = llama_batch_ext_add_token(g.batch, 0, tok);
        if (idx < 0) break;
        const llama_pos pos = n_past;
        llama_batch_ext_set_pos(g.batch, idx, &pos);
        llama_batch_ext_set_output_logits(g.batch, idx, true);
        if (llama_process(g.lctx, LLAMA_PROCESS_TYPE_DECODE, g.batch) != 0) {
            g.last_error = "生成阶段解码失败";
            break;
        }
        n_past++;
    }
    return to_jstring(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_vaultguard_llm_LlmNative_nativeLastError(JNIEnv * env, jclass) {
    std::lock_guard<std::mutex> lock(g_mu);
    return to_jstring(env, g.last_error);
}

} // extern "C"
