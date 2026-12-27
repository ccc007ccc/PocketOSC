// Independent graph validation using the native Android ONNX Runtime 1.30 API.
#include <onnxruntime_cxx_api.h>
#include <nnapi_provider_factory.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Shape = std::vector<int64_t>;
constexpr auto kQnn = "QNNExecutionProvider";
constexpr auto kCpu = "CPUExecutionProvider";
const char* stage = "startup";

double milliseconds(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

void logOrt(void*, OrtLoggingLevel severity, const char*, const char*, const char* where,
            const char* message) {
    std::fprintf(stderr, "ORT[%d] %s %s\n", static_cast<int>(severity), where, message);
}

void configureQnn(Ort::Env& env, Ort::SessionOptions& options, bool gpu) {
    stage = "enumerate";
    std::vector<Ort::ConstEpDevice> selected;
    for (auto ep : env.GetEpDevices()) {
        auto type = ep.Device().Type();
        std::printf("device provider=%s hardware_type=%d\n", ep.EpName(), static_cast<int>(type));
        if (std::strcmp(ep.EpName(), kQnn) != 0) continue;
        if (type == (gpu ? OrtHardwareDeviceType_GPU : OrtHardwareDeviceType_NPU)) {
            selected = {ep};
        }
    }
    if (selected.empty()) throw std::runtime_error("no QNN device for requested hardware");
    stage = "configure";
    Ort::KeyValuePairs ep;
    ep.Add("backend_type", gpu ? "gpu" : "htp");
    if (!gpu) ep.Add("htp_performance_mode", "burst");
    options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
    options.AppendExecutionProvider_V2(env, selected, ep);
    std::printf("configured backend_type=%s cpu_fallback=disabled\n", gpu ? "gpu" : "htp mode=burst");
}

std::map<std::string, size_t> dumpPlacement(Ort::Session& session, bool listCpu = false) {
    std::map<std::string, size_t> counts;
    for (const auto& graph : session.GetEpGraphAssignmentInfo()) {
        counts[graph.GetEpName()] += graph.GetNodes().size();
        if (listCpu && graph.GetEpName() == std::string(kCpu)) {
            for (const auto& node : graph.GetNodes()) {
                std::printf("cpu_node name=%s domain=%s op=%s\n", node.GetName().c_str(),
                            node.GetDomain().c_str(), node.GetOperatorType().c_str());
            }
        }
    }
    for (const auto& [provider, nodes] : counts) {
        std::printf("assigned provider=%s nodes=%zu\n", provider.c_str(), nodes);
    }
    return counts;
}

void verifyPlacement(Ort::Session& session, const char* expected) {
    stage = "assignment";
    auto counts = dumpPlacement(session);
    if (counts.size() != 1 || counts[expected] == 0) {
        throw std::runtime_error(std::string("cannot confirm exclusive assignment to ") + expected);
    }
}

std::string dimensions(const Shape& shape) {
    std::string result;
    for (int64_t d : shape) {
        if (!result.empty()) result += 'x';
        result += std::to_string(d);
    }
    return result;
}

Ort::Value synthetic(OrtAllocator* allocator, const std::string& name, const Ort::TypeInfo& type) {
    const auto info = type.GetTensorTypeAndShapeInfo();
    Shape shape = info.GetShape();
    if (!shape.empty() && shape[0] == -1) shape[0] = 1;
    const auto dtype = info.GetElementType();
    std::printf("input name=%s shape=%s onnx_type=%d\n", name.c_str(), dimensions(shape).c_str(),
                static_cast<int>(dtype));
    if (name == "image" && dtype == ONNX_TENSOR_ELEMENT_DATA_TYPE_UINT8 && shape == Shape{1, 288, 288, 3}) {
        auto tensor = Ort::Value::CreateTensor<uint8_t>(allocator, shape.data(), shape.size());
        auto* pixels = tensor.GetTensorMutableData<uint8_t>();
        for (int y = 0; y < 288; ++y) {
            for (int x = 0; x < 288; ++x) {
                *pixels++ = static_cast<uint8_t>(x * 255 / 287);
                *pixels++ = static_cast<uint8_t>(y * 255 / 287);
                *pixels++ = 128;
            }
        }
        return tensor;
    }

    // 720 x 960 source, centred 576 px square, focal length 720 px. Body is tested
    // separately with neutral coefficients, independent of any Fit1 predictions.
    std::vector<float> data;
    if (name == "cam") data = {720, 360, 480};
    else if (name == "crop_box") data = {72, 192, 576, 576};
    else if (name == "cliff_cond") data = {0, 0, 480.0f / 720.0f};
    else if (name == "mhr_params") data.resize(204);
    else if (name == "shape_params") data.resize(45);
    else throw std::runtime_error("unsupported input or image signature: " + name);
    if (dtype != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || shape != Shape{1, static_cast<int64_t>(data.size())}) {
        throw std::runtime_error("expected static float32 input with batch 1: " + name);
    }
    auto tensor = Ort::Value::CreateTensor<float>(allocator, shape.data(), shape.size());
    std::copy(data.begin(), data.end(), tensor.GetTensorMutableData<float>());
    return tensor;
}

void check(const std::string& name, const Ort::Value& value, bool first) {
    const auto info = value.GetTensorTypeAndShapeInfo();
    if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || info.GetElementCount() == 0) {
        throw std::runtime_error("expected nonempty float32 output: " + name);
    }
    auto* begin = value.GetTensorData<float>();
    auto* end = begin + info.GetElementCount();
    auto* bad = std::find_if(begin, end, [](float v) { return !std::isfinite(v); });
    if (bad != end) throw std::runtime_error("non-finite " + name + " at index " + std::to_string(bad - begin));
    if (first) {
        auto range = std::minmax_element(begin, end);
        std::printf("output name=%s shape=%s min=%g max=%g\n", name.c_str(),
                    dimensions(info.GetShape()).c_str(), *range.first, *range.second);
    }
}

void probe(Ort::Env& env, const char* path, bool cpu, bool gpu, bool nnapi, bool allow_partial, int threads) {
    Ort::SessionOptions options;
    if (threads > 0) {
        // Match the app's MHR session, including worker sleep between operators.
        options.SetIntraOpNumThreads(threads);
        options.AddConfigEntry("session.intra_op.allow_spinning", "0");
        std::puts("body_only=yes intra_op_spinning=disabled");
    }
    options.AddFreeDimensionOverrideByName("batch", 1);
    options.AddConfigEntry("session.record_ep_graph_assignment_info", "1");
    if (nnapi) {
        stage = "configure_nnapi";
        Ort::ThrowOnError(OrtSessionOptionsAppendExecutionProvider_Nnapi(options, NNAPI_FLAG_USE_FP16 | NNAPI_FLAG_CPU_DISABLED));
    } else if (!cpu) configureQnn(env, options, gpu);
    stage = "session";
    std::printf("loading model=%s\n", path);
    auto start = Clock::now();
    Ort::Session session(env, path, options);
    std::printf("session_ms=%.3f\n", milliseconds(start));
    if (!allow_partial) verifyPlacement(session, cpu ? kCpu : nnapi ? "NnapiExecutionProvider" : kQnn);
    else {
        stage = "assignment";
        auto counts = dumpPlacement(session, true);
        if (counts.find("NnapiExecutionProvider") == counts.end()) throw std::runtime_error("NNAPI has no assigned nodes");
        std::puts("placement=partitioned, NNAPI and CPU provider counts reported above");
    }

    stage = "inputs";
    Ort::AllocatorWithDefaultOptions allocator;
    const auto inputs = session.GetInputNames();
    auto outputs = session.GetOutputNames();
    if (threads > 0) outputs = {"joints_3d"};
    if (inputs.empty() || outputs.empty()) throw std::runtime_error("missing model inputs or outputs");
    std::vector<Ort::Value> values;
    std::vector<const char*> inputNames, outputNames;
    for (size_t i = 0; i < inputs.size(); ++i) {
        inputNames.push_back(inputs[i].c_str());
        values.push_back(synthetic(allocator, inputs[i], session.GetInputTypeInfo(i)));
    }
    for (const auto& name : outputs) outputNames.push_back(name.c_str());

    constexpr size_t preheat = 5;
    std::array<double, 51> warm{};
    Ort::RunOptions runOptions;
    for (size_t i = 0; i < preheat + warm.size(); ++i) {
        stage = "run";
        start = Clock::now();
        auto results = session.Run(runOptions, inputNames.data(), values.data(), values.size(),
                                   outputNames.data(), outputNames.size());
        double elapsed = milliseconds(start);
        std::printf("run=%zu ms=%.3f\n", i, elapsed);
        if (i >= preheat) warm[i - preheat] = elapsed;
        stage = "outputs";
        for (size_t j = 0; j < outputs.size(); ++j) check(outputs[j], results.at(j), i == 0);
    }
    std::sort(warm.begin(), warm.end());
    std::printf("warm_n=%zu warm_median_ms=%.3f warm_p95_ms=%.3f finite_outputs=yes\n",
                warm.size(), warm[warm.size() / 2], warm[(95 * warm.size() - 1) / 100]);
    stage = "release";
}
}  // namespace

int main(int argc, char** argv) {
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    bool cpu = argc > 1 && std::strcmp(argv[1], "--cpu") == 0;
    bool gpu = argc > 1 && std::strcmp(argv[1], "--gpu") == 0;
    bool nnapi = argc > 1 && std::strcmp(argv[1], "--nnapi") == 0;
    bool partial = argc > 1 && std::strcmp(argv[1], "--nnapi-allow-partial") == 0;
    int threads = 0;
    const char* model = argc > 1 ? argv[argc - 1] : nullptr;
    bool threadMode = argc > 1 && std::strcmp(argv[1], "--threads") == 0;
    if (argc == 4 && threadMode) {
        cpu = true;
        char* end = nullptr;
        long value = std::strtol(argv[2], &end, 10);
        if (*end || value < 1 || value > 32) { std::fprintf(stderr, "invalid thread count\n"); return 2; }
        threads = static_cast<int>(value);
    }
    nnapi = nnapi || partial;
    if (argc != (threadMode ? 4 : cpu || gpu || nnapi ? 3 : 2)) {
        std::fprintf(stderr, "usage: %s [--cpu|--gpu|--nnapi|--nnapi-allow-partial] MODEL.onnx | --threads N MODEL.onnx\n", argv[0]);
        return 2;
    }
    try {
        std::printf("ort=%s requested=%s threads=%d synthetic=yes\n", Ort::GetVersionString().c_str(),
                    cpu ? "cpu" : partial ? "nnapi+ort-cpu" : nnapi ? "nnapi" : gpu ? "gpu" : "htp", threads);
        Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "pocketosc", logOrt, nullptr);
        if (!cpu && !nnapi) {
            stage = "register";
            const char* lib = std::getenv("QNN_EP_PATH");
            if (!lib || !*lib) lib = "libonnxruntime_providers_qnn.so";
            std::printf("registering plugin=%s\n", lib);
            env.RegisterExecutionProviderLibrary(kQnn, lib);
        }
        probe(env, model, cpu, gpu, nnapi, partial, threads);
        if (!cpu && !nnapi) {
            stage = "unregister";
            env.UnregisterExecutionProviderLibrary(kQnn);
        }
        std::printf("PASS provider=%s partitioned_allowed=%s\n", cpu ? kCpu : nnapi ? "NnapiExecutionProvider" : kQnn, partial ? "yes" : "no");
        return 0;
    } catch (const Ort::Exception& e) {
        std::fprintf(stderr, "FAIL stage=%s ort_code=%d %s\n", stage, static_cast<int>(e.GetOrtErrorCode()), e.what());
    } catch (const std::exception& e) {
        std::fprintf(stderr, "FAIL stage=%s %s\n", stage, e.what());
    }
    return 1;
}
