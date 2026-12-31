# PocketOSC 验收记录

[使用指南](../README.zh-CN.md) · [组件管理](components.zh-CN.md) · [离线测速](offline-benchmark.zh-CN.md) · [复验步骤](#复验)

## v0.7.1 再发布复验（版本码 27）

2027 年 1 月 1 日，在 OnePlus PJZ110（Android 16）上使用隔离包和私有显示屏。在线推理使用模拟 HTTPS，语音来自合成 PCM。OSC 仅发往本机。未使用付费账号、真人语音、实体 PICO、实体 Quest 或 VRChat 游戏会话。

- 核心库 33 项、协议 3 项、应用 525 项 JVM 测试全部通过，无跳过。Debug 和 Release Lint 均无报告。工程结构、网页脚本语法及运行库清单通过。构建工具仍提示 ARM64 AAPT2 覆盖为实验选项和 Gradle 的弃用警告。
- 同名 0.7.1 的版本码从 26 升至 27。Android 包管理器核对两份正式 APK 的签名一致，没有新增权限，字幕服务未导出并声明为麦克风前台服务。重压缩前后 440 个条目的解压内容和存储方式一致。检查了四语、原生接口、16 KiB 对齐、公开运行库整包下载、两个 HTTP 206 范围及续传摘要。
- [在线听写和字幕对照](#聊天布局和识别)覆盖 15 组配置，另以相同的百炼账号模拟 PICO 和 Quest。两条入口的正常识别和英译中请求地址、模型、音频及翻译正文一致。表单比较忽略随机的分隔符。每轮两个入口各收到一条中文 OSC 消息。字幕先送一个短音，百炼模拟返回已知的 HTTP 400 空音或时长错误，其他平台模拟空转写。下一段正常语音仍能发送。
- 模拟 PICO 的应用窗口退出后，同一次字幕会话继续运行。注入系统静音标记并播放非零音频，无新增请求和 OSC 消息。解除静音后再延迟三次采样才报告原输入设备，原收音会话只处理恢复后的新语音。检查了通知、网页状态、静音期间释放 CPU 唤醒锁、恢复后重新申请和通知停止后的清理。模拟 Quest 在窗口退出后也收到字幕，没有申请这把锁。
- 隔离包首次准备 QNN 时缺少 ONNX Runtime，按清单补齐依赖后，普通窗口和模拟 PICO 后台分别用 Qwen3-ASR 1.7B QNN 与 Hy-MT3 1.8B Q4 CPU 翻译两句内置样音。模拟 PICO 在第一句之前关闭窗口，第二句在第 13 秒开始，恢复窗口后仍为同一会话。第三句中途停止，随后 5 秒没有发出尾句。无有效游戏开麦状态时也没有发送。
- 用相同模型另做 31 分钟后台测试。模拟 PICO 的同一收音会话共读取 91,544 个合成帧。首句和第 1,860,083 毫秒开始的第二句均收到预期中文，两句之间没有重复发送。超过唤醒锁的初始 30 分钟后仍持锁，停止后释放。该检查验证了前台服务、模型与发送，不涉及实体麦克风的并发分配。
- 模拟 PICO 和 Quest 均检查了首次提示、系统设置跳转目标、窄窗口、指针和方向键。手机通过字幕网络路由、在线账号、强制停止后恢复模型选择和网页授权检查。网页状态的字段白名单已加入系统静音布尔值，未发布转写和音量仍不外传。
- 手机布局检查第一次未读到配对弹窗控件，未改动代码或断言，原样复跑通过。Chromium 通过 14 组网页控制、5 组服务与模型及 10 组浏览器语音检查。隔离包从公开目录安装 Vosk，用合成英语验证了听写、字幕和局域网回环。
- 使用应用的 JSON 解析器和请求生成器在本地回放 OpenRouter 公开目录。397 个聊天模型、39 个转写模型的 ID 和路径均符合预期，含 29 个以 `~` 开头的别名。未筛选的 489 个条目中排除了 92 个异步批处理模型。以上为本次目录快照，未提交真实推理请求。
- 独立扩展仓库的协议、引擎及 Android 提供方共 34 项测试和两套 Lint 通过。百度短语音用模拟响应检查过短、音质差、空结果和其他错误。主仓按固定提交和摘要复核了 15 个源码文件。

## v0.7.1 百炼字幕复验（版本码 26）

2027 年 1 月 1 日，在 OnePlus PJZ110 的私有测试窗口运行[听写和字幕对照](#聊天布局和识别)。使用合成音频、临时账号、模拟百炼响应和本机 UDP 回环。

- 基于 `v0.7.0` 的隔离包仅加入测试入口并将提示音增益设为零。选择 `qwen3-asr-flash` 和 `qwen-mt-flash`，手动听写的 1320 毫秒片段成功译成中文并发送。自动字幕先切出 380 毫秒片段，模拟服务返回 HTTP 400 和 `InvalidFile.AudioLengthError`，字幕立即停止并提示检查模型 ID 和接口类型。
- 修复后分别用 `qwen3-asr-flash` 和 `qwen-audio-3.1-asr-flash` 检查兼容接口和原生接口。模拟短音错误后都继续处理下一段 1320 毫秒的完整语音。每轮正常识别和翻译的请求路径及正文分别与手动一致，回环收到两条中文消息。时长来自本次合成输入，不代表服务商的时长限制。
- 手机检查了在线账号、重启后恢复模型选择和网页授权。Chromium 以模拟服务验证网页听写、翻译、实时显示和连续字幕。未在 PICO、真实百炼账号或 VRChat 玩家会话上验证。

## v0.7.0 发布验收

2026 年 12 月 31 日，版本码 25。OnePlus PJZ110（Android 16）和 Quest 3（API 34）使用隔离包、私有窗口和合成语音。

- 手机和头显都通过网页服务授权与路由检查，头显通过紧凑窗口检查。手机布局首次检查未读到配对弹窗控件，原样复跑通过。常用语增加回归检查，在聊天页清空再换一个 OSC 目标，首次点击即由新端口收到原文，草稿和修订号保持不变。
- Chromium 通过 14 组[网页回环](#网页)和 10 组[浏览器语音检查](#浏览器语音)。覆盖独立保存主题、减少透明效果、语言切换、320 像素窄窗、键盘和触控。手机测试应用没有录音权限。
- 通过 Android NSD 发现同一设备发布的模拟 OSCQuery 服务。静音、状态未知期间均未发出新字幕。静音前的最后一句在关麦后经 Vosk 和 Hy-MT3 Q4 输出英文原文和中文译文。一次重开麦后的新语音未匹配预期英文词组，增加收包记录后连续两次复验通过。
- 通过 9 组[网页服务与模型检查](#网页服务与模型检查)。实际下载并移除 SenseVoice、从正式目录安装微信输入法离线扩展及语言包，验证停用、启用、移除、撤权、过期确认和任务取消。以 QNN 1.7B 和 Hy-MT3 Q4 CPU 完成四轮组合测速。用公开样片的 720 × 1280 照片运行 Fit1，返回 17 个关节。在线服务使用模拟响应，蓝牙设备和 82 bpm 为测试输入。
- 在同一手机的两个独立会话验证 TLS 模型连接、网页选择和实际翻译。另在录制用隔离包上以 Quest 3 为客户端、手机为共享端，经网页控制接口连接，选用 Qwen3-ASR 1.7B QNN 和 Hy-MT3 1.8B Q4 Hexagon。头显注入合成语音、Chromium 经转发的 HTTPS 连接传入同一句语音，两次均在头显 UDP 回环收到中英双语。撤销网页权限后连接断开。
- 未用真实在线账号、实体心率设备、真人语音、Quest 浏览器或 VRChat 玩家会话验证。回环只检查 PocketOSC 的输出。未将模型测速结果作为游戏帧率或实际字幕延迟。

## v0.6.9 发布验收

2026 年 12 月 31 日，版本码 24。使用 OnePlus PJZ110（Android 16）的隔离应用和私有测试窗口检查监控、心率与网页语音。

- 核心库 33 项、扩展协议 3 项、应用 495 项 JVM 测试全部通过，无跳过。Debug 和 Release 的 Android Lint 均无报告。工程结构、运行库清单、网页脚本语法、未签名 Release APK 内容校验通过。构建工具仍提示 ARM64 AAPT2 覆盖为实验选项，以及 Android Gradle 插件调用的 `Configuration.setVisible` 将在 Gradle 11 移除。
- 手机通过布局、模拟头显紧凑窗口、网页授权与模型选择、字幕网络路由测试。检查了未连接状态、心率模板、网页麦克风开关、证书指纹显示和关闭服务后清空授权。网络路由测试使用手机本机地址收包，手填和自动发现路径均通过。
- [GPU 采样](#无线-adb)在隔离包内通过 9 种模拟情况，覆盖 0%、100%、忙碌时间比值、无 `su`、拒绝授权、无有效读数、延迟授权并补全型号、中途断开和响应超时。等待授权时其他采样继续。网页验证了 0%、53% 和不可读三种状态，读数失效后不保留旧数值。
- 在 PJZ110 上直接运行 Android 采样脚本，普通应用身份读取 KGSL 两个占用率节点均被拒绝，已授权的 `su` 会话读到 Adreno830v2 和连续变化的占用率。直接可读时通过替身函数确认未调用 `su`。另用 ADB 回环对端验证应用配对、分段接收、重连和重建会话。本机无线 ADB 未建立连接，未对实体远端设备完成 ADB 到 `su` 的全流程测试。
- [心率检查](../app/src/androidTest/kotlin/io/pocketosc/HeartChecks.kt)用模拟传感器读数驱动实际广播会话，UDP 回环收到 76、80、98 bpm。仅心率模板无需连接 ADB 设备。验证了无接触、断线、旧连接回调、6 秒无新读数时停止相关广播，以及普通文字广播独立运行。
- Chromium 通过 14 组网页控制回环检查，覆盖四语、明暗主题、320 像素窄窗、模板、目标选择、实时显示、分页和离线中译英。[浏览器语音](#浏览器语音)另通过 9 组检查。16、44.1 和 48 kHz 输入均生成预期的 16 kHz 单声道 PCM16LE 帧，浏览器输出保持静音。
- 隔离应用未获录音权限。临时 Chromium 核对 HTTPS 证书后用固定英文样音模拟麦克风。Vosk 英语听写插入网页选区，未同步草稿或发出 OSC。开启公开字幕后经 Vosk 识别、Hy-MT3 Q4 英译中，UDP 回环收到包含原文和译文的 `/chatbox/input`。测试还覆盖拒绝权限、授权时取消、其他标签页无法取得听写、断音超时、目标变化后重新确认、切后台的两种选择及快速停止。
- 未用实体心率设备、头显浏览器、真人录音或 VRChat 实测。回环检查不能确认其他浏览器对本机自签名证书的支持，也不能保证切入游戏后浏览器仍能取得麦克风和持续在后台运行。

## v0.6.8 发布验收

2026 年 12 月 30 日，版本码 23。使用 OnePlus PJZ110（Android 16）和 Quest 3（Android 14）的 `io.pocketosc.check` 隔离应用与私有测试窗口。扩展现在都在同一应用内管理，最初的[独立 APK 审查](extension-audit.zh-CN.md)仅作历史记录。当前范围见[开发计划](extensions.zh-CN.md#android-交付状态)。

- [v0.6.8 直装包](https://github.com/ccc007ccc/PocketOSC/releases/download/v0.6.8/PocketOSC.apk) 为 5,494,121 字节，SHA-256 为 `783c21fad43eaa85cae0148716e0c3bab65ea6aa4b6f8fe440768cc30b8c7a12`。签名证书与 0.6.5、0.6.7 一致，SHA-256 为 `525eb334c04870ec80c93edde1781cf6e56f79688fb38d1dd667d74a4e8fd814`。重压缩前后 436 项解压内容和存储方式一致。APK 清单、四语资源、原生接口和 16 KiB 对齐检查通过。公开运行库整包、两段 HTTP 206 下载和续传内容的摘要均匹配。
- 使用直装包覆盖升级手机上的 0.6.7 和 Quest 3 上的 0.6.5，两端读回的安装包摘要均与发布文件一致。应用 ID、首次安装时间和原有权限记录不变。新增的普通权限 `CHANGE_WIFI_MULTICAST_STATE` 由系统授予，供 Android 12L 及以下设备在发现局域网扩展期间接收 Wi-Fi 组播。手机上的 4 个偏好文件摘要、`no_backup` 下 45 个文件的标识、大小和修改时间均保持一致。Quest 正式版冷启动成功，未启动共享或收音。
- Chromium 与隔离应用通过 14 组网页回环检查，含四语窄屏、操作授权、撤销、分页与真实 Hy-MT3 Q4 中译英。与签名构建同时运行时，浏览器曾在 22 秒内未收到中译英结果。未改动超时限制，单独复跑本机翻译和完整网页流程均通过。
- 核心库 33 项、协议 3 项、应用 486 项 JVM 测试通过。独立扩展工程的引擎 5 项、协议 3 项、Android 提供方 24 项测试通过。主程序和提供方的 Debug、Release Lint 均无问题。主程序锁定[扩展引擎源码](https://github.com/ccc007ccc/PocketOSC-extensions/tree/74f0f337edfa8e2a704dc1524bed5444a75cbbfb)中的 15 个文件。构建工具仍提示本机 ARM64 AAPT2 覆盖为实验选项，以及 Android Gradle 插件调用的 `Configuration.setVisible` 将在 Gradle 11 移除。
- [正式索引](https://github.com/ccc007ccc/PocketOSC-extension-index/blob/ee442c944deff3de68dd3ae8308f9a409e9972fd/channels/stable.json)与模板各通过 12 项测试，覆盖提交说明中可直接导入的词典。[GitHub Actions](https://github.com/ccc007ccc/PocketOSC-extension-index/actions/runs/52678052487)联网校验通过。手机实际读到微信输入法和 Vosk 两个 1.0.0 正式包，第二次刷新根文件和三个频道发出 4 个条件请求。本机代理将 GitHub 域名解析到保留地址，本地索引脚本按规则拒绝访问。另用固定 HTTPS 地址验证包内容和摘要，未放宽公开地址检查。
- 私有窗口从目录点击安装、选用和删除通过。确认安装不会改写原有任务选择，删除清理模型、文件和关联选择。常规与浅窗口覆盖明暗主题、筛选、局域网标签、已安装页和更新红点。词典导入检查覆盖取消、拒绝旧 APK、升级保留停用状态、拒绝降级和旧会话、并发翻译、重启恢复与删除。网页无权调用扩展。
- 两个离线扩展分别从正式目录安装运行库和模型。切换网络期间 Vosk 曾下载失败，重试成功。目录和小文件遇到暂时性读取异常最多重试一次，已进入模型归档接收阶段不自动重新下载，账号与付费请求不因该策略重放。导入损坏的 Vosk 普通话模型时原英语选择和版本不变，随后切到普通话、切回英语并删除普通话模型通过。
- 微信输入法普通话与 Vosk 英语使用合成语音，分别检查本机私有进程、听写、字幕及同机 TCP 回环。定稿与听写文字一致。临时预览未进入翻译，每段只触发一次模拟翻译。Wi-Fi 可用时，两款均经 DNS-SD 发现并通过同机局域网地址识别，检查前台通知、共享期间禁止删除和停止时断开。提前加载合入后，恢复 Wi-Fi 并对两款扩展重新验证了共享。
- 比较微信离线的权重预处理和 ONNX Runtime 序列化方式后，Android 上没有稳定收益。保留原始模型和无权重计算图。改为明确选用、收音和共享时按需加载。打开应用恢复已有选择时不启动推理。
- 百度智能云短语音和 DeepL 使用本地文件导入，验证空账号拒绝、测试账号保存和替换、清空及删除时移除 Keystore 别名，接口响应使用模拟数据。未使用付费账号，正式索引不收录这两项。未找到可接入 Android 的同款豆包离线引擎，未交付桌面工作进程。
- Quest 3 从公开目录一键安装、选用和删除通过。常规横屏与 411 × 190 dp 浅窗口复验了明暗主题、筛选、局域网、已安装页面和更新红点。浅窗口的自动化检查改用滚动容器实际可见范围。词典导入、停用、升级、重启与删除通过。手机和 Quest 实测首次后台提示、合成指针和方向键、紧凑编辑器和窄窗弹窗。Quest 的应用详情请求明确指定 Android 设置后，可解析至 `com.android.settings/.applications.InstalledAppDetails`。未更改正式应用或系统的权限设置。
- 双机使用同一 Wi-Fi。手机在后台共享，Quest 3 未安装语音模型，通过 DNS-SD 发现服务并自行连接。两端测试窗口均关闭后，Quest 送出合成音频，本机 OSC 回环收到字幕。Vosk 英语用测试词典翻译为中文，微信普通话保留同语种原文。每次收到一条字幕，随后 2.5 秒内没有重复发送。停止共享后，在途请求报断开，头显停止收音和扫描，保留原选择。初次测试发现空闲期间断开未停止收音和扫描，修正后两款均通过。
- 仅以短时合成语音检查流程，未验证真人麦克风、游戏接收、长时间后台运行、真实付费账号或 PICO 实机。8 kHz 普通话合成源重采样后出现错字，换用直接合成的 16 kHz 样音后手机和头显两条路径均通过原有关键词检查。以下结果不能代表日常识别准确率。

下表为双机测试中单次识别请求的测量值，单位为毫秒。手机预先加载模型，Quest 按实时节奏发送音频。发现时间单独计算，预览和定稿从送音开始计时，未包含后续分句、翻译或 OSC 等待。

| 手机识别器 | Quest 发现 | 首条预览 | 预览条数 | 送音时长 | 定稿 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 微信输入法普通话 | 155 | 827 | 6 | 3,441 | 3,572 |
| Vosk 英语 | 407 | 992 | 8 | 3,065 | 3,129 |

以下为同一手机的单次样例，单位为毫秒。冷启动直接送入语音。提前加载用例先选用扩展并等待加载完成，再送入同一段语音。各列从对应步骤开始计时，实际等待受设备负载影响。

| 识别器 | 冷启动首条预览 | 提前加载耗时 | 加载后首条预览 | 加载后从送音到定稿 | 送音时长 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 微信输入法普通话 | 3,167 | 3,932 | 811 | 3,592 | 3,474 |
| Vosk 英语 | 1,066 | 1,500 | 979 | 3,123 | 3,052 |

高负载下，微信离线曾在 3.35 秒合成样音结束前没有给出临时预览，定稿仍正确。提前加载可把准备时间移到开始说话之前，刚选好就说话仍要等模型加载。对比时未改变音频节奏或放宽预览断言。

## v0.6.7 发布验收

2026 年 12 月 29 日，版本码 22。正式版发布页为 [v0.6.7](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.6.7)。

- 直装包 `PocketOSC.apk` 为 5,276,911 字节，SHA-256 为 `38f41e357cd09899450b6a272a9166dd44db64e19da7e0060055d97d5199bbba`。签名证书与 v0.6.6 一致，SHA-256 为 `525eb334c04870ec80c93edde1781cf6e56f79688fb38d1dd667d74a4e8fd814`。重压缩前后 434 项内容及存储方式一致，APK 签名、四语资源、JNI 和 16 KiB 对齐检查通过。
- 核心库 33 项、应用 417 项 JVM 测试通过，无失败或跳过。Debug、Release Lint 均无报告，工程结构检查通过。公开推理运行库完整下载、两个区间及续传内容的压缩和解压摘要复验通过。
- 首次打开时显示一次可跳过的后台运行说明，跳过或打开设置都会保存状态。OnePlus PJZ110 Android 16 隔离包的私有窗口用例检查了普通手机通用说明、模拟 Quest 的专属步骤、关闭后状态保持，以及 Quest Android 应用设置跳转目标。没有在实体 Quest 或 PICO 上验证电池设置操作，也未改变设备的电池策略或麦克风权限。
- 后台服务沿用用户启动后显示前台通知、停止后不自动重启的设计。未发现应用启动时恢复录音、广播或模型共享的路径。Android 官方说明前台服务用于需要用户可见通知的持续任务，系统仍按服务类型和启动条件约束运行，见[前台服务说明](https://developer.android.com/develop/background-work/services/fgs)。

## v0.6.6 发布验收

2026 年 12 月 29 日，版本码 21。正式包沿用 v0.6.5 的签名证书。覆盖范围如下。

- 450 项 JVM 测试通过，Debug 和 Release 的 Android Lint 均无问题。设置通知聚合、已确认更新状态与暂时性错误处理均已覆盖。已检查工程结构、运行库清单、Release APK 内容、四语资源和原生库。保留 ARM64、最低 API 28、目标 API 37、标准桌面入口和可调整大小的 1024 × 640 dp 初始窗口。正式版启动时自动检查更新，Debug 版保留手动检查。
- [PICO 兼容性](headsets.zh-CN.md)仅按文档、APK 清单和源码判断。设备策略单测覆盖 PICO、Quest、VR 界面模式及普通手机。没有 PICO 实机或崩溃栈，无法认定闪退根因或确认已修复。
- 在 Quest 3（Android 14）只读查询跳转目标。默认的应用详情操作由 `com.oculus.vrshell` 优先处理，指定 `com.android.settings` 后匹配已导出的 `.applications.InstalledAppDetails`。系统中文资源为「应用的电池用量」和「无限制」。未在实体头显上点击入口或变更权限。手机隔离包的模拟 Quest 窗口、指针、方向键、设置意图参数与回退检查通过。
- OnePlus PJZ110 的独立测试会话通过[局域网模型复验](#局域网模型复验)的 `empty` 检查。自动发现后直接连接、拒绝失效证书记录、手输地址重连、两个客户端并发模拟推理、心跳和停止共享断线均通过。最近三次从选择到连接分别为 323、267 和 188 毫秒，包含首次建连、调度与状态轮询。该数据来自同一手机的 Wi-Fi 接口回环，不能据此推算加密开销或跨设备字幕时延。未使用真实麦克风、游戏或本机推理模型。
- 已移除测试包。此版本的模型共享协议需要两端使用新版，0.6.5 及更早版本不能与本版本互连。

## v0.6.5 发布验收

2026 年 12 月 29 日，在 OnePlus PJZ110（Android 16）和 Quest 3（Android 14）之间通过同一 Wi-Fi 实测。两端均从 0.6.4 版本码 17 覆盖升级至 0.6.5 版本码 19。正式包名为 `io.pocketosc`。

- [PocketOSC.apk](https://github.com/ccc007ccc/PocketOSC/releases/download/v0.6.5/PocketOSC.apk) 共 5,268,719 字节，SHA-256 为 `2317a35d9c42c8f5333d18f653b4541fc13160c040453234d6b0cefac103c1a7`。与 0.6.4 同签名。重压缩前后 434 项内容及存储方式一致，四语资源、JNI 和 16 KiB 对齐通过。
- 分别读回两端的已安装 APK，摘要都与发布文件一致。升级前后，手机原有 40 个组件文件的大小、时间和 inode 清单，设置文件的摘要及两端的权限记录都保持一致。测试包和测试副本已移除。
- 443 项 JVM 测试和 14 组 Chromium 网页检查通过。Debug 和 Release 的 Android Lint 均无问题。复测了共享端退到后台、模拟头显窗口、在线服务和网页权限。

以下联测使用版本码 19 的隔离包和私有测试显示屏。手机加载 Qwen3-ASR 1.7B QNN 与 Hy-MT3 1.8B Q4，头显测试包未安装模型。

- 头显通过局域网自动发现手机。在两端对照本次连接的六位数字，匹配后选择识别和翻译。测试仅允许两个指定的隔离实例连接。使用合成语音与固定文本，首次识别和翻译两项合计 1,843 毫秒。这是一次样例检查，不代表日常字幕延迟。
- 先关闭手机测试窗口，再在头显启用合成输入并关闭窗口。两端转入后台后，头显本机的 OSC 回环收到预期中文字幕。保持连接跨过心跳周期，再次翻译成功。主动断开后字幕停止，头显没有启动本地推理。
- 测试使用独立安装包和离线模型副本。未调用真实麦克风、真实游戏或在线账号。没有修改正式版的授权或开启持续共享。
- 公开运行库完整 ZIP 和内置清单匹配。两项运行库分别验证了 HTTP 206、从中间续传、压缩段和解压内容的 SHA-256。首次 Python 请求遇到响应截断，改用 curl 获得完整响应后通过全部校验。

## 0.6.5-preview.1 局域网模型

2026 年 12 月 29 日在 OnePlus PJZ110、Android 16 上使用隔离包复验。版本码 18，未替换已发布的 0.6.4。操作步骤见[局域网模型复验](#局域网模型复验)。

- 核心库 33 项、应用 410 项 JVM 测试全部通过。Debug、Release 两份 Android Lint 均无问题。工程结构、语言资源、运行库清单和网页 14 组回环通过。Gradle 仍提示本机 ARM64 AAPT2 覆盖为实验选项，弃用调用 `Configuration.setVisible` 来自 Android Gradle 插件的 `BasePlugin.createAndroidJdkImageConfiguration`。
- 空白安装从 320 dp 私有窗口的字幕页进入，自动注册与发现成功。单端拒绝后两端退出确认，重连后使用模拟引擎同时服务两个独立客户端，其中一个断开后另一个仍可使用。检查网页无权发起共享任务、断线后旧授权不能复用。
- 真实 Qwen3-ASR 1.7B QNN 和 Hy-MT3 1.8B Q4 在同一手机的独立会话间运行。分别关闭共享端、接收端窗口，确认前台服务通知、保活、合成语音英译中和后台字幕 OSC 回环。完成听写、连续字幕、在线服务与网页权限、模拟头显、浅窗和常规布局回归。
- 未连接实体头显，未使用真实麦克风或游戏。手机本机接口回环无法反映两台设备之间的无线时延、头显后台录音限制或持续运行的温升。

## v0.6.4 发布验收

2026 年 12 月 29 日，在 OnePlus PJZ110 的 Android 16 隔离包和私有测试显示屏上复验。正式包为 `io.pocketosc`。[发布页](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.6.4)提供 `PocketOSC.apk` 和 `SHA256SUMS`。

### 版本码 17

- 版本名仍为 0.6.4。应用内更新按版本名比较，已安装版本码 16 的用户需要手动下载覆盖。
- [v0.6.4 标签](https://github.com/ccc007ccc/PocketOSC/tree/v0.6.4)指向 `78e0afa`。直装包为 5,231,855 字节，SHA-256 为 `71c2d09b1b375cec49b0262fedd86ba71059adb7e77ae5409fc3896233da5ec7`，签名与首版一致。四语资源、JNI 和 16 KiB 对齐通过，重压缩前后 434 个条目的内容及存储方式相同。
- 在草稿和公开下载页回读 APK 与校验文件，均与本地一致。最新版本下载链接返回同一份 APK，隔离包检查更新返回 `update_current`。未覆盖安装手机或头显上的正式版。
- [ADB 证书校验](development.zh-CN.md#代码边界)增加用途和关键扩展检查。仅在私有 ADB 校验器上标注 Lint 例外。Debug、Release Lint 均无错误或警告。核心库 33 项、应用 402 项 JVM 测试通过。
- 手机隔离包连接 [BoringSSL 回环对端](#无线-adb)，分别拒绝了只允许客户端认证、只允许密钥加密、带未知关键扩展的三张证书。用不同的配对和连接证书验证了错误模拟码、正常配对、断线重连及重建会话。未连接实体头显。

### 首次发布（版本码 16）

- 从清理后的项目构建，核心库 33 项、应用 402 项 JVM 测试全部通过，无跳过项。工程结构、资源、本地链接、运行库清单签名、区间和解压摘要通过。Debug、Release Lint 各有 0 个错误和 1 条 `CustomX509TrustManager` 警告，涉及 [ADB 临时自签名证书](development.zh-CN.md#代码边界)。此连接仅适用于可信局域网。
- 正式直装包为 5,227,759 字节，SHA-256 为 `5f70fc8309bf7fdf9dea6ef956d90eeee9fb8b3c22b79149534260aa2e0ebdd8`。签名证书与 v0.6.3 一致，包名、四语资源、图像、原生库、JNI 和 16 KiB 对齐通过。重压缩前后 434 个条目的内容和存储方式相同。
- 首次发布对应[提交 `aa940f9`](https://github.com/ccc007ccc/PocketOSC/commit/aa940f91e9e98d57b5f2927528f4c8bc0dfd06fe)。从草稿和正式发布页分别下载 APK 与校验文件，均与本地文件逐字节一致。GitHub 最新正式版与隔离包一致，手机检查更新返回 `update_current`。这次未覆盖安装手机和头显上的正式版。
- 继续使用原版适配器 ZIP。Python 下载检查遇到响应长度异常，改用 curl 通过 HTTPS 复验整包、两个适配器区间和断点续传。四次区间请求均返回 206，压缩内容和解压后的摘要均与直装包索引一致。
- [在线选择恢复](#在线选择恢复)通过。强停后恢复了分别确认的两个服务，未启动收音、发送或付费请求。更改其中一个账号只撤销对应任务的选择。模拟服务、网页授权、VPN 下手填和模拟发现的 OSC 回环均通过。
- [无线 ADB](#无线-adb)在独立 BoringSSL 回环对端通过取消、错误模拟码、前导零、密钥一致性、分片、断线重连和重建会话测试。传统 TCP 授权、拒绝加密降级、服务名和地址匹配另用内存数据验证。本轮没有连接实体头显或真实 adbd。
- 修正布局检查在窗口切换时过早读取焦点的问题后，连续两轮普通布局通过。另测极矮窗口、横屏、模拟 Quest 窗口、手势、明暗主题、配对和密钥编辑的截屏保护、翻译设置、手动翻译、长消息分页、模拟语音发送及未安装 NPU 扩展时取消下载确认。
- 在隔离包补齐 QNN V79 依赖的 ONNX Runtime 后，QNN 听写和连续字幕均通过两轮合成音频测试。最后一轮听写覆盖五种手势，长按约 19 秒，连续字幕两句分别用时约 7.06 秒和 4.79 秒。开麦状态未知时暂停识别，网页显示等待并拒绝运行中修改开关。未使用真实麦克风、相机、游戏或付费账号。
- [Chromium 与手机端回环](#网页)通过 14 组检查，覆盖四语窄屏、游戏开麦状态、预热模型选择、配对隐私、头显地址冲突、权限撤销和离线中译英。

## v0.6.3 发布验收

2026 年 12 月 28 日至 29 日，在 OnePlus PJZ110 和 Quest 3 上复验。两台设备均覆盖安装了同一份 `io.pocketosc` 正式包，版本码 15。[发布页](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.6.3)提供 `PocketOSC.apk` 和 `SHA256SUMS`。

### 在线故障与字幕

- 两台设备的隔离包都使用合成音频和模拟响应。首次识别返回 HTTP 504，重试成功。翻译连续三次返回 HTTP 503，跳过这一句后，下一句正常译出一次，收音保持开启。另以静音音轨验证 160 毫秒提示音完整播放。未调用真实付费账号，未测试佩戴头显时的听感。
- 手机开启 VPN 时，手动发送、手填目标字幕、模拟发现目标字幕各在本机收到一次。手机和 Quest 分别只读查询游戏麦克风状态，最终一轮各取得 40/40 个有效读数，各观察到一次状态变化。Quest 的手填本机地址检查曾因 OSCQuery 无响应失败，游戏重新公布可用端口后通过。未向游戏发送测试消息，未验证其他玩家可见性。
- 手机使用 QNN 和合成样音测试离线连续字幕。首轮第二句超出 12 秒时限被跳过，随后两轮均收到两句，最后一轮从开始播放到收到字幕分别用时 8.54 秒和 4.81 秒。手动停止后无残留发送，开启跟随后状态未知时暂停识别。

### 构建与安装

- 核心库 33 项和应用 387 项 JVM 测试通过，无跳过项。Debug、Release Lint 均无报告。Chromium 与手机隔离包通过 13 组回环检查，包括四语窄屏、控制授权和离线中译英。另测手机横屏、极矮窗口、模拟 Quest 窗口和长按听写。
- 直装版 3,933,264 字节，压缩前后 432 个条目的内容和存储方式一致。复验四语资源、原生库、16 KiB 对齐及公开运行库的分段下载和续传。两台设备的新旧签名匹配，安装后的 APK 与直装版 SHA-256 均为 `ce6cb9e964c7dff79f259e637127ff30fa41bcf11cc8e5e2648a927a3e1c2031`。
- 两台设备首次安装时间和系统授权不变，Quest 实机以 1280 × 800 横向窗口启动。手机覆盖安装后、首次启动前，40 份组件文件和 4 份偏好文件的摘要均与升级前一致。启动后主偏好文件摘要发生变化，组件和在线账号文件摘要仍一致。

## 0.6.2 发布后的本机字幕复验

2026 年 12 月 28 日，在 OnePlus PJZ110 上复验。此次本地签名包沿用版本码 14，没有替换发布页的 APK。

- VPN 开启且系统拒绝单独绑定 Wi-Fi 时，手动消息、手填目标字幕和模拟自动发现目标字幕均在本机收到一次。原有发送故障修复后，用户已在游戏中确认恢复正常。
- 在用户运行的 VRChat 上只读采样约 6 分钟，1,438 次读取均成功，观察到 6 次状态变化。隔离包用应用内自动发现和 OSCQuery 两次抽查，分别取得 40/40 和 39/40 个有效读数。检测有延迟，短于轮询间隔的变化可能漏检。
- 400 项 JVM 测试全部通过，Debug 与 Release Lint 均无报告。用模拟 OSCQuery 服务和带标记的合成音频检查静音、开麦、状态丢失、恢复和关麦尾句。本机 UDP 只收到已确认的字幕。真机隔离包用合成样音、QNN 识别和本机翻译验证默认连续字幕、手动停止和开启跟随后无状态时暂停。未把合成字幕送到真实游戏，也未验证其他玩家可见性。
- 私有窗口检查覆盖开关默认值、保存、运行中锁定、确认提示、横屏和窄窗。Chromium 回环 13 组检查和手机端均通过。四语网页可显示跟随设置，无法修改开关，网页状态中没有游戏麦克风的实时读数。
- 签名与已安装版本匹配，重压缩前后 432 个条目的内容、存储方式一致。覆盖安装后比对 APK 摘要、40 份组件文件、4 份偏好和权限，均符合预期。

## v0.6.2 发布验收

2026 年 12 月 28 日，OnePlus PJZ110，Android 16、SM8750、Adreno 830、Hexagon V79。[发布页](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.6.2)提供 `PocketOSC.apk` 与 `SHA256SUMS`。测试数据来自隔离包内的合成输入和下方列出的公开样片。未使用私人录音、相机或真实游戏。

### 打包与安装

- 包名 `io.pocketosc`，版本码 14。签名直装版 3,916,880 字节（3.74 MiB），比 Gradle 输出减少 139,924 字节。432 个条目的存储方式和解压内容逐一相同。SHA-256 为 `bcc123975566202866bc1fed41e13637eb56ec5cb5606871f67e57d744375748`。
- 从 Git 导出的源代码可按[构建指南](development.zh-CN.md#从源码构建)准备依赖并构建调试包，无需本地原生源码或模型权重。核心库 33 项和应用 356 项 JVM 测试通过，无跳过项。Debug、Release Lint 无报告。工程目录、文档章节、网页资源和语言一致性检查通过。
- 复验正式包签名、四语资源、原生符号、16 KiB 对齐、媒体清单及运行库索引。正式包在开发手机覆盖安装成功。冷启动后比对安装包摘要、3 份偏好文件、40 份组件文件及系统授权状态，均符合预期。Android 报告此次冷启动耗时 302 毫秒，组件在后台继续校验。

### 下载与推理

- 空白安装可以手动发送，不载入可选推理库。两份适配器的公开 ZIP、HTTP 206 分段和断点续传校验通过。手机首次安装两个适配器共读取 4,371,178 个压缩字节，另选 NPU 扩展读取 6,295,861 字节。重复操作的新增下载量均为 0。备用 ZIP 导入覆盖取消、损坏文件与正常安装。
- 核对手机确认页、网页撤权及缺失依赖。拒绝过期和错误进度。共享依赖失败后终止无人需要的传输，其他独立任务继续。清空进度后按新的缺失量确认。另测单项测速、取消与重试、NPU 扩展提示、设备试跑与切回 CPU。
- 下表用内置英文样本及 Hy-MT3 1.8B Q4 翻译，单位为毫秒。首轮含模型加载，后面是三轮中位数。组合测试从提交完整样音计至得到译文，不计收音、分句及游戏显示。各次测试时 Android 热状态为 2，结果受温度、缓存和系统负载影响。

| 测试 | 首轮 | 后三轮中位数 |
| --- | ---: | ---: |
| 仅翻译 · CPU | 3,601 | 1,204 |
| 仅翻译 · Vulkan GPU | 10,006 | 2,601 |
| 仅翻译 · Hexagon NPU | 4,666 | 282 |
| Qwen3-ASR 1.7B QNN → Hexagon 翻译 | 12,823 | 924 |
| Qwen3-ASR 1.7B GGUF Hexagon → Hexagon 翻译 | 12,801 | 1,008 |

### 界面与实际链路

- 手机和模拟 Quest 窗口检查了明暗主题、简化效果、横滑和底栏拖动、聊天输入卡片、定时广播和模型中心。实际触摸序列验证了从追踪进入后，切到语音翻译、滚动、快速切回追踪和运行库的操作。模拟 230 × 142 dp 窗口时，输入区右侧的设备选择按钮仍完整可点，确认框可滚动查看正文及操作区。
- 手动文字在本机 UDP 回环按两页、每页 3 秒、两轮发送，首末包相隔 9.029 秒。合成输入持续按住约 21 秒，识别出 219 个 UTF-16 单元并收到 4 个实时包。检查了振动事件、无障碍操作的显式确认和取消、松手写入草稿。连续字幕检查覆盖两句发出、静音不重复，以及第三句中途手动停止后无残留发送。
- 复用 [TensorFlow.js 公开深蹲视频](#公开深蹲样片)，Full、Lite 和 Fit1 均在 65 帧上得到 65 帧完整六点。本机收齐 OSC 的 P50 分别为 26.2、19.4 和 33.1 毫秒。旋转、遮挡、静帧抖动及选图测速检查通过。
- Chromium 连入手机隔离包时，未安装模型通过 12 组检查，已安装模型通过 13 组。覆盖四语和 320 像素窄窗、键盘与触摸、草稿冲突、下载授权与撤销、断线重连和轮播中断。后者还通过实际离线中译英回环。
- 线路选择和账号操作使用合成请求及模拟响应，另对照服务商文档和 OpenRouter 的公开目录。实际服务商鉴权、实体头显、真实麦克风、其他芯片及游戏端可见性仍需[分项复验](#仍需实机验收)。

## v0.6.1 按需下载

2026 年 12 月 28 日在 OnePlus PJZ110（Android 16、SM8750、Adreno 830、Hexagon V79）验证。配套运行库已发布到 [engines-b13726-1](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)，不参与 APK 更新比较。应用正式签名包仅本机安装，GitHub 最新正式版仍为 v0.3.0。

| 内容 | 字节 | 验证结果 |
| --- | ---: | --- |
| 压缩后 APK | 3,908,688 | 3.73 MiB，原签名，版本号 13，四语，压缩前后 432 项内容与存储方式一致 |
| [公开适配器包](../app/engines/inference.txt) | 4,384,653 | 仅两个 ARM64 适配器和三份声明或许可，无厂商运行库、模型或本地 SDK 文件 |
| GGUF 适配器 | 4,236,049 | 仅取所需区间，独立加载 CPU、Vulkan 并翻译 |
| QNN 识别适配器 | 135,129 | 从 PocketOSC 获取，厂商运行库从官方 Maven AAR 获取 |
| [可选 V79 扩展](../app/src/main/assets/hexagon.txt) | 6,295,861 | 直接取自 llama.cpp b13726，下载不改变已安装的 GGUF 文件 |

- APK SHA-256 为 `2745081d94b840e340c84c0cebb8fe7d7dba0de9b7a4103543d47a1aea8ab674`。正式包覆盖安装后冷启动成功。为保留当前设备已有功能，先将隔离包联网取得的五个只读运行库文件按新修订放入正式包，分别核对长度、摘要、属主和 SELinux 标签。原有 35 份组件文件、3 份偏好与授权状态在启动前后保持一致。
- 公开 ZIP 的 SHA-256 为 `a613b3ed2b8f597412c529447f54d143acb78bf3163afbeba543c754ee953fb6`。GitHub 返回的摘要、整包下载和 APK 内索引一致。两个区间和从区间中途继续下载均返回 HTTP 206，压缩与解压摘要一致。独立网络复验出现过超时，重试成功。
- 隔离包首次安装两个适配器实际读取 4,371,178 个压缩字节。用真实归档的前 64 KiB 模拟 GGUF 下载中断后，手机只补齐 4,170,513 字节，并成功加载。再次加载两个适配器及已就绪的 V79 扩展时，新增下载均为 0。备用 ZIP 导入覆盖取消、损坏与正确文件。按完整 Snapdragon 归档校验了 V73、V75、V79、V81、V85 的全部七段文件。只有 V79 完成实机推理。
- 空白安装可打字回环发送，打开语音、翻译、字幕和追踪准备页及取消不会拉取模型。手机从已有 Q4 权重的状态只补 GGUF 运行库，保留输入草稿。已有 QNN 图时单独补齐识别适配器和上游依赖。QNN 许可三页均可离线查看，翻页、缩放和返回下载确认正常。
- 模型中心和独立测速能提示并取消 NPU 扩展下载。装好后检查了取消试跑、重新选择、跨页切换和回到 CPU。使用固定英文合成样音及 Hy-MT3 Q4，后三轮中位数为 QNN 1.7B 识别加 GGUF NPU 翻译 972 毫秒、GGUF 1.7B 识别加 GGUF NPU 翻译 1,025 毫秒。单独 NPU 翻译中位 275 毫秒。测试时系统报告热状态 2。以上数值仅代表这台手机和此样例。
- 374 项 JVM 测试、Debug 与 Release Lint、依赖目录及签名、JNI 导出、APK 图像与隐私清单、16 KiB 段对齐检查通过。两个上游 ARM64 库的 LOAD 段也为 16 KiB 对齐。打包脚本拒绝为本地 SDK 模式配置公开下载。隔离包验证了已装模型独立测速、窄窗主题、网页授权与更新检查。Chromium 回环覆盖四语、320 像素布局、模型下载确认、授权撤回、离线翻译、草稿与分页中断。未使用真实游戏、私人素材、现场录音或在线服务密钥。

## v0.6.0 轻量版

2026 年 12 月 28 日在 OnePlus PJZ110（Android 16、骁龙 8 Elite、SM8750、Adreno 830）复验。本次构建供本机验证，APK 和配套 ZIP 没有发布到 GitHub。

### 安装和组件

| 产物 | 字节数 | MiB |
| --- | ---: | ---: |
| Gradle 签名 APK | 4,033,444 | 3.85 |
| 重新压缩并签名的 APK | 3,892,240 | 3.71 |
| 可选运行库 ZIP | 10,376,839 | 9.90 |

直装版比 0.5.0 的 5,874,799 字节减少 **33.75%**。两份新版 APK 的 431 个条目存储方式与解压内容相同。签名证书与旧版一致。APK 中保留 4 个界面与相机相关的原生库，另行安装模型和原生推理库。[打包检查](../tools/verify-apk.py)核对签名、清单、四种语言、JNI 导出与 16 KiB 对齐。手机安装的 `io.pocketosc` 版本码为 12，安装后 SHA-256 与交付的直装版相同。最后一次同包覆盖安装前后比对了 3 份偏好文件、35 个组件文件（6,576,206,134 字节）和已授权限，结果一致。

- 可选 ZIP 包含 GGUF、QNN 识别适配器及五代 DSP 程序，7 个压缩区间均与本地输入逐一核对。切换 HTTPS 示例目录和本机文件导入，ZIP 摘要一致，索引去掉配置后恢复原样。修改一个字节的副本被拒绝。另行构建了未启用 Vulkan、Hexagon 和 QNN 的 CPU 版，其 ZIP 只包含 GGUF 适配器。
- 在空白隔离包打字并发给本机 OSC 接收器，进程没有加载 GGUF 和 QNN 识别库，磁盘没有新增模型。聊天翻译、语音输入、字幕和追踪分别检查依赖，取消后草稿和空间占用不变。已安装对应权重时导入显示下载 0 B。取消、拒绝损坏内容、导入匹配 ZIP 和单独补齐 QNN 适配器均通过。
- 在开发机用已登录的 GitHub CLI 核对当时最新正式版为 v0.3.0。手机手动检查显示本机 v0.6.0 更高，也不会建议降级。覆盖 API 请求受限后的同仓库跳转校验。版本比较、预发布、畸形响应、不可信地址、超时和取消另有模拟测试。开发机凭据不进安装包。

### 独立测速与隐私

- 用[隔离包](../app/src/androidTest/kotlin/io/pocketosc/BenchmarkChecks.kt)检查无模型、仅有 SenseVoiceSmall、仅有 Hy-MT3 Q3 和十款本机模型均就绪的场景。空列表能进入模型中心。单模型可直接运行。完整列表中的五个识别模型、两款翻译和三个姿态模型分别跑完四轮。单测、取消、重试、组合选择和切换处理器后，日常配置及草稿保持不变。
- 临时组合选择 Qwen3-ASR 0.6B QNN 和 Hy-MT3 Q3，确认文字翻译运行在 Hexagon V79，后三轮从语音到译文中位 631 毫秒。另用开启 R8 压缩和资源缩减的隔离构建，在私有显示屏上点选 CPU 再切到 NPU，单独完成 Q4 翻译和 QNN 1.7B 识别。此检查采用测试包名及测试签名。
- 在设备端复核[公开深蹲样片](#公开深蹲样片)的 SHA-256。用同一帧照片检查选择、复用和逐个测试。取消选择、无法解码及没有人体的情况均无速度成绩。正式 APK 和运行库 ZIP 中没有测试照片和视频。AAPT2 将正式包里的 205 个 PNG 全部映射到 AppCompat 控件。用无媒体内容的临时 `.PnG`、`.WEBP` 和 `.MP4` 文件分别检查应用资源、网页资源和核心库资源，构建均按预期被阻止，移除后正常完成。
- 检查主窗口、性能测试和在线账号列表可截屏，打开密钥编辑器后对编辑窗口限制截屏，返回列表后恢复。独立黑屏常亮窗口的保护、锁定手势和退出后恢复系统栏均通过。

### 聊天、语音和追踪

- 核心 33 项和应用 334 项 JVM 测试全部通过，无跳过项。调试和正式版 Android Lint 均无报告。目录、四语资源、网页清单和运行库签名检查通过。
- 逐页检查简体中文、英语、日语和韩语的明暗主题。检查 411 × 190 dp 短窗、320 dp 窄窗、宽横屏和模拟 Quest 窗口。新增测速列表、单项和组合弹窗在四种语言下分别以 320 dp 实测。比对正文横滑、底栏拖动和取消时的标题、位置与镜片，复验输入卡片、间隔菜单及模型中心三个页签的滚动和点按。
- Chromium 与手机回环通过 13 组检查，覆盖多语言、触控与键盘、隐私授权、离线中译英、下载和过期操作。网页 3 秒广播末次测量间隔 3.00 秒。手机端长句拆两页各停留 3 秒，播放两轮，首包至末包间隔 9.04 秒。新消息、常用语或用户停止均会打断后续内容。
- 用合成 PCM 连续按住约 19.3 秒，输入约 14.8 秒音频，得到 219 个 UTF-16 单元和 10 个实时包。检查手势与振动事件。另测两段连续字幕与手动停止，未使用真人收音，也不依赖游戏麦克风状态。
- [六组识别和翻译](offline-benchmark.zh-CN.md#v060-的识别和翻译组合)均完成固定样音的四轮推理。QNN 1.7B 和 Hy-MT3 Q4 的 Hexagon 翻译组合，首轮 5.76 秒，后三轮中位 0.94 秒。独立检查 CPU 与 QNN 的样音、长句和预热。另用普通话、粤语、英、日、韩的公开样音检查四种识别方案，核对语言判断及译文使用的文字。单句不用于评定翻译质量。
- Full、Lite 和 Fit1 在末次 65 帧公开回放中均输出 65 帧完整六点，本机收到 OSC 的 P50 分别为 20.9、18.1 和 36.6 毫秒。实体头显、真人收音、真实服务商和游戏接收的范围见[待测项](#仍需实机验收)。

## v0.5.0 正式包与最终复验

2026 年 12 月 28 日，在 OnePlus PJZ110（Android 16、SM8750）复验。下表记录这次含 QNN 识别适配器的 ARM64 构建。安装包大小不包括可选模型和运行库。

| 构建 | 字节数 | MiB |
| --- | ---: | ---: |
| 初版玻璃界面 | 6,488,505 | 6.19 |
| 签名正式版 | 6,108,259 | 5.83 |
| [重新压缩并签名](../tools/compact-apk.sh)后的直装版 | 5,874,799 | 5.60 |

直装版比初版玻璃界面缩小 9.46%，比旧功能集的 0.4.4 增加 0.59 MiB。正式版与直装版的 432 个条目解压后逐字节相同，存储方式一致。[APK 校验](../tools/verify-apk.py)通过，包含四语资源、完整的两组 JNI 导出和 6 个满足 16 KiB 对齐的 ARM64 原生库。直装版包名 `io.pocketosc`，版本码 11。安装后的 APK 与交付文件 SHA-256 一致，签名证书与先前正式版一致。

### 设置和模型

在这台有 root 的开发手机上，单独迁移了应用设置、镜头偏好和 10 组组件。首次启动前后分别比对两份偏好文件和全部 32 个组件文件，6,563,178,854 字节的组件内容全部匹配。正式版模型中心显示 6.11 GiB，确认两套语音识别、文字翻译、三个追踪模型和四组运行库可用。迁移同时保留了原有的后端和追踪模型选择。

这次开发机迁移需要跨应用私有目录访问权限。普通安装不会自动继承旧版设置、模型、系统权限或 Quest 调试授权。未复制调试密钥、权限询问记录、下载任务和缓存。

在直装版的 **设置 → 性能测试** 中用两种后端各处理 4 轮固定英语样音。两组均识别为 “Please wait for me next to the blue portal.” 并译为“请在蓝色传送门旁等我。”。表中列出从开始识别到得到译文的用时。两次运行之间窗口状态和系统负载可能变化，不能据此判断代码压缩对速度的影响。

| 语音识别 → 文字翻译 | 首轮含装载 | 后三轮中位 | 后三轮最慢 |
| --- | ---: | ---: | ---: |
| QNN → CPU | 5.49 秒 | 1.80 秒 | 1.98 秒 |
| CPU → CPU | 6.94 秒 | 4.23 秒 | 4.50 秒 |

### 工程、界面和回环

- [工程检查](../tools/check-project.py)通过。核心 33 项、应用 236 项单测全部通过，无跳过项。调试版和正式版 Android Lint 均未报告问题。
- 隔离包检查了四语、明暗主题、窄窗、横屏、玻璃与简化样式、键盘、屏幕保护和模拟 Quest 窗口。[导航检查](../app/src/androidTest/kotlin/io/pocketosc/LayoutChecks.kt)比对了正文横滑、按住底栏拖动、反向移动和取消时的中间帧。检查过聊天输入卡片左右阴影和两个玻璃菜单。
- 两轮 Chromium 回环各通过 12 组检查。覆盖触摸横滑、导航拖动、原生横向滚动、取消，以及开启实时显示、快速撤销和输入法组字期间旧草稿保持私密。手机回环另确认修改广播间隔不会发送旧正文。
- 隔离包重复检查了模拟语音发送、手动翻译和固定样音识别。此次从识别到译文的后三轮中位耗时为 CPU 2,475 毫秒、QNN 1,697 毫秒。三种追踪模型再次通过下方 65 帧公开样片回放与遮挡检查。跨设备和真实游戏的验证范围见[待测项](#仍需实机验收)。

## v0.5.0 开发阶段的隔离包

2026 年 12 月 27–28 日，OnePlus PJZ110，Android 16，骁龙 8 Elite（SM8750）。本节记录应用包名已改为 `io.pocketosc`、项目工作目录迁移前的检查。实机运行的是 `io.pocketosc.check` 和对应的仪器测试包。旧应用与新应用使用不同包名，模型、偏好和授权不会自动跨包迁移。本组记录不涵盖正式签名安装或后续导航改动。

### 构建、组件和聊天

- Ubuntu chroot 中的 `:core:test`、`:app:testDebugUnitTest`、`:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 通过。设备上的组件、布局、手动翻译、手动语音发送、固定样音和姿态回放检查均返回 `result=PASS`。
- [组件检查](../app/src/androidTest/kotlin/io/pocketosc/ComponentChecks.kt) 验证了 Full 与 Lite 共享 LiteRT 和 MediaPipe、通知栏全部暂停、后台恢复、拒绝移除使用中的运行库、移除并重装 Full，以及取消 Fit1 时保留已安装的 QNN。QNN 大文件从已保存的 1,225,667 字节处续传并通过校验。三种姿态模型和四组运行库共 301,203,055 字节，未计入语音与翻译权重。
- 同一检查覆盖网页管理离线模型的手机授权、字幕模型组合与空间估算、过期选择和撤销授权。估算时没有启动语音或翻译模型下载。
- [手动聊天检查](../app/src/androidTest/kotlin/io/pocketosc/ManualChecks.kt) 通过本机 UDP 接收器检查输入法组字隔离、实时更新、多页顺序、首屏提示音和发送期间新草稿的保留。一次离线中译英从提交到收到最终包耗时 2,414 毫秒。另一次从开启实时显示到收到最终译文包耗时 1,629 毫秒，含测试中等待确认的 550 毫秒。
- 手动语音发送使用模拟的识别文本，验证阶段结果、松手发送、相同内容复用、提示音、保留旧草稿，以及取消或设置变更后丢弃待发内容。该项未打开麦克风。
- 内置 2.955 秒英文样音分别用 CPU 和 QNN 识别，均接 Hy-MT3 CPU 翻译。后三轮从识别到译文的中位数分别为 2,546 毫秒和 1,748 毫秒。详见[逐项计时及输入](offline-benchmark.zh-CN.md)。实际开麦还要考虑收音、分句、多个目标语言和发送等待。

### Chromium 网页回环

2026-12-28，手机上的临时控制服务绑定回环地址，[浏览器脚本](../tools/check-controller.py) 输出 12 组通过记录，手机端也返回通过。覆盖自动连接、指针拖动和键盘操作、四种界面语言及 320 像素窄窗、明暗布局和刷新重连。验证了字幕隐私与设置冲突、组件占用和依赖、离线模型授权、追踪参数和过期目标拒绝。

聊天检查包含草稿长度与并发编辑、输入法组字、公开实时显示确认、隐藏页面后停发、旧标签页隔离、断线超时、多页内容完整性、首屏提示音、历史记录、下一条草稿及离线中译英。设置 3 秒广播时，实测一次间隔 3.03 秒。手机端确认相机未开启。浏览器与 OSC 接收器都在本机，跨设备 Wi-Fi、头显浏览器和真实游戏接收仍需分别验收。

### 公开深蹲样片

输入为 TensorFlow.js [pose_squats.mp4](https://github.com/tensorflow/tfjs-models/blob/master/pose-detection/test_data/pose_squats.mp4)，720 × 1280，65 帧。[回放检查](../app/src/androidTest/java/io/pocketosc/ReplayChecks.java) 先重复帧索引 21 的站姿 12 次完成校准，再按 200 毫秒间隔标记时间戳，尽快处理全部样片。设定身高 170 厘米、焦距 1,200 像素和六点追踪。

| 模型 | 六点完整 | 模型 P50 / P95（毫秒） | 输入到本机收齐 OSC P50 / P95（毫秒） | 腰高范围（米） |
| --- | ---: | ---: | ---: | ---: |
| MediaPipe Full | 65/65 | 18.1 / 22.1 | 18.9 / 22.8 | 0.45–0.91 |
| MediaPipe Lite | 65/65 | 14.0 / 16.8 | 14.8 / 18.5 | 0.45–0.88 |
| Fit1 · NPU | 65/65 | 26.3 / 33.4 | 27.6 / 35.2 | 0.46–0.88 |

模型耗时包括预处理。本机回环另计位姿解算、调度、编码和 UDP 接收检查。两列都不含视频解码、相机取景、Wi-Fi 与 VRChat 渲染。首次有效输出包含头部对齐，末尾黑图停报和四个方向的图像旋转检查通过。回放速度无法直接换算成手机相机的持续有效帧率。

### 入镜顺序与遮挡

**第一次校准建议让头和脚都入镜。** 同一张站姿图在 Full 和 Lite 上表现出明显顺序差异。冷启动即裁掉头部时，后 15 帧均未取得完整腰脚。先让全身入镜再裁掉头部时，两者均保持 15 帧完整输出。Fit1 在这两种条件下都保留了完整腰脚。此处的冷启动指建立追踪会话时就看不到头部。

| 模型 | 首帧即裁头，腰脚完整 | 先全身再裁头，腰脚完整 | 裁脚时估算地面，有腰无双脚 | 恢复全图后腰脚完整 |
| --- | ---: | ---: | ---: | ---: |
| Full | 0/15 | 15/15 | 20/20 | 7/10 |
| Lite | 0/15 | 15/15 | 20/20 | 9/10 |
| Fit1 | 15/15 | 15/15 | 20/20 | 10/10 |

[裁头检查](../app/src/androidTest/java/io/pocketosc/VideoReview.java) 每组输入 30 帧，统计后 15 帧。第一组始终裁掉顶部 307 像素，第二组先输入 15 帧全图再裁头。裁脚检查先连续输入 30 帧只保留顶部 800 像素的图像，扣除校准时间后统计 20 帧，再恢复全图 10 帧。以上都用同一张静止图，转身、移动和真实遮挡需另测。

Fit1 主图在三个抽样帧上的 CPU 与 NPU 对照共 51 个关节点，髋相对三维坐标最大差 9.6 毫米，二维最大差 0.9 像素。该对照反映后端差异，无法衡量对真人关节位置的绝对误差。[稳定性检查](../app/src/androidTest/java/io/pocketosc/StabilityChecks.java) 对站姿图施加轻微平移及亮度变化，96 帧姿态估计平均 10.9 毫秒，其中 Fit1 主图 3.7 毫秒、身体图 6.3 毫秒。96 对相邻输出的腰部位置变化均方根为 0.71 毫米。该场景含支撑脚锁定，真人抬脚和滑步需单独观察。

## 早期设备记录

以下结果来自旧包名或更早的开发版，作为复测参考。

- Quest 3 经网络 ADB 返回设备信息与整机负载。OnePlus PJZ110 允许应用后台活动后，锁屏 60.77 秒取得 59 次采样和 12 个本机回环广播。断开后清空读数、重连保持停播和通知栏停止均曾通过。不同 Android 厂商的后台限制可能影响结果。
- 早期检查曾从 Quest 的 OSCQuery 读取游戏麦克风状态。另用合成音频回环检查启动时已开麦和正常关麦后补发尾句。应用发包、游戏收到、其他玩家看见是三个需要分别记录的结果。
- 早期手机相机短测确认可选后置超广角或 1× 并恢复选择。短测窗口包含无人帧，未测得长时间稳定的有效腰脚帧率。自然动作素材中，缺少持续站姿时可能无法完成校准。

## 复验

按[构建说明](../README.zh-CN.md#从源码构建)准备依赖。手机开发环境中的依赖、Gradle 任务、样片下载和浏览器脚本均在同一个真实 Ubuntu chroot 会话中运行。在仓库根目录构建隔离包和仪器测试包。

```sh
./gradlew -PcomponentCheck :core:test :extension-protocol:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

在 Android 设备上安装对应的 `io.pocketosc.check` 和 `io.pocketosc.check.test`。普通 Debug 的包名为 `io.pocketosc.debug`。以下 `su` 命令从手机 Termux 的仓库根目录运行，调用 Android 自带的仪器测试。每项检查应返回 `result=PASS` 和 `INSTRUMENTATION_CODE: -1`。测试入口见 [DeviceChecks](../app/src/androidTest/java/io/pocketosc/DeviceChecks.java)。

默认使用已发布的索引。若要测试自行编译的适配器，按[可选原生后端](development.zh-CN.md#可选原生后端)准备输入。每次构建传入相同的选项。设备列表还取决于芯片和驱动。

Android 14 及以上可对支持的机内检查增加 `-e fixtureWindow yes`，在[私有测试显示屏](../app/src/androidTest/kotlin/io/pocketosc/FixtureDisplay.kt)上启动测试包的窗口。不镜像物理屏幕，不需要解锁设备。截图通过 PixelCopy 获取隔离包自己的窗口，软键盘使用窗口边距模拟。相机、系统通知和熄屏检查不可与此参数组合。系统限制后台活动时，仍需核实测试进程是否受限。

### 扩展中心

只在空白隔离包中运行。以下用例不会打开其他应用的安装器。使用 Android 14 及以上私有窗口，通知权限仅授予隔离包。识别使用合成样音，云端账号检查使用临时字符串。开启真实局域网服务时使用可信网络，手机和头显的实机结果分别记录。

```sh
su -c 'pm grant io.pocketosc.check android.permission.POST_NOTIFICATIONS'
su -c 'am instrument -w -e fixtureWindow yes -e webRoutes yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e fixtureWindow yes -e extensionLayout yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e fixtureWindow yes -e extensionLayout yes -e shallow yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
# 此项联网读取正式目录，点击安装第一个离线扩展，选择识别，最后在应用内删除
su -c 'am instrument -w -e fixtureWindow yes -e extensionLayout install io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

[安装与配置检查](../app/src/androidTest/kotlin/io/pocketosc/ExtensionPackageChecks.kt)使用下列命令，按表中顺序替换最后一个阶段名。每次重新启动隔离应用。`share-` 用例使用同机 Wi-Fi 地址，`host-` 和 `guest-` 分别在两台设备运行。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e extensionPackage lifecycle io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

| 阶段 | 复验内容 |
| --- | --- |
| `lifecycle`、`restart`、`removed` | 拒绝旧格式、取消导入、启停、更新保留停用、拒绝旧版本和过期会话、并发、重启恢复、删除文件和选择 |
| `catalog` | 从公开地址读取正式索引两次，核实根和三个频道的条件请求、完整快照及记录数 |
| `baidu`、`deepl` | 分别从隔离包缓存读取 `baidu.pocketoscx` 和 `deepl.pocketoscx`，验证未配置时拒绝请求、密钥保存、替换、清空与删除。不会请求付费服务 |
| `online-vosk`、`online-wetype` | 按公开目录下载安装数据包、运行库和模型，检查预览、最终结果、听写、字幕及 TCP 回环。预先放入普通话合成音频 |
| `indexed-vosk`、`indexed-wetype` | 上架前可用索引的 `scripts/entry.py` 输出 `vosk-entry.json` 或 `wetype-entry.json` 到隔离包缓存，从该记录引用的固定地址安装，替代上行 |
| `vosk`、`wetype` | 本地导入路径，使用缓存中对应的 `.pocketoscx` 和原始模型归档 `vosk.zip` 或 `wetype.zip`。仅下载运行库。与目录安装分开验证 |
| `switch-vosk` | 从英语切到普通话。先试损坏的归档，再从缓存中的 `vosk-cn.zip` 导入正版普通话模型，检查识别、切回英语、删除普通话模型 |
| `resume-vosk`、`resume-wetype` | 重启后主动选用，检查重复操作只准备一次、首个预览时间、定稿及同机 TCP 识别 |
| `cold-vosk`、`cold-wetype` | 跳过主动选用，从模型未加载状态直接送帧，单独观察首次预览和定稿耗时 |
| `share-vosk`、`share-wetype` | 启动手机共享、检查通知和 DNS-SD 实际发现，验证使用中阻止删除，通过本机局域网地址传输语音，停止时断开客户端 |
| `host-vosk`、`host-wetype` | 手机启动已安装的离线识别扩展，确认前台通知和后台共享后把本次安装实例的 UUID 写到隔离包的 `cache/lan-ready`，最长等待 120 秒 |
| `guest-vosk:<UUID>`、`guest-wetype:<UUID>` | 另一台空白隔离设备使用上行的 UUID，只允许经发现匹配该实例。预先授予隔离包录音和通知权限，使用合成音频和本机 OSC 回环。出现 `cache/lan-caption` 后在手机隔离包创建 `cache/lan-stop`，检查断线、停止收音和扫描、保留选择及测试词典清理 |
| `remove-vosk`、`remove-wetype`、`removed` | 分别删除两款离线扩展，重启验证没有残留的选择或安装记录 |

正式包从[扩展仓库](https://github.com/ccc007ccc/PocketOSC-extensions)取得。用 `run-as` 写入隔离包缓存，不向仓库提交原始模型、账号或音频。普通话样音为 16 kHz 单声道 PCM16LE，预期文字含「你好」和「语音识别」。Vosk 英语使用[内置合成样音](../app/src/androidTest/kotlin/io/pocketosc/ProviderChecks.kt)。

```sh
su -c 'run-as io.pocketosc.check sh -c "cat > cache/baidu.pocketoscx"' < ../PocketOSC-extensions/baidu/baidu.pocketoscx
su -c 'run-as io.pocketosc.check sh -c "cat > cache/mandarin.pcm"' < /path/to/mandarin.pcm
```

可直接导入[词典示例](../examples/extension-demo/README.zh-CN.md)。[局域网示例](../examples/lan-extension-server/README.zh-CN.md)在主仓用 `./gradlew -p examples/lan-extension-server test` 验证。独立扩展仓库运行 `python3 tools/check-protocol.py ../PocketOSC` 和 `./gradlew :protocol:test :engine:test :providers:test :providers:lintDebug :providers:lintRelease`。

### 局域网模型复验

[模型共享检查](../app/src/androidTest/kotlin/io/pocketosc/ModelSharingChecks.kt)使用 Android 14 及以上的私有显示屏，同一手机内运行独立会话。需已连可信 Wi-Fi 或以太网，隔离包具有通知权限。测试端只选择隔离包刚创建的地址。共享期间同一子网内的设备都可连接。合成语音与 OSC 回环不会访问真实麦克风或游戏。

1. 在没有本机模型的**隔离包**上运行 `empty`，从字幕页查找服务，核对 `registered`、`discovered` 和 `twoGuests`。发现受限时会回退到手动地址，`discovered=false` 表示发现仍待复验。检查选择设备后直连、广播证书指纹不匹配时拒绝连接、手动地址重连、两个客户端分别推理和停止共享断线。
2. 在隔离包中安装可用的 Qwen3-ASR QNN、Hy-MT3 Q4 和所需运行库。运行 `models` 检查共享端从设置开启、退到后台和心跳保活。运行 `captions` 检查接收端选用模型、关闭窗口、后台收音和字幕回环。仅后者需要临时录音权限以启动系统前台服务。示例假设此权限初始未授予。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e modelSharing empty io.pocketosc.check.test/io.pocketosc.DeviceChecks'
# 装好模型后继续
su -c 'am instrument -w -e fixtureWindow yes -e modelSharing models io.pocketosc.check.test/io.pocketosc.DeviceChecks'
(
    set -e
    su -c 'pm grant io.pocketosc.check android.permission.RECORD_AUDIO'
    trap 'su -c "pm revoke io.pocketosc.check android.permission.RECORD_AUDIO"' EXIT
    su -c 'am instrument -w -e fixtureWindow yes -e modelSharing captions io.pocketosc.check.test/io.pocketosc.DeviceChecks'
)
```

### 轻量安装和检查更新

检查目标始终是 `io.pocketosc.check`。空白检查支持默认在线版与仅供本地导入的开发版。还会检查网页下载授权、依赖集合和续传报价，拒绝过期请求。未安装组件时验证打字回环、缺失提示、取消后保留草稿，以及进程没有加载 GGUF 或 QNN 适配器。默认在线版还会检查 QNN 下载前的许可阅读器。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e engineSetup empty io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

公开源复验会真实联网。用普通构建时，在 Ubuntu 运行 `python3 tools/verify-engine-host.py --save` 以核对托管和续传，再在 Android 上按需选择下列仪器检查。对在线界面验收先给隔离包授予通知权限，避免系统弹窗影响测试窗口。文件选择器均替换为隔离的测试夹具。

| 参数 | 准备与结果 |
| --- | --- |
| `-e engineSetup hosted` | 空白安装获取并加载两个适配器，匹配芯片才包含 QNN 适配器。重复运行验证复用 |
| `-e engineSetup online` | 只预置 Hy-MT3 Q4 权重，点下载补齐唯一缺失的适配器。不会打开选择器 |
| `-e engineSetup qnn` | 匹配 QNN 且默认选中该模型，仅预置相应模型图。验证许可并下载缺失的适配器和 Maven 依赖 |
| `-e benchmark addon` | 预置 Q4 和 GGUF，尚未安装 NPU 扩展。从性能测试打开下载确认后取消 |
| `-e engineSetup htp` | 已安装 GGUF，下载并复验本机扩展。重复运行检查下载量为 0 |
| `-e modelDevices yes` | 预置 Q4 和 GGUF。扩展缺失时验证取消，已安装时验证试跑、切换设备和跨页操作 |

```sh
su -c 'pm grant --user 0 io.pocketosc.check android.permission.POST_NOTIFICATIONS'
su -c 'am instrument -w -e fixtureWindow yes -e engineSetup hosted io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e fixtureWindow yes -e engineSetup htp io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

导入检查要求隔离包已持有标准 Hy-MT3 Q4 权重，尚未安装这次构建的 GGUF 和 QNN 识别适配器。先放入配套运行库 ZIP，确认只找到一个文件。[选择器夹具](../app/src/androidTest/kotlin/io/pocketosc/TestDocumentPicker.kt)用临时、待发布的 MediaStore 条目测试取消、损坏文件和正确内容，使用后删除条目。验证原权重复用、按需安装和两个运行库互相独立。

```sh
(
    set -eu
    set -- app/build/outputs/engines/PocketOSC-engine-*-arm64.zip
    test "$#" = 1 && test -f "$1" || exit 1
    su -c 'run-as io.pocketosc.check sh -c "cat > cache/engine-fixture.zip"' < "$1"
    su -c 'am instrument -w -e fixtureWindow yes -e engineSetup install io.pocketosc.check.test/io.pocketosc.DeviceChecks'
)
```

在不打断正式应用的情况下，可用 Android 的 [PackageManager](../app/src/androidTest/kotlin/io/pocketosc/ReleaseArchiveChecks.kt) 比对上一版和待发布的直装包。先设置 `PREVIOUS_APK` 和 `CANDIDATE_APK` 为两份已核对摘要的文件路径。隔离包应与待发布版本从同一份源码构建。这项检查会读取签名、版本、前台服务类型和权限变化，不执行覆盖安装。

```sh
(
    set -eu
    trap 'su -c "run-as io.pocketosc.check rm -f cache/release-previous.apk cache/release-candidate.apk"' EXIT
    su -c 'run-as io.pocketosc.check sh -c "cat > cache/release-previous.apk"' < "$PREVIOUS_APK"
    su -c 'run-as io.pocketosc.check sh -c "cat > cache/release-candidate.apk"' < "$CANDIDATE_APK"
    su -c 'am instrument -w -e releaseCheck archive io.pocketosc.check.test/io.pocketosc.DeviceChecks'
)
```

下列检查会从手机应用访问 GitHub 的公开发布信息。手机在请求受限时核对同仓库最新正式版的跳转位置。开发环境可另用已登录的 GitHub CLI 核实公开版本，不向手机传递 CLI 凭据。超时、限流、版本比较和取消的离线测试见 [ReleaseCheckTest](../app/src/test/kotlin/io/pocketosc/updates/ReleaseCheckTest.kt)。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e releaseCheck yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 组件与模型

**完整组件复验会移除并重下隔离包的追踪模型和运行库。** 使用没有其他下载、离线语音模型或依赖占用的空白隔离包，提前允许通知。需支持 HTP V79、可访问下载源并有足够存储。该项应在安装语音和翻译模型之前运行。

```sh
su -c 'am instrument -w -e components yes -e notifications yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

若只检查 Full 和 Lite，可单独准备这两个模型并验证旋转与黑图输出。下方完整样片回放另需 Fit1。

```sh
su -c 'am instrument -w -e download FULL,LITE io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 心率与模板

在 Android 上运行以下隔离检查。用模拟的蓝牙心率读数、实际的广播会话和 UDP 回环核对消息内容，验证只用心率、无接触、超时、断连、旧回调和普通文字广播。此项不会扫描或配对真人设备。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e heart yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

有实体设备时，另查 Android 11 及以下的位置权限和 Android 12 及以上的附近设备权限，验证查找、订阅、取下传感器、后台运行和断开。保持游戏目标为测试回环，避免公开个人数据。

### 无线 ADB

在 Android 隔离包上用 [GPU 采样检查](../app/src/androidTest/kotlin/io/pocketosc/GpuSamplingChecks.kt) 验证采样脚本。脚本在 Android mksh 中读取测试目录的模拟节点，使用替身函数模拟授权，不调用真实 `su`。覆盖正常值、计数换算、拒绝、延迟批准、授权后无数据、连接中断和迟到读数。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e gpuSampling yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

在 Ubuntu 构建环境准备 C++17 编译器、OpenSSL 命令和 Android BoringSSL 开发文件。Debian 系提供 `android-libboringssl-dev`。仅为测试准备头文件时可在临时目录解开对应版本的开发包，用 `BORINGSSL_INCLUDE` 指向其中的 `usr/include/android`。脚本默认从 `/usr/lib/$(gcc -print-multiarch)/android` 加载 `libssl.so.0` 和 `libcrypto.so.0`，可用 `BORINGSSL_LIB` 指定路径。

```sh
bash tools/adb-fixture/run.sh
```

[回环模拟对端](../tools/adb-fixture/peer.cpp)只监听本机的两个临时端口。脚本第一行输出逗号分隔的端口，保持它运行，在同一手机的 Termux 将下方占位符替换为整行数字。120 秒内完成后脚本退出并清除临时证书、密钥和二进制。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e adbFixture <配对端口>,<连接端口> io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

核对 [AdbChecks](../app/src/androidTest/kotlin/io/pocketosc/AdbChecks.kt) 的通过标记和脚本的退出码。手机应在握手阶段拒绝三张无效证书，且不保存配对信息。随后对端应拒绝不匹配的模拟码、完成一次配对并换用独立的连接证书提供三次采样。检查取消、前导零、手动补连接端口、断线重连和重建会话。对端不执行收到的命令，不需要打开手机的真实调试服务。布局测试另查配对窗口的截屏保护、地址粘贴、换地址清码及关闭后释放查找。

### 在线选择恢复

仅在隔离包运行。用测试专属偏好和临时密钥分别保存确认后的识别和翻译选择，强制停止进程再启动。检查路由恢复、录音和实时发送保持关闭以及账号变更只影响相关任务。这组测试不向真实服务发请求。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e routeRestart save io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am force-stop io.pocketosc.check'
su -c 'am instrument -w -e fixtureWindow yes -e routeRestart verify io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 聊天、布局和识别

[在线听写和字幕对照](../app/src/androidTest/kotlin/io/pocketosc/OnlineCaptionChecks.kt)使用测试账号、同一段合成音频和模拟 HTTPS 响应。四组百炼北京配置均用 `qwen-mt-flash` 英译中。Kimi 用独立的自定义账号识别。另测新加坡、其余预设、OpenRouter 别名和两种自定义协议。每轮核对 `manualAndCaptionRequests=identical`、`shortAudioRecovery=PASS` 和 `loopbackPosts=2`。模拟 PICO 还要核对 `background`、`systemSilenceAndResume`、`originalRouteResumed` 和 `notificationStopAndPower`。下列命令适用于初始没有录音和通知权限的 Android 13 及以上隔离包。通知检查需要已允许通知，Android 在前台服务启动时检查录音权限。没有使用真实麦克风。

```sh
(
    set -e
    trap 'su -c "pm revoke io.pocketosc.check android.permission.RECORD_AUDIO; pm revoke io.pocketosc.check android.permission.POST_NOTIFICATIONS"' EXIT
    su -c 'pm grant io.pocketosc.check android.permission.RECORD_AUDIO'
    su -c 'pm grant io.pocketosc.check android.permission.POST_NOTIFICATIONS'
    for model in qwen3-asr-flash qwen-audio-3.0-asr-flash qwen-audio-3.1-asr-flash qwen-audio-4-asr \
        DASHSCOPE_INTL SILICONFLOW OPENAI DEEPSEEK ZHIPU GROQ OPENROUTER ROUTER_ALIAS MOONSHOT CUSTOM CUSTOM_QWEN pico quest; do
        su -c "am instrument -w -e fixtureWindow yes -e onlineCaptions $model io.pocketosc.check.test/io.pocketosc.DeviceChecks"
    done
)
```

字幕路由检查需要接入有私有 IPv4 地址的 Wi-Fi 或以太网，无需麦克风、模型或游戏。测试用同一子网的模拟目标选择网络，所有 OSC 包只发给手机自身的局域网地址。可在禁止应用单独绑定 Wi-Fi 的 VPN 下复测，核对手动发送、手填目标字幕和自动发现目标字幕均收到一次。

```sh
su -c 'am instrument -w -e captionRoute yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

在用户允许读取状态、VRChat 正在运行且开启 OSC 时，可将下方占位符替换为指定游戏设备的局域网 IPv4。此项仅读取开麦状态，不录音，不发聊天消息。自动发现需唯一匹配该设备的 OSCQuery 服务，40 次采样至少 38 次有效才通过。私有测试窗口可减少系统回收无窗口测试进程的情况。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e gameMic <游戏设备IPv4> io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

逐项执行。未指定私有显示屏时，布局检查需要解锁手机并占用前台。手动翻译需先在隔离包安装 Hy-MT3。固定样音对照另需 SM8750、含 QNN 识别适配器的构建、CPU 与 QNN 两套识别模型及依赖。最后一条命令用前台窗口避免系统冻结长时间运行的检查，并等待组件扫描完成。

```sh
su -c 'am instrument -w -e layout yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e motion yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e translation yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e foreground yes -e manualSpeech yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e manualMt yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e foreground yes -e qnnAsr yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

导航检查在支持折射的手机上分别验证明暗主题、正文半程横滑和取消、底栏按住与反向拖动、跨页切换，以及定时广播与聊天菜单。横滑正文只改变标题与选中块位置，按住底栏才放大镜片。语音发送的 `-e foreground yes` 在相同回环会话打开测试窗口，可避免部分手机冻结无窗口的进程。两种方式均使用模拟转写，不用麦克风。

单独检查 CPU 的普通话识别、英译和分页时，隔离包需要 Qwen3-ASR 1.7B GGUF、Hy-MT3 1.8B Q4 和共享运行库。先按[公开语音样例说明](cpu-asr.zh-CN.md#设备复验)在 Ubuntu 中准备样音。每次在 Termux 运行下面两条命令，测试会删除隔离包中的输入副本。

```sh
su -c 'run-as io.pocketosc.check sh -c "mkdir -p cache && cat > cache/test-asr.pcm"' < .local/speech/sense-zh.pcm
su -c 'am instrument -w -e fixtureWindow yes -e foreground yes -e speechCpu yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 0.6.0 新增检查

```sh
for task in glass landscape shallow modelDevices online webRoutes; do
    su -c "am instrument -w -e fixtureWindow yes -e $task yes io.pocketosc.check.test/io.pocketosc.DeviceChecks"
done
```

| 参数 | 检查内容 |
| --- | --- |
| `glass` | 从追踪进入模型中心，切换和滚动三类列表，检查浅色、深色、减少透明效果及横屏时的点击区域。核对账号列表允许截屏、密钥编辑器限制截屏、返回列表时恢复 |
| `landscape`、`shallow` | 宽横屏、固定 411 × 190 dp 测试窗口，后者另测 320 dp 宽的更多菜单 |
| `modelDevices` | 已装 Hy-MT3 Q4 和至少一个可用的加速后端。检查设备试运行、取消、重新进入、切回 CPU |
| `online`、`webRoutes` | 用临时账号、模拟服务和回环连接检查保存、修改、删除、授权和网页限制。另用合成输入模拟识别超时与翻译服务中断，核对重试、跳句和后续恢复。通过静音音轨检查短提示音播放进度，不修改系统音量 |

[测速界面检查](../app/src/androidTest/kotlin/io/pocketosc/BenchmarkChecks.kt)在隔离显示屏里操作真实按钮。简体中文下，`language` 逐个测试已经就绪的识别和翻译模型，可以只装其中一款。安装两款以上识别、两款翻译后，`pair` 选用与日常配置不同的组合。已有一款翻译时，`cancel` 检查取消和重试。每项完成后核对原模型、设备、路由和聊天草稿。另有 `localized` 以隔离包当前语言检查 320 dp 明暗弹窗，不启动推理。身体追踪单图测试见[公开样片](#公开样片)。

```sh
for task in language pair cancel localized; do
    su -c "am instrument -w -e fixtureWindow yes -e benchmark $task io.pocketosc.check.test/io.pocketosc.DeviceChecks"
done
```

[听写](../app/src/androidTest/kotlin/io/pocketosc/DictationChecks.kt)和[连续字幕](../app/src/androidTest/kotlin/io/pocketosc/VoiceDeviceCheck.kt)均使用应用内注入的合成音频。本机测试包需已安装识别及翻译模型，且启动录音前台服务要通过系统录音权限检查。以下命令适用于初始未授予录音权限的隔离包，会在结束时撤销临时权限。

```sh
(
    set -e
    su -c 'pm grant io.pocketosc.check android.permission.RECORD_AUDIO'
    trap 'su -c "pm revoke io.pocketosc.check android.permission.RECORD_AUDIO"' EXIT
    for task in dictation voiceCapture; do
        su -c "am instrument -w -e fixtureWindow yes -e $task yes io.pocketosc.check.test/io.pocketosc.DeviceChecks"
    done
    su -c 'am instrument -w -e fixtureWindow yes -e voiceCapture pico io.pocketosc.check.test/io.pocketosc.DeviceChecks'
)
```

把最后一条命令中的 `-e voiceCapture pico` 改为 `-e voiceCapture picoLong` 可在模拟 PICO 关闭窗口后持续测试 31 分钟。第二句在首轮唤醒锁超时后才开始。检查 `wakeLockRenewed`、`backgroundOffline`、`unknownGameMic` 和 `voiceCapture` 均为 `PASS`。这项检查使用真实前台服务与本机模型，音频仍由测试输入提供。

下例用 QNN 1.7B 识别和 Hexagon 翻译，需已安装两种模型和依赖。将 `qnnPair` 换为 `qnnPairLite`、`htpPair`、`htpPairFull`、`sensePair` 或 `gpuPair` 可测试[其余组合](offline-benchmark.zh-CN.md#v060-的识别和翻译组合)。`mtCoverage` 和 `mtLightCoverage` 分别检查 Q4 和 Q3 的中英日韩互译、数字和否定句。跨语言样音准备和使用见[设备复验](cpu-asr.zh-CN.md#设备复验)。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e foreground yes -e acceleration qnnPair io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 网页

首次复验可在 Ubuntu chroot 内给浏览器准备独立环境。系统需要有中日韩和表情字体。依赖与浏览器放在本地缓存目录。

```sh
python3 -m venv .local/osc/web/venv
export PLAYWRIGHT_BROWSERS_PATH="$PWD/.local/osc/web/browsers"
.local/osc/web/venv/bin/python -m pip install playwright==1.66.1
.local/osc/web/venv/bin/python -m playwright install chromium
```

先在 Termux 启动临时回环服务。要覆盖离线中译英，请先在隔离包安装 Hy-MT3，否则浏览器脚本会跳过该项。

```sh
su -c 'am instrument -w -e controller yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

保持上面的仪器测试运行。在同一部手机的 Ubuntu chroot 中，使用已经准备好 Playwright 和 Chromium 的 Python 环境，运行 `.local/osc/web/venv/bin/python tools/check-controller.py http://127.0.0.1:<端口>`，将 `<端口>` 替换为此轮控制服务输出的端口。在新会话中需要重新设置 `PLAYWRIGHT_BROWSERS_PATH`。可加 `--screenshots .local/review/web-render` 留存测试画面。首次连接限时 120 秒，连接后另有 240 秒运行浏览器检查。请同时核对浏览器脚本与手机仪器测试的结果。

### 浏览器语音

此项在私有显示屏启动回环服务，不申请手机录音权限。先在隔离包准备 Hy-MT3 和英文 Vosk。以下第一条命令使用正式目录，按需安装 Vosk。第二条命令在测试进程中允许浏览器收音，只接受回环地址。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e extensionPackage online-vosk io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e fixtureWindow yes -e controller yes -e browserVoice yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

保持第二条命令运行。在 Ubuntu 中把仪器输出的 `secureController` 地址和 `certificate` 指纹作为参数传给[浏览器语音检查](../tools/check-browser-voice.py)。脚本核对证书，仅在临时 Chromium 中信任该公钥。音频来自应用内的固定英文样音，字幕只发往脚本绑定的 UDP 回环端口。

```sh
export PLAYWRIGHT_BROWSERS_PATH="$PWD/.local/osc/web/browsers"
.local/osc/web/venv/bin/python tools/check-browser-voice.py 'https://127.0.0.1:<端口>' '<SHA-256 指纹>'
```

检查拒绝权限、授权途中取消、会话所有权和超时、私有听写、目标变化时撤销公开确认、字幕中英输出、切换可见性及停止后的资源释放。系统是否允许接受自签名证书、后台标签页和游戏共享麦克风的实际表现，仍须用对应系统和浏览器验收。

可选的开麦联测使用同机 Wi-Fi 接口和上面的隔离仪器，先重新启动一次仪器。脚本会临时发布一个名为 `VRChat-Client-PocketTest-…` 的 OSCQuery 测试服务，只回应本机请求。请在自己的测试网络运行，结束后注销。合成音频进入真实 AudioWorklet，应用自动发现服务并读取 `MuteSelf`，所有 OSC 发往脚本的回环端口。确认静音无消息、正常关麦前的尾句译完发出、未知状态不发布、重开麦只识别新语音。

```sh
.local/osc/web/venv/bin/python -m pip install zeroconf==0.154.1
.local/osc/web/venv/bin/python tools/check-browser-game-mic.py 'https://127.0.0.1:<端口>' '<SHA-256 指纹>' --interface wlan0
```

### 网页服务与模型检查

先按[网页](#网页)准备临时浏览器环境。隔离包启动回环控制服务，只用测试账号、模拟服务和模拟心率设备。第一条命令在 Termux 执行。将输出的 `secureController`、`certificate` 传给 Ubuntu 内的[检查脚本](../tools/check-browser-services.py)。

```sh
su -c 'am instrument -w -e fixtureWindow yes -e controller yes -e webServices yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

```sh
export PLAYWRIGHT_BROWSERS_PATH="$PWD/.local/osc/web/browsers"
.local/osc/web/venv/bin/python tools/check-browser-services.py 'https://127.0.0.1:<端口>' '<SHA-256 指纹>'
```

按需附加以下选项。脚本只针对隔离包，下载选项需要访问公开来源。

| 选项 | 前提和操作 |
| --- | --- |
| `--benchmark` | 已安装可用的本机识别和翻译模型。核对取消、四轮耗时和中位数 |
| `--pose <公开全身照>` | 同时包含组合测速。需已安装追踪模型。通过网页选图，复验分辨率、关节和相机状态 |
| `--catalog` | 正式目录中至少有一个未安装的 WeType 或 Vosk 扩展。临时安装、停用、启用后移除语言包和扩展 |
| `--remove` | 隔离包中未安装、未选用且无下载进度的 SenseVoice。下载并校验，拒绝过期请求，确认移除并检查磁盘占用归零 |

### 公开样片

在 Ubuntu chroot 内执行 `bash tools/prepare-replay.sh`。[准备脚本](../tools/prepare-replay.sh)会下载 TensorFlow.js 仓库的[公开深蹲样片](#公开深蹲样片)。脚本和测试包分别在本地核对同一个 SHA-256。只在隔离包里放入该公开文件。安装 Full、Lite 和 Fit1 后，从 Termux 执行整段回放和第 22 帧静图测试。静图通过测试包专用的临时文件选择回调交付，另外检查取消选择、损坏文件和无人黑图。相机与相册均不参与。

```sh
su -c 'run-as io.pocketosc.check sh -c "mkdir -p files && cat >files/pose_squats.mp4"' < .local/pose_squats.mp4
su -c 'am instrument -w -e fixtureWindow yes -e foreground yes -e replay yes -e partial yes -e headless yes -e stability yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e fixtureWindow yes -e benchmark tracking io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'run-as io.pocketosc.check rm -f files/pose_squats.mp4'
```

### 可选的前台检查

以下参数可分别传给 `am instrument -w`，放在测试包名之前。运行前请确认设备可用于前台检查。

| 参数 | 范围和条件 |
| --- | --- |
| `-e screenProtection yes` | 检查纯黑常亮、点按显示解锁环、长按计时与退出后恢复原状态 |
| `-e questWindow yes` | 在手机和 Quest 的私有显示屏检查首次提示、紧凑窗口、模拟指针和方向键 |
| `-e picoWindow yes` | 在手机的私有显示屏模拟 PICO，检查专属提示、设置后备入口、紧凑窗口、模拟指针和方向键 |
| `-e quest <头显 IPv4>` | 连接已开启网络 ADB 的 Quest，需在头显授权。监控数据通过手机本机 OSC 回环检查 |
| `-e camera yes` | 会打开真实相机、切换镜头与模型。请先在隔离包授权并安装三种追踪模型 |

## 仍需实机验收

- 0.7.0 的局域网模型已在手机和 Quest 3 上用合成音频验证。仍需手机锁屏共享，头显切到 VRChat，检查真实麦克风占用、持续字幕、延迟和续航。再测路由器禁用多播时的手输地址、切换网络、断开后重连，核对没有自动调用本地模型或付费账号。

- 在其他芯片上验证 Vulkan、骁龙 DSP 代际和 QNN 图匹配。天玑尚无专用 NPU 适配。分别检查小内存设备上模型加载、暂停和卸载后的可用内存。
- 在线服务本次使用模拟响应。实际服务商鉴权、可用模型、额度与端到端延迟需使用有权调用的测试账号核实。新运行库版本发布前应按[分发流程](development.zh-CN.md#按需分发)重新核对许可和分段下载。
- 在 PC 和 Quest 上分别确认默认连续字幕和仅在游戏开麦时识别。检查开关麦边界、快速切换、正常关麦尾句、换装、断线与重连。游戏静音不应关闭手机录音。用另一台客户端确认字幕可见性、覆盖顺序和限速。记录真实语音、不同口音与多语种下的等待时间。
- 用实体头显浏览器验证长时间跨设备操作、重连、权限变更和触控。在提供配对码的设备上核对真实服务发现、配对、端口变更和设备端撤销授权。仅有网络 ADB 的固件复测传统 TCP 首次授权。复测 Quest 监控在锁屏及网络切换后的行为。
- 用 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 核对头部对齐和追踪点地址。完成游戏内校准后，踏步、抬脚、前后移动和转身，比较超广角与 1× 的遮挡和脚滑。至少持续 30 分钟，对比开始及最后 5 分钟的有效帧率、延迟、温升和耗电，并观察同时开启字幕、监控和追踪的影响。见[追踪研究报告](tracking-research.zh-CN.md)。
