#include "qwen_engine.hpp"

#include <android/log.h>
#include <jni.h>
#include <limits>

namespace {
constexpr int max_samples = 16 * 16000;
using qwen::Engine;

std::string bytes(JNIEnv* env, jbyteArray array) {
    if (!array) throw std::invalid_argument("Missing path");
    const auto length = env->GetArrayLength(array);
    if (length <= 0 || length > 4096) throw std::invalid_argument("Invalid path length");
    std::string result(length, '\0');
    env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck() || result.find('\0') != std::string::npos)
        throw std::invalid_argument("Invalid path");
    return result;
}

struct Cancellation {
    JNIEnv* env;
    jobject supplier;
    jmethodID getter = nullptr;

    static bool requested(void* request) {
        const auto& self = *static_cast<const Cancellation*>(request);
        if (self.env->ExceptionCheck()) return true;
        const bool cancelled = self.env->CallBooleanMethod(self.supplier, self.getter);
        return cancelled || self.env->ExceptionCheck();
    }
};

jbyteArray output(JNIEnv* env, const std::string& value) {
    if (env->ExceptionCheck() || value.size() > 16384) return nullptr;
    const auto length = static_cast<jsize>(value.size());
    const auto result = env->NewByteArray(length);
    if (result && length != 0)
        env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte*>(value.data()));
    return result;
}

void report(const char* stage) {
    // Never log a transcript, prompt, or arbitrary exception message.
    __android_log_print(ANDROID_LOG_WARN, "PocketOSC-QNN", "%s failed", stage);
}

void report(const char* stage, const qwen::QnnError& failure) {
    __android_log_print(ANDROID_LOG_WARN, "PocketOSC-QNN", "%s: %s (%llu)", stage,
        failure.operation, static_cast<unsigned long long>(failure.status));
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_pocketosc_translation_QnnAsrNative_open(JNIEnv* env, jobject, jbyteArray library, jbyteArray model, jint arch) {
    try {
        return reinterpret_cast<jlong>(new Engine(bytes(env, library), bytes(env, model), arch));
    } catch (const qwen::QnnError& failure) {
        report("HTP_MODEL_LOAD", failure);
    } catch (...) {
        report("HTP_MODEL_LOAD");
    }
    return 0;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_pocketosc_translation_QnnAsrNative_infer(JNIEnv* env, jobject, jlong handle, jshortArray pcm,
                                                 jboolean warmup, jboolean performance, jobject cancelled) {
    const char* stage = "HTP_PCM";
    try {
        if (!handle || !pcm || !cancelled) return nullptr;
        const auto n = env->GetArrayLength(pcm);
        if (n <= 0 || n > max_samples) return nullptr;
        Cancellation request{env, cancelled};
        const auto type = env->GetObjectClass(cancelled);
        if (!type) return nullptr;
        request.getter = env->GetMethodID(type, "getAsBoolean", "()Z");
        env->DeleteLocalRef(type);
        if (!request.getter) return nullptr;
        // A cancelled request has no transcript but its context is still usable.
        // Reserve null for failures even when the caller cancels at the same time.
        if (Cancellation::requested(&request)) return output(env, {});
        std::vector<jshort> input(n);
        env->GetShortArrayRegion(pcm, 0, n, input.data());
        if (env->ExceptionCheck()) return nullptr;
        std::vector<float> samples(n);
        std::transform(input.begin(), input.end(), samples.begin(), [](jshort v) { return v / 32768.f; });
        auto& engine = *reinterpret_cast<Engine*>(handle);
        auto result = engine.transcribe(samples.data(), samples.size(), "auto", stage,
                                        warmup ? 3 : 256, performance, {}, Cancellation::requested, &request);
        if (Cancellation::requested(&request)) return output(env, {});
        if (!warmup && result.token_limit) {
            report("HTP_TOKEN_LIMIT");
            // Reject the truncated transcript in Kotlin without discarding a
            // functioning HTP context. A null return means a native failure.
            return output(env, {});
        }
        return output(env, warmup ? std::string{} : result.raw);
    } catch (const qwen::Cancelled&) {
        return output(env, {});
    } catch (const qwen::QnnError& failure) {
        report(stage, failure);
    } catch (...) {
        report(stage);
    }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_io_pocketosc_translation_QnnAsrNative_close(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}
