#include <jni.h>
#include <malloc.h>
#include <llama.h>
#include <mtmd-helper.h>
#ifdef POCKETOSC_VULKAN
#include "VulkanLoader.h"
#include <ggml-vulkan.h>
#endif
#ifdef POCKETOSC_HEXAGON
#include <ggml-hexagon.h>
#endif
#ifdef POCKETOSC_UPSTREAM_HEXAGON
#include <dlfcn.h>
#include <ggml-backend-impl.h>
#endif
#if defined(POCKETOSC_VULKAN) || defined(POCKETOSC_HEXAGON)
#include <llama-model.h>
#include <ggml-backend.h>
#endif

#include <algorithm>
#include <cstdlib>
#include <cmath>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
template<class T, void (*release)(T *)> using Owned = std::unique_ptr<T, decltype(release)>;
constexpr int batch_tokens = 128;

#ifdef POCKETOSC_UPSTREAM_HEXAGON
// Only called inside the private HTP service after it rechecks the APK-pinned
// files. Load by absolute path, in dependency order. Keep both handles alive
// while the process owns the registered device and its function pointers.
ggml_backend_reg_t upstream_hexagon(const std::string &directory) {
    if (!dlopen((directory + "/libggml-base.so").c_str(), RTLD_NOW | RTLD_LOCAL)) return nullptr;
    void *lib = dlopen((directory + "/libggml-hexagon.so").c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!lib) return nullptr;
    auto init = reinterpret_cast<decltype(&ggml_backend_hexagon_reg)>(dlsym(lib, "ggml_backend_hexagon_reg"));
    auto *reg = init ? init() : nullptr;
    return reg && reg->api_version == GGML_BACKEND_API_VERSION ? reg : nullptr;
}
#endif

// The Kotlin owner serializes all use (including destruction) and holds the model lease.
struct Session {
    Owned<llama_model, llama_model_free> model{nullptr, llama_model_free};
    Owned<mtmd_context, mtmd_free> audio{nullptr, mtmd_free};
    Owned<llama_context, llama_free> ctx{nullptr, llama_free};
    Owned<llama_batch_ext, llama_batch_ext_free> batch{nullptr, llama_batch_ext_free};
    std::vector<llama_token> input;
    // llama retains a pointer to the device list for its entire lifetime.
    ggml_backend_dev_t devices[2] = {};
    int capacity = 0;
    int prompt_limit = 0;
    int pos = 0;

    void reset() {
        pos = 0;
        input.clear();
        llama_memory_clear(llama_get_memory(ctx.get()), true);
    }

    bool append(const std::string &text, bool special) {
        const auto *vocab = llama_model_get_vocab(model.get());
        const auto offset = input.size();
        if (offset >= static_cast<size_t>(prompt_limit)) return false;
        input.resize(prompt_limit);
        const int n = llama_tokenize(vocab, text.data(), text.size(), input.data() + offset,
                                     input.size() - offset, false, special);
        if (n <= 0) return false;
        input.resize(offset + n);
        return true;
    }

    bool decode(const llama_token *tokens, int count) {
        if (pos < 0 || count <= 0 || pos > capacity - count) return false;
        llama_batch_ext_clear(batch.get());
        for (int i = 0; i < count; ++i) {
            const int idx = llama_batch_ext_add_token(batch.get(), 0, tokens[i]);
            if (idx < 0 || !llama_batch_ext_set_pos(batch.get(), idx, &pos)) return false;
            ++pos;
        }
        if (!llama_batch_ext_set_output_logits(batch.get(), count - 1, true)) return false;
        return llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0;
    }
};

std::string bytes(JNIEnv *env, jbyteArray value) {
    if (!value) throw std::invalid_argument("Missing model input");
    const auto length = env->GetArrayLength(value);
    if (length <= 0 || length > 16384) throw std::invalid_argument("Invalid model input length");
    std::string out(length, '\0');
    env->GetByteArrayRegion(value, 0, length, reinterpret_cast<jbyte *>(out.data()));
    if (env->ExceptionCheck() || out.find('\0') != std::string::npos)
        throw std::invalid_argument("Invalid model input");
    return out;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_pocketosc_translation_CpuNative_open(JNIEnv *env, jobject, jbyteArray path, jbyteArray projector,
                                             jint threads, jint max_steps, jboolean gpu, jbyteArray dsp_path) {
    try {
        static std::once_flag init;
        std::call_once(init, [] {
            auto quiet = [](ggml_log_level, const char *, void *) {};
            llama_log_set(quiet, nullptr);
            mtmd_helper_log_set(quiet, nullptr);
            llama_backend_init();
        });
        auto s = std::make_unique<Session>();
        auto model = llama_model_default_params();
        model.n_gpu_layers = 0;
        model.load_mode = LLAMA_LOAD_MODE_MMAP;
        model.devices = s->devices;
        if (dsp_path) {
#ifdef POCKETOSC_HEXAGON
            // One private process per backend. The GGML runtime asks FastRPC for
            // the actual DSP architecture. Do not override it based on a marketing name.
            if (gpu) return 0;
            const std::string path = bytes(env, dsp_path);
            static ggml_backend_dev_t htp = [&path]() -> ggml_backend_dev_t {
                if (setenv("GGML_HEXAGON_LIBHTP_DIR", path.c_str(), 1) != 0) return nullptr;
#ifdef POCKETOSC_UPSTREAM_HEXAGON
                auto *reg = upstream_hexagon(path);
#else
                auto *reg = ggml_backend_hexagon_reg();
#endif
                if (!reg || ggml_backend_reg_dev_count(reg) == 0) return nullptr;
                auto *dev = ggml_backend_reg_dev_get(reg, 0);
                if (!dev) return nullptr;
                if (!ggml_backend_reg_by_name(ggml_backend_reg_name(reg))) ggml_backend_register(reg);
                return dev;
            }();
            if (!htp) return 0;
            s->devices[0] = htp;
#else
            return 0;
#endif
        } else if (gpu) {
#ifdef POCKETOSC_VULKAN
            // The GPU service runs in its own process. Register once, explicitly.
            static ggml_backend_dev_t device = []() -> ggml_backend_dev_t {
                if (!loadVulkan()) return nullptr;
                auto *reg = ggml_backend_vk_reg();
                if (!reg || ggml_backend_reg_dev_count(reg) == 0) return nullptr;
                auto *dev = ggml_backend_reg_dev_get(reg, 0);
                if (!dev) return nullptr;
                const auto type = ggml_backend_dev_type(dev);
                if (type != GGML_BACKEND_DEVICE_TYPE_GPU && type != GGML_BACKEND_DEVICE_TYPE_IGPU) return nullptr;
                // Adreno 830 rejects the floating-point Q4_K matvec pipeline. Its
                // fused Qwen3 graph can also decode unrelated, repeating tokens even
                // though Vulkan reports success. Limit both workarounds to Adreno
                // and to this private process, before ggml creates its first device.
                const char *name = ggml_backend_dev_description(dev);
                if (name && std::string(name).find("Adreno") != std::string::npos) {
                    setenv("GGML_VK_FORCE_MMVQ", "1", 0);
                    setenv("GGML_VK_DISABLE_FUSION", "1", 0);
                }
                if (!ggml_backend_reg_by_name(ggml_backend_reg_name(reg))) ggml_backend_register(reg);
                return dev;
            }();
            if (!device) return 0;
            s->devices[0] = device;
#else
            return 0;
#endif
        }
        if (s->devices[0]) {
            model.n_gpu_layers = -1;
            model.split_mode = LLAMA_SPLIT_MODE_NONE;
            model.load_mode = LLAMA_LOAD_MODE_AUTO;
        }
        s->model.reset(llama_model_load_from_file(bytes(env, path).c_str(), model));
        if (!s->model) return 0;
#if defined(POCKETOSC_VULKAN) || defined(POCKETOSC_HEXAGON)
        // A registered device can still decline every tensor. Verify where the
        // first decoder block actually lives before reporting hardware offload.
        if (s->devices[0]) {
            bool offloaded = false;
            for (const auto *key : {"blk.0.ffn_down.weight", "blk.0.attn_q.weight", "blk.0.ffn_up.weight"}) {
                const auto *tensor = s->model->get_tensor(key);
                if (tensor && tensor->buffer && ggml_backend_buft_get_device(
                    ggml_backend_buffer_get_type(tensor->buffer)) == s->devices[0]) {
                    offloaded = true;
                    break;
                }
            }
            if (!offloaded) return 0;
        }
#endif
        auto params = llama_context_default_params();
        // Qwen3-ASR uses 13 audio tokens per second. Even a 16 s clip fits
        // with the template and 256 generated tokens. Hy-MT3 accepts longer text.
        params.n_ctx = projector ? 768 : 3072;
        params.n_batch = params.n_ubatch = batch_tokens;
        params.n_threads = params.n_threads_batch = std::clamp<int>(threads, 1, 8);
        s->ctx.reset(llama_init_from_model(s->model.get(), params));
        if (!s->ctx) return 0;
        s->capacity = static_cast<int>(llama_n_ctx_seq(s->ctx.get()));
        if (max_steps <= 0 || max_steps >= s->capacity) return 0;
        s->prompt_limit = s->capacity - max_steps;
        if (projector) {
            auto audio = mtmd_context_params_default();
            audio.use_gpu = s->devices[0] != nullptr;
            audio.print_timings = false;
            audio.warmup = false;
            audio.n_threads = params.n_threads;
            s->audio.reset(mtmd_init_from_file(bytes(env, projector).c_str(), s->model.get(), audio));
            if (!s->audio || !mtmd_support_audio(s->audio.get()) || mtmd_get_audio_sample_rate(s->audio.get()) != 16000) return 0;
        }
        s->batch.reset(llama_batch_ext_init(s->ctx.get()));
        return s->batch ? reinterpret_cast<jlong>(s.release()) : 0;
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_pocketosc_translation_CpuNative_device(JNIEnv *env, jobject, jlong handle) {
    if (!handle) return nullptr;
    const auto &s = *reinterpret_cast<Session *>(handle);
    return env->NewStringUTF(s.devices[0] ? ggml_backend_dev_description(s.devices[0]) : "CPU");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketosc_translation_CpuNative_begin(JNIEnv *env, jobject, jlong handle, jbyteArray prefix,
                                              jbyteArray prompt, jbyteArray suffix) {
    try {
        if (!handle || !prompt) return false;
        auto &s = *reinterpret_cast<Session *>(handle);
        if (s.audio) return false;
        s.reset();
        // Isolate template controls from user input, even if the text
        // contains strings which look exactly like special tokens.
        return s.append(bytes(env, prefix), true) && s.append(bytes(env, prompt), false) &&
               s.append(bytes(env, suffix), true);
    } catch (...) { return false; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketosc_translation_CpuNative_audio(JNIEnv *env, jobject, jlong handle, jshortArray pcm) {
    try {
        if (!handle || !pcm) return false;
        auto &s = *reinterpret_cast<Session *>(handle);
        const int n = env->GetArrayLength(pcm);
        if (!s.audio || n <= 0 || n > 16 * 16000) return false;
        s.reset();
        std::vector<jshort> samples(n);
        env->GetShortArrayRegion(pcm, 0, n, samples.data());
        if (env->ExceptionCheck()) return false;
        std::vector<float> wave(n);
        for (int i = 0; i < n; ++i) wave[i] = samples[i] / 32768.f;
        Owned<mtmd_bitmap, mtmd_bitmap_free> data(mtmd_bitmap_init_from_audio(n, wave.data()), mtmd_bitmap_free);
        Owned<mtmd_input_chunks, mtmd_input_chunks_free> chunks(mtmd_input_chunks_init(), mtmd_input_chunks_free);
        if (!data || !chunks) return false;
        // Qwen3-ASR auto language. mtmd inserts the audio boundary tokens around the marker.
        const std::string prompt = std::string("<|im_start|>system\n<|im_end|>\n<|im_start|>user\n") +
            mtmd_get_marker(s.audio.get()) + "<|im_end|>\n<|im_start|>assistant\n";
        const mtmd_input_text text{prompt.c_str(), prompt.size(), false, true};
        const mtmd_bitmap *item = data.get();
        if (mtmd_tokenize(s.audio.get(), chunks.get(), &text, &item, 1) != 0) return false;
        if (mtmd_helper_get_n_tokens(chunks.get()) > static_cast<size_t>(s.prompt_limit)) return false;
        return mtmd_helper_eval_chunks(s.audio.get(), s.ctx.get(), chunks.get(), 0, 0, batch_tokens, true, &s.pos) == 0 &&
               s.pos > 0 && s.pos <= s.prompt_limit;
    } catch (...) { return false; }
}

// One bounded prefill block or one generated token per call, so cancellation never
// waits for the whole answer. Null = failure; empty = EOG. UTF-8 can span tokens.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_pocketosc_translation_CpuNative_next(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return nullptr;
        auto &s = *reinterpret_cast<Session *>(handle);
        if (s.pos == 0 && s.input.empty()) return nullptr;
        const int remaining = static_cast<int>(s.input.size()) - s.pos;
        if (remaining > 0) {
            if (!s.decode(s.input.data() + s.pos, std::min(remaining, batch_tokens))) return nullptr;
            if (remaining > batch_tokens) return env->NewByteArray(0); // prefill; Kotlin checks ready()
        }
        const auto *vocab = llama_model_get_vocab(s.model.get());
        // This context has no backend sampler. Match llama_sampler_greedy_apply's
        // first-maximum rule directly on the logits, avoiding a vocabulary-sized
        // temporary array of {id, logit, probability} for every output token.
        const auto *logits = llama_get_logits_ith(s.ctx.get(), -1);
        const int count = llama_vocab_n_tokens(vocab);
        if (!logits || count <= 0) return nullptr;
        llama_token id = 0;
        for (llama_token i = 1; i < count; ++i) {
            if (logits[i] > logits[id]) id = i;
        }
        if (!std::isfinite(logits[id])) return nullptr;
        if (llama_vocab_is_eog(vocab, id)) return env->NewByteArray(0);
        if (!s.audio && llama_vocab_is_control(vocab, id)) return nullptr;
        char piece[1024];
        const int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, s.audio != nullptr);
        if (n <= 0 || !s.decode(&id, 1)) return nullptr;
        auto result = env->NewByteArray(n);
        if (result) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<const jbyte *>(piece));
        return result;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketosc_translation_CpuNative_ready(JNIEnv *, jobject, jlong handle) {
    if (!handle) return false;
    auto &s = *reinterpret_cast<Session *>(handle);
    return s.pos >= static_cast<int>(s.input.size());
}

extern "C" JNIEXPORT void JNICALL
Java_io_pocketosc_translation_CpuNative_close(JNIEnv *, jobject, jlong handle) {
    if (!handle) return;
    delete reinterpret_cast<Session *>(handle);
    // The allocator can keep gigabytes of freed model buffers resident. A
    // session is closed off the UI thread, on unload or a model switch only.
    mallopt(M_PURGE, 0);
}
