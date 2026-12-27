#include <jni.h>
#include <llama.h>
#include <mtmd-helper.h>

#include <algorithm>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
template<class T, void (*release)(T *)> using Owned = std::unique_ptr<T, decltype(release)>;

// The Kotlin owner serializes all use (including destruction) and holds the model lease.
struct Session {
    Owned<llama_model, llama_model_free> model{nullptr, llama_model_free};
    Owned<mtmd_context, mtmd_free> audio{nullptr, mtmd_free};
    Owned<llama_context, llama_free> ctx{nullptr, llama_free};
    Owned<llama_batch_ext, llama_batch_ext_free> batch{nullptr, llama_batch_ext_free};
    Owned<llama_sampler, llama_sampler_free> greedy{nullptr, llama_sampler_free};
    std::vector<llama_token> input;
    int pos = 0;

    void reset() {
        pos = 0;
        input.clear();
        llama_memory_clear(llama_get_memory(ctx.get()), true);
        llama_sampler_reset(greedy.get());
    }

    bool append(const std::string &text, bool special) {
        const auto *vocab = llama_model_get_vocab(model.get());
        const auto offset = input.size();
        input.resize(2048);
        const int n = llama_tokenize(vocab, text.data(), text.size(), input.data() + offset,
                                     input.size() - offset, false, special);
        if (n <= 0) return false;
        input.resize(offset + n);
        return true;
    }

    bool decode(const llama_token *tokens, int count) {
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
Java_io_pocketfbt_translation_CpuNative_open(JNIEnv *env, jobject, jbyteArray path, jbyteArray projector, jint threads) {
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
        s->model.reset(llama_model_load_from_file(bytes(env, path).c_str(), model));
        if (!s->model) return 0;
        auto params = llama_context_default_params();
        params.n_ctx = 3072;
        params.n_batch = params.n_ubatch = 128;
        params.n_threads = params.n_threads_batch = std::clamp<int>(threads, 1, 8);
        s->ctx.reset(llama_init_from_model(s->model.get(), params));
        if (!s->ctx) return 0;
        if (projector) {
            auto audio = mtmd_context_params_default();
            audio.use_gpu = false;
            audio.print_timings = false;
            audio.warmup = false;
            audio.n_threads = params.n_threads;
            s->audio.reset(mtmd_init_from_file(bytes(env, projector).c_str(), s->model.get(), audio));
            if (!s->audio || !mtmd_support_audio(s->audio.get()) || mtmd_get_audio_sample_rate(s->audio.get()) != 16000) return 0;
        }
        s->batch.reset(llama_batch_ext_init(s->ctx.get()));
        s->greedy.reset(llama_sampler_init_greedy());
        return s->batch && s->greedy ? reinterpret_cast<jlong>(s.release()) : 0;
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketfbt_translation_CpuNative_begin(JNIEnv *env, jobject, jlong handle, jbyteArray prompt) {
    try {
        if (!handle || !prompt) return false;
        auto &s = *reinterpret_cast<Session *>(handle);
        if (s.audio) return false;
        s.reset();
        // Fixed Hy-MT3 single-user chat template. Never parse controls in user text.
        return s.append("<｜hy_begin▁of▁sentence｜><｜hy_User｜>", true) &&
               s.append(bytes(env, prompt), false) && s.append("<｜hy_Assistant｜>", true);
    } catch (...) { return false; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketfbt_translation_CpuNative_audio(JNIEnv *env, jobject, jlong handle, jshortArray pcm) {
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
        if (mtmd_helper_get_n_tokens(chunks.get()) > 2048) return false;
        return mtmd_helper_eval_chunks(s.audio.get(), s.ctx.get(), chunks.get(), 0, 0, 128, true, &s.pos) == 0;
    } catch (...) { return false; }
}

// One bounded prefill block or one generated token per call, so cancellation never
// waits for the whole answer. Null = failure; empty = EOG. UTF-8 can span tokens.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_pocketfbt_translation_CpuNative_next(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return nullptr;
        auto &s = *reinterpret_cast<Session *>(handle);
        if (s.pos == 0 && s.input.empty()) return nullptr;
        const int remaining = static_cast<int>(s.input.size()) - s.pos;
        if (remaining > 0) {
            if (!s.decode(s.input.data() + s.pos, std::min(remaining, 128))) return nullptr;
            if (remaining > 128) return env->NewByteArray(0); // prefill; Kotlin checks ready()
        }
        const auto *vocab = llama_model_get_vocab(s.model.get());
        const llama_token id = llama_sampler_sample(s.greedy.get(), s.ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, id)) return env->NewByteArray(0);
        if ((!s.audio && llama_vocab_is_control(vocab, id)) || s.pos >= 3072) return nullptr;
        char piece[1024];
        const int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, s.audio != nullptr);
        if (n <= 0 || !s.decode(&id, 1)) return nullptr;
        auto result = env->NewByteArray(n);
        if (result) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<const jbyte *>(piece));
        return result;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_pocketfbt_translation_CpuNative_ready(JNIEnv *, jobject, jlong handle) {
    if (!handle) return false;
    auto &s = *reinterpret_cast<Session *>(handle);
    return s.pos >= static_cast<int>(s.input.size());
}

extern "C" JNIEXPORT void JNICALL
Java_io_pocketfbt_translation_CpuNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}
