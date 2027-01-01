# PocketOSC 组件管理

在手机顶部点 **模型中心**，也可从 **设置 → 模型中心** 进入。顶部的 **语音翻译**、**身体追踪**、**运行库** 页签固定显示。点按页签或在列表上左右滑动切换，各页保留各自的滚动位置。从追踪页打开时会先显示身体追踪。

## 先选功能

普通文字、设备监控和网页基础控制无需下载模型。浏览器语音输入需要应用端离线识别模型，翻译字幕另需离线翻译模型。下表列出本机处理所需的文件。如果在手机上为某项任务选了[在线服务](online.zh-CN.md)，该任务就无需下载本机模型。把文字或录音交给服务商前请确认费用和隐私条款。

| 要使用的功能 | 需要安装的组件 |
| --- | --- |
| 聊天翻译 | 一档 Hy-MT3 1.8B 和 GGUF 运行库。优先选 Q4 |
| 按住说话转成草稿 | 一种语音识别模型。只需听写时，可以跳过翻译模型 |
| 语音翻译、头顶字幕 | 识别与翻译各一种。**补齐字幕模型**只下载当前选择缺少的本机组件 |
| MediaPipe Full 或 Lite | 所选的姿态模型、MediaPipe 和 LiteRT。先装 Full，再装 Lite 只需补下载约 5.5 MiB |
| MediaPipe Holistic | [面捕](guide.zh-CN.md#面部捕捉)同时识别脸、手和上身。模型约 13.1 MiB，复用 MediaPipe 和 LiteRT。首次含依赖约 22.5 MiB。可以单独安装，无需身体模型 |
| Google GLR v4 Small + Holistic | **增强 · 吐舌** 依赖 Holistic。新增 31.8 MiB 模型，含依赖首次约 54.3 MiB。GLR 选 CPU、GPU 时无需 QNN。支持 HTP V79 的手机可选装 ONNX Runtime 和 QNN（约 57.3 MiB），安装后再点 NPU 启用 |
| Fit1 | 检测器、姿态主图、身体图、MediaPipe、LiteRT、ONNX Runtime 和 QNN HTP V79。[仅限非商业使用](../app/src/main/assets/FIT1-NOTICES.md) |

**语音翻译** 顶部显示识别和翻译各自的模型、运行方式和就绪状态。点本机任务可以直接跳到对应卡片。也可在 **运行方式 → 本机模型组合** 先下载一套，再点 **使用**。下载组合会跳过已有文件。切换组合保留其他已安装的模型。

### 按需安装推理库

打字和发送不需要推理库。首次点听写、翻译或字幕时，确认页会列出当前任务缺少的文件、流量和空间。点 **下载** 即可，不需要手工找文件。

- **按需下载**。默认从 [PocketOSC 的配套发布页](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)获取所需的压缩区间。GGUF 识别和翻译共用 **PocketOSC · GGUF**（约 4.04 MiB）。两档 QNN 识别共用 **PocketOSC · QNN ASR**（约 132 KiB），还需从 Maven Central 下载本机的高通运行库。涉及这些运行库时，确认页可离线查看 [QNN 条款](third-party.zh-CN.md#qnn-runtime-2530)。
- **选用本地文件**。已有与本版匹配的原始 ZIP 时，在确认页展开 **文件明细 → 导入 ZIP**，点 **选择 ZIP** 或 **选择 ZIP 并下载**。应用会先核对完整文件，再提取需要的适配器。若还缺模型或上游运行库，校验通过后会继续下载已确认的内容。取消文件选择不会发起下载。没有配置下载地址的本地开发版会直接显示导入提示。
- 导入 ZIP 不计入 **本次下载**，需要的磁盘空间仍会计入估算。下次安装另一个适配器时可能需要再次选择同一 ZIP。文件保存在下载目录时仍占用空间，确认不再需要导入后可以自行移除。网页端可提示缺少哪些文件，选择本地 ZIP 需在手机上完成。

### 识别和翻译选哪档

大小仅指模型及附属文件，1 MiB 为 1,048,576 字节。所需运行内存还取决于上下文和计算缓冲区。可在下载确认页查本次所需的存储空间。

| 任务 | 模型 | 模型文件 | 运行方式 |
| --- | --- | ---: | --- |
| 文字翻译 | [Hy-MT3-1.8B · Q4_K_M](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/tree/02969629feae5b30a9c084179517a5de188f8862) | 1.26 GiB | 腾讯官方 GGUF，默认使用 |
| 文字翻译 | [Hy-MT3-1.8B · Q3_K_M](https://huggingface.co/Xylolabs/Hy-MT3-1.8B-GGUF/tree/4110d0381c8bd0f9f1d78bc9db3bf0303590de6c) | 907 MiB | Xylolabs 的 GGUF 量化版 |
| 语音识别 | [SenseVoiceSmall · INT8](cpu-asr.zh-CN.md#sensevoicesmall) | 228.45 MiB | CPU，另需 ONNX Runtime |
| 语音识别 | [Qwen3-ASR-0.6B · Q8_0](cpu-asr.zh-CN.md#qwen3-asr) | 971.93 MiB | GGUF，包含配套音频投影 |
| 语音识别 | [Qwen3-ASR-1.7B · Q8_0](cpu-asr.zh-CN.md#qwen3-asr) | 2.35 GiB | GGUF，包含配套音频投影 |
| 语音识别 | [Qwen3-ASR-0.6B · QNN HTP](qnn-asr.zh-CN.md#设备和下载量) | 919.90–922.39 MiB | 针对特定骁龙芯片的模型图，另需对应运行库 |
| 语音识别 | [Qwen3-ASR-1.7B · QNN HTP](qnn-asr.zh-CN.md#设备和下载量) | 2.23 GiB | 针对特定骁龙芯片的模型图，与同芯片的 0.6B 版共用运行库 |

- **设备推荐**优先保证翻译质量，所有机型都搭配 Hy-MT3 1.8B Q4。识别通常选 Qwen3-ASR-0.6B GGUF。内存较少时优先考虑 SenseVoiceSmall。在已验证的 SM8750 设备上，若有 QNN 支持，应用还会根据内存选用 QNN 0.6B 或 1.7B。
- **小内存优先**搭配 SenseVoiceSmall 和 Hy-MT3 1.8B Q3。识别支持普通话、粤语、英语、日语、韩语。翻译与 Q4 共用同一提示模板，文件小约 379 MiB，准确度可能下降。Q3 与 Q4 需分别下载。
- 启动后先扫描组件。所选本机模型缺失时，应用会在空闲时尝试已安装的可用模型。安装后请查看顶部的实际选择。加速验证失败时保留之前的设置，不会自动切到在线服务。

### 同一个 GGUF 能用哪些设备

在已安装的模型卡片点 **使用**，再在选中的 GGUF 卡片上选择运行设备。识别与翻译可以分别选择，切换设备无需重下相同的模型。没有出现某项时请核对安装包和硬件支持。

| 卡片选项 | 支持条件 | 使用建议 |
| --- | --- | --- |
| CPU | 所有 ARM64 版 GGUF 运行库均支持 | 先跑一轮[性能测试](offline-benchmark.zh-CN.md)作对照 |
| GPU · Vulkan | 含 Vulkan 的构建、系统报告 Vulkan 1.2 或更高、驱动支持 SPIR-V 1.5 且能执行模型 | 首次编译着色器可能较慢。重复推理也可能慢于 CPU |
| NPU · Hexagon | 含 Hexagon 的构建、Android 12 及以上、匹配芯片和可用的 DSP 驱动 | 同一份 GGUF 交给骁龙的 Hexagon 处理，部分运算仍可能使用 CPU |

**GGUF 的 NPU 扩展按需安装。** 首次点 **NPU** 时会显示对应机型和下载量，SM8750 的 V79 扩展约 6.00 MiB。手机直接从 [llama.cpp b13726](https://github.com/ggml-org/llama.cpp/releases/tag/b13726) 取得两份共用库和一个匹配的 DSP 程序。安装后再次点 NPU 才会试跑。CPU、GPU 和 QNN 识别无需这个扩展。移除前请把使用它的识别和翻译都切回其他设备。

**试运行只在本机进行。** 切换到加速设备时，应用检查首个解码层权重所在的设备，再识别内置英语样音或翻译固定短句，检查结果的关键词和长度。通过才保存选择。失败或取消后可继续用原来的设置。建议在 **设置 → 性能测试** 比较实际输出和耗时。

**QNN HTP 识别**是单独的模型选项。它需要 QNN 识别适配器、Android 12 及以上和按具体芯片下载的预编译模型与运行库。GGUF 的 NPU 选项无需下载这些 QNN 文件。不同芯片可能共用同代运行库，但 QNN 模型仍要逐芯片匹配。

| 芯片 | Hexagon | GGUF 的 NPU 选项 | QNN 语音识别 |
| --- | --- | --- | --- |
| SM8550 | V73 | 可匹配 | 无对应图 |
| SM8650 | V75 | 可匹配 | 两档 |
| SM8750 | V79 | 已实测 | 两档已实测 |
| SM8850 | V81 | 可匹配 | 两档 |
| SM8950、SM8975 | V85 | 可匹配 | 各有两档 |

表中仅 SM8750 已在 PocketOSC 中实机验证。其余机型仍取决于厂商固件、驱动和专用图兼容性。天玑等平台可以使用 CPU，并在条件满足时试用 Vulkan。尚无这些平台的专有 NPU 适配。Fit1 的 HTP V79 限制独立于语音模型。SM8750 的 QNN 识别可与 Fit1 复用相同的运行库。

## 下载、暂停和清理

- 想核对组件内容，点卡片底部的 **文件明细** 或本地占用量。展开后可查看各文件的名称和大小，部分模型还提供 **来源与许可** 链接。模型已安装且可切换时，点 **使用** 即可选用。
- 手机上的下载确认页显示 **本次下载**、**新增占用**、**所需可用空间** 和 **当前可用**。前两项按选中的模型、已安装依赖和保留的部分文件计算。所需空间还考虑解压时临时保留的压缩数据，以及队列中其他下载的空间需求。展开确认页的 **文件明细** 可核对本次需要补齐的模型和运行库文件。
- 最多同时下载两个组件，多个请求共享同一个依赖时只下载一次。暂时性网络故障最多重试三次。模型下载源无法续传时，该文件从头下载。运行库要求上游正确返回 HTTP 206 和指定字节区间。服务器忽略区间时，应用停止本次请求，避免意外下载整个 AAR、ZIP 或 tar.gz。
- 手机和浏览器确认下载时，会记录每个缺失组件及其可复用的字节数。其他任务继续下载共享依赖时可沿用原确认。若依赖被移除、进度被清理，或完整的暂存文件未通过校验，可能需要再次确认新的下载量。安装期间进度最多显示 99%，校验和安装完成后才标记为已安装。
- **暂停** 保留进度，其他请求需要的共享下载继续。**取消下载** 清除当前请求独占的未完成数据。已安装的依赖会保留。系统限制后台下载时请将应用留在前台，中断后在模型中心点 **继续**。
- 展开卡片底部的明细，可以 **清除进度** 或 **移除** 空闲的模型。移除会删除该模型的本地文件。闲置运行库可在 **运行库** 单独清理。组件仍有使用者、被其他组件依赖或正在变更时无法移除。Android 可能将已加载的原生库保留到进程退出，切换同名但内容不同的库时可能需要重启应用。

## 手机和网页的权限

[网页模型管理](../app/src/main/kotlin/io/pocketosc/web/WebModels.kt)和手机共享组件状态。网页通过已登记的组件 ID 或模型选择提交操作，下载地址、路径和库名由应用决定。网页能看到正在使用的服务商与模型名，但读不到密钥。

| 范围 | 操作 |
| --- | --- |
| 已连接网页 | 查看状态和进度，管理追踪模型和闲置运行库，使用已就绪的本机翻译，停止实时显示和字幕 |
| **允许管理模型和扩展** | 估算、发起、暂停或取消语音与翻译下载。选择模型和运行设备，手动或自动预热。安全连接还可管理扩展、运行测速、移除空闲的语音和翻译模型 |
| **允许在线服务和局域网共享** | 在安全连接上选用已配置的服务、查找与连接局域网设备、共享模型。使用在线和局域网服务会传送语音片段或文字 |
| 仅在应用端操作 | 导入本地文件、添加目录、管理账号密钥、授予系统权限、打开应用所在设备的麦克风 |

安全连接指 HTTPS 或同机回环。授权只在本次网页控制期间有效，可以随时在应用中撤销。模型选择和自动预热设置会保留。提交时应用会再次核对授权、所选模型和设置。移除语音和翻译模型前会等待相关引擎释放资源，再次验证授权。已变化的选择需刷新后重试。详情见[网页控制](guide.zh-CN.md#网页控制)。

## 安装与加载

1. [AppComponents](../app/src/main/kotlin/io/pocketosc/AppComponents.kt) 合并姿态、语音和翻译模型及三个独立索引。[基础运行库](../app/src/main/assets/runtimes.txt)有单独的签名。[配套适配器](../app/engines/inference.txt)和 [GGUF 加速扩展](../app/src/main/assets/hexagon.txt)由 APK 签名保护。扩展清单异常只会停用该加速路径，追踪清单异常不影响 GGUF。
2. [Catalog](../app/src/main/kotlin/io/pocketosc/components/Catalog.kt) 检查重复 ID、缺失依赖和循环依赖。[ComponentLibrary](../app/src/main/kotlin/io/pocketosc/components/ComponentLibrary.kt) 为手机、网页和通知提供统一状态。[ComponentQueue](../app/src/main/kotlin/io/pocketosc/components/ComponentQueue.kt) 按依赖顺序调度，每个组件同时只有一个写入者。
3. [Transfer](../app/src/main/kotlin/io/pocketosc/components/Transfer.kt) 处理 HTTPS 请求、范围校验和进度。[ComponentStore](../app/src/main/kotlin/io/pocketosc/components/ComponentStore.kt) 将不同修订的下载暂存到独立目录。安装前核验长度和 SHA-256，压缩区间和解压文件分别核验。完整组件设为只读后原子移动到应用私有、禁止备份的目录。修复多文件组件时会重新检查完好的文件，未完成的目录不能加载。
4. [ComponentRepository](../app/src/main/kotlin/io/pocketosc/components/ComponentRepository.kt) 在 `acquire` 时为模型及其全部依赖登记使用者，并核对文件集合和完整性。[PoseEngine](../app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt) 与[离线模型管理器](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) 通过各自的适配器打开组件。推理结束、初始化失败或取消后，适配器负责关闭 `ComponentFiles`，释放占用。
5. [GGUF 加速服务](../app/src/main/kotlin/io/pocketosc/translation/AcceleratorService.kt)在独立的私有进程中运行。主进程在推理期间持有模型、运行库和所选扩展的使用权。子进程在加载原生代码前独立核对运行库。[HexagonKernels](../app/src/main/kotlin/io/pocketosc/translation/HexagonKernels.kt)负责选择架构，只有 NPU 进程按绝对路径加载 [UpstreamHexagon](../app/src/main/kotlin/io/pocketosc/components/UpstreamHexagon.kt) 中的后端。

**校验结果仅在同一进程内复用。** 初次扫描、恢复检查和每次申请使用原生运行库时都完整核验摘要。已完整核验的模型文件须由应用持有、只读、只有一个硬链接，且文件状态已稳定，才可在后续加载时复用结果。[FileIdentity](../app/src/main/kotlin/io/pocketosc/components/FileIdentity.kt) 对比路径与已打开文件描述符的设备号、inode、长度、权限、归属和高精度时间。状态变化或时间精度不足时需重新核验，路径与描述符不符则拒绝加载。缓存不会写到磁盘或跨进程共享。

## 维护组件清单

新模型需固定组件 ID、修订、文件名、HTTPS 来源、长度、SHA-256、依赖及许可。增加运行库时，在 [runtime-catalog.py](../tools/runtime-catalog.py) 固定上游归档、字节区间和摘要，更新许可、APK 资源检查和测试。构建准备完成后运行 `python3 tools/runtime-catalog.py` 核对清单及签名。普通构建无需运行库清单的私钥。清单签名与 Android 应用发布签名分别管理。

[来源与许可](third-party.zh-CN.md) · [从源码构建](../README.zh-CN.md#从源码构建) · [真机复验](validation.zh-CN.md#复验) · [翻译与字幕](translation.zh-CN.md) · [离线模型测速](offline-benchmark.zh-CN.md)
