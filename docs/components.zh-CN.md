# PocketOSC 组件管理

**模型中心** 统一管理语音识别、文字翻译、身体追踪模型和共享运行库。普通文字聊天、Quest 监控和网页控制无需下载模型。模型与依赖安装完毕后，推理在手机本地完成。

在手机顶部点 **模型中心**，也可从 **设置 → 离线功能** 进入。顶部的 **语音翻译**、**身体追踪**、**运行库** 页签固定显示。点按页签或在列表上左右滑动即可切换。各页会记住各自的滚动位置。

## 先选功能

| 要使用的功能 | 需要安装的组件 |
| --- | --- |
| 聊天翻译 | Hy-MT3-1.8B，约 1.26 GiB，CPU 推理 |
| 按住说话转成草稿 | 一种 Qwen3-ASR-1.7B 识别模型。CPU 版含音频投影文件，约 2.35 GiB。QNN 版模型约 2.23 GiB，另需共享运行库 |
| 头顶字幕 | 在 **语音翻译** 点 **补齐字幕模型**，安装所选识别模型和共用的 Hy-MT3 |
| MediaPipe Full 或 Lite | 所选的姿态模型、MediaPipe 和 LiteRT。先装 Full，再装 Lite 只需补下载约 5.5 MiB |
| Fit1 | 检测器、姿态主图、身体图、MediaPipe、LiteRT、ONNX Runtime 和 QNN HTP V79。[仅限非商业使用](../app/src/main/assets/FIT1-NOTICES.md) |

QNN 识别要求包含对应适配器的构建及骁龙 8 Elite（SM8750）设备。它与 Fit1 共用 QNN 运行库。三种追踪模型全部安装需要传输约 179.6 MiB，组件文件合计约 287.25 MiB。模型间共享依赖，分别列出的首次下载量不宜相加。

**更换包名后需重新下载。** 新版 `io.pocketosc` 与旧版的应用私有目录彼此独立。安装新版不会自动复制旧包中的组件、进度或偏好。组件管理器只能接收同一包名下以往保留的独立模型文件和未完成下载。

## 下载、暂停和清理

- 想核对组件内容，点卡片底部的 **文件明细** 或本地占用量。展开后可查看各文件的名称和大小，部分模型还提供 **来源与许可** 链接。模型已安装且可切换时，点 **使用** 即可选用。
- 手机上的下载确认页显示 **本次下载**、**新增占用**、**所需可用空间** 和 **当前可用**。前两项按选中的模型、已安装依赖和保留的部分文件计算。所需空间还考虑解压时临时保留的压缩数据，以及队列中其他下载的空间需求。展开确认页的 **文件明细** 可核对本次需要补齐的模型和运行库文件。
- 最多同时下载两个组件。多个请求共享同一个依赖时只下载一次。暂时性网络故障最多重试三次。模型下载源无法续传时，该文件从头下载。运行库需要从上游 AAR 读取指定字节区间，服务器必须支持分段读取。
- **暂停** 保留进度，其他请求需要的共享下载继续。**取消下载** 清除当前请求独占的未完成数据。已安装的依赖会保留。系统限制后台下载时请将应用留在前台，中断后在模型中心点 **继续**。
- 展开卡片底部的明细，可以 **清除进度** 或 **移除** 空闲的模型。移除会删除该模型的本地文件。闲置运行库可在 **运行库** 单独清理。组件仍有使用者、被其他组件依赖或正在变更时无法移除。Android 可能将已加载的原生库保留到进程退出，切换同名但内容不同的库时可能需要重启应用。

## 手机和网页的权限

[网页控制](../app/src/main/kotlin/io/pocketosc/web/WebControls.kt)和手机共享组件状态。连接的网页可查看进度、管理追踪模型和闲置运行库，并使用已就绪的翻译模型。网页通过已登记的组件 ID 或模型选择提交操作，下载地址、路径和库名由应用决定。

只有在手机 **网页控制** 勾选 **允许管理离线模型** 后，网页才能估算、发起、暂停或取消语音与翻译模型下载，切换已安装的识别后端，或手动预热。授权仅在本次网页控制会话内有效。手机可以撤销授权。网页提交时会再次核对授权和字幕模型组合，已过时的选择需刷新后重试。移除语音或翻译模型、设置自动预热、运行性能测试及开启麦克风仍需在手机上完成。

## 安装与加载

1. [AppComponents](../app/src/main/kotlin/io/pocketosc/AppComponents.kt) 核验随 APK 提供的运行库清单签名，合并[姿态](../app/src/main/kotlin/io/pocketosc/pose/PoseCatalog.kt)、[离线 CPU](../app/src/main/kotlin/io/pocketosc/translation/TranslationCatalog.kt) 和 [QNN 识别](../app/src/main/kotlin/io/pocketosc/translation/QnnAsrCatalog.kt)模型，标记不兼容项。签名验证失败时，依赖该清单的模型停用。无需下载运行库的 CPU 识别与翻译仍可用。
2. [Catalog](../app/src/main/kotlin/io/pocketosc/components/Catalog.kt) 检查重复 ID、缺失依赖和循环依赖。[ComponentLibrary](../app/src/main/kotlin/io/pocketosc/components/ComponentLibrary.kt) 为手机、网页和通知提供统一状态。[ComponentQueue](../app/src/main/kotlin/io/pocketosc/components/ComponentQueue.kt) 按依赖顺序调度，每个组件同时只有一个写入者。
3. [Transfer](../app/src/main/kotlin/io/pocketosc/components/Transfer.kt) 处理 HTTPS 请求、范围校验和进度。[ComponentStore](../app/src/main/kotlin/io/pocketosc/components/ComponentStore.kt) 将不同修订的下载暂存到独立目录。安装前核验长度和 SHA-256，压缩区间和解压文件分别核验。完整组件设为只读后原子移动到应用私有、禁止备份的目录。修复多文件组件时会重新检查完好的文件，未完成的目录不能加载。
4. [ComponentRepository](../app/src/main/kotlin/io/pocketosc/components/ComponentRepository.kt) 在 `acquire` 时为模型及其全部依赖登记使用者，并核对文件集合和完整性。[PoseEngine](../app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt) 与[离线模型管理器](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) 通过各自的适配器打开组件。推理结束、初始化失败或取消后，适配器负责关闭 `ComponentFiles`，释放占用。

**校验结果仅在同一进程内复用。** 初次扫描、恢复检查和每次申请使用原生运行库时都完整核验摘要。已完整核验的模型文件须由应用持有、只读、只有一个硬链接，且文件状态已稳定，才可在后续加载时复用结果。[FileIdentity](../app/src/main/kotlin/io/pocketosc/components/FileIdentity.kt) 对比路径与已打开文件描述符的设备号、inode、长度、权限、归属和高精度时间。状态变化或时间精度不足时需重新核验，路径与描述符不符则拒绝加载。缓存不会写到磁盘或跨进程共享。

## 维护组件清单

新模型需固定组件 ID、修订、文件名、HTTPS 来源、长度、SHA-256、依赖及许可。增加运行库时，在 [runtime-catalog.py](../tools/runtime-catalog.py) 固定上游归档、字节区间和摘要，更新许可、APK 资源检查和测试。构建准备完成后运行 `python3 tools/runtime-catalog.py` 核对清单及签名。普通构建无需运行库清单的私钥。清单签名与 Android 应用发布签名分别管理。

[从源码构建](../README.zh-CN.md#从源码构建) · [真机复验](validation.zh-CN.md#复验) · [翻译与字幕](translation.zh-CN.md) · [离线模型测速](offline-benchmark.zh-CN.md)
