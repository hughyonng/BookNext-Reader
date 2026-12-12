// 离线翻译的 JNI 桥：加载腾讯混元 Hy-MT3 GGUF 模型、按给定提示词生成译文、可取消、释放。
// 本机 Qwen3.5 聊天（AI 读书 / 解读 / 查词）也复用这套 llama.cpp 封装，走单独的 nativeGenerateChatStream。
// 提示词模板、分段、语言名都在 Kotlin 那边（OfflineTranslator.kt / HyMtPrompt.kt / QwenChatPrompt.kt）。
// 出错时抛 RuntimeException，消息是固定的英文代码（load_failed / ctx_failed / too_long / decode_failed / cancelled），
// Kotlin 再翻成中文提示。译文用字节数组返回，避免 JNI 的「改良 UTF-8」处理不了表情等 4 字节字符。

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

extern "C" int sqlite3_vec_init(void *db, char **pzErrMsg, const void *pApi);

#define LOG_TAG "BookNextMT"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// 原来写死的一组采样参数（混元翻译官方推荐值）；本轮开放成可传参，这里仅作为「没传」时的兜底，
// 真正的调用方（OfflineTranslator / LocalLlm）都会显式传值，不依赖这组默认值。
constexpr float DEFAULT_TEMPERATURE = 0.7f;
constexpr int32_t DEFAULT_TOP_K = 20;
constexpr float DEFAULT_TOP_P = 0.6f;
constexpr float DEFAULT_REPEAT_PENALTY = 1.05f;

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex busy;  // 同一时间只翻一段 / 只聊一轮
    // 2026-12-03 起：聊天流式通道（nativeGenerateChatStream）原来尝试判断能否复用上一轮的 KV 缓存，
    // 但判断条件和「问这本书」每轮都重新检索新摘录的实际用法不匹配，前缀几乎从未对上，形同虚设
    // （详见 commit 说明）。改为和混元翻译一样，每次都清空重来，不再维护驻留词元序列这个字段。
};

std::once_flag g_backend_once;

int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

void throw_java(JNIEnv * env, const char * code) {
    jclass cls = env->FindClass("java/lang/RuntimeException");
    if (cls != nullptr) env->ThrowNew(cls, code);
}

std::string to_std(JNIEnv * env, jstring s) {
    if (s == nullptr) return {};
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// 解码时的中止回调：用户点了取消就让 llama_decode 尽快返回
bool abort_cb(void * data) {
    auto * e = static_cast<Engine *>(data);
    return e->cancel.load();
}

void free_engine(Engine * e) {
    if (e == nullptr) return;
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

// 把提示词切成 token；放不下（太长）返回空
std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    int32_t n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, false, true);
    if (n <= 0) return {};
    std::vector<llama_token> toks(n);
    int32_t got = llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), toks.data(), n, false, true);
    if (got < 0) return {};
    toks.resize(got);
    return toks;
}

void append_piece(const llama_vocab * vocab, llama_token tok, std::string & out) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::vector<char> big(-n);
        n = llama_token_to_piece(vocab, tok, big.data(), (int32_t) big.size(), 0, false);
        if (n > 0) out.append(big.data(), n);
    } else if (n > 0) {
        out.append(buf, n);
    }
}

// 只发送完整的 UTF-8 字符，避免 Kotlin 收到半个汉字。
size_t utf8_complete_end(const std::string & s) {
    size_t i = 0;
    while (i < s.size()) {
        const unsigned char c = (unsigned char) s[i];
        const size_t n = c < 0x80 ? 1 : (c >= 0xC2 && c <= 0xDF) ? 2 : (c >= 0xE0 && c <= 0xEF) ? 3 :
                         (c >= 0xF0 && c <= 0xF4) ? 4 : 1;
        if (i + n > s.size()) break;
        i += n;
    }
    return i;
}

void send_text(JNIEnv * env, jobject sink, jmethodID method, const std::string & out, size_t start, size_t end) {
    if (sink == nullptr || method == nullptr || end <= start) return;
    jbyteArray arr = env->NewByteArray((jsize) (end - start));
    if (arr == nullptr) return;
    env->SetByteArrayRegion(arr, 0, (jsize) (end - start),
                            reinterpret_cast<const jbyte *>(out.data() + start));
    env->CallVoidMethod(sink, method, arr);
    env->DeleteLocalRef(arr);
}

// 按传入的参数组一条采样链：重复惩罚 → top_k → top_p → 温度 → 抽样。
// 原来是硬编码的「混元翻译官方推荐参数」，本轮开放成可传参（A7 第③项）：
// 混元翻译继续传同样的值（行为不变），Qwen 聊天 / 解读 / AI 读书可以传别的温度（B3 要用）。
llama_sampler * make_sampler(const llama_vocab * vocab, uint32_t seed, float temperature, int32_t top_k, float top_p, float repeat_penalty) {
    llama_sampler * chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, repeat_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(top_k));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(seed));
    return chain;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint n_threads, jint n_ctx) {
    std::call_once(g_backend_once, [] { llama_backend_init(); });
    const std::string path = to_std(env, jpath);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;  // 只用 CPU（不编 GPU 后端，安装包小、兼容性好）
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (model == nullptr) {
        LOGE("模型加载失败：%s", path.c_str());
        throw_java(env, "load_failed");
        return 0;
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) (n_ctx > 0 ? n_ctx : 4096);
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = n_threads > 0 ? n_threads : 4;
    cp.n_threads_batch = cp.n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) {
        LOGE("创建推理上下文失败（多半是内存不够）");
        llama_model_free(model);
        throw_java(env, "ctx_failed");
        return 0;
    }

    auto * e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    llama_set_abort_callback(ctx, abort_cb, e);
    LOGI("离线翻译模型已加载，线程 %d，上下文 %u", cp.n_threads, cp.n_ctx);
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_booknext_app_data_local_db_SqliteVecNative_nativeRegister(JNIEnv *, jobject) {
    void * sqlite = dlopen("libsqliteJni.so", RTLD_NOW | RTLD_GLOBAL);
    if (sqlite == nullptr) return -1;
    using AutoExtension = int (*)(void (*)(void));
    auto auto_extension = reinterpret_cast<AutoExtension>(dlsym(sqlite, "sqlite3_auto_extension"));
    if (auto_extension == nullptr) return -2;
    return auto_extension(reinterpret_cast<void (*)(void)>(sqlite3_vec_init));
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeLoadEmbedding(
    JNIEnv * env, jobject, jstring jpath, jint n_threads, jint n_ctx, jboolean cls_pooling) {
    std::call_once(g_backend_once, [] { llama_backend_init(); });
    const std::string path = to_std(env, jpath);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (model == nullptr) {
        throw_java(env, "load_failed");
        return 0;
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) (n_ctx > 0 ? n_ctx : 512);
    // embedding 必须让整段文本一次进入同一个 ubatch；上限由用户选择的 n_ctx 控制。
    cp.n_batch = cp.n_ctx;
    cp.n_ubatch = cp.n_ctx;
    cp.n_threads = n_threads > 0 ? n_threads : 4;
    cp.n_threads_batch = cp.n_threads;
    cp.embeddings = true;
    cp.pooling_type = cls_pooling ? LLAMA_POOLING_TYPE_CLS : LLAMA_POOLING_TYPE_MEAN;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) {
        llama_model_free(model);
        throw_java(env, "ctx_failed");
        return 0;
    }

    auto * e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    llama_set_embeddings(ctx, true);
    llama_set_abort_callback(ctx, abort_cb, e);
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeEmbed(
    JNIEnv * env, jobject, jlong handle, jstring jtext) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) { throw_java(env, "load_failed"); return nullptr; }
    std::lock_guard<std::mutex> lock(e->busy);
    e->cancel.store(false);
    llama_memory_clear(llama_get_memory(e->ctx), true);

    const std::string text = to_std(env, jtext);
    std::vector<llama_token> toks = tokenize(e->vocab, text);
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    if (toks.empty()) { throw_java(env, "empty_text"); return nullptr; }
    if ((int32_t) toks.size() > n_ctx) { throw_java(env, "text_too_long"); return nullptr; }
    if (llama_decode(e->ctx, llama_batch_get_one(toks.data(), (int32_t) toks.size())) != 0) {
        throw_java(env, "embed_failed");
        return nullptr;
    }
    const int32_t dim = llama_model_n_embd(e->model);
    const float * raw = llama_get_embeddings_seq(e->ctx, 0);
    if (raw == nullptr || dim <= 0) {
        throw_java(env, "embedding_unavailable");
        return nullptr;
    }
    std::vector<float> out((size_t) dim);
    double norm = 0.0;
    for (int32_t i = 0; i < dim; ++i) {
        out[i] = raw[i];
        norm += (double) raw[i] * (double) raw[i];
    }
    const double scale = norm > 0.0 ? 1.0 / std::sqrt(norm) : 1.0;
    for (int32_t i = 0; i < dim; ++i) out[i] = (float) (out[i] * scale);
    jfloatArray result = env->NewFloatArray(dim);
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, dim, out.data());
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeCountTokens(
    JNIEnv * env, jobject, jlong handle, jstring jtext) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) { throw_java(env, "load_failed"); return 0; }
    std::lock_guard<std::mutex> lock(e->busy);
    const std::string text = to_std(env, jtext);
    if (text.empty()) return 0;
    return (jint) tokenize(e->vocab, text).size();
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeGenerate(JNIEnv * env, jobject, jlong handle, jstring jprompt, jint max_tokens) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) { throw_java(env, "load_failed"); return nullptr; }
    std::lock_guard<std::mutex> lock(e->busy);
    e->cancel.store(false);

    // 每次翻译前清空上一次留下的上下文
    llama_memory_clear(llama_get_memory(e->ctx), true);

    const std::string prompt = to_std(env, jprompt);
    std::vector<llama_token> toks = tokenize(e->vocab, prompt);
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    if (toks.empty() || (int32_t) toks.size() > n_ctx - 32) { throw_java(env, "too_long"); return nullptr; }
    int32_t budget = max_tokens > 0 ? max_tokens : 1024;
    if (budget > n_ctx - (int32_t) toks.size()) budget = n_ctx - (int32_t) toks.size();

    // 一次把提示词送进去（大于 n_batch 时分批）
    const int64_t t0 = now_ms();
    for (size_t i = 0; i < toks.size(); i += 512) {
        const int32_t n = (int32_t) std::min<size_t>(512, toks.size() - i);
        if (llama_decode(e->ctx, llama_batch_get_one(toks.data() + i, n)) != 0) {
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return nullptr;
        }
    }
    const int64_t t1 = now_ms();

    llama_sampler * smpl = make_sampler(e->vocab, 0x5eed, DEFAULT_TEMPERATURE, DEFAULT_TOP_K, DEFAULT_TOP_P, DEFAULT_REPEAT_PENALTY);
    std::string out;
    int32_t n_gen = 0;
    for (int32_t i = 0; i < budget; i++) {
        if (e->cancel.load()) { llama_sampler_free(smpl); throw_java(env, "cancelled"); return nullptr; }
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        append_piece(e->vocab, tok, out);
        n_gen++;
        if (llama_decode(e->ctx, llama_batch_get_one(&tok, 1)) != 0) {
            llama_sampler_free(smpl);
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return nullptr;
        }
    }
    llama_sampler_free(smpl);
    LOGI("提示词 %d 词元用 %lld ms；生成 %d 词元用 %lld ms",
         (int) toks.size(), (long long) (t1 - t0), n_gen, (long long) (now_ms() - t1));

    jbyteArray arr = env->NewByteArray((jsize) out.size());
    if (arr != nullptr && !out.empty()) env->SetByteArrayRegion(arr, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return arr;
}

// 混元翻译用：每次独立、互不相关（场景本身要求如此，参见设计 A7 第②项），所以每次都清空上下文。
// 采样参数（temperature/topK/topP/repeatPenalty）本轮改成由 Kotlin 显式传入，OfflineTranslator 传的值
// 和原来硬编码的完全一样，行为位级不变。
extern "C" JNIEXPORT void JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeGenerateStream(
    JNIEnv * env, jobject, jlong handle, jstring jprompt, jint max_tokens,
    jfloat temperature, jint top_k, jfloat top_p, jfloat repeat_penalty, jobject sink) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) { throw_java(env, "load_failed"); return; }
    std::lock_guard<std::mutex> lock(e->busy);
    e->cancel.store(false);
    llama_memory_clear(llama_get_memory(e->ctx), true);

    jclass sink_class = sink ? env->GetObjectClass(sink) : nullptr;
    jmethodID on_text = sink_class ? env->GetMethodID(sink_class, "onText", "([B)V") : nullptr;
    if (sink == nullptr || on_text == nullptr) {
        if (sink_class) env->DeleteLocalRef(sink_class);
        throw_java(env, "callback_failed");
        return;
    }

    const std::string prompt = to_std(env, jprompt);
    std::vector<llama_token> toks = tokenize(e->vocab, prompt);
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    if (toks.empty() || (int32_t) toks.size() > n_ctx - 32) {
        env->DeleteLocalRef(sink_class);
        throw_java(env, "too_long");
        return;
    }
    int32_t budget = max_tokens > 0 ? max_tokens : 1024;
    if (budget > n_ctx - (int32_t) toks.size()) budget = n_ctx - (int32_t) toks.size();

    const int64_t t0 = now_ms();
    for (size_t i = 0; i < toks.size(); i += 512) {
        const int32_t n = (int32_t) std::min<size_t>(512, toks.size() - i);
        if (llama_decode(e->ctx, llama_batch_get_one(toks.data() + i, n)) != 0) {
            env->DeleteLocalRef(sink_class);
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return;
        }
    }
    const int64_t t1 = now_ms();

    llama_sampler * smpl = make_sampler(e->vocab, 0x5eed, temperature, top_k, top_p, repeat_penalty);
    std::string out;
    size_t sent = 0;
    int32_t n_gen = 0;
    for (int32_t i = 0; i < budget; i++) {
        if (e->cancel.load()) {
            llama_sampler_free(smpl);
            env->DeleteLocalRef(sink_class);
            throw_java(env, "cancelled");
            return;
        }
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        append_piece(e->vocab, tok, out);
        n_gen++;
        if (n_gen == 1 || n_gen % 2 == 0) {
            const size_t end = utf8_complete_end(out);
            send_text(env, sink, on_text, out, sent, end);
            sent = end;
        }
        if (llama_decode(e->ctx, llama_batch_get_one(&tok, 1)) != 0) {
            llama_sampler_free(smpl);
            env->DeleteLocalRef(sink_class);
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return;
        }
    }
    send_text(env, sink, on_text, out, sent, out.size());
    llama_sampler_free(smpl);
    env->DeleteLocalRef(sink_class);
    LOGI("提示词 %d 词元用 %lld ms；流式生成 %d 词元用 %lld ms",
         (int) toks.size(), (long long) (t1 - t0), n_gen, (long long) (now_ms() - t1));
}

// Qwen 聊天 / AI 读书 / 解读用：多轮对话场景，和混元翻译分开一条通道（A7 第②项）。
// 2026-12-03 起：和 nativeGenerateStream 行为一致，每次都无条件清空上下文、整段重新 prefill。
// 原本这里尝试判断能否复用上一轮 KV 缓存，但本通道唯一的多轮场景「问这本书」每轮都会为新问题
// 重新检索一批不同的原文摘录塞进提示词，上一轮驻留的内容基本不可能是这一轮的前缀，判断条件
// 几乎从未成立——不是偶发没生效，是设计和实际用法从一开始就不匹配，形同虚设，故去掉。
extern "C" JNIEXPORT void JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeGenerateChatStream(
    JNIEnv * env, jobject, jlong handle, jstring jprompt, jint max_tokens,
    jfloat temperature, jint top_k, jfloat top_p, jfloat repeat_penalty, jobject sink) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) { throw_java(env, "load_failed"); return; }
    std::lock_guard<std::mutex> lock(e->busy);
    e->cancel.store(false);

    jclass sink_class = sink ? env->GetObjectClass(sink) : nullptr;
    jmethodID on_text = sink_class ? env->GetMethodID(sink_class, "onText", "([B)V") : nullptr;
    if (sink == nullptr || on_text == nullptr) {
        if (sink_class) env->DeleteLocalRef(sink_class);
        throw_java(env, "callback_failed");
        return;
    }

    const std::string prompt = to_std(env, jprompt);
    std::vector<llama_token> toks = tokenize(e->vocab, prompt);
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    if (toks.empty()) {
        env->DeleteLocalRef(sink_class);
        throw_java(env, "too_long");
        return;
    }

    // 2026-12-03 起：不再尝试判断能否复用上一轮 KV 缓存。「问这本书」这个本通道唯一的多轮场景，
    // 每轮都会为新问题重新检索一批不同的原文摘录塞进提示词，上一轮驻留的内容基本不可能是这一轮的
    // 前缀，之前的复用判断条件几乎从未成立，形同虚设。改成和混元翻译一样，每次都清空重来，
    // 诚实、简单、行为可预期。真正能从多轮复用里拿到收益的场景（章节摘要顺序跑）留给 B 批解决。
    llama_memory_clear(llama_get_memory(e->ctx), true);

    if ((int32_t) toks.size() > n_ctx - 32) {
        // 放不下：让调用方知道太长（Kotlin 侧已会先裁剪历史，这里是兜底）
        env->DeleteLocalRef(sink_class);
        throw_java(env, "too_long");
        return;
    }
    int32_t budget = max_tokens > 0 ? max_tokens : 1024;
    if (budget > n_ctx - (int32_t) toks.size()) budget = n_ctx - (int32_t) toks.size();

    const int64_t t0 = now_ms();
    for (size_t i = 0; i < toks.size(); i += 512) {
        const int32_t n = (int32_t) std::min<size_t>(512, toks.size() - i);
        if (llama_decode(e->ctx, llama_batch_get_one(toks.data() + i, n)) != 0) {
            env->DeleteLocalRef(sink_class);
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return;
        }
    }
    const int64_t t1 = now_ms();

    llama_sampler * smpl = make_sampler(e->vocab, 0x5eed, temperature, top_k, top_p, repeat_penalty);
    std::string out;
    size_t sent = 0;
    int32_t n_gen = 0;
    for (int32_t i = 0; i < budget; i++) {
        if (e->cancel.load()) {
            llama_sampler_free(smpl);
            env->DeleteLocalRef(sink_class);
            throw_java(env, "cancelled");
            return;
        }
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        append_piece(e->vocab, tok, out);
        n_gen++;
        if (n_gen == 1 || n_gen % 2 == 0) {
            const size_t end = utf8_complete_end(out);
            send_text(env, sink, on_text, out, sent, end);
            sent = end;
        }
        if (llama_decode(e->ctx, llama_batch_get_one(&tok, 1)) != 0) {
            llama_sampler_free(smpl);
            env->DeleteLocalRef(sink_class);
            throw_java(env, e->cancel.load() ? "cancelled" : "decode_failed");
            return;
        }
    }
    send_text(env, sink, on_text, out, sent, out.size());
    llama_sampler_free(smpl);
    env->DeleteLocalRef(sink_class);

    LOGI("聊天通道：提示词 %d 个词元用 %lld ms；流式生成 %d 个用 %lld ms",
         (int) toks.size(), (long long) (t1 - t0), n_gen, (long long) (now_ms() - t1));
}

extern "C" JNIEXPORT void JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeCancel(JNIEnv *, jobject, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e != nullptr) e->cancel.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) return;
    e->cancel.store(true);
    { std::lock_guard<std::mutex> lock(e->busy); }  // 等正在进行的翻译退出
    free_engine(e);
}
