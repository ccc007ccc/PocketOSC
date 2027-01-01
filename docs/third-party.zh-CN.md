# 第三方组件与模型许可

在手机上打开 **设置 → 关于 PocketOSC → 开源许可与模型来源** 即可查看[应用内声明](../app/src/main/assets/THIRD_PARTY_NOTICES.txt)和 QNN 许可原文。APK 含组件索引、许可和一段[合成测速样音](offline-benchmark.zh-CN.md#合成样音来源)。用户确认后，应用从 [PocketOSC 组件发布页](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)下载适配器，从各自上游下载权重、词表、音频投影和厂商运行库。[组件安装流程](components.zh-CN.md#安装与加载)会核对每个文件的大小和 SHA-256。

下表链接指向项目固定的下载版本。各项条款只适用于相应的模型、代码或数据。[Apache License 2.0 全文](../app/src/main/assets/QNN-ASR-LICENSE.txt)随每个 APK 提供。

## 应用内扩展

[扩展仓库](https://github.com/ccc007ccc/PocketOSC-extensions)提供 PocketOSC 的引擎代码和配置，外部模型及服务各自适用原提供方的条款。扩展包不包含第三方模型权重或执行程序。

- [微信输入法](https://z.weixin.qq.com/)普通话语音包由腾讯提供，只在用户选择安装时下载或从本地导入。应用校验指定版本并读取模型和词表，通过 ONNX Runtime 在本机推理。包文件仅用作数据归档，不安装或运行其中的程序。请在有权使用该语音包的前提下使用。
- [Vosk](https://github.com/alphacep/vosk-api) Android 0.3.75 与 [JNA](https://github.com/java-native-access/jna) 5.19.1 使用 Apache 2.0 许可选项。Alpha Cephei 的[模型页](https://alphacephei.com/vosk/models)将 `vosk-model-small-cn-0.22`、`vosk-model-small-en-us-0.15` 列为 Apache 2.0。两种模型及原生库均按需获取。
- [Gson](https://github.com/google/gson) 2.13.2 用于严格校验扩展数据和目录，采用 Apache 2.0。
- [百度智能云](https://cloud.baidu.com/product/speech/asr)和 [DeepL](https://developers.deepl.com/) 使用用户自行开通的服务，数据处理与收费遵循各自的服务条款。

## 文字翻译

| 模型 | 发布者与来源 | 许可与署名 |
| --- | --- | --- |
| [Hy-MT3-1.8B · Q4_K_M](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/tree/02969629feae5b30a9c084179517a5de188f8862) | 腾讯混元提供官方 GGUF 版本 | [Apache 2.0](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/blob/02969629feae5b30a9c084179517a5de188f8862/LICENSE.txt) |
| [Hy-MT3-1.8B · Q3_K_M](https://huggingface.co/Xylolabs/Hy-MT3-1.8B-GGUF/tree/4110d0381c8bd0f9f1d78bc9db3bf0303590de6c) | Jiyong Youn（hletrd，Xylolabs Inc.）使用 llama.cpp 转换和量化[腾讯原始模型](https://huggingface.co/tencent/Hy-MT3-1.8B/tree/3e6f986e50bc409f31168973183bf653b236174d) | [Apache 2.0](https://huggingface.co/Xylolabs/Hy-MT3-1.8B-GGUF/blob/4110d0381c8bd0f9f1d78bc9db3bf0303590de6c/LICENSE.txt) · [转换者 NOTICE](https://huggingface.co/Xylolabs/Hy-MT3-1.8B-GGUF/blob/4110d0381c8bd0f9f1d78bc9db3bf0303590de6c/NOTICE) |

混元翻译的文件及模板见[翻译模型配置](../app/src/main/kotlin/io/pocketosc/translation/TextModel.kt)和[基础下载清单](../app/src/main/kotlin/io/pocketosc/translation/TranslationCatalog.kt)。

## 离线语音识别

**SenseVoiceSmall**，作者为阿里巴巴集团 FunAudioLLM / FunASR 团队。[原始模型](https://huggingface.co/FunAudioLLM/SenseVoiceSmall/tree/ffd0fc2e988908223edced957803ebde50851ee9)及其衍生权重遵循 [FunASR 模型开源协议 v1.1 和 SenseVoiceSmall 商用说明](licenses/SenseVoiceSmall-MODEL_LICENSE.md)。协议允许合规商用、量化和分发，要求保留模型名、出处和作者信息。分发权重时，作者建议附上协议、转换方式和来源。

应用下载 Fangjun Kuang（k2-fsa）发布的 [ONNX INT8 图及索引词表](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07)。[转换脚本](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/blob/2365baeacb507f821a0c8120fcee3d484dba7a07/export-onnx.py)从原分词器导出 `tokens.txt`。官方商用说明覆盖权重，第三方词表和运行库须分别核对条款。

**Qwen3-ASR** 由阿里巴巴 Qwen 团队发布。以下模型和转换包按 Apache 2.0 提供。

| 格式 | 0.6B | 1.7B |
| --- | --- | --- |
| ggml-org 的 GGUF Q8_0 及音频投影 | [原始模型](https://huggingface.co/Qwen/Qwen3-ASR-0.6B/tree/5eb144179a02acc5e5ba31e748d22b0cf3e303b0) · [转换包](https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/tree/b98bf4381df3b400b929dcaff0dc83b6dafe221b) | [原始模型](https://huggingface.co/Qwen/Qwen3-ASR-1.7B/tree/7278e1e70fe206f11671096ffdd38061171dd6e5) · [转换包](https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/tree/3b2c29585c2180452ccb14d3b6b58127f352400d) |
| Happenmasss 的 QNN HTP 图 | 由 [Qwen3-ASR-0.6B-hf](https://huggingface.co/Qwen/Qwen3-ASR-0.6B-hf/tree/7f1569a48a89f3e3f4dc3a5c9d28bddd903bc76c) 导出 [FP16 图](https://huggingface.co/Happenmasss/Qwen3-ASR-0.6B-QNN-HTP/tree/6968a5bdc14af87311f00682f1800619e0b64304) | 从 [mlx-community 8 位版](https://huggingface.co/mlx-community/Qwen3-ASR-1.7B-8bit/tree/a8379a2e2f9e313c9292cdf1af4055ab56d50d55) 还原并重新量化为 [W8/FP16 图](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe) |

每个[芯片对应的 QNN 模型包](qnn-asr.zh-CN.md#设备和下载量)都带有该档的 `LICENSE` 和 `NOTICE`。应用的[原生适配器](../app/src/main/cpp/qnn_asr)使用 1.7B 版本的 [C++ worker](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/worker)，加入内存输入、取消和按芯片加载等处理。对应的[原始声明](../app/src/main/assets/QNN-ASR-NOTICE.txt)随 APK 提供。

## 推理引擎与 Vulkan

[本地推理库](../app/src/main/cpp/CMakeLists.txt)从同一版本的 [llama.cpp、ggml 和 mtmd](https://github.com/ggml-org/llama.cpp/tree/5ddea817bd72a4963cc769c8c81ca11a7e0a6b40) 构建。引擎采用 [MIT 许可](https://github.com/ggml-org/llama.cpp/blob/5ddea817bd72a4963cc769c8c81ca11a7e0a6b40/LICENSE)。Wuffs、xxHash 和音频依赖的说明见[应用内声明](../app/src/main/assets/THIRD_PARTY_NOTICES.txt)。

启用 `-Pvulkan=true` 时，`libpocketosc_mt.so` 静态链接 ggml-vulkan 和 Shaderc，运行时按需编译着色器。手机系统提供 Vulkan 加载器与驱动。[源码准备脚本](../tools/fetch-translation.sh)和 [Vulkan 构建配置](../app/src/main/cpp/Vulkan.cmake)固定以下版本并校验源码归档。

| 组件和版本 | 用途和许可 |
| --- | --- |
| [Vulkan-Headers v1.4.350](https://github.com/KhronosGroup/Vulkan-Headers/blob/v1.4.350/LICENSE.md) | Vulkan 接口定义。所用头文件采用 Apache 2.0，可选双许可的部分按 Apache 2.0 使用 |
| [Shaderc b64fd42](https://github.com/google/shaderc/blob/b64fd42c4a2a9d501c47aca5d3571f7673a5e9cc/LICENSE) | 着色器编译接口，Apache 2.0 |
| [glslang e1b562a](https://github.com/KhronosGroup/glslang/blob/e1b562a8bed273a02f30b59b66a5d499793cede5/LICENSE.txt) | GLSL 解析与 SPIR-V 生成，包含 BSD、MIT、Apache 2.0 及 NVIDIA 预处理器条款。生成的解析器适用 [Bison 2.2 例外](https://github.com/KhronosGroup/glslang/blob/e1b562a8bed273a02f30b59b66a5d499793cede5/LICENSES/Bison-exception-2.2.txt) |
| [SPIRV-Tools ef96ed7](https://github.com/KhronosGroup/SPIRV-Tools/blob/ef96ed763b43b59b33b31b362f09a02b729fa1c9/LICENSE) | SPIR-V 处理，Apache 2.0 |
| [SPIRV-Headers 04fd3ca](https://github.com/KhronosGroup/SPIRV-Headers/blob/04fd3caa1e8267e4d95c806cad901181728e1006/LICENSE) | 生成的 SPIR-V 头文件，MIT 和 Khronos 头文件声明 |

APK 保留了 [llama.cpp 汇总的 Shaderc 与依赖声明](https://github.com/ggml-org/llama.cpp/blob/5ddea817bd72a4963cc769c8c81ca11a7e0a6b40/licenses/LICENSE-shaderc)，其中的 Apache 2.0 正文与其他组件共用。生成的解析器骨架适用 GPL-3.0-or-later 和 Bison 例外。该例外允许 PocketOSC 按自己的条款分发包含此解析器的应用。单独再分发解析器骨架时应核对原协议。

## 高通运行库与分发范围

2026 年 12 月 28 日按实际使用的两个版本核对。以下记录适用于本项目采用的分发方式，未取得高通另行书面许可。更换上游版本或拟改成自行镜像时应重新查看原协议。

### QNN Runtime 2.53.0

[高通发布的 Maven AAR](https://repo.maven.apache.org/maven2/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar)和本地 QAIRT 2.53.0 SDK 的 AI Stack License PDF 摘要一致。第 1 条第 (iv) 项允许在遵守条款的条件下，将目标代码作为应用的一部分分发和再许可，明确排除独立分发。第 2 条 (b) 和第 10 条 (h) 要求保留权利及第三方声明。第 2 条 (c) 至 (e)、第 3 条及第 10 条 (f) 还涉及使用责任、受限用途、知识产权及出口管制。

- 高通的 `libQnn*.so`（含 Stub、Skel）由设备直接从上述 AAR 分段获取，限本应用内部加载。APK 和 PocketOSC 的公开 ZIP 均不包含这些库。首次需要这些文件时，可在下载确认中打开许可原件。网页版提示在手机上查看。
- `libpocketosc_qnn_asr.so` 是针对 PocketOSC 的识别接口，使用经许可的 API 声明构建，保留 Happenmasss 的 Apache 2.0 许可及 NOTICE。构建目标只依赖 Android 系统的 `libc`、`libdl`、`liblog` 和 `libm`，在运行时加载已校验的 QNN。公开包中没有厂商 SDK、头文件、模型图或高通运行库。
- APK 内 `assets/licenses/QNN-LICENSE.pdf` 的 SHA-256 为 `ec1dccfdcba5c6e64126e84199b8362bf4999107bfa567ebe831dbb4c461692b`。`QNN-NOTICE.txt` 使用所下载 AAR 随附的版本，摘要为 `0c5e8aad3506d0ab881cabaf0dae8de64e1784dc1ee6c873caf24a78fbf01924`。可用[固定输入摘要](../tools/qnn-probe/inputs.sha256)核对。

### Hexagon SDK Community 6.7.0.0

`-Phexagon=true` 的自用构建包含同一版本 llama.cpp 的 [ggml-hexagon 后端和 HTP 计算程序](https://github.com/ggml-org/llama.cpp/tree/5ddea817bd72a4963cc769c8c81ca11a7e0a6b40/ggml/src/ggml-hexagon)，源码按 MIT 许可使用。[DSP 构建脚本](../tools/build-hexagon.sh)使用 Qualcomm Hexagon SDK 6.7.0.0 与 Hexagon Tools 21.0.04。所用的 [Linux x86_64 SDK 归档](https://github.com/snapdragon-toolchain/hexagon-sdk/releases/tag/v6.7.0.0) SHA-256 为 `00725fc449916d7b9af2c2a3c6b54d61f3c872d5dbc1d3ca3fd2f839b1d5dc70`。SDK、头文件、QAIC 生成代码和编译结果保存在本地。

核对的是[高通软件中心的 Linux 完整包](https://softwarecenter.qualcomm.com/api/download/software/sdks/Hexagon_SDK/Linux/Debian/6.7.0.0/Hexagon_SDK_Linux_6.7.0.zip)内的 `Readme File for Hexagon SDK-Community Version (06-11-2025).pdf`，SHA-256 为 `1b9ef827d4ced48888ccfeb208c51b88dd33ad689b1dfc8d80a23b29da6ceca5`。第 1.1 条将 SDK 用途限于指定平台的内部测试、评估和开发。第 1.2 条限制文档分发。第 2.1、3.1、3.2 条保留未授予的权利，限制许可材料或其部分的分发及特定开源用法。未找到足以涵盖本项目 QAIC 生成文件及可能包含 SDK 材料的 DSP 程序的独立再分发授权。此判断不推及所有编译产物。项目不公开 SDK 文档、含本地 QAIC 桩的旧适配器或旧版七文件 ZIP。

### 公开构建的 GGUF 加速

[公开包](../app/engines/inference.txt)只带 `libpocketosc_mt.so`、`libpocketosc_qnn_asr.so` 和三份声明或许可。GGUF 适配器使用 `-PupstreamHexagon=true`，只在独立的 NPU 进程加载后端。用户选择 NPU 时，应用从 [ggml-org/llama.cpp b13726](https://github.com/ggml-org/llama.cpp/releases/tag/b13726) 的 Android ARM64 Snapdragon 归档获取 `libggml-base.so`、`libggml-hexagon.so` 和一份匹配的 HTP 程序。上游版本与应用所用源码提交 `5ddea817bd72a4963cc769c8c81ca11a7e0a6b40` 一致。整包长 76,923,141 字节，SHA-256 为 `007820b29425eba2ef84393fc40b5f71b83c772ab202ae999a0710ac957e54ab`。应用仅内置[区间和摘要](../app/src/main/assets/hexagon.txt)，不镜像或重新打包上游二进制。llama.cpp 的 MIT 许可适用于其代码，第三方材料仍按各自条款处理。

[打包工具](../tools/engine_pack.py)会拒绝为本地 SDK 模式生成在线地址，并检查公开构建的链接目标与库文件。升级时请依照[构建与发布检查](development.zh-CN.md#按需分发)复验。

## 无线 ADB

监控使用 [adblib 1.3](https://github.com/tananaev/adblib) 的 ADB 公钥格式和传统 TCP 授权接口，保留其 BSD 声明。无线调试的六位码配对使用 [spake2-kt 1.0.2](https://github.com/rhythmcache/spake2-kt/tree/v1.0.2)。配对、加密监控和局域网模型连接使用 [Conscrypt Android 2.10.0](https://github.com/google/conscrypt/tree/2.10.0) 及其内含的 [BoringSSL](https://github.com/google/boringssl/tree/3dc4b63808921e914a3fb1fa61869abc3938781b)。后三项使用 Apache 2.0，Conscrypt 的上游 NOTICE 和 Chromium 证书列表的附加条款见[随包声明](../app/src/main/assets/THIRD_PARTY_NOTICES.txt)。

配对测试用的 [BoringSSL 回环对端](../tools/adb-fixture/peer.cpp)只在开发机上编译，不进入 APK。

## 共享运行库、身体追踪和界面

- [ONNX Runtime 1.30.0](https://github.com/microsoft/onnxruntime/blob/v1.30.0/LICENSE) 和 [ONNX Runtime QNN 执行提供程序 2.9.0](https://github.com/onnxruntime/onnxruntime-qnn/blob/v2.9.0/LICENSE) 使用 MIT 许可。两者的许可和第三方声明在 APK 的 `assets/licenses/` 内。
- [Qualcomm QNN Runtime 2.53.0](https://central.sonatype.com/artifact/com.qualcomm.qti/qnn-runtime/2.53.0) 由高通单独授权。APK 中的 `assets/licenses/QNN-LICENSE.pdf` 和 `QNN-NOTICE.txt` 来自该版 AAR。QAIRT 头文件由构建者自行取得，运行库和 DSP 文件按高通条款使用。可对照[许可来源](../tools/qnn-probe/fetch.sh)、[文件摘要](../tools/qnn-probe/inputs.sha256)和[运行库清单](../app/src/main/assets/runtimes.txt)。
- [MediaPipe 姿态与检测模型](../app/src/main/kotlin/io/pocketosc/pose/PoseCatalog.kt)来自 Google。**InstantHMR Medium Fit1 仅限非商业使用**，姿态主图和 MHR 身体图还适用 SAM License。详情见 [Fit1 声明](../app/src/main/assets/FIT1-NOTICES.md)。
- [MediaPipe Holistic Landmarker](https://ai.google.dev/edge/mediapipe/solutions/vision/holistic_landmarker) 使用 Google 提供的 [float16 v1 模型](https://storage.googleapis.com/mediapipe-models/holistic_landmarker/holistic_landmarker/float16/1/holistic_landmarker.task)。[模型卡](https://huggingface.co/litert-community/MediaPipe-HolisticLandmarker)注明 Apache 2.0。应用按需下载，核对 13,683,609 字节和 SHA-256 `e2dab61191e2dcd0a15f943d8e3ed1dce13c82dfa597b9dd39f562975a50c3f8`。相机图像由手机处理，[MediaPipe 隐私说明](https://github.com/google-ai-edge/mediapipe#privacy-notice)列出使用与性能统计。
- [Google GLR v4.0 Small](https://huggingface.co/google/glr-v4/tree/e7139c988ea7c1c6f0fc481fc0a5d7198f0f217a/v4_0/tflite/glr_head_small) 的[模型卡](https://huggingface.co/google/glr-v4/blob/e7139c988ea7c1c6f0fc481fc0a5d7198f0f217a/README.md)注明 Apache 2.0。增强面捕按需下载 TFLite 原件，大小 33,359,088 字节，SHA-256 `3bc19356b095dd4973e9781c771eb0838787f7dc5c3e1544b56c7670d01cb174`。LiteRT 直接读取原件，QNN 路径在手机内存中生成等价的 ONNX 推理图。APK 不包含权重。
- 表情输出根据 [VRCFaceTracking 参数文档](https://docs.vrcft.io/docs/tutorial-avatars/tutorial-avatars-extras/parameters)映射部分 Unified Expressions 参数。应用未捆绑 VRCFaceTracking 或任何角色。参见[面捕参数表](face-tracking.zh-CN.md)。
- [Glasmio 0.1.7](https://github.com/NEORUAA/Glasmio) 代码采用 Apache 2.0。PocketOSC 使用[自有矢量图标](../app/src/main/kotlin/io/pocketosc/ui/GlassKit.kt)和系统字体。上游[第三方声明](https://github.com/NEORUAA/Glasmio/blob/main/THIRD_PARTY_NOTICES.md)单独列出 Apple 图形、字体和示例素材的授权边界。
