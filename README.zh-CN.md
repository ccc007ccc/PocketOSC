# PocketOSC

[English](README.md) · 简体中文

用 Android 手机给 VRChat 发消息、把自己的话翻译成头顶字幕、查看 Quest 负载，或用手机摄像头做身体追踪。戴上头显后，可以在浏览器里操作手机。

**[下载已发布版本](https://github.com/ccc007ccc/PocketOSC/releases/latest)** · Android 9 及以上 · ARM64 · [翻译与字幕指南](docs/translation.zh-CN.md) · [验收记录](docs/validation.zh-CN.md)

本文介绍 **v0.6.1** 开发版，公开版本的功能以发布页为准。**只需安装 APK。** 打字发送不会下载模型或推理库。需要本机推理时，在功能入口或模型中心确认下载，应用会自动取得[配套组件](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)，无需选择 ZIP。

在手机 **设置 → 检查更新** 可比较本机版本和 GitHub 上最新的正式版。有新版时可查看摘要并前往发布页。只有点击时才查询，不会自动安装。网页端的设置页提供 GitHub 最新版本链接。

[聊天与轮播](#聊天) · [头顶字幕](#手机持续收音的头顶字幕) · [网页控制](#网页控制) · [Quest](#quest-监控与广播) · [模型选择](#模型中心) · [在线服务](#在线服务) · [身体追踪](#身体追踪) · [构建](#从源码构建)

![PocketOSC 手机明暗主题实机截图，依次为聊天、字幕、Quest、追踪和设置](docs/images/android-zh.webp)

## 先发一条消息

1. 让手机与运行 VRChat 的设备接入同一可信局域网。在 VRChat 快捷菜单里开启 OSC。Android 17 及以上按提示允许局域网访问。
2. 在顶部点 **选择设备**，优先用 **自动发现**。一体机选 Quest，PC VR 选运行游戏的电脑。开启 **自动选择** 后会优先使用上次的设备。找不到时可 **手动填写** 局域网 IPv4 和 UDP 端口，VRChat 默认接收端口为 9000。
3. 回到 **聊天**，输入短句，点 **发送一次**。其他玩家可能看到这条消息。想先在[游戏键盘](https://docs.vrchat.com/docs/osc-as-input-controller)上确认，可在更多操作中选 **填入游戏草稿**。普通文字无需模型、麦克风权限或 ADB 连接。

聊天、字幕和追踪共用 **OSC 目标**。**仅本机** 发往手机的 `127.0.0.1`。只想校准和预览请选择 **不发送 OSC**。相关任务运行时会锁定目标，切换设备前请先停止。OSC 使用 UDP，应用无法确认游戏是否收到或显示。可在 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 查看数据。

手机和网页都提供 **聊天、字幕、Quest、追踪、设置** 五个页面和模型中心，支持简体中文、英语、日语和韩语。窄屏使用底部导航，宽屏利用侧栏和分栏。手机在 Android 12 及以上使用 [Glasmio](https://github.com/NEORUAA/Glasmio)，旧系统使用简化样式。左右滑动页面时标题和导航一起移动。在 Android 13 及以上的手机上，按住选中的底栏入口再拖动，可看到玻璃镜片随手指拉伸和回弹。**设置** 可切换明暗外观和减少透明效果，使用相机时自动简化效果。

## 聊天

- 回车换行，Ctrl 或 ⌘ 加回车发送。草稿最多 512 个 UTF-16 单元。每页连同页码最多 144 个单元、9 行，部分表情占多个单元。
- 点 **翻译** 可在发送时翻译成中文、英语、日语或韩语中的一种。到 **设置 → 翻译设置** 选择目标语言和是否附带原文。翻译失败会保留草稿，应用不会自行发送原文。
- **实时显示会公开输入中的文字或译文。** 输入法组字完成后才会更新。多页内容只实时显示末页，点发送才会按顺序发出各页。取消和停止无法撤回已发内容。
- 在 **设置 → 常用语** 保存最多 30 条。聊天页点一下就按原文发送，保留当前草稿。手机与网页共享本次会话最近 100 条成功发送的消息，包括常用语和语音自动发送。临时更新、游戏草稿、模板、定时广播和头顶字幕不写入这份记录。

### 长消息怎么轮播

1. 在 **聊天 → 发送选项 → 分页与轮播** 开启 **智能拆分**。每页可停留 **3、5、7、10 或 15 秒**，整组播放 **1 至 5 遍**。默认每页 5 秒、播放 1 遍。手机和网页共用并记住这些设置。
2. 点普通发送按钮。原文或译文超出一页时，应用按顺序发送带页码的消息，每轮只在第一页播放已开启的提示音。**单页始终只发一次。** 播放期间可以继续编辑下一条草稿。
3. 第一页发出后，发送新消息、点常用语或开始按住说话会打断旧轮播。也可点 **停止轮播**。未发的页面和轮次随即取消。完整播放后只记一条历史，继续编辑过的草稿会保留。

要让同一条短消息一直重复，可在发送选项中选 **定时广播**。它和 **填入游戏草稿** 都要求原文能放在一页，并关闭键盘实时显示和翻译。确认广播后立即发送，随后每 3、5、10、15、30 或 60 秒更新，默认 5 秒。可从页面或通知栏停止。

### 按住说话

先在[模型中心](#模型中心)安装一种识别模型，或在手机授权[在线识别](#在线服务)。在 **聊天** 点麦克风图标。首次允许录音后请再按一次。等按钮显示录音中再说话，按住可持续收音。松手默认转成可编辑草稿，上滑至 **松开取消** 再松手可放弃。开始收音、松手、取消、首次滚动丢弃旧文字或识别中断时，手机会按系统触感设置振动提示。只写草稿无需连接 VRChat。

长按时手机分段识别，预览跟随最近内容滚动。在线识别可能在松手前就上传音频。本次听写最多保留最近 512 个 UTF-16 单元，原草稿占用的空间还会减少可插入的内容。重要的长段落建议分几次说，松手后检查草稿。

**实时显示** 会公开录音中的最新一页。**自动发送** 会在松手后发送本次保留的语音文字或译文，保留原草稿，长消息沿用分页与轮播设置。只开实时显示时，最终结果仍写入草稿。两项默认关闭，可同时使用。切回键盘、离开聊天页或更改目标、翻译或分页设置后需重新开启。

## 手机持续收音的头顶字幕

**只要字幕开启，手机就会持续收音、翻译并自动发到 VRChat 聊天框。即使游戏内静音或手机切到后台，附近玩家仍可能看到字幕。** 私下交谈前请先停止翻译。

1. 在 **模型中心 → 语音翻译** 核对识别和翻译方式。缺少本机模型时点 **补齐字幕模型**。在 **字幕** 选择一种或多种语言，可排序、显示语种标签或附带原文。若说的就是目标语言，请开启 **显示原文**。
2. 选好运行 VRChat 的设备，在手机点 **开启头顶字幕**，核对目标和语言并允许录音。看到 **手机正在收音和翻译** 后靠近手机说话。自动发现或手动填写的目标均可使用，PocketOSC 不会根据游戏的麦克风状态启停录音。
3. 在手机点 **停止翻译**，也可从通知栏或已连接的网页停止。收音随即结束，未发字幕全部取消。关闭网页或在游戏里切换静音都不会停止字幕。

先结束听写、实时显示和定时广播，再开启字幕。字幕开启时仍可手动发消息，应用会优先发送新消息并丢弃积压的旧语音，麦克风继续收音。详见[翻译与字幕指南](docs/translation.zh-CN.md)。

## 网页控制

在手机顶部点 **网页控制 → 开启网页控制**。用同一可信 Wi-Fi 上的头显或电脑浏览器打开手机显示的完整 HTTP 地址。默认端口 8765 被占用时会改用空闲端口。手机自己的浏览器请使用标为 **本机** 的地址，其端口可能不同。

| 操作条件 | 可用功能 |
| --- | --- |
| 首个连接的控制端 | 设置 OSC 目标，编辑和发送聊天，管理常用语，使用原文或本机翻译实时显示，设置或停止长消息轮播，连接 Quest，编辑广播模板，两项任务都在本机时可调整字幕语言和格式，查看头顶字幕的收音状态和最近已发字幕，停止字幕，管理追踪模型和闲置运行库 |
| 手机已授权相机且应用在前台 | 打开相机、选择镜头、查看实时骨架、校准和控制追踪 |
| 手机勾选 **允许管理离线模型** | 本次会话可管理语音与翻译下载。对在本机运行的任务，可切换已安装模型、选择支持的运行设备、手动预热 |
| 仅手机操作 | 导入运行库 ZIP、开始录音、开启头顶字幕、管理在线账号与调用在线模型、移除语音或翻译模型、设置自动预热和运行性能测试 |

网页编辑后可点 **同步到手机**，发送时也会同步。两端同时修改会提示选择版本。首个控制端的 IP 可以刷新重连，换设备请先 **关闭网页控制** 再开启。关闭标签页不会停止网页服务。Wi-Fi 地址变化会关闭服务。监控、字幕、定时广播和追踪需分别停止。

普通页面可以截图、录屏和投屏，分享画面前请留意草稿和聊天内容。密钥编辑窗口和主动开启的黑屏常亮窗口会限制截屏。

**HTTP 和 OSC 均为明文。** 网页可读取草稿、已发送文字和骨架，并代表你公开发送。请只在可信网络使用，用完关闭网页控制。网页不会收到原始录音、相机画面或未发布的字幕转写。听写写入共享草稿后，网页也能看到。选择在线模型时，对应服务商会收到语音片段或待翻译文字。MediaPipe Tasks 会向 Google 发送使用和性能统计，详见 [MediaPipe 隐私说明](https://github.com/google-ai-edge/mediapipe#privacy-notice)。

## Quest 监控与广播

**戴着头显控制手机**可直接在 Quest 浏览器使用[网页控制](#网页控制)，无需 ADB。若在 Quest 安装应用，PocketOSC 按二维窗口布局。窗口采用较大的点击区域、简化的透明效果，支持指针和方向键。身体追踪需要一台面向玩家的固定手机，应用在头显上不会调用追踪相机。窗口适配已在手机模拟环境检查，仍需实体头显复验。

**查看头显负载**需要网络 ADB。

1. 在头显开启开发者模式和网络 ADB。如需从 USB 切到 TCP，可用已获授权的电脑运行 `adb -s <设备序列号> tcpip 5555`。应用使用传统 ADB TCP，无线调试的配对码端口不适用。用完请关闭网络调试。
2. 在 **Quest → 设备监控** 填入头显 IPv4 和 TCP 端口，默认 5555。点 **连接头显**，首次在头显内允许调试。ADB 地址与 OSC 目标独立，应用的 ADB 密钥保存在私有非备份目录。
3. 等待两次采样。CPU 根据相邻 `/proc/stat` 计算，空闲时间含 iowait。GPU 使用 KGSL 的 `gpu_busy_percentage`，已用内存按总量减可用量计算。数值反映整台头显的负载，部分固件无法提供全部读数。
4. 在 **Quest → 广播模板** 编辑 `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}` 等模板，按字段替换后的预览检查长度。模板单独保存。直接在聊天页打出的 `{cpu}` 会按原文发送。

连接中断会清空读数、停止监控广播并最多重连三次。恢复后需要手动重启广播。普通文字广播独立运行。监控、广播、字幕和网页控制可在后台继续，允许通知后可从通知栏操作。若锁屏掉线，可在 **Quest → 连接说明和后台设置** 查看电池设置。放宽后台限制会增加耗电。系统终止应用后不会自动恢复广播。

## 模型中心

普通文字、Quest 监控和网页控制无需下载模型。**打字翻译**只需翻译模型，**按住说话转草稿**只需识别模型，**头顶字幕**两者都要。默认在本机处理，安装后无需 API 密钥。识别和翻译可以分别改用[在线服务](#在线服务)。

在 **模型中心 → 语音翻译** 点上方的识别或翻译任务，可定位到正在使用的本机模型。也可在 **运行方式** 选一套组合。**设备推荐**沿用混元 Hy-MT3 1.8B 的标准 Q4。**小内存优先**搭配 SenseVoiceSmall 和压缩率更高的 Q3。下载组合只补缺少的文件，安装后回到这里点 **使用**。

首次使用本机听写、打字翻译或字幕时，手机会列出缺少的文件、本次下载量和所需空间。GGUF 识别与翻译共用约 4.04 MiB 的运行库。QNN 识别的适配器约 132 KiB，另需匹配的高通运行库。应用只读取本机所需的区间，复用已装的库和模型。离线导入可在 **文件明细** 里找到。详见[运行库安装](docs/components.zh-CN.md#按需安装推理库)。

下表的语音与翻译大小仅计算模型文件，追踪为含依赖的首次下载量。实际下载和临时空间以确认页为准。

| 用途 | 本机模型 | 大小约 | 怎么选 |
| --- | --- | ---: | --- |
| 翻译 | Hy-MT3-1.8B · Q4_K_M | 1.26 GiB | 默认，腾讯官方 GGUF，聊天和字幕共用 |
| 翻译 | Hy-MT3-1.8B · Q3_K_M | 907 MiB | 同一模型的社区量化版，节省约 379 MiB，准确度可能下降 |
| 识别 | SenseVoiceSmall · INT8 | 228 MiB | CPU，普通话、粤语、英语、日语、韩语。另需 ONNX Runtime |
| 识别 | Qwen3-ASR-0.6B · Q8_0 | 972 MiB | 多语种 GGUF，含音频投影文件 |
| 识别 | Qwen3-ASR-1.7B · Q8_0 | 2.35 GiB | 多语种 GGUF，优先准确度，含音频投影文件 |
| 识别 | Qwen3-ASR-0.6B · QNN HTP | 920–923 MiB | 骁龙专用预编译模型，另需匹配的运行库 |
| 识别 | Qwen3-ASR-1.7B · QNN HTP | 2.23 GiB | 同样需要匹配芯片和运行库，内存充足时可试用 |
| 追踪 | MediaPipe Full | 18.4 MiB | 建议先用它校准和检查取景 |
| 追踪 | MediaPipe Lite | 15.0 MiB | 负载较低，适合比较帧率和脚部表现 |
| 追踪 | Fit1 · NPU | 165.1 MiB | 需要高通 HTP V79。**仅限非商业使用**，见[许可与声明](app/src/main/assets/FIT1-NOTICES.md) |

### 选择 CPU、GPU 或 NPU

1. 在已选的 **GGUF** 模型卡片上切换 CPU、GPU（Vulkan）或 NPU（Hexagon）。三种方式共用同一档模型文件。首次点 NPU 会提示下载独立扩展，SM8750 约 6.00 MiB。装好后再次点选，内置样例试跑通过才会保存。失败或取消会保留之前的选择。
2. **QNN HTP** 是另一种 NPU 识别方案，使用独立的模型图和运行库，无法复用 GGUF 文件。QNN 可匹配 SM8650、SM8750、SM8850、SM8950 和 SM8975。GGUF 的 Hexagon 选项还覆盖 SM8550。两种方案目前都只在 SM8750 实机验证。天玑等其他平台可用 CPU，并可在支持时试用 Vulkan，暂未接入其专有 NPU。
3. 在 **设置 → 性能测试** 选择任一已就绪的模型，或在模型卡片上点 **测速**。识别、翻译和追踪可单独测试。识别与翻译都已安装时可自由组合。GGUF 可以临时选设备，测速不改日常设置。GPU 可能比 CPU 慢。需要缩短首句等待时，用 **设置 → 模型预热** 提前加载本机模型。

语音和翻译使用合成英文样音和固定样句。追踪使用你选择的本机全身照，图片仅在内存中处理，不上传、不另存。测速不会打开麦克风或相机，不调用在线账号，也不发 OSC。静帧耗时与相机实时帧率有区别。

**语音翻译**、**身体追踪** 和 **运行库** 页签固定在顶部，点按或左右滑动切换，各页保留滚动位置。点卡片底部 **文件明细** 或本地占用量可查文件和可用的来源与许可链接，也能移除闲置项。下载使用 HTTPS，应用核验运行库清单签名、文件长度和 SHA-256。暂停保留进度，取消清除独占的未完成数据。卸载模型后可在 **运行库** 另行清理闲置依赖。

[组件与兼容性](docs/components.zh-CN.md) · [CPU 识别](docs/cpu-asr.zh-CN.md) · [QNN 识别](docs/qnn-asr.zh-CN.md) · [测速方法](docs/offline-benchmark.zh-CN.md)

## 在线服务

在手机 **设置 → 运行方式 → 在线服务账号** 添加账号。支持阿里云百炼（北京、新加坡）、硅基流动、OpenAI、DeepSeek、Moonshot、智谱、Groq、OpenRouter 和兼容的自定义 HTTPS 接口。各平台支持的任务不同。手填模型 ID 或查询目录，保存后返回 **运行方式**，分别为识别和翻译选账号并确认。保存账号本身不会启用在线处理，应用进程重启后两项都恢复本机处理。

**在线识别会上传语音片段，在线翻译会上传待译文字。** 即使使用本机识别，在线翻译服务也能收到转写。实时显示、多语种字幕可能多次计费。取消无法撤回已上传的数据。网页无法读取密钥或调用手机上的在线账号，仍能同步草稿、发原文、停止实时显示和字幕。模型目录可用不保证有推理权限或免费额度。详见[在线服务设置与隐私](docs/online.zh-CN.md)。

## 身体追踪

1. 在 **追踪** 选好模型，点 **打开相机** 并授权。根据可用空间调整站位和机位，让头顶和双脚都入镜，并给抬脚、下蹲留出余量。首次识别时，如果头部被裁掉，MediaPipe 可能找不到人。移动时保持髋、膝和脚可见。空间不足时，可试试广角镜头，或把手机架高、稍向下拍。应用默认优先选择后置超广角。脚部太小时可试试 1×，看不清时可增加照明。
2. 只想预览请选 **不发送 OSC**。输入真实身高（厘米）和点数，点 **开始校准**。面向镜头，站直，双脚略分并平放，保持静止约一秒。轮流抬脚、下蹲，检查骨架及有效追踪点。
3. 停止追踪，选择 VRChat 目标，点 **校准并发送 OSC**。在游戏内按 [VRChat 全身追踪指南](https://docs.vrchat.com/docs/full-body-tracking) 校准角色。更改点数后重做游戏内校准。切换镜头、模型、方向，或移动支架、重置头显空间后需重新校准。
4. 保持应用在手机前台。切到后台或锁屏会关闭相机并停止追踪。需要黑屏常亮时用 **设置 → 屏幕常亮防烧屏**，长按一秒退出。在头显上可打开手机提供的控制网页查看骨架。

3 点追踪腰和双脚，默认 5 点加双膝，6 点再加胸口。头和手仍由头显与手柄追踪。[OSC 追踪点](https://docs.vrchat.com/docs/osc-trackers) 编号 1–6 依次为腰、左脚、右脚、左膝、右膝和胸口。校准后首个有效输出还会发送头部位置和偏航对齐。丢点时暂停该点，丢腰时整帧停发。可用双肩和双髋估算地面，双脚重新入镜后建议再校准。单目深度、遮挡、脚部旋转和多人同框都会影响结果。

## 从源码构建

准备 JDK 21、Android SDK 37.2、Build-Tools 37.0.0、Bash、curl、unzip、sha256sum、Python 3 和 OpenSSL。将 `ANDROID_HOME` 指向 SDK。在仓库根目录运行以下命令。

```sh
bash tools/qnn-probe/fetch.sh
./gradlew :app:assembleDebug
```

准备脚本校验[固定版本的 AAR 与许可](tools/qnn-probe/inputs.sha256)。构建无需模型权重。调试包默认使用 `io.pocketosc.debug`，加 `-PcomponentCheck` 时使用 `io.pocketosc.check`。

普通构建使用[已部署的下载清单](app/engines/inference.txt)，无需自行编译推理库或准备高通 SDK。APK 签名保护下载地址、范围、大小及 SHA-256。若环境里设置过 `QAIRT_SDK_ROOT`，普通构建前先取消该变量。

仅在重编译推理库时另备 NDK r30、CMake 3.22 或更高版本和 Ninja，设置 `ANDROID_NDK_HOME` 并运行 `bash tools/fetch-translation.sh`。可传 `-PlocalEngines` 构建 CPU 版，或按表配置。使用本地构建选项会生成独立 ZIP，默认只供导入。

| 可选功能 | 构建准备 | Gradle 参数 | APK 校验和压缩参数 |
| --- | --- | --- | --- |
| GGUF · Vulkan | `bash tools/fetch-translation.sh --vulkan`，包括 Shaderc 源码 | `-Pvulkan=true` | 无 |
| GGUF · 上游 Hexagon | 使用与 llama.cpp 源码对应的上游清单 | `-PupstreamHexagon=true` | 无 |
| GGUF · 本地 SDK，仅供测试 | 在 x86_64 Linux 上设置 `HEXAGON_SDK_ROOT` 后执行 `bash tools/build-hexagon.sh` | `-Phexagon=true` | `--hexagon` |
| QNN 识别 | 设置 `QAIRT_SDK_ROOT` 指向 QAIRT 2.53.0 SDK | 环境变量自动启用 | `--qnn-asr` |

本地 SDK 模式使用 Qualcomm Hexagon SDK 6.7.0.0 和 Tools 21.0.04，不能与上游模式或 `-PengineBaseUrl` 同用。详见[构建和分发流程](docs/development.zh-CN.md#按需分发)及[高通运行库与分发范围](docs/third-party.zh-CN.md#高通运行库与分发范围)。

要构建签名正式版，在本地配置 `POCKETOSC_RELEASE_KEYSTORE` 和 `POCKETOSC_RELEASE_PASSWORD`。`POCKETOSC_RELEASE_ALIAS` 默认为 `pocketosc`。同一包名的升级需要匹配原签名。`--release` 会用 SDK Build-Tools 和 PATH 中的 `llvm-readelf` 或 `readelf` 检查签名、清单、语言、JNI 和 16 KiB 对齐。未配置签名时，请省略 `--release` 并把文件名替换为 `app-release-unsigned.apk`。

```sh
./gradlew :app:assembleRelease
# 普通构建从公开地址复验并缓存配套 ZIP。本地重编译时跳过这一步。
python3 tools/verify-engine-host.py --save app/build/outputs/apk/release/app-release.apk
python3 tools/verify-apk.py --release app/build/outputs/apk/release/app-release.apk
```

如需更小的直装包，保留签名环境变量，运行 `bash tools/compact-apk.sh`。校验和压缩命令都要按上表追加对应参数。脚本使用 SDK 的 Zopfli 重压缩并重新签名，核对证书、存储方式和每个文件的解压内容后写入 `app/build/outputs/compact/app-release.apk`，保留 Gradle 原包。

本项目的手机 Termux 环境使用真实 Ubuntu chroot 安装依赖、编译和校验，已有会话时复用该会话。Android 目标程序在 Android 上运行。见[开发约定](docs/development.zh-CN.md)、[复验步骤](docs/validation.zh-CN.md#复验)和[原生探针](tools/qnn-probe/README.md)。

## 代码入口

- [Toolbox](app/src/main/kotlin/io/pocketosc/ui/Toolbox.kt) 负责页面和弹窗。[PocketSession](app/src/main/kotlin/io/pocketosc/PocketSession.kt) 统一手机、通知和[网页控制](app/src/main/kotlin/io/pocketosc/web/WebControls.kt)的运行状态。[浏览器界面](app/src/main/assets/web/controller.html) 由手机提供。
- [ChatSession](app/src/main/kotlin/io/pocketosc/chat/ChatSession.kt) 调度消息发送。[OfflineModels](app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) 管理模型选择、预热和释放。[VoiceTranslation](app/src/main/kotlin/io/pocketosc/translation/VoiceTranslation.kt) 管理连续收音、分句翻译和字幕发送。
- [QuestMonitor](app/src/main/kotlin/io/pocketosc/quest/QuestMonitor.kt) 负责采样与重连。[MainActivity](app/src/main/java/io/pocketosc/MainActivity.java) 管理相机与权限。[PoseEngine](app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt)、[PoseSolver](core/src/main/java/io/pocketosc/solve/PoseSolver.java) 和 [TrackerOutput](core/src/main/java/io/pocketosc/osc/TrackerOutput.java) 负责姿态推理、解算与输出。

[追踪架构与选型](docs/tracking-research.zh-CN.md) · [模型来源与许可](docs/third-party.zh-CN.md) · [第三方组件声明](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC 是独立项目，与 VRChat 官方无关联。
