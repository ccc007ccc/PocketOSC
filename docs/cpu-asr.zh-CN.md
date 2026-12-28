# CPU 离线语音识别

在模型中心的语音分类中安装一个识别模型即可听写。设备可用空间有限时，先试 SenseVoiceSmall。需要更多语种时，可以从 Qwen3-ASR-0.6B 开始。两档 Qwen3-ASR 可分别安装并切换。语音翻译另需翻译模型。运行 QNN 的骁龙设备可参考[按芯片选择 NPU 模型](qnn-asr.zh-CN.md)。

| 模型 | 文件下载量 | 语言和用途 |
| --- | ---: | --- |
| [SenseVoiceSmall · INT8](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07) | 228.45 MiB | 普通话、粤语、英语、日语、韩语。另需共享 ONNX Runtime |
| [Qwen3-ASR-0.6B · Q8_0](https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/tree/b98bf4381df3b400b929dcaff0dc83b6dafe221b) | 971.93 MiB | 多语种识别，含同版音频投影文件 |
| [Qwen3-ASR-1.7B · Q8_0](https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/tree/3b2c29585c2180452ccb14d3b6b58127f352400d) | 2.35 GiB | 多语种识别，含同版音频投影文件 |

首次安装 SenseVoiceSmall 且设备上没有 ONNX Runtime 时，共需下载约 **240.32 MiB**，安装后约占 **260.02 MiB**。如已通过身体追踪安装同版运行库，识别模型可以复用它。三个 CPU 选项均可独立于高通 QNN 使用。

表中的下载大小仅含模型、词表、音频投影等文件。两档 Qwen3-ASR 和 Hy-MT3 共用[按需安装的 GGUF 运行库](components.zh-CN.md#按需安装推理库)，首次确认后自动补齐约 4.04 MiB。仅使用 CPU 或 GPU 时无需下载 NPU 扩展。语言、口音、环境、录音长度和设备温度都会影响效果。安装后可在[离线模型测速](offline-benchmark.zh-CN.md)中比较同一句样音的实际识别结果和速度。

## 来源和许可

PocketOSC 的 APK 和源码仓库均不分发模型权重。用户在模型中心按需从上游下载。[下载清单](../app/src/main/kotlin/io/pocketosc/translation/TranslationCatalog.kt)将每组模型固定到具体仓库提交，安装时逐个核验文件长度和 SHA-256。量化、格式转换与运行库分别有自己的来源和条款。

### SenseVoiceSmall

[SenseVoiceSmall](https://huggingface.co/FunAudioLLM/SenseVoiceSmall/tree/ffd0fc2e988908223edced957803ebde50851ee9) 由阿里巴巴集团 **FunAudioLLM / FunASR** 团队发布。这里使用 Fangjun Kuang（k2-fsa）提供的 [ONNX INT8 转换和索引词表](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/blob/2365baeacb507f821a0c8120fcee3d484dba7a07/export-onnx.py)。

- [FunASR 模型开源协议 v1.1 及 SenseVoiceSmall 商用说明全文](licenses/SenseVoiceSmall-MODEL_LICENSE.md)与[官方许可快照](https://huggingface.co/FunAudioLLM/SenseVoiceSmall/blob/ffd0fc2e988908223edced957803ebde50851ee9/MODEL_LICENSE.md)一致。该协议涵盖原始权重和衍生权重。官方说明明确允许合规商用、格式转换、量化及分发，包含 ONNX 和 INT8。
- 第 2.2 条要求使用、复制、修改或分享时注明来源和作者，保留 SenseVoiceSmall 名称。官方建议再分发权重时附上许可全文、转换方式和来源。另需遵守协议的行为规范、终止及修订条款。第三方新增代码、词表和运行库分别适用各自条款。
- 应用读取[模型图中的归一化参数](../app/src/main/kotlin/io/pocketosc/translation/SenseVoiceFeatures.kt)，使用 [ONNX Runtime 1.30.0](https://github.com/microsoft/onnxruntime/tree/v1.30.0) 的 CPU 执行提供程序，自动识别语言和[合并文字片段](../app/src/main/kotlin/io/pocketosc/translation/SenseVoiceDecoder.kt)。[NNAPI 算子支持表](https://onnxruntime.ai/docs/execution-providers/NNAPI-ExecutionProvider.html)没有列出本图使用的动态量化矩阵乘法组合，因此本项只标为 CPU。

### Qwen3-ASR

[Qwen3-ASR-0.6B](https://huggingface.co/Qwen/Qwen3-ASR-0.6B/tree/5eb144179a02acc5e5ba31e748d22b0cf3e303b0) 和 [Qwen3-ASR-1.7B](https://huggingface.co/Qwen/Qwen3-ASR-1.7B/tree/7278e1e70fe206f11671096ffdd38061171dd6e5) 的原始权重来自阿里巴巴 Qwen 团队。表内两款 GGUF 由 **ggml-org** 转换，均采用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。每档模型与对应音频投影来自同一快照。0.6B 档也列在项目固定版本 [llama.cpp 的音频测试](https://github.com/ggml-org/llama.cpp/blob/5ddea817bd72a4963cc769c8c81ca11a7e0a6b40/tools/mtmd/tests.sh#L119) 中。

启用加速的构建在兼容设备上支持同一档 GGUF 文件切换 CPU、GPU（Vulkan 1.2）和 NPU（Hexagon）。内置样例验证通过后才保存切换结果。首次使用时建议先做[离线测速](offline-benchmark.zh-CN.md)。[高通 QNN 版](qnn-asr.zh-CN.md#模型来源和验证范围)采用另一套面向具体芯片的社区转换文件。两种格式的音频编码和解码运行接口不同，不能交换模型文件。

## 设备复验

使用 `io.pocketosc.check` 隔离构建，先在该包内安装要复验的模型。下面两条命令分别运行 Qwen3-ASR 和 SenseVoiceSmall 的检查。两者使用[内置合成英文样音](offline-benchmark.zh-CN.md#合成样音来源)，不会打开麦克风。

```sh
su -c 'am instrument -w -e cpuAsr yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e senseVoice yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

[Qwen 检查](../app/src/androidTest/kotlin/io/pocketosc/CpuAsrCheck.kt)要求 0.6B 档已安装。若检测到 1.7B 档，会先释放 0.6B 的运行内存，再按同样流程测 1.7B，保留两档已下载的文件。检查覆盖首轮、后三轮、16 秒长句、长句后的短句和释放内存后重新预热。输出中的 PSS 以 KiB 记录整个进程在不同阶段的快照，受共享页面、文件缓存和其他应用活动影响，无法代表模型独占内存或峰值。

[SenseVoice 检查](../app/src/androidTest/kotlin/io/pocketosc/SenseVoiceCheck.kt)另测静音、长句、取消和再次识别。准备五种语言的样例时，在 Ubuntu chroot 内运行 `python3 tools/prepare-speech.py`。该[脚本](../tools/prepare-speech.py)从固定版本的 [test_wavs](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07/test_wavs) 下载普通话、粤语、英语、日语和韩语样例，检查各文件的摘要及采样格式，提取 16 kHz 单声道 PCM16 LE 音频。样例只用于隔离包，不加入 APK。

下列命令在 Termux 中执行。每次检查前重新放入五个文件，结束时测试会清除包内副本。

```sh
for lang in zh yue en ja ko; do
    su -c "run-as io.pocketosc.check sh -c 'cat > cache/sense-$lang.pcm'" < ".local/speech/sense-$lang.pcm"
done
su -c 'am instrument -w -e fixtureWindow yes -e foreground yes -e acceleration languagesSense io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

[识别到译文的检查](../app/src/androidTest/kotlin/io/pocketosc/LanguageChecks.kt)需要支持 Hexagon 的隔离包、兼容芯片和已安装的 Hy-MT3 1.8B Q4_K_M。上面的 `languagesSense` 以 CPU 运行 SenseVoiceSmall。改成 `languagesQnn` 可测 Qwen3-ASR 1.7B 的 QNN 版，`languagesLite` 和 `languagesFull` 分别测 0.6B、1.7B GGUF 的 Hexagon 后端。四组都以 Hexagon 翻译。只测 SenseVoiceSmall 识别时，可将 `-e acceleration languagesSense` 替换为 `-e senseVoice yes`。私有显示窗口要求见[复验步骤](validation.zh-CN.md#复验)。

2026 年 12 月 28 日在 SM8750 上，四组各五段样例均识别出相应语种，英语译成中文，其余四种译成英文。检查覆盖语种标签、输出文字类型和分句长度，不能据此推断实际准确率。

## 联发科及其他平台的加速可行性

以下是对已发布模型和运行库的技术核查，记录于 2026 年 12 月 28 日。**PocketOSC 尚未验证联发科 NeuroPilot、Google Tensor 或三星 Exynos 上的 NPU 语音识别。** 在这些设备上可先选择 CPU 模型。

### 可取得的联发科模型

[LiteRT 社区的 Qwen3-ASR-0.6B 快照](https://huggingface.co/litert-community/Qwen3-ASR-0.6B/tree/5028edc410addd0f9cf0b35a58a38aeb8bea4604)提供了两种接入方式。上游模型卡标注 Apache 2.0。此处列出的文件均未加入应用的下载清单。

| 格式 | 上游文件大小 | 接入条件 |
| --- | ---: | --- |
| 针对具体 MediaTek SoC 编译的 `.tflite` | 约 1.88–2.19 GB | 各芯片独立的 NPU 和 CPU 混合计算图，需 LiteRT、MediaTek 调度库与对应版本的 NeuroPilot 适配库 |
| `qwen3_asr_0.6b_5s_i8.litertlm` | 约 960 MB | 面向 CPU 或 GPU，内含声学编码器、语言模型、嵌入表与分词器。官方示例使用 LiteRT-LM Omni |

上表采用上游十进制文件大小。独立图需要应用处理 5 秒音频窗、128 维对数梅尔频谱、自回归解码、分词还原和跨窗去重。Google 的 [Android 示例配置](https://github.com/google-ai-edge/litert-samples/blob/a5f46457fc76935da821374f6aaedcc8cf579d97/samples/litert/speech_recognition/AndroidApp/app/src/main/assets/model_metadata.json)列出了模型地址和解码参数。[示例运行代码](https://github.com/google-ai-edge/litert-samples/blob/a5f46457fc76935da821374f6aaedcc8cf579d97/samples/litert/speech_recognition/AndroidApp/app/src/main/java/com/google/ai/edge/examples/asr/LiteRtRunner.kt)允许 CPU 回退，目标文件名映射只处理 Tensor 和部分骁龙型号。仅凭有对应下载文件或能生成文字，无法判定联发科 NPU 参与了计算。

### 运行库和验收条件

1. **精确匹配芯片。** 将模型快照与 [LiteRT 2.4.2 的 MediaTek 芯片表](https://github.com/google-ai-edge/LiteRT/blob/v2.4.2/litert/vendors/mediatek/supported_soc.csv)逐项匹配，交集为推荐用 v8 的 MT6897、MT6983、MT6985、MT6989、MT6991、MT8171、MT8188、MT8189，以及用 v9 的 MT6993。[Google 的设备指南](https://developers.google.com/edge/litert/next/mediatek)列出的型号与该版本芯片表有出入。例如指南列出 MT6878，芯片表未列出。验收时需要核对实际芯片、固件和图文件，不能按商品名推断。
2. **补齐依赖和许可。** 现有 LiteRT 2.4.2 运行库服务于身体追踪。Google Maven 提供[同版 MediaTek 调度库](https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert-npu-runtime-mediatek/2.4.2/litert-npu-runtime-mediatek-2.4.2.pom)。[Google 部署示例](https://github.com/google-ai-edge/litert-samples/blob/a5f46457fc76935da821374f6aaedcc8cf579d97/samples/litert/image_segmentation/kotlin_npu/android/litert_npu_runtime_libraries/fetch_mediatek_library.sh)还从独立的厂商 SDK 压缩包中提取 `libneuronusdk_adapter.mtk.so` 或 `libneuronusdk_adapter.so`。当前[运行库清单生成器](../tools/runtime-catalog.py)按 AAR 内单个 DEFLATE 文件记录字节区间，不能直接套用于厂商的 tar.gz 归档。需要另行核实厂商分发许可，并为该归档格式提供经过校验的按需提取方式。
3. **核对硬件执行。** 在实际设备上通过 [LiteRT 环境接口](https://github.com/google-ai-edge/LiteRT/blob/v2.4.2/litert/kotlin/src/main/kotlin/com/google/ai/edge/litert/Environment.kt)指定经过验证的调度库目录。检查 [CompiledModel 委托统计](https://github.com/google-ai-edge/LiteRT/blob/v2.4.2/litert/c/litert_compiled_model.h)中是否存在被分配给 NPU 的节点，结合样音输出、跨窗衔接、取消、延迟和内存检查，再决定可展示的加速能力。
4. **区分其他路径。** [LiteRT-LM Omni 的 Qwen3 实现](https://github.com/google-ai-edge/LiteRT-LM/blob/fc17a81321127fa4c75e377980af1991c6f475a2/omni/speech2text/qwen3_asr.cc)使用独立的 C++ 接口。[Kotlin JNI 的构建目标](https://github.com/google-ai-edge/LiteRT-LM/blob/fc17a81321127fa4c75e377980af1991c6f475a2/kotlin/java/com/google/ai/edge/litertlm/jni/BUILD)未包含该 Omni 目标，直接添加 Android 语言模型依赖仍需补齐语音接口。此次模型快照也没有 Google Tensor 或三星专用的图。[Google NPU 部署指南](https://developers.google.com/edge/litert/next/npu)说明了三星调度库的源码编译要求。
