# CPU 离线语音识别

在模型中心的语音分类中安装一个识别模型即可听写。设备可用空间有限时，先试 SenseVoiceSmall。需要更多语种时，可以从 Qwen3-ASR-0.6B 开始。两档 Qwen3-ASR 可分别安装并切换。语音翻译另需翻译模型。

| 模型 | 文件下载量 | 语言和用途 |
| --- | ---: | --- |
| [SenseVoiceSmall · INT8](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07) | 228.45 MiB | 普通话、粤语、英语、日语、韩语。另需共享 ONNX Runtime |
| [Qwen3-ASR-0.6B · Q8_0](https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/tree/b98bf4381df3b400b929dcaff0dc83b6dafe221b) | 971.93 MiB | 多语种识别，含同版音频投影文件 |
| [Qwen3-ASR-1.7B · Q8_0](https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/tree/3b2c29585c2180452ccb14d3b6b58127f352400d) | 2.35 GiB | 多语种识别，含同版音频投影文件 |

首次安装 SenseVoiceSmall 且设备上没有 ONNX Runtime 时，共需下载约 **240.32 MiB**，安装后约占 **260.02 MiB**。如已通过身体追踪安装同版运行库，识别模型可以复用它。三个 CPU 选项均可独立于高通 QNN 使用。

下载大小只反映模型、词表、音频投影等文件的体积。运行时还会使用计算缓冲区和上下文。语言、口音、环境、录音长度和设备温度都会影响效果。安装后可在[离线模型测速](offline-benchmark.zh-CN.md)中比较同一句样音的实际识别结果和速度。

## 来源和许可

- SenseVoiceSmall 由阿里巴巴集团 FunAudioLLM / FunASR 团队发布。保留 [原始模型名称和作者信息](https://huggingface.co/FunAudioLLM/SenseVoiceSmall)，适用 [FunASR 模型开源协议 v1.1 及商用说明](licenses/SenseVoiceSmall-MODEL_LICENSE.md)。[许可原文快照](https://huggingface.co/FunAudioLLM/SenseVoiceSmall/blob/ffd0fc2e988908223edced957803ebde50851ee9/MODEL_LICENSE.md)涵盖量化和格式转换后的权重。
- SenseVoiceSmall 使用 Fangjun Kuang（k2-fsa）发布的 [ONNX 动态量化转换和索引词表](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/blob/2365baeacb507f821a0c8120fcee3d484dba7a07/export-onnx.py)。应用通过 [ONNX Runtime 1.30.0](https://github.com/microsoft/onnxruntime/tree/v1.30.0) 的 CPU 执行提供程序运行该图。[NNAPI 算子支持表](https://onnxruntime.ai/docs/execution-providers/NNAPI-ExecutionProvider.html)未列出此图使用的动态量化矩阵乘法组合，应用不将此选项标为 NPU 加速。
- Qwen 团队的 [Qwen3-ASR-0.6B](https://huggingface.co/Qwen/Qwen3-ASR-0.6B) 和 [Qwen3-ASR-1.7B](https://huggingface.co/Qwen/Qwen3-ASR-1.7B) 及上表 ggml-org 转换版本采用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。每档模型和对应音频投影必须来自同一快照。
- [下载清单](../app/src/main/kotlin/io/pocketosc/translation/TranslationCatalog.kt)固定了每组模型的仓库提交、文件长度和 SHA-256。APK 只携带应用代码及必要接口。权重和 ONNX 原生库按需下载。

## 设备复验

使用 `io.pocketosc.check` 隔离构建，先在该包内安装要复验的模型。下面两条命令分别运行 Qwen3-ASR 和 SenseVoiceSmall 的检查。两者使用[内置合成英文样音](offline-benchmark.zh-CN.md#合成样音来源)，不会打开麦克风。

```sh
su -c 'am instrument -w -e cpuAsr yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e senseVoice yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

[Qwen 检查](../app/src/androidTest/kotlin/io/pocketosc/CpuAsrCheck.kt)要求 0.6B 档已安装。若检测到 1.7B 档，会先卸载 0.6B，再按同样流程测 1.7B。检查覆盖首轮、后三轮、16 秒长句、长句后的短句和卸载后重新预热。输出中的 PSS 以 KiB 记录整个进程在不同阶段的快照，受共享页面、文件缓存和其他应用活动影响，无法代表模型独占内存或峰值。

[SenseVoice 检查](../app/src/androidTest/kotlin/io/pocketosc/SenseVoiceCheck.kt)另测静音、取消后再次识别，以及可选的五语种自动识别。可将同一快照 [test_wavs](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07/test_wavs) 中五个样例转为 16 kHz 单声道 PCM16 LE 原始音频，预先放在隔离应用的缓存目录，文件名依次为 `sense-zh.pcm`、`sense-en.pcm`、`sense-ja.pcm`、`sense-ko.pcm`、`sense-yue.pcm`。检查会在结束时清理这五个临时样例。
