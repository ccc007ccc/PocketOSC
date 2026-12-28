# 骁龙 QNN 离线语音识别

在模型中心选择 **NPU · 0.6B** 或 **NPU · 1.7B**。首次使用建议先跑一次[内置样音测速](offline-benchmark.zh-CN.md)，确认当前手机能完成识别。若没有对应选项或识别失败，可改用 [SenseVoiceSmall 或 Qwen3-ASR 的 CPU 版](cpu-asr.zh-CN.md)。

## 设备和下载量

QNN 识别需要 Android 12 或更高版本、ARM64 应用、启用 QNN 识别的构建，以及下表中的精确芯片型号。应用读取 `Build.SOC_MODEL` 选择模型文件，原生运行时还会核对实际 HTP 架构。**表内列出可匹配的预编译包。** PocketOSC 已有的实测范围见下文。

首次使用还需[按需安装](components.zh-CN.md#按需安装推理库) **PocketOSC · QNN ASR** 适配器，约 132 KiB。两档模型共用一份。手机会列出所需文件，点下载后分别从 PocketOSC 取得适配器、从 Maven Central 获取高通等运行库。可在确认页查看 [AI Stack License](third-party.zh-CN.md#qnn-runtime-2530)。下表和示例仅计模型与上游运行库。

所有大小均以 MiB 计，1 MiB 为 1,048,576 字节。点击模型大小可打开对应的上游文件目录。

| 芯片型号 | Hexagon | 0.6B 模型 | 1.7B 模型 | 首次另需下载运行库 | 运行库安装占用 |
| --- | --- | ---: | ---: | ---: | ---: |
| SM8650 | V75 | [919.90](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304/sm8650-o3) | [2281.89](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8650-o3) | 43.60 | 117.03 |
| SM8750 | V79 | [919.91](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304/sm8750-o3) | [2281.95](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8750-o3) | 57.29 | 153.16 |
| SM8850 | V81 | [922.10](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304/sm8850-o3) | [2286.26](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8850-o3) | 44.03 | 118.04 |
| SM8950 | V85 | [922.20](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304/sm8950-o3) | [2287.14](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8950-o3) | 44.02 | 118.00 |
| SM8975 | V85 | [922.39](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304/sm8975-o3) | [2287.31](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8975-o3) | 44.02 | 118.00 |

- 以 SM8750 为例，首次安装 0.6B 共下载约 **977.20 MiB**，安装后约 **1,073.07 MiB**。首次安装 1.7B 共下载约 **2,339.24 MiB**，安装后约 **2,435.11 MiB**。运行库只需装一份。实际增量和临时空间以下载确认页为准。
- SM8750 复用 Fit1 的 QNN HTP V79、ONNX Runtime 和 QNN 执行提供程序。其他目标只获取相应的 HTP 运行库。SM8950 和 SM8975 都使用 V85，两者的模型图仍需分别匹配。QNN 语音识别的芯片范围不代表 Fit1 的兼容范围。
- 0.6B 和 1.7B 各自包含声学图、解码图、嵌入表、滤波器、提示和词表等文件。两档 QNN 模型与 [GGUF 版本](cpu-asr.zh-CN.md) 采用各自的文件格式，需要独立下载。

以上数据来自 [0.6B 下载清单](../app/src/main/kotlin/io/pocketosc/translation/QnnLiteCatalog.kt)、[1.7B 下载清单及目标映射](../app/src/main/kotlin/io/pocketosc/translation/QnnAsrCatalog.kt)、[运行库清单](../app/src/main/assets/runtimes.txt) 与[按目标计算的测试数据](../app/src/test/kotlin/io/pocketosc/translation/QnnAsrCatalogTest.kt)。下载量和磁盘占用均不代表运行内存。

## 模型来源和验证范围

两档原始模型来自阿里巴巴 Qwen 团队。QNN 转换包由社区作者 **Happenmasss** 发布。PocketOSC 让用户按需从上游获取权重，安装时逐文件核对长度和 SHA-256，APK 和源码仓库均不分发权重。

- **0.6B** 的 [QNN 导出记录](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304) 指向官方 [Qwen3-ASR-0.6B-hf 检查点](https://huggingface.co/Qwen/Qwen3-ASR-0.6B-hf/tree/7f1569a48a89f3e3f4dc3a5c9d28bddd903bc76c)。
- **1.7B** 的 [QNN 导出记录](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe) 指向 [Qwen3-ASR-1.7B](https://huggingface.co/Qwen/Qwen3-ASR-1.7B)。转换者从 [mlx-community 8 位版本](https://huggingface.co/mlx-community/Qwen3-ASR-1.7B-8bit/tree/a8379a2e2f9e313c9292cdf1af4055ab56d50d55) 还原权重后重新量化。
- 这两个仓库将本应用使用的 `sm…-o3` 目录标为已编译。上游另有 `sm8850-magic-v6-verified` 实测包，使用不同目录和测试配置。它的跑分不能作为本应用在 SM8850 上的实测结果。
- 上游使用 QAIRT 2.50.0.260828 编译 V75、V79 和 V81 图，使用 2.52.0.261104 编译 V85 图。PocketOSC 的运行库固定为 [Qualcomm QNN Runtime 2.53.0](https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.pom)。系统固件、驱动和运行库版本都会影响可用性，芯片命中清单只完成了第一步检查。

模型和上游适配代码采用 [Apache License 2.0](../app/src/main/assets/QNN-ASR-LICENSE.txt)，每档组件均含对应的 `LICENSE` 和 `NOTICE`。[QNN Runtime 的发布许可](https://softwarecenter.qualcomm.com/api/download/software/licenses/ai_model_hub/v1/LICENSE.pdf)由高通单独提供。SDK 头文件和 DSP 文件按各自条款使用。

QNN 在 Hexagon 上执行声学和解码图，CPU 负责音频预处理、部分张量处理与文字解析。翻译由单独选择的翻译模型完成。

## OnePlus PJZ110 实测

2026 年 12 月 27 日，在 OnePlus PJZ110（SM8750，Hexagon V79）上用隔离测试包对照两种 **1.7B** 识别后端。输入为同一段 2.955 秒的合成英文 PCM，两者均识别出 “Please wait for me next to the blue portal.”。同一款 Hy-MT3 CPU 翻译模型输出「请在蓝色传送门旁等我。」。

| 指标 | 1.7B CPU 识别与 CPU 翻译 | 1.7B QNN HTP 识别与 CPU 翻译 |
| --- | ---: | ---: |
| 首轮识别 | 6,101 ms | 5,750 ms |
| 后三轮识别中位数 | 1,580 ms | 793 ms |
| 后三轮识别与翻译中位数 | 2,556 ms | 1,641 ms |
| 独立识别预热 | — | 4,703 ms |
| 预热后首条识别 | — | 833 ms |

该次无界面测试在应用进程中计时，未启动麦克风、相机或 OSC 发送。分句、网络和游戏显示时间均在计时范围之外。另一轮复测见[离线模型测速](offline-benchmark.zh-CN.md)。单一英文样例无法代表多语种准确率、长期发热或与身体追踪并发时的表现。

## 构建与复验

按[通用构建准备](../README.zh-CN.md#从源码构建)编译，默认使用已托管的 QNN 适配器。仅在重编译时将 `QAIRT_SDK_ROOT` 指向本机已获许可的 QAIRT 2.53.0 SDK 并运行 `bash tools/fetch-translation.sh`。构建仅使用 `include/QNN` 头文件，不复制厂商库。若明确选择了本地构建且未设置该变量，将省略 QNN 识别。

手机开发环境在真实 Ubuntu chroot 内执行构建和 APK 校验。以下以未签名正式包为例。

```sh
./gradlew --no-daemon :app:assembleRelease
# 默认构建需要先缓存已发布的适配器包。本地重编译时略过。
python3 tools/verify-engine-host.py --save
python3 tools/verify-apk.py --qnn-asr app/build/outputs/apk/release/app-release-unsigned.apk
```

在隔离包 `io.pocketosc.check` 中安装 1.7B 的 CPU 与 QNN 两档及 Hy-MT3 Q4_K_M。回到 Android 环境执行[设备检查](../app/src/androidTest/kotlin/io/pocketosc/QnnAsrCheck.kt)。若系统会挂起后台测试，可加 `-e foreground yes` 保持应用在前台。

```sh
su -c 'am instrument -w -e qnnAsr yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

[其他芯片的适配考察](cpu-asr.zh-CN.md#联发科及其他平台的加速可行性) · [模型选择与预热](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) · [原生架构检查](../app/src/main/cpp/qnn_asr/qnn_runtime.hpp)
