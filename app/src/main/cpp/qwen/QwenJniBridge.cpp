#include <jni.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <string>
#include <utility>
#include <vector>

#include <dirent.h>
#include <sched.h>
#include <unistd.h>

#include <android/log.h>

#include "qwen.h"

namespace {

constexpr int kSampleRate = 24000;
constexpr int kSamplesPerFrame = 1920;
constexpr int kDefaultThreads = 4;

JavaVM *g_vm = nullptr;
jclass g_result_class = nullptr;
jmethodID g_result_constructor = nullptr;
jclass g_caps_class = nullptr;
jmethodID g_caps_constructor = nullptr;
jclass g_params_class = nullptr;
jfieldID g_language_id_field = nullptr;
jfieldID g_instruction_field = nullptr;
jfieldID g_speaker_field = nullptr;
jfieldID g_max_tokens_field = nullptr;

struct QwenContext {
    qt_context *engine = nullptr;
    jobject progress_callback = nullptr;
    jmethodID progress_method = nullptr;
    int backend_preference = 1;
    int cpu_threads = kDefaultThreads;
    int max_batch = 1;
    int max_seq_len = 4096;
    std::string last_error;
};

struct SynthesisState {
    QwenContext *context = nullptr;
    std::vector<float> samples;
    jobject chunk_callback = nullptr;
    jmethodID chunk_method = nullptr;
    long long total_samples = 0;
    int max_tokens = 0;
    int last_reported = 0;
};

std::string to_string(JNIEnv *env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

jstring to_jstring(JNIEnv *env, const std::string &value) {
    if (value.empty()) {
        return nullptr;
    }
    return env->NewStringUTF(value.c_str());
}

void capture_error(QwenContext *context, const char *fallback) {
    const char *last = qt_last_error();
    context->last_error =
        last != nullptr && last[0] != '\0' ? last : fallback;
}

void clear_progress_callback(JNIEnv *env, QwenContext *context) {
    if (context == nullptr) {
        return;
    }
    if (context->progress_callback != nullptr) {
        env->DeleteGlobalRef(context->progress_callback);
    }
    context->progress_callback = nullptr;
    context->progress_method = nullptr;
}

void report_progress(SynthesisState *state) {
    QwenContext *context = state->context;
    if (context == nullptr || context->progress_callback == nullptr ||
        context->progress_method == nullptr) {
        return;
    }

    JNIEnv *env = nullptr;
    bool attached = false;
    const jint status =
        g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return;
        }
        attached = true;
    } else if (status != JNI_OK || env == nullptr) {
        return;
    }

    const int generated =
        static_cast<int>(state->total_samples / kSamplesPerFrame);
    if (generated > state->last_reported) {
        state->last_reported = generated;
        env->CallVoidMethod(
            context->progress_callback,
            context->progress_method,
            generated,
            state->max_tokens);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    if (attached) {
        g_vm->DetachCurrentThread();
    }
}

bool collect_chunk(const float *samples, int count, void *user_data) {
    auto *state = static_cast<SynthesisState *>(user_data);
    if (state == nullptr || samples == nullptr || count <= 0) {
        return false;
    }
    state->total_samples += count;
    if (state->chunk_callback != nullptr && state->chunk_method != nullptr) {
        JNIEnv *env = nullptr;
        bool attached = false;
        const jint status =
            g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
                return false;
            }
            attached = true;
        } else if (status != JNI_OK || env == nullptr) {
            return false;
        }
        jfloatArray array = env->NewFloatArray(count);
        if (array == nullptr) {
            env->ExceptionClear();
            if (attached) {
                g_vm->DetachCurrentThread();
            }
            return false;
        }
        env->SetFloatArrayRegion(array, 0, count, samples);
        const jboolean accepted = env->CallBooleanMethod(
            state->chunk_callback,
            state->chunk_method,
            array);
        const bool failed = env->ExceptionCheck() == JNI_TRUE;
        if (failed) {
            env->ExceptionClear();
        }
        env->DeleteLocalRef(array);
        if (attached) {
            g_vm->DetachCurrentThread();
        }
        report_progress(state);
        if (failed) {
            return false;
        }
        return accepted == JNI_TRUE;
    }
    state->samples.insert(state->samples.end(), samples, samples + count);
    report_progress(state);
    return true;
}

std::string find_codec_path(const std::string &model_dir) {
    DIR *dir = opendir(model_dir.c_str());
    if (dir == nullptr) {
        return {};
    }
    std::string result;
    while (dirent *entry = readdir(dir)) {
        const std::string name(entry->d_name);
        if (name.rfind("qwen-tokenizer-12hz", 0) == 0 &&
            name.size() >= 5 &&
            name.compare(name.size() - 5, 5, ".gguf") == 0) {
            result = model_dir + "/" + name;
            break;
        }
    }
    closedir(dir);
    return result;
}

std::string find_talker_path(const std::string &model_dir) {
    DIR *dir = opendir(model_dir.c_str());
    if (dir == nullptr) {
        return {};
    }
    std::string result;
    while (dirent *entry = readdir(dir)) {
        const std::string name(entry->d_name);
        if (name.rfind("qwen-talker-", 0) == 0 &&
            name.size() >= 5 &&
            name.compare(name.size() - 5, 5, ".gguf") == 0) {
            result = model_dir + "/" + name;
            break;
        }
    }
    closedir(dir);
    return result;
}

int read_max_frequency(int cpu) {
    char path[128];
    std::snprintf(
        path,
        sizeof(path),
        "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq",
        cpu);
    FILE *file = std::fopen(path, "r");
    if (file == nullptr) {
        return 0;
    }
    int frequency = 0;
    std::fscanf(file, "%d", &frequency);
    std::fclose(file);
    return frequency;
}

cpu_set_t performance_core_mask() {
    std::vector<std::pair<int, int>> cores;
    int minimum = 0;
    for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) {
        const int frequency = read_max_frequency(cpu);
        if (frequency <= 0) {
            continue;
        }
        cores.emplace_back(frequency, cpu);
        if (minimum == 0 || frequency < minimum) {
            minimum = frequency;
        }
    }

    cpu_set_t mask;
    CPU_ZERO(&mask);
    if (cores.empty()) {
        return mask;
    }

    const int threshold = minimum + minimum * 15 / 100;
    cores.erase(
        std::remove_if(
            cores.begin(),
            cores.end(),
            [threshold](const auto &entry) { return entry.first <= threshold; }),
        cores.end());
    std::sort(cores.begin(), cores.end(), std::greater<>());
    if (cores.empty()) {
        return mask;
    }
    const std::size_t count = std::min<std::size_t>(4, cores.size());
    for (std::size_t i = 0; i < count; ++i) {
        CPU_SET(cores[i].second, &mask);
    }
    return mask;
}

const char *language_name(int language_id) {
    switch (language_id) {
        case 2055:
            return "Chinese";
        default:
            return "auto";
    }
}

jobject make_result(
    JNIEnv *env,
    const std::vector<float> &samples,
    int sample_rate,
    bool success,
    const std::string &error,
    jlong elapsed_ms) {
    jfloatArray audio = nullptr;
    if (!samples.empty()) {
        audio = env->NewFloatArray(static_cast<jsize>(samples.size()));
        if (audio != nullptr) {
            env->SetFloatArrayRegion(
                audio,
                0,
                static_cast<jsize>(samples.size()),
                samples.data());
        } else {
            env->ExceptionClear();
        }
    }
    jstring message = to_jstring(env, error);
    return env->NewObject(
        g_result_class,
        g_result_constructor,
        audio,
        sample_rate,
        success ? JNI_TRUE : JNI_FALSE,
        message,
        elapsed_ms);
}

jobject synthesize_impl(
    JNIEnv *env,
    jlong pointer,
    jstring text,
    jstring reference_wav,
    jstring speaker_embedding_path,
    jobject native_params,
    jobject chunk_callback) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || context->engine == nullptr || text == nullptr) {
        return make_result(
            env,
            {},
            0,
            false,
            "Qwen3-TTS is not loaded",
            0);
    }
    if (reference_wav != nullptr || speaker_embedding_path != nullptr) {
        return make_result(
            env,
            {},
            0,
            false,
            "Voice cloning is not enabled in this custom_voice build",
            0);
    }

    const std::string input = to_string(env, text);
    const std::string instruction = native_params
        ? to_string(env, static_cast<jstring>(
            env->GetObjectField(native_params, g_instruction_field)))
        : std::string();
    const std::string speaker = native_params
        ? to_string(env, static_cast<jstring>(
            env->GetObjectField(native_params, g_speaker_field)))
        : std::string();
    const int language_id = native_params
        ? env->GetIntField(native_params, g_language_id_field)
        : 2055;
    const int max_tokens = native_params
        ? env->GetIntField(native_params, g_max_tokens_field)
        : 512;

    qt_tts_params params;
    qt_tts_default_params(&params);
    params.text = input.c_str();
    params.lang = language_name(language_id);
    params.instruct = instruction.empty() ? nullptr : instruction.c_str();
    params.speaker = speaker.empty() ? nullptr : speaker.c_str();
    params.max_new_tokens = max_tokens;

    SynthesisState state;
    state.context = context;
    state.max_tokens = max_tokens;
    if (chunk_callback != nullptr) {
        state.chunk_callback = env->NewGlobalRef(chunk_callback);
        if (state.chunk_callback == nullptr) {
            return make_result(
                env,
                {},
                0,
                false,
                "Unable to retain streaming callback",
                0);
        }
        jclass callback_class = env->GetObjectClass(chunk_callback);
        state.chunk_method =
            env->GetMethodID(callback_class, "onAudioChunk", "([F)Z");
        env->DeleteLocalRef(callback_class);
        if (state.chunk_method == nullptr) {
            env->ExceptionClear();
            env->DeleteGlobalRef(state.chunk_callback);
            return make_result(
                env,
                {},
                0,
                false,
                "Streaming callback method is missing",
                0);
        }
    }
    params.on_chunk = collect_chunk;
    params.on_chunk_user_data = &state;

    const auto started = std::chrono::steady_clock::now();
    const qt_status status = qt_synthesize(context->engine, &params, nullptr);
    const jlong elapsed = static_cast<jlong>(
        std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started)
            .count());
    if (state.chunk_callback != nullptr) {
        env->DeleteGlobalRef(state.chunk_callback);
        state.chunk_callback = nullptr;
    }
    if (status != QT_STATUS_OK) {
        capture_error(context, "Qwen3-TTS synthesis failed");
        return make_result(
            env,
            {},
            0,
            false,
            context->last_error,
            elapsed);
    }
    context->last_error.clear();
    return make_result(
        env,
        state.samples,
        kSampleRate,
        true,
        {},
        elapsed);
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    g_vm = vm;
    qt_log_set(
        [](qt_log_level level, const char *message, void *) {
            const int priority = level == QT_LOG_ERROR
                ? ANDROID_LOG_ERROR
                : level == QT_LOG_WARN ? ANDROID_LOG_WARN
                : level == QT_LOG_DEBUG ? ANDROID_LOG_DEBUG
                                        : ANDROID_LOG_INFO;
            __android_log_write(priority, "QwenNative", message);
        },
        nullptr);
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    jclass local_result =
        env->FindClass("com/qwen/tts/studio/engine/QwenEngine$NativeResult");
    if (local_result == nullptr) {
        return JNI_ERR;
    }
    g_result_class = static_cast<jclass>(env->NewGlobalRef(local_result));
    env->DeleteLocalRef(local_result);
    g_result_constructor =
        env->GetMethodID(g_result_class, "<init>", "([FIZLjava/lang/String;J)V");
    if (g_result_constructor == nullptr) {
        return JNI_ERR;
    }

    jclass local_caps =
        env->FindClass("com/qwen/tts/studio/engine/QwenEngine$NativeCapabilities");
    if (local_caps == nullptr) {
        return JNI_ERR;
    }
    g_caps_class = static_cast<jclass>(env->NewGlobalRef(local_caps));
    env->DeleteLocalRef(local_caps);
    g_caps_constructor =
        env->GetMethodID(g_caps_class, "<init>", "(ZZZZIII)V");
    if (g_caps_constructor == nullptr) {
        return JNI_ERR;
    }

    jclass local_params =
        env->FindClass("com/qwen/tts/studio/engine/QwenEngine$NativeParams");
    if (local_params == nullptr) {
        return JNI_ERR;
    }
    g_params_class = static_cast<jclass>(env->NewGlobalRef(local_params));
    env->DeleteLocalRef(local_params);
    g_language_id_field = env->GetFieldID(g_params_class, "languageId", "I");
    g_instruction_field =
        env->GetFieldID(g_params_class, "instruction", "Ljava/lang/String;");
    g_speaker_field =
        env->GetFieldID(g_params_class, "speaker", "Ljava/lang/String;");
    g_max_tokens_field = env->GetFieldID(g_params_class, "maxAudioTokens", "I");
    if (g_language_id_field == nullptr || g_instruction_field == nullptr ||
        g_speaker_field == nullptr || g_max_tokens_field == nullptr) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) {
        if (g_result_class != nullptr) {
            env->DeleteGlobalRef(g_result_class);
        }
        if (g_caps_class != nullptr) {
            env->DeleteGlobalRef(g_caps_class);
        }
        if (g_params_class != nullptr) {
            env->DeleteGlobalRef(g_params_class);
        }
    }
    g_result_class = nullptr;
    g_caps_class = nullptr;
    g_params_class = nullptr;
}

JNIEXPORT jlong JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeInit(JNIEnv *, jobject) {
    auto *context = new QwenContext();
    context->cpu_threads = kDefaultThreads;
    return reinterpret_cast<jlong>(context);
}

JNIEXPORT void JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeFree(
    JNIEnv *env,
    jobject,
    jlong pointer) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr) {
        return;
    }
    clear_progress_callback(env, context);
    if (context->engine != nullptr) {
        qt_free(context->engine);
    }
    delete context;
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSetBackendPreference(
    JNIEnv *,
    jobject,
    jint preference) {
    return preference == 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSetCpuThreads(
    JNIEnv *,
    jobject,
    jint threads) {
    if (threads <= 0) {
        return JNI_FALSE;
    }
    const std::string value = std::to_string(threads);
    return setenv("QWENTTS_N_THREADS", value.c_str(), 1) == 0
        ? JNI_TRUE
        : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeGetCpuThreads(
    JNIEnv *,
    jobject) {
    const char *configured = std::getenv("QWENTTS_N_THREADS");
    if (configured != nullptr) {
        const int parsed = std::atoi(configured);
        if (parsed > 0) {
            return parsed;
        }
    }
    return kDefaultThreads;
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSetMaxBatch(
    JNIEnv *,
    jobject,
    jlong pointer,
    jint max_batch) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || max_batch <= 0 || max_batch > 8) {
        return JNI_FALSE;
    }
    context->max_batch = max_batch;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSetMaxSeqLen(
    JNIEnv *,
    jobject,
    jlong pointer,
    jint max_seq_len) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || max_seq_len < 256 || max_seq_len > 4096) {
        return JNI_FALSE;
    }
    context->max_seq_len = max_seq_len;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSetProgressCallback(
    JNIEnv *env,
    jobject,
    jlong pointer,
    jobject callback) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr) {
        return JNI_FALSE;
    }
    clear_progress_callback(env, context);
    if (callback == nullptr) {
        return JNI_TRUE;
    }
    jclass callback_class = env->GetObjectClass(callback);
    if (callback_class == nullptr) {
        return JNI_FALSE;
    }
    jmethodID method = env->GetMethodID(callback_class, "onProgress", "(II)V");
    env->DeleteLocalRef(callback_class);
    if (method == nullptr) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    context->progress_callback = env->NewGlobalRef(callback);
    context->progress_method = method;
    return context->progress_callback != nullptr ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeGetActiveBackendName(
    JNIEnv *env,
    jobject) {
    return env->NewStringUTF("CPU");
}

JNIEXPORT jboolean JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeLoadModels(
    JNIEnv *env,
    jobject,
    jlong pointer,
    jstring model_dir,
    jstring model_name) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || model_dir == nullptr) {
        return JNI_FALSE;
    }
    const std::string directory = to_string(env, model_dir);
    const std::string requested_name = to_string(env, model_name);
    const std::string talker =
        requested_name.empty() ? find_talker_path(directory)
                               : directory + "/" + requested_name;
    const std::string codec = find_codec_path(directory);
    if (talker.empty() || codec.empty()) {
        context->last_error =
            "Qwen3-TTS model directory must contain a talker and codec GGUF";
        return JNI_FALSE;
    }

    if (context->engine != nullptr) {
        qt_free(context->engine);
        context->engine = nullptr;
    }

    const cpu_set_t performance_mask = performance_core_mask();
    const int performance_cores = CPU_COUNT(&performance_mask);
    const int threads = [&] {
        const char *configured = std::getenv("QWENTTS_N_THREADS");
        const int parsed = configured ? std::atoi(configured) : 0;
        const int requested = parsed > 0 ? parsed : context->cpu_threads;
        return performance_cores > 0
            ? std::min(requested, performance_cores)
            : requested;
    }();
    const std::string thread_value = std::to_string(threads);
    setenv("QWENTTS_N_THREADS", thread_value.c_str(), 1);

    cpu_set_t original_mask;
    const bool restore_affinity =
        sched_getaffinity(0, sizeof(original_mask), &original_mask) == 0;
    if (CPU_COUNT(&performance_mask) > 0) {
        sched_setaffinity(0, sizeof(performance_mask), &performance_mask);
    }

    qt_init_params params;
    qt_init_default_params(&params);
    params.talker_path = talker.c_str();
    params.codec_path = codec.c_str();
    params.device = "CPU";
    params.max_batch = context->max_batch;
    params.max_seq_len = context->max_seq_len;
    context->engine = qt_init(&params);

    if (restore_affinity) {
        sched_setaffinity(0, sizeof(original_mask), &original_mask);
    }
    if (context->engine == nullptr) {
        capture_error(context, "Qwen3-TTS model load failed");
        return JNI_FALSE;
    }
    context->last_error.clear();
    return JNI_TRUE;
}

JNIEXPORT jobject JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSynthesize(
    JNIEnv *env,
    jobject,
    jlong pointer,
    jstring text,
    jstring reference_wav,
    jstring speaker_embedding_path,
    jobject native_params) {
    return synthesize_impl(
        env,
        pointer,
        text,
        reference_wav,
        speaker_embedding_path,
        native_params,
        nullptr);
}

JNIEXPORT jobject JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeSynthesizeStreaming(
    JNIEnv *env,
    jobject,
    jlong pointer,
    jstring text,
    jstring reference_wav,
    jstring speaker_embedding_path,
    jobject native_params,
    jobject chunk_callback) {
    if (chunk_callback == nullptr) {
        return make_result(
            env,
            {},
            0,
            false,
            "Streaming callback is required",
            0);
    }
    return synthesize_impl(
        env,
        pointer,
        text,
        reference_wav,
        speaker_embedding_path,
        native_params,
        chunk_callback);
}

JNIEXPORT jstring JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeGetLastError(
    JNIEnv *env,
    jobject,
    jlong pointer) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr) {
        return nullptr;
    }
    return to_jstring(env, context->last_error);
}

JNIEXPORT jobject JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeGetModelCapabilities(
    JNIEnv *env,
    jobject,
    jlong pointer) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || context->engine == nullptr) {
        return nullptr;
    }
    const char *type = qt_model_type(context->engine);
    const std::string model_type = type ? type : "";
    const bool base = model_type == "base";
    const bool custom_voice = model_type == "custom_voice";
    const bool voice_design = model_type == "voice_design";
    return env->NewObject(
        g_caps_class,
        g_caps_constructor,
        JNI_TRUE,
        base ? JNI_TRUE : JNI_FALSE,
        custom_voice ? JNI_TRUE : JNI_FALSE,
        (custom_voice || voice_design) ? JNI_TRUE : JNI_FALSE,
        0,
        base ? 1 : (custom_voice ? 2 : 3),
        qt_n_speakers(context->engine));
}

JNIEXPORT jstring JNICALL
Java_com_qwen_tts_studio_engine_QwenEngine_nativeGetAvailableSpeakers(
    JNIEnv *env,
    jobject,
    jlong pointer) {
    auto *context = reinterpret_cast<QwenContext *>(pointer);
    if (context == nullptr || context->engine == nullptr) {
        return nullptr;
    }
    std::string names;
    const int count = qt_n_speakers(context->engine);
    for (int i = 0; i < count; ++i) {
        const char *name = qt_speaker_name(context->engine, i);
        if (name == nullptr) {
            continue;
        }
        if (!names.empty()) {
            names.push_back('\n');
        }
        names += name;
    }
    return names.empty() ? nullptr : env->NewStringUTF(names.c_str());
}

}  // extern "C"
