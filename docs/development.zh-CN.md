# PocketOSC 开发约定

[首页](../README.zh-CN.md) · [使用指南](guide.zh-CN.md) · [English build guide](build.md) · [头显兼容性](headsets.zh-CN.md) · [组件管理](components.zh-CN.md) · [验收记录](validation.zh-CN.md)

## 从源码构建

准备 JDK 21、Android SDK 37.2、Build-Tools 37.0.0、Bash、curl、unzip、sha256sum、Python 3 和 OpenSSL。将 `ANDROID_HOME` 指向 SDK。在仓库根目录运行以下命令。

```sh
unset QAIRT_SDK_ROOT
bash tools/qnn-probe/fetch.sh
./gradlew :app:assembleDebug
```

准备脚本校验[固定版本的 AAR 与许可](../tools/qnn-probe/inputs.sha256)。构建无需模型权重。调试包默认使用 `io.pocketosc.debug`，加 `-PcomponentCheck` 时使用 `io.pocketosc.check`。

扩展引擎由[独立仓库](https://github.com/ccc007ccc/PocketOSC-extensions)维护。Gradle 的 `prepareProviders` 在编译前运行 [源码准备脚本](../tools/extension-sources.py)，根据[固定提交及文件 SHA-256](../app/engines/extensions.json)校验并生成 Kotlin 源码。可把同一提交的 `PocketOSC-extensions` 放在主仓旁边。缺少源码或不匹配时，构建从 GitHub 获取固定提交，只取清单中的代码。不会执行下载的构建脚本。

升级引擎时先审查独立仓库的变更并通过协议对照、单测和 Lint。提交并推送引擎源码后，在主仓运行以下命令，核对锁文件差异，再复验新主程序。普通构建无需运行这些维护命令。

```sh
python3 tools/extension-sources.py --pin > app/engines/extensions.json
python3 tools/extension-sources.py --source /nonexistent
```

无线 ADB 使用 [spake2-kt v1.0.2](https://github.com/rhythmcache/spake2-kt/tree/v1.0.2) 和 Maven Central 上的 Conscrypt Android 2.10.0。[仓库配置](../settings.gradle)限制 JitPack 只解析这一项独立 JAR，[Gradle 任务](../app/build.gradle)使用前核对 SHA-256。普通构建不需要在开发机安装 BoringSSL。

普通构建使用[已部署的下载清单](../app/engines/inference.txt)，无需自行编译推理库或准备高通 SDK。APK 签名保护下载地址、范围、大小及 SHA-256。若环境里设置过 `QAIRT_SDK_ROOT`，普通构建前先取消该变量。

仅在重编译推理库时另备 NDK r30、CMake 3.22 或更高版本和 Ninja，设置 `ANDROID_NDK_HOME` 并运行 `bash tools/fetch-translation.sh`。可传 `-PlocalEngines` 构建 CPU 版，或按表配置。使用本地构建选项会生成独立 ZIP，默认只供导入。

| 可选功能 | 构建准备 | Gradle 参数 | APK 校验和压缩参数 |
| --- | --- | --- | --- |
| GGUF · Vulkan | `bash tools/fetch-translation.sh --vulkan`，包括 Shaderc 源码 | `-Pvulkan=true` | 无 |
| GGUF · 上游 Hexagon | 使用与 llama.cpp 源码对应的上游清单 | `-PupstreamHexagon=true` | 无 |
| GGUF · 本地 SDK，仅供测试 | 在 x86_64 Linux 上设置 `HEXAGON_SDK_ROOT` 后执行 `bash tools/build-hexagon.sh` | `-Phexagon=true` | `--hexagon` |
| QNN 识别 | 设置 `QAIRT_SDK_ROOT` 指向 QAIRT 2.53.0 SDK | 环境变量自动启用 | `--qnn-asr` |

本地 SDK 模式使用 Qualcomm Hexagon SDK 6.7.0.0 和 Tools 21.0.04，不能与上游模式或 `-PengineBaseUrl` 同用。详见[构建和分发流程](#按需分发)及[高通运行库与分发范围](third-party.zh-CN.md#高通运行库与分发范围)。

要构建签名正式版，在本地配置 `POCKETOSC_RELEASE_KEYSTORE` 和 `POCKETOSC_RELEASE_PASSWORD`。`POCKETOSC_RELEASE_ALIAS` 默认为 `pocketosc`。同一包名的升级需要匹配原签名。`--release` 会用 SDK Build-Tools 和 PATH 中的 `llvm-readelf` 或 `readelf` 检查签名、清单、语言、JNI 和 16 KiB 对齐。未配置签名时，请省略 `--release` 并把文件名替换为 `app-release-unsigned.apk`。

```sh
./gradlew :app:assembleRelease
# 普通构建从公开地址复验并缓存配套 ZIP。本地重编译时跳过这一步。
python3 tools/verify-engine-host.py --save app/build/outputs/apk/release/app-release.apk
python3 tools/verify-apk.py --release app/build/outputs/apk/release/app-release.apk
```

如需更小的直装包，保留签名环境变量，运行 `bash tools/compact-apk.sh`。校验和压缩命令都要按上表追加对应参数。脚本使用 SDK 的 Zopfli 重压缩并重新签名，核对证书、存储方式和每个文件的解压内容后写入 `app/build/outputs/compact/app-release.apk`，保留 Gradle 原包。

## 工程目录

| 位置 | 职责 |
| --- | --- |
| `core/src` | 姿态数据、解算、OSC 编解码及 JVM 单测 |
| `extension-protocol/src` | 应用私有工作进程与局域网提供方共用的纯 JVM 协议常量和编解码 |
| `app/src/main/{java,kotlin}/io/pocketosc` | 手机会话、硬件、网络、模型和界面 |
| `app/src/main/cpp` | GGUF 文字翻译和识别、可选 Vulkan 与 Hexagon 支持、QNN 识别适配器 |
| `app/src/main/aidl/io/pocketosc/translation` | GPU 和 NPU 私有进程的模型会话接口 |
| `app/src/main/assets/web` | 可离线使用的网页控制端 |
| `app/src/test`、`app/src/androidTest` | JVM 测试、Android 隔离包实机检查 |
| `tools`、`docs` | 依赖准备和复验脚本、架构与使用说明 |
| `examples` | 可直接导入的词典数据包与局域网 TCP 服务端示例 |
| `.local` | 本地依赖缓存、临时回放和验收输出，Git 忽略 |

签名信息通过环境变量传入。`local.properties`、签名文件、真实设备数据、回放和下载缓存留在版本库外。

## 架构与数据流

```mermaid
flowchart TD
    A[手机与头显二维窗口] --> S[PocketSession]
    B[浏览器] --> R[RemotePanel / WebControls]
    R --> S
    B -->|HTTPS| BC[WebMicrophone / BrowserAudio]
    BC --> V
    V --> MG[MicGate / CaptionConnection]
    MG -->|OSCQuery MuteSelf| G
    R --> WS[WebServices]
    WS --> M
    WS --> HR
    WS --> XW[WebExtensions / WebBenchmarks]
    XW --> D
    R --> W[WebModels]
    W --> L
    R --> J[WebQuest]
    J --> Q
    N[通知栏] --> S
    S --> C[ChatSession]
    S --> V[VoiceDictation / VoiceTranslation]
    V --> M[ModelRouting]
    C --> M
    M --> O[OnlineModels]
    M --> L[OfflineModels]
    M --> E[ExtensionRouting / ExtensionHost]
    E -->|Messenger| EX[应用内扩展工作进程]
    E -->|TCP| LAN[局域网扩展服务]
    M --> H[ModelClient]
    H -->|TLS 1.3| I[另一台设备的 ModelSharing]
    I --> X[对方选定的离线识别和翻译]
    L --> F[ComponentRepository]
    S --> D[ComponentLibrary / ComponentQueue]
    D --> F
    S --> Q[QuestMonitor]
    Q --> ADB[AdbSetup / AdbStream]
    S --> HR[HeartMonitor]
    HR --> BLE[BluetoothHeartRadio]
    HR --> C
    Q --> C
    V --> C
    C --> G[VRChat OSC]
    A --> T[MainActivity / CameraController]
    T --> P[PoseEngine]
    P --> F
    P --> K[PoseSolver / TrackerOutput]
    K --> G
    T --> HF[HolisticEngine]
    HF --> F
    HF --> HS[HolisticSession]
    HF --> GLR[GlrEngine / GlrRuntime]
    GLR --> FD[FaceDetail]
    HS --> FO[FaceSolver / FaceCalibration / FaceOutput]
    FD --> FO
    FO --> G
```

| 场景 | 状态归属与职责 | 复验入口 |
| --- | --- | --- |
| 手机、网页和通知栏 | [PocketSession](../app/src/main/kotlin/io/pocketosc/PocketSession.kt) 在主线程协调目标、资源占用和授权。[Toolbox](../app/src/main/kotlin/io/pocketosc/ui/Toolbox.kt) 负责页面和弹窗，[WebControls](../app/src/main/kotlin/io/pocketosc/web/WebControls.kt) 分发浏览器请求。[WebModels](../app/src/main/kotlin/io/pocketosc/web/WebModels.kt) 核对模型授权、依赖和选择，[WebQuest](../app/src/main/kotlin/io/pocketosc/web/WebQuest.kt) 管理网页查找与连接。常规状态接口不含未发送的语音识别结果 | [网页回环](validation.zh-CN.md#网页) |
| 聊天与字幕 | [ChatSession](../app/src/main/kotlin/io/pocketosc/chat/ChatSession.kt) 串行发送并协调阅读时间。[VoiceTranslation](../app/src/main/kotlin/io/pocketosc/translation/VoiceTranslation.kt) 处理持续收音和分句。按住说话走独立的 [VoiceDictation](../app/src/main/kotlin/io/pocketosc/translation/VoiceDictation.kt) | [聊天、布局和识别](validation.zh-CN.md#聊天布局和识别) |
| 扩展中心 | [ExtensionHost](../app/src/main/kotlin/io/pocketosc/extensions/ExtensionHost.kt) 管理已验证的数据包、按需发现和请求客户端。[ExtensionInstallations](../app/src/main/kotlin/io/pocketosc/extensions/ExtensionInstallations.kt) 串行恢复与提交安装状态，[ExtensionWorker](../app/src/main/kotlin/io/pocketosc/extensions/ExtensionWorker.kt) 在应用私有进程执行推理。[ExtensionIndexRepository](../app/src/main/kotlin/io/pocketosc/extensions/ExtensionIndex.kt) 管理独立目录和条件缓存。引擎实现在[独立扩展工程](https://github.com/ccc007ccc/PocketOSC-extensions) | [扩展中心](validation.zh-CN.md#扩展中心) |
| 局域网模型 | [ModelSharing](../app/src/main/kotlin/io/pocketosc/sharing/ModelSharing.kt) 管理发现、直连和前台服务状态。[ModelChannel](../app/src/main/kotlin/io/pocketosc/sharing/ModelChannel.kt) 负责收发结果、取消和保活。共享期间，同一子网内的客户端可访问指定的本机适配器 | [局域网模型复验](validation.zh-CN.md#局域网模型复验) |
| 模型与下载 | [ModelRouting](../app/src/main/kotlin/io/pocketosc/online/ModelRouting.kt) 分开选择识别和翻译。[OfflineModels](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) 管理设备、预热和释放。下载前端共享清单，[ComponentQueue](../app/src/main/kotlin/io/pocketosc/components/ComponentQueue.kt) 串行更新状态，存储和校验在 IO 线程执行 | [轻量安装](validation.zh-CN.md#轻量安装和检查更新) |
| 监控与追踪 | [QuestMonitor](../app/src/main/kotlin/io/pocketosc/quest/QuestMonitor.kt) 采集 Android 设备负载。[HeartMonitor](../app/src/main/kotlin/io/pocketosc/heart/HeartMonitor.kt) 独立管理标准蓝牙心率服务。两者按模板字段分别决定是否可以发送。[MainActivity](../app/src/main/java/io/pocketosc/MainActivity.java) 管理相机权限与生命周期。[PoseEngine](../app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt) 输出关键点，由 [PoseSolver](../core/src/main/java/io/pocketosc/solve/PoseSolver.java) 解算，[TrackerOutput](../core/src/main/java/io/pocketosc/osc/TrackerOutput.java) 编码。面捕用 [HolisticEngine](../app/src/main/kotlin/io/pocketosc/pose/HolisticEngine.kt) 提取同帧信号，由 [FaceSolver](../core/src/main/java/io/pocketosc/solve/FaceSolver.java) 解算，[FaceOutput](../core/src/main/java/io/pocketosc/osc/FaceOutput.java) 按勾选分组发送 | [公开回放](validation.zh-CN.md#公开样片) |
| 版本检查 | [ReleaseWatcher](../app/src/main/kotlin/io/pocketosc/updates/ReleaseWatcher.kt) 在会话中共享一次自动检查结果，设置页也可手动重试。[ReleaseCheck](../app/src/main/kotlin/io/pocketosc/updates/ReleaseCheck.kt) 和在线推理共用[有长度限制的 JSON 读取器](../app/src/main/kotlin/io/pocketosc/network/JsonResponse.kt)，各自处理响应字段和错误。GitHub 请求不带账号或凭据 | [版本比较与限流](../app/src/test/kotlin/io/pocketosc/updates/ReleaseCheckTest.kt) |

## 代码边界

- 包名、命名空间用 `io.pocketosc`，包路径与源码目录一致。应用私有 JNI 库以 `libpocketosc_` 开头。改动 JNI 接口时同步核对 Kotlin 声明、C++ 导出、R8 规则和打包检查。
- `core` 只放 JVM 可独立测试的位姿数据、解算与 OSC 编码。Android 权限、相机和服务由 `app` 接入。按功能放置业务代码和对应测试。`PocketSession` 协调手机、通知与网页，发送和推理共用会话规则。
- 视图放在 `ui` 的对应功能目录。页面横滑让标题与选中块跟随同一分页进度，直接拖动导航才触发镜片形变。玻璃控件的采样层应独立于控件自身。保留低版本系统、减少透明效果和[头显窗口](headsets.zh-CN.md)路径。
- [网页收音](../app/src/main/kotlin/io/pocketosc/web/WebMicrophone.kt)要求应用端单独授权和浏览器用户操作。控制与语音共用首个连接地址，局域网语音只走 HTTPS，另允许同机回环。浏览器通过 [AudioWorklet](../app/src/main/assets/web/controller-pcm.js) 生成 16 kHz 单声道 PCM16LE。每帧 20 毫秒，按帧序号依次确认。队列溢出、缺帧或超时即停止，绝不重传。两端共用 [MicGate](../app/src/main/kotlin/io/pocketosc/translation/MicGate.kt)。跟随游戏开麦时，每两帧发送一包。每次开麦分配新编号，关麦后浏览器改发静音帧。主机只处理两次有效开麦读数间、编号匹配的音频。正常静音结束当前分句，保留已确认的识别、翻译和发送任务。状态失效或用户停止时让旧任务失效。语音输入和字幕共用原有识别、翻译、发送和资源锁。未确认文字仅返回听写标签页。公开字幕必须确认模型、目标和语言配置，关闭会话后清空授权。
- [蓝牙心率](../app/src/main/kotlin/io/pocketosc/heart/BluetoothHeartRadio.kt)只在点击查找后按服务 UUID 180D 扫描，点选后订阅 2A37 通知。旧连接回调、无接触和过期读数都不能触发广播。不持久化心率历史、蓝牙地址或自动重连。在本次安全连接授权后，网页可以请求主机扫描和连接。只返回经过处理的显示名、临时选择编号和状态，不传硬件地址。
- 网页资源集中于 `app/src/main/assets/web`。增减资源时同步 `RemotePanel` 和 APK 清单。手机与网页的语言选项保持一致，文案和格式参数覆盖所有语言。
- OSC、ADB 与局域网模型共用[局域网地址检查](../app/src/main/kotlin/io/pocketosc/network/LocalEndpoint.kt)、[网络选择](../app/src/main/kotlin/io/pocketosc/network/LanRoute.kt)和[服务发现](../app/src/main/kotlin/io/pocketosc/network/LanDiscovery.kt)，分别保存目标。[AdbSetup](../app/src/main/kotlin/io/pocketosc/quest/AdbSetup.kt)仅在本机弹窗内配对，临时端口和六位码不落盘。[AdbStream](../app/src/main/kotlin/io/pocketosc/quest/AdbStream.kt)只打开固定的只读采样流，已确认的加密端点拒绝降级。断线时清除读数并停止依赖设备负载的广播。
- [ADB 采样命令](../app/src/main/kotlin/io/pocketosc/quest/TelemetryCommand.kt)只使用固定只读路径，按普通权限读取 KGSL 百分比或忙碌时间比值。两者均无效且目标设备提供 `su` 时，每条采样流至多启动一次独立的 GPU 读取进程。通过 Android mksh 管道传送固定采样信号，等待授权时继续更新 CPU 和内存。权限丢失、超时或读不到数据后不复用上次的百分比。未从网络、网页或用户配置接收命令和文件路径。
- Android 无线调试在配对和连接时分别生成临时自签名证书。[AdbTls](../app/src/main/kotlin/io/pocketosc/quest/AdbTls.kt)只在单个 ADB 套接字上校验单张证书的有效期、签发者和自签名。若证书限制用途，必须允许数字签名和 TLS 服务端认证。遇到不支持的关键扩展时拒绝握手。[AOSP 的 ADB 证书](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/crypto/x509_generator.cpp)没有共用的受信任 CA，因此只给私有的 `DeviceCertificate` 标注 `CustomX509TrustManager` Lint 例外。配对码验证本次配对，后续由目标设备核准客户端公钥。服务名、地址和临时证书本身都不能证明目标身份，只在可信网络使用。不要将该证书策略用于 HTTPS、在线服务或组件下载。
- [局域网模型](guide.zh-CN.md#局域网模型)在选定的 Wi-Fi 或以太网私有 IPv4 上绑定动态 TCP 端口，使用 `_pocketosc-ml._tcp.` 发现。同一子网内可手输地址。[ModelTls](../app/src/main/kotlin/io/pocketosc/sharing/ModelTls.kt) 使用 TLS 1.3，双方验证临时证书及密钥持有证明。自动发现时检查所选 DNS-SD 记录的 `tls-sha256` 与连接证书一致，失效记录不能直接转到另一台设备。手输地址在没有广播记录时仅绑定本次连接的证书。发现广播无法证明设备归属，只有在可信网络上才应开启共享。协议 v2 不与 0.6.5 的 v1 混连。
- [模型协议](../app/src/main/kotlin/io/pocketosc/sharing/ModelProtocol.kt)限定 16 kHz 单声道 PCM16LE、UTF-8 文本、目标语言和请求编号。最多四条连接，每条最多两项在途任务。只向对应的本地引擎提交请求。连接绑定到所选网络和会话，断开后停止相关录音和发送，旧选择保持不可用，禁止跨连接复用或自动切换到付费服务。[WebSharing](../app/src/main/kotlin/io/pocketosc/web/WebSharing.kt) 在安全连接和共享授权下提供发现、直连、启动共享和断开。关闭网页控制或撤销授权时只释放网页建立的连接。
- [扩展中心](extensions.zh-CN.md)的任务选择经 `ModelRouting.current` 解析。识别和翻译分别使用唯一的生效渠道，扩展中断时保留选择。聊天、字幕、预热和网页授权均按这一结果判断。只有最终识别结果可交给翻译或公开发送。主程序锁定引擎实现，扩展包按引擎声明配置，`extension-protocol` 只保存公共协议。修改消息或编解码时同步核对示例与扩展仓库中的协议快照。
- 独立局域网扩展使用 `_pocketosc-ext._tcp.` 和明文 TCP，按用户选择的服务及实例 ID 匹配。它和上面的模型共享服务分别发现、连接、取消和停止。索引只收录验证后的正式包，校验工具、Schema 和模板变更需要与[正式索引](https://github.com/ccc007ccc/PocketOSC-extension-index)一起复验。
- [在线账号](online.zh-CN.md)由手机管理，分别保存用户确认的语音和文字服务选择。重启时核对账号和任务是否可用，只恢复选择。录音、聊天翻译和实时发送仍需在本次会话中由用户开启。[WebServices](../app/src/main/kotlin/io/pocketosc/web/WebServices.kt) 在 HTTPS 或双端回环上核验在线和局域网授权。选择服务和首次传输数据分别确认，文字、语音和字幕绑定任务、服务版本与相关设置。账号、服务、授权或会话变化后不能沿用旧确认。网页不能改账号、读取密钥或启动应用端麦克风。网络适配测试应使用合成请求及模拟服务，检查异常信息、日志和网页状态不含凭据或服务商返回的原始错误。
- [WebExtensions](../app/src/main/kotlin/io/pocketosc/web/WebExtensions.kt) 只列出应用已配置的目录，复核索引、安装状态和临时选择后复用应用的安装逻辑。[WebRemoval](../app/src/main/kotlin/io/pocketosc/web/WebRemoval.kt) 在引擎卸载后再次核对授权。[WebBenchmarks](../app/src/main/kotlin/io/pocketosc/web/WebBenchmarks.kt) 与应用共用离线测速流程。浏览器上传选中的测速照片使用独立的 `/benchmark-photo` 路径，限安全连接、单次测试选择、JPEG 和 1.5 MiB。原始上传缓冲区在请求结束时清空，任务副本在完成或取消后清空。
- [全身追踪](guide.zh-CN.md#身体追踪)与[面捕](face-tracking.zh-CN.md)共用相机、目标和时效检查。全身模式用 `TrackerSelection` 保持固定 OSC 编号，0 个预设点表示读取单独的自定义配置，空掩码无效。面捕按镜头持有 Holistic 或 GLR 与 Holistic 的组合租约。正视校准仅留在内存，关闭或切换镜头时释放。相机、局部脸部轮廓、手部坐标及全部控制参数不能进入网页状态。网页只读取简化骨架、检测指示、处理器选择与指定的预览值。修改映射时复验 [OSC 测试](../core/src/test/java/io/pocketosc/osc/FaceOutputTest.java)和公开样片。
- [FaceDevices](../app/src/main/kotlin/io/pocketosc/pose/FaceDevices.kt) 保存 Holistic 和 GLR 各自的处理器选择，默认 GPU。[HolisticSession](../app/src/main/kotlin/io/pocketosc/pose/HolisticSession.kt)直接加载指定的 CPU 或 GPU。[GlrRuntime](../app/src/main/kotlin/io/pocketosc/pose/GlrRuntime.kt)按选择创建一个 LiteRT 或 QNN 会话。仅增强模式且 GLR 选择 NPU 时额外申请 QNN 租约。QNN 禁用 CPU 后备执行。手机和网页共用选择与锁定逻辑，下载运行库后保持原选择。修改处理器设置时核对保存恢复、错误提示、过期请求拒绝及回环收包。
- [GlrGraph](../app/src/main/kotlin/io/pocketosc/pose/GlrGraph.kt)按已固定摘要的 GLR Small 原件结构在内存中转换推理图，使用指定算子序号、输出及归一化方式。只对已验证的文件调用。变更模型必须重新检查输入布局、采样点、数值一致性及运行库兼容性。GLR 裁剪与 Holistic 共用当前未镜像画面，`MPImage` 保持到取样结束。切换模型和镜头后不得复用旧的脸部数据。
- 模型与可选运行库由组件中心按需获取、验证、租用和释放。变更版本时核对来源、许可证、摘要和依赖，更新签名清单与测试。合成测速样音的内容固定，设备录音、照片、视频、模型文件、外部 SDK 和构建产物不得入库。
- [公开回放](validation.zh-CN.md#公开样片)只放在 `.local` 和隔离包的私有目录。不得将个人素材、截帧、原始转写或可识别个人的测试输出放入 Git、APK 或运行库 ZIP。文档中的两张界面预览使用隔离包的模拟数据，更新前逐张检查内容。
- Git 忽略规则不影响 Android 的资源收集。工程检查、`:app:checkMediaInputs` 和 [APK 校验](../tools/verify-apk.py)共用[媒体扩展名清单](../tools/media-extensions.txt)。增补格式时同步更新 `.gitignore`。构建前检查应用和核心库的资源目录，唯一允许的样音按长度和摘要核对。正式包校验还会用 AAPT2 将压缩后的图片文件名映射回资源名，核对仅保留 AppCompat 控件图片。

## 可选原生后端

完成[基础构建准备](#从源码构建)后，普通 Gradle 构建仅把[已部署的清单](../app/engines/inference.txt)复制为 `assets/inference.txt`。它声明 GGUF CPU、可选 Vulkan、可选上游 Hexagon 和 QNN 语音识别支持，无需编译原生库。默认运行设备仍是 CPU。

### 按需分发

当前适配器托管在 [engines-b13726-1](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)，仅用于组件下载。适配器和应用有独立的版本号。检查更新只看最新正式版。

普通构建用下列命令复验公开源。脚本以无账号的普通客户端身份核对 ZIP 全包摘要、两个 HTTP 206 区间、从各区间中途续传的内容和解压摘要。`--save` 仅在检查通过后把原件缓存到 `app/build/outputs/engines/`，供 APK 校验和重压缩复用。

```sh
python3 tools/verify-engine-host.py --save app/build/outputs/apk/debug/app-debug.apk
python3 tools/verify-apk.py app/build/outputs/apk/debug/app-debug.apk
```

**需要改动 JNI 时**，先用 `bash tools/fetch-translation.sh` 准备源码，另行配置 NDK r30、CMake 和 Ninja。传 `-PlocalEngines`、任一原生构建选项、`-PengineBaseUrl` 或设置 `QAIRT_SDK_ROOT` 会切换到[源码构建](../app/translation.gradle)。每次构建传入同样的选项。`:app:packageInference` 调用 [engine_pack.py](../tools/engine_pack.py) 生成 `app/build/outputs/engines/PocketOSC-engine-…-arm64.zip` 和 `app/build/generated/inference-assets/inference.txt`。索引固定文件名、版本、长度、偏移和压缩前后的 SHA-256。切换参数前另存仍需保留的产物。

- 本地开发默认使用文件导入，索引首行的来源为 `-`。把配套 ZIP 交给设备即可。不要在测试时将下载目录中的同名文件直接当作已安装组件。
- 已完成[许可核对](third-party.zh-CN.md#高通运行库与分发范围)的构建可设置 `-PengineBaseUrl`，取值为无凭据、查询串和片段的 HTTPS 目录。公开模式检查本地 CMake 配置、链接图、共享库依赖和路径，拒绝混用本地 Hexagon SDK。ZIP 末尾附带第三方声明、Apache 2.0 许可与 QNN-ASR 署名，不作为运行库区间下载。
- `verify-apk.py` 默认从输出目录查找索引指定的 ZIP，也可用 `--engine-pack` 指定副本。预置清单按已发布整包及各段摘要复核，本机构建用同次编译的库逐项比对。构建与校验均不会上传文件。

### 更换在线版本

1. 为每个版本选定新标签，保留旧地址。从已固定的源码编译，只有需要重新构建 QNN 适配器时才准备已获许可的 QAIRT 头文件。下例的 `ENGINE_BASE_URL` 应指向新标签。

   ```sh
   bash tools/fetch-translation.sh --vulkan
   ./gradlew -Pvulkan=true -PupstreamHexagon=true -PengineBaseUrl="$ENGINE_BASE_URL" :app:packageInference
   ```

2. 复核唯一 ZIP 中的两个 ARM64 适配器与三份声明。向单独的预发布条目上传该文件，保持应用正式版的 latest 标记。勿上传本地 SDK、DSP 文件、用户数据或模型。校验服务器公布的 SHA-256。
3. 将本次生成的索引更新到 `app/engines/inference.txt`，运行 `python3 tools/verify-engine-host.py --save`。取消 `QAIRT_SDK_ROOT` 后用普通参数重建 APK。用[隔离包](validation.zh-CN.md#轻量安装和检查更新)复验首次安装、复用、取消和推理。
4. 若变更 llama.cpp 提交，先确认上游 Android Snapdragon 构建与源码提交一致。用 [hexagon-ranges.py](../tools/hexagon-ranges.py) 对照完整的上游 tar.gz 和每个候选区间。更新版本和区块后可用 `--write` 重建 `app/src/main/assets/hexagon.txt`。保留压缩和解压双摘要并在真机验证，不把上游二进制转存到自己的发布页。

### Vulkan

运行 `bash tools/fetch-translation.sh --vulkan` 取得固定版本的 llama.cpp、Vulkan-Headers、Shaderc、glslang、SPIRV-Tools 和 SPIRV-Headers。构建时添加 `-Pvulkan=true`。[Vulkan.cmake](../app/src/main/cpp/Vulkan.cmake) 校验本地源码，手机运行时由系统提供 Vulkan 驱动。验证设备需支持 Vulkan 1.2 和 SPIR-V 1.5。

### Hexagon

普通构建使用[上游下载清单](../app/src/main/assets/hexagon.txt)。源码构建加 `-PupstreamHexagon=true` 可启用同一方案，适配器只调用匹配的 ggml 后端接口。下列步骤仅用于内部评估本地的 [Hexagon 构建](../app/src/main/cpp/Hexagon.cmake)，需要 x86_64 Linux 主机上的 Qualcomm Hexagon SDK 6.7.0.0 和 Tools 21.0.04。

1. 在已获 SDK 使用授权的 x86_64 Linux 构建环境中，将 `HEXAGON_SDK_ROOT` 指向 SDK 根目录。本项目使用 DECK 时，这一步和 DSP 编译都在该机的 `dev` 容器内执行。
2. 在同版本仓库根目录运行 `bash tools/fetch-translation.sh`，再运行 `bash tools/build-hexagon.sh`。[脚本](../tools/build-hexagon.sh)会核对归档摘要，生成 V73、V75、V79、V81、V85 的 DSP 程序、QAIC 接口和本地编译所需头文件。可通过前两个位置参数分别指定 llama.cpp 归档和输出目录。
3. 如果在另一个有权使用这些输入的环境中构建 Android 应用，请把生成目录下的 `include`、`interface`、`lib` 放到该环境仓库的 `.local/translation/hexagon/`。Android 依赖及工具链仍由该主机自行准备。不要将整个 SDK、头文件、接口或二进制产物提交到仓库。
4. 构建时加 `-Phexagon=true`。[打包脚本](../tools/engine_pack.py)检查 ELF 和路径信息，将五个 DSP 程序作为独立条目加入运行库 ZIP。校验和重压缩时加 `--hexagon`，保留同一构建的本地 DSP 文件，以便逐项比对解压内容。

**本地 SDK 构建仅供内部评估。** `-Phexagon=true` 与 `-PupstreamHexagon=true`、在线地址互斥。详见[许可核查结果](third-party.zh-CN.md#高通运行库与分发范围)。

### QNN 识别

普通构建已固定 QNN 适配器。要重编译，将 `QAIRT_SDK_ROOT` 指向有权使用的 Qualcomm QAIRT 2.53.0 SDK，其中应有 `include/QNN/QnnInterface.h`。Gradle 检测到该变量时编译 [QNN 适配器](../app/src/main/cpp/qnn_asr/README.md)。高通运行库与匹配的模型图仍由手机从原始来源取得。校验本地 QNN 构建时加 `--qnn-asr`。

### 同时启用三项

在 Android 构建环境完成以上准备，配置正式签名后，可以用下列命令构建自用测试包。

```sh
./gradlew -Pvulkan=true -Phexagon=true :app:assembleRelease
python3 tools/verify-apk.py --release --qnn-asr --hexagon app/build/outputs/apk/release/app-release.apk
bash tools/compact-apk.sh --qnn-asr --hexagon
```

[GGUF 加速服务](../app/src/main/kotlin/io/pocketosc/translation/AcceleratorService.kt)通过非导出的 `:gpu` 和 `:htp` 进程隔离驱动。主进程负责组件占用和模型选择。改动设备枚举或加载路径时，检查 [JNI 的权重设备验证](../app/src/main/cpp/translation.cpp)和[固定样例试运行](../app/src/main/kotlin/io/pocketosc/translation/AcceleratorCheck.kt)。失败或取消后应仍能使用原配置，重新进入时只恢复已通过验证的选择。

## 提交前检查

在 Git 工作区根目录运行与改动相关的检查。结构检查只需要 Git 和 Python 3，运行库检查需要先准备固定版本的 AAR。复验条件和命令见[验收记录](validation.zh-CN.md#复验)。

```sh
python3 tools/check-project.py
python3 tools/runtime-catalog.py
./gradlew :core:test :extension-protocol:test :app:testDebugUnitTest :app:lintDebug
git diff --check
```

涉及网页时用 Chromium 验证回环服务。涉及交互时检查明暗主题、窄窗、软键盘、触控和方向键。使用 `-PcomponentCheck` 的隔离包，默认采用本机 OSC 回环、合成音频和公开回放。单独记录实体头显、真人收音、相机与真实游戏接收的实测范围。交付前检查正式签名、包名、四语资源、原生库和安装包内容。

## 应用发布

1. 同步 [versionName 和 versionCode](../app/build.gradle)。应用标签用 `v主版本.次版本.修订号`。普通版本使用仓库里的适配器索引。仅在 JNI 或运行库变化时按[按需分发](#按需分发)另发对应文件。
2. 用干净工作树复验普通构建。运行上面的检查、`:app:lintRelease` 和[签名构建](#从源码构建)。核实正式包为 `io.pocketosc`，用 `apksigner verify --print-certs` 比对预期的签名证书。运行 `bash tools/compact-apk.sh` 后用直装版完成安装检查。
3. 在新的空目录把通过校验的 APK 命名为 `PocketOSC.apk`，运行 `sha256sum PocketOSC.apk > SHA256SUMS`。将这两个文件放入对应提交的 GitHub Release 草稿。核对待公开的 Git 历史和附件中没有本地配置、测试回放、模型或签名材料。
4. 说明按 `## 简体中文`、`## English`、`## 日本語`、`## 한국어` 分节。应用按界面语言显示相应小节的前四条，最多 240 个 UTF-16 单元。缺少该语言时优先使用英文。把首次安装方法和影响使用的变化放在各节开头。
5. 从草稿下载附件，运行 `sha256sum -c SHA256SUMS`，比对原包和证书。正式发布后核对 latest、标签提交与公开附件。在[隔离包](validation.zh-CN.md#轻量安装和检查更新)运行 `-e releaseCheck yes`，同版本应报告 `update_current`。开发机可使用已登录的 GitHub CLI，移动端查询始终不携带开发者凭据。
