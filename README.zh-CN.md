# PocketOSC

[English](README.md) · 简体中文

PocketOSC 把 Quest 性能监控、VRChat 聊天框和单目身体追踪放进同一个 Android 应用。手机和网页都从 **OSC 文本** 打开，之后依次是 **Quest 监控、身体追踪、设置**。点击顶栏切页，手机和网页还可拖动切页。手机旋转遵循系统设置，宽窗口支持双栏，明暗模式跟随系统，界面为简体中文。

**[下载 PocketOSC v0.3.0](https://github.com/ccc007ccc/PocketOSC/releases/download/v0.3.0/PocketOSC.apk)** · [更新说明与校验文件](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.3.0) · 适用于 Android 9 及以上 ARM64 手机。

本文介绍当前分支的功能。上方链接是已发布版本。支持模糊的系统只在顶栏和弹窗背景使用该效果。

一个 APK 包含全部工具。只用 Quest 监控、OSC 文字或网页控制时，无需下载 AI 组件。正式版可直接覆盖 PocketFBT v0.2.1 的标准版或 Fit1 完整版。旧版内置的模型会随更新移除，离线使用前请先下载需要的模型。构建正式版 APK 时沿用正式包名与签名。

## 只设置一次 OSC 地址

1. 在 VRChat 中启用 OSC，让手机与运行游戏的设备接入同一可信局域网。Android 17 及以上按提示允许局域网访问。
2. 点顶部 **OSC 目标**。一体机游戏填头显 IPv4，已经填过 Quest 地址可点 **使用头显 IP**。PC 游戏填电脑的局域网 IPv4。开启自动选择后，手机会通过 mDNS 查找 VRChat 的 OSC 和 OSCQuery 服务。只有一台时自动填入，多台时优先使用上次的设备，也可从列表切换。优先使用 OSC 服务公布的 UDP 端口，其次读取 OSCQuery 的 `HOST_INFO`，默认 9000。
3. 保存后，聊天框和身体追踪共用这个目标。点 **使用自动选择** 可跟随发现的 VRChat 设备，并记住上次选择。**仅本机** 把 OSC 发往手机，**不发送 OSC** 则只在手机上校准和预览。发送、广播或追踪期间锁定目标。OSC 使用 UDP，手机无法确认游戏是否收到。

## Quest 监控

- 在头显上开启开发者模式和网络 ADB。如需从 USB 切到 TCP，可用已获授权的电脑运行 `adb -s <设备序列号> tcpip 5555`。应用使用传统 ADB TCP，不能使用无线调试的配对码端口。用完请关闭网络调试。
- 进入 **Quest 监控**，填头显的局域网 IPv4 和 ADB 端口（默认 TCP 5555），也可点 **填入 OSC IP** 只复制地址，点 **连接头显**，首次在头显内允许调试。应用独立生成 ADB 密钥，保存在私有非备份目录。ADB 地址与 OSC 目标分开保存。
- 等待约两次采样。机型、芯片、GPU、核心数、Android 版本和负载均来自头显。CPU 取相邻 `/proc/stat` 差值，空闲计入 iowait。内存按总量减可用量计算，GPU 采用 KGSL 的 `gpu_busy_percentage`。这是整机数据，固件未提供的项目显示 `—`。

## OSC 文本

进入 **OSC 文本 → 手动输入**，可以先写好消息，再设置 OSC 目标。无需连接头显或下载模型，`{cpu}` 等内容会原样发送。手动输入和监控模板可随时切换，已有内容会保留。

- 手机和网页都显示行数及 UTF-16 长度。每条消息最多 9 行、144 个单元，部分表情占两个单元。超出发送限制仍可修改。若粘贴后超过编辑框的 512 个单元，会保留粘贴前的内容并提示。
- 回车换行。设置目标后，用 **Ctrl + 回车** 或 **⌘ + 回车** 直接发送手动文字。
- 手动草稿只留在当前会话里。**发送一次** 成功发出 UDP 包后会清空草稿。取消、发送失败、填入游戏草稿、定时广播或切换模式时都会保留。刷新网页前可点 **同步到手机** 保留未发送的修改。
- **设置** 可以保存最多 30 条常用语，并修改广播间隔和提示音。点常用语会直接发送并保留输入框里的草稿。手机和网页共享当前会话最近 100 条手动发送记录，含常用语，可逐条复制。填入草稿、模板和定时广播不写入记录。

**监控模板** 会保存，可在光标处插入机型、芯片、显卡、核心数、系统、CPU、GPU、内存百分比或内存用量。例如 `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}`。发送限制按替换字段后的预览计算。

| 操作 | 效果 |
| --- | --- |
| **填入草稿** | 通过 [OSC 聊天框输入](https://docs.vrchat.com/docs/osc-as-input-controller) 请求填入游戏键盘，留给你确认 |
| **发送一次** | 直接发送一次，其他玩家可见 |
| **定时广播** | 确认后立即发出，之后每 3、5、10、15、30 或 60 秒更新，默认 5 秒 |
| **停止广播** | 从页面或通知栏停发，保留监控和网页连接 |

输入框上方可以分别开启 **实时显示**、**翻译** 和 **智能拆分**。点一下实时显示即可开启或关闭。开启时，输入中已经提交的文字会公开出现在 VRChat 聊天框里。关闭实时显示时，翻译只在发送后开始。智能拆分会沿句子、标点、词或完整字素拆页。单页仍受 144 个 UTF-16 单元和 9 行限制。

手动翻译使用手机 CPU 上的 Hy-MT3 1.8B。首次在 **发送选项 → 翻译设置** 下载约 1.26 GiB 的模型。模型就绪后可以选中文、英语、日语或韩语，无需录音权限或在线翻译服务。开启翻译时，模型出错会保留草稿并提示。

### 手动语音输入

在 **OSC 文本 → 手动输入** 点输入框左侧的麦克风图标。按住说话，松手后识别整段录音并写入可编辑草稿，单次最多 8 秒。向上滑再松手可取消，点键盘图标切回来。只转草稿时，有离线识别模型即可使用，无需连接 VRChat。

- **实时显示** 点一下即可开启或关闭。选定 VRChat 设备后生效。按住时，阶段识别结果会陆续更新到角色头顶的聊天框。只开这一项时，松手后的完整结果写入草稿。
- **自动发送** 在松手后公开发送本次完整识别结果。原有草稿会保留。两个开关可以同时开启，并复用 **翻译** 和 **智能拆分** 的设置。
- 两项默认关闭，切回键盘、离开手动输入，或改变目标与翻译配置时需重新开启。上滑取消可停止后续更新，已发出的内容可能已被其他玩家看到，无法可靠撤回。

### 把译文显示在 VRChat 角色头顶

1. 在 **OSC 文本 → 语音翻译 → 离线模型** 安装语音识别和文字翻译模型。在 VRChat 里开启 OSC，再选中可信局域网上运行游戏的电脑或 Quest。
2. 选好字幕语种，确认 **开启头顶字幕**。打开游戏麦克风，靠近手机说话。对已发现的 OSCQuery 目标，应用会读取当前状态。游戏已开麦时可以直接说话。PocketOSC 用手机麦克风采音，把译文自动发到角色头顶的聊天框，无提示音，其他玩家可见。
3. 点 **停止翻译** 或从通知栏停止。会话期间手机麦克风保持开启。正常关麦后丢弃新音频，并补发关麦前已接纳的尾句。状态失效、换装或重新开麦时，丢弃上一轮尚未发出的内容。目标只有开关变化事件时，连续开麦满 12 秒会暂停收音，等待新的状态。

音频和模型推理都留在手机上。应用会显示最近发出的文字，实际效果由游戏决定。PC 和 Quest 的实机验证进度见[实施计划](docs/translation-plan.zh-CN.md)。

## 后台与锁屏

连接头显、开启定时广播或网页控制后，前台服务维持这些任务。允许通知后可在通知栏停发或选择 **全部停止**。切换应用或锁屏会关闭相机并停止身体追踪。重新回到应用时可能恢复预览，需要重新校准。切换工具标签可以保留正在运行的相机。

- 监控连接中断会清空读数、停止监控广播并最多重连三次。恢复后需要手动重新开启广播。手动输入的文字广播独立运行。
- 锁屏掉线时，在监控页展开 **连接说明和后台设置**，进入 **应用设置 → 耗电管理**。本次测试的一加手机还需要选择 **完全允许后台行为**。系统菜单因机型而异，放宽限制可能增加耗电。停止服务后应用释放唤醒锁。系统强制结束进程后不会自动恢复广播。

## 网页控制整个工具箱

在 Quest 的 Android 应用窗口中可用指针点顶栏标签，窗口收窄后内容会重新排列。如果使用身体追踪，请用能拍到全身的手机运行追踪，在头显浏览器打开手机的网页控制。头显原生窗口仍需用真机验收。

点顶部 **网页 → 开启网页**，在同一可信 Wi-Fi 的头显或电脑浏览器打开显示的完整 HTTP 地址。首个连接的设备自动获得控制权，直到关闭网页。手机自己的浏览器请打开弹窗中标为 **本机** 的地址。默认端口 8765 被占用时会改用空闲端口，本机端口可能与 Wi-Fi 端口不同。网页可以设置全局目标、连接 Quest、编辑模板和文字、发送消息、管理模型、查看骨架以及控制校准和追踪。开启网页无需相机，首次相机授权需在手机上完成，使用相机时应用必须在前台。

网页编辑可点 **同步到手机**，发送时也会同步。两端同时修改文字会提示冲突。当前控制端 IP 可以刷新重连。关闭浏览器标签不会停止手机上的任务。用完点 **关闭网页** 或网页的 **断开** 关闭控制服务。Wi-Fi 地址变化也会关闭服务。

**只在可信网络连接自己的设备。** HTTP 和 OSC 均为明文。连接的网页可以读取文字、公开发送、修改目标、操作相机和删除下载的组件。网页只接收骨架与状态，手机不录制或上传相机原图。MediaPipe Tasks 会向 Google 发送使用和性能统计，详见 [MediaPipe 隐私说明](https://github.com/google-ai-edge/mediapipe#privacy-notice)。

## 身体追踪与模型下载

进入 **身体追踪**，选择一个模型，应用会自动补齐依赖。点当前模型名可重新打开 **模型与运行库**。手机和网页都可以查看进度、速度、剩余下载量和本地占用，支持暂停、继续、取消和失败重试。下载时可以切到后台，通知栏可以 **全部暂停**。如系统终止进程，重新打开应用后点 **继续**。

| 模型 | 首次下载 | 安装后文件 | 选择建议 |
| --- | ---: | ---: | --- |
| MediaPipe Full | 18.4 MiB | 30.3 MiB | 首次使用的基线，先让全身入镜 |
| MediaPipe Lite | 15.0 MiB | 26.8 MiB | 较小、负载较低，远处脚部和遮挡需实测 |
| Fit1 · NPU | 165.1 MiB | 272.8 MiB | 质量最佳，需 Qualcomm HTP V79，适用于骁龙 8 Elite 及同级平台，旧款骁龙通常不兼容。已验证骁龙 8 Elite。**仅限非商业使用**，见[许可与声明](app/src/main/assets/FIT1-NOTICES.md) |

每行按全新安装计算。三个模型共用 LiteRT 和 MediaPipe，已经安装 Full 后再装 Lite 只需下载 5.5 MiB。Fit1 还需要 ONNX Runtime 和 QNN。移除模型后保留运行库，展开 **共享运行库** 可清理闲置项。正在使用或仍被依赖的组件无法移除。

模型来自 Google 和 Hugging Face，应用通过 HTTPS 从 Google Maven 和 Maven Central 按字节范围读取 ARM64 运行库。下载时需要网络支持分段读取，并预留临时解压空间。运行库清单有数字签名，文件按长度和 SHA-256 校验，安装后可离线使用。

1. **摆好手机**。固定在腰部高度，小空间优先竖放，尽量拍到双髋、膝和脚。点 **打开相机**，首次优先后置超广角，找不到时尝试后置 1×。手选镜头出帧后会记住选择。如果脚部太小，可增加照明或尝试 1×。
2. **先在本机试**。目标选 **仅本机**，输入真实身高（厘米）并选点数，点 **开始校准**。面向镜头站直，双脚略分并平放，保持静止至少一秒。移动、明显转身或长时间丢点会重置进度。
3. **查看输出**。轮流抬脚、下蹲、转身。预览线条表示检测到的关节，状态栏列出当前有效的追踪点。镜头、模型或手机方向改变会停止追踪。移动支架或重置头显空间后也要重新校准。
4. **接入 VRChat**。停止追踪后设置全局目标，点 **校准并发送 OSC**。用 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 检查各点，再按 [VRChat FBT 指南](https://docs.vrchat.com/docs/full-body-tracking) 完成角色校准。更改点数后需要重做游戏内校准。

头和手继续由头显和手柄追踪。3 点为腰和双脚，默认 5 点加双膝，6 点再加胸口。按 [VRChat OSC Trackers](https://docs.vrchat.com/docs/osc-trackers) 发送位置（米）和旋转（度）。腰、左脚、右脚、左膝、右膝、胸口的编号固定为 1–6。校准后首次有效输出还会发送一次头部位置与偏航对齐。丢点时暂停该点，丢腰时整帧停发。防抖可在追踪中切换稳定、均衡、灵敏。

拍不到脚时，解算器可用双肩和双髋估算地面，只输出可用点。足部重新入镜后建议重新校准。单目深度、遮挡与脚部旋转仍有误差，多人同框可能切换目标。

Fit1 使用 EfficientDet Lite0 FP16 检测人体，可与当前帧姿态推理并行。检测器 GPU 异常时可改用 CPU。主网络经 ORT QNN HTP 运行并禁用主图 CPU 回退，MHR 身体图默认由 6 个 CPU 线程解码。首次加载可能需要几秒。NPU 不可用时可切回 Full 或 Lite。

## 从源码构建

使用 JDK 21、SDK 37.2、Build-Tools 37.0.0、NDK r30、CMake 3.22 或更高版本、Ninja，以及仓库自带的 Gradle wrapper。将 `ANDROID_HOME` 指向 SDK，若 NDK 不在 SDK 的默认目录，则设置 `ANDROID_NDK_HOME`。准备 Bash、curl、unzip、sha256sum、Python 3 和 OpenSSL。在仓库根目录执行以下命令。

    bash tools/qnn-probe/fetch.sh
    bash tools/fetch-translation.sh
    export POCKETOSC_RELEASE_KEYSTORE=/密钥路径/release.p12
    export POCKETOSC_RELEASE_PASSWORD='密钥库密码'
    ./gradlew :app:assembleRelease
    python3 tools/verify-apk.py app/build/outputs/apk/release/app-release.apk

QNN 准备脚本将构建用 AAR 和许可放入忽略目录 `.local/qnn/`，按[固定摘要](tools/qnn-probe/inputs.sha256)校验。运行库清单检查会从这些 AAR 和 Gradle 缓存还原下载区间并验签。翻译准备脚本校验固定的 llama.cpp 源码压缩包，用于构建 ARM64 离线引擎。应用构建无需下载权重。`assets/licenses/` 随 APK 提供 SAM、高通及 ONNX Runtime 相关许可和声明。签名构建需要设置 `POCKETOSC_RELEASE_KEYSTORE` 和 `POCKETOSC_RELEASE_PASSWORD`。请使用自己的签名文件（别名 `pocketfbt`），只有原发布证书可以覆盖已安装的正式版。未配置签名时 Release 只会输出未签名包。`-PdetectorGpu=false` 可切换 Fit1 人体检测到 CPU，`-PbodyThreads=6` 设置身体解码线程数。

手机 Termux 环境下，依赖安装、构建与校验均在真实 Ubuntu chroot 执行。输入 `ubuntu` 进入，已有会话请继续使用。共享 SDK 的 ARM64 AAPT2 和 JDK 21 由本机工具链配置。Android 仪器测试从 Termux 发起，见[复验步骤](docs/validation.zh-CN.md#复验)。[原生探针](tools/qnn-probe/README.md)另有单独的准备步骤。

## 代码入口

- [Toolbox.kt](app/src/main/kotlin/io/pocketfbt/Toolbox.kt) 和 [ToolNavigation.kt](app/src/main/kotlin/io/pocketfbt/ToolNavigation.kt) 负责 Compose 页面与切换。[PocketSession](app/src/main/kotlin/io/pocketfbt/PocketSession.kt) 在手机、通知和[网页接口](app/src/main/kotlin/io/pocketfbt/WebControls.kt)之间共享会话。
- [QuestMonitor](app/src/main/kotlin/io/pocketfbt/QuestMonitor.kt) 管理采样和重连。[ChatText](app/src/main/kotlin/io/pocketfbt/ChatText.kt) 定义模板、校验、`TextProcessor` 与 OSC 编码。[ChatSession](app/src/main/kotlin/io/pocketfbt/ChatSession.kt) 管理发送与取消。
- [组件管理](docs/components.zh-CN.md)负责依赖、下载、校验与安装。[PoseEngine](app/src/main/kotlin/io/pocketfbt/pose/PoseEngine.kt) 打开已安装的模型。[MainActivity](app/src/main/java/io/pocketfbt/MainActivity.java) 管理相机与权限。[PoseSolver](core/src/main/java/io/pocketfbt/solve/PoseSolver.java) 解算位姿，[TrackerOutput](core/src/main/java/io/pocketfbt/osc/TrackerOutput.java) 在独立线程处理新鲜位姿与一次性对齐。

[架构与选型](PocketFBT-research.zh-CN.md) · [验收记录](docs/validation.zh-CN.md) · [第三方组件声明](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC 是独立项目，与 VRChat 官方无关联。
