// 离线翻译的 JNI 桥：加载腾讯混元 Hy-MT3 GGUF 模型、按给定提示词生成译文、可取消、释放。
// 只做最少的事，提示词模板、分段、语言名都在 Kotlin 那边（OfflineTranslator.kt / HyMtPrompt.kt）。
// 出错时抛 RuntimeException，消息是固定的英文代码（load_failed / ctx_failed / too_long / decode_failed / cancelled），
// Kotlin 再翻成中文提示。译文用字节数组返回，避免 JNI 的「改良 UTF-8」处理不了表情等 4 字节字符。

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "BookNextMT"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex busy;  // 同一时间只翻一段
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

// 按官方推荐参数组一条采样链：重复惩罚 1.05 → top_k 20 → top_p 0.6 → 温度 0.7 → 抽样
llama_sampler * make_sampler(const llama_vocab * vocab, uint32_t seed) {
    llama_sampler * chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.6f, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(0.7f));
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

    llama_sampler * smpl = make_sampler(e->vocab, 0x5eed);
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

extern "C" JNIEXPORT void JNICALL
Java_com_booknext_app_offline_LlamaNative_nativeGenerateStream(
    JNIEnv * env, jobject, jlong handle, jstring jprompt, jint max_tokens, jobject sink) {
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

    llama_sampler * smpl = make_sampler(e->vocab, 0x5eed);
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
