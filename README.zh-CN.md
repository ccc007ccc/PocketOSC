# PocketOSC

[English](README.md) · 简体中文

在 Android 手机上给 VRChat 发消息、把自己的话翻译成头顶字幕、用相机追踪身体和表情，或查看设备负载和心率。只装一份应用，头显、电脑或另一台手机上的浏览器也能用自己的麦克风输入语音和翻译字幕。

**[下载 PocketOSC.apk](https://github.com/ccc007ccc/PocketOSC/releases/latest/download/PocketOSC.apk)** · [版本说明与校验文件](https://github.com/ccc007ccc/PocketOSC/releases/latest) · [使用指南](docs/guide.zh-CN.md)

支持 Android 9 及以上的 ARM64 设备，界面可选简体中文、英语、日语和韩语。**只需安装 APK，打字发送无需下载模型。** 本机识别、翻译和追踪用到的文件会在确认后按需下载。

![PocketOSC 聊天、字幕、设备监控、全身追踪、面部捕捉和设置](docs/images/android-zh.webp)

## 先发一条消息

1. 手机与运行 VRChat 的设备连接同一可信局域网。在 VRChat 快捷菜单开启 OSC。Android 17 及以上请允许局域网访问。
2. 点顶部的 **选择设备 → 自动发现**。一体机选 Quest，PC VR 和桌面模式都选运行游戏的电脑。也可手动填写该设备的局域网 IPv4 和 UDP 端口，默认是 `9000`。
3. 在 **聊天** 输入短句，点 **发送一次**。其他玩家可能看到这条消息。想先在游戏里确认，选 **填入游戏草稿**。

**仅本机** 指运行 PocketOSC 的设备。两个应用都在同一台 Quest 上时，自动发现会选用本机地址 `127.0.0.1`。从手机发送到 Quest 时，请选头显的局域网地址。没看到消息时，检查是否选了 **不发送 OSC**，再用游戏内的 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 查看数据。UDP 发送成功无法证明对方已收到。

## 按你的玩法选择功能

| 想做什么 | 从哪里开始 | 需要准备 |
| --- | --- | --- |
| [长消息轮播](docs/guide.zh-CN.md#长消息怎么轮播) | 聊天 → 发送选项 → 分页与轮播 | 设每页停留时间和轮数。发新消息会中断旧轮播 |
| [按住说话](docs/guide.zh-CN.md#按住说话) | 聊天 → 麦克风 | 录音权限和识别模型。松手默认写入草稿 |
| [翻译文字](docs/guide.zh-CN.md#模型中心) | 聊天 → 翻译 | 只需翻译模型，可附带原文 |
| [自动翻译字幕](docs/translation.zh-CN.md) | 字幕 → 开启头顶字幕 | 录音权限、识别和翻译。可以选择多个目标语言 |
| [网页语音输入和字幕](docs/guide.zh-CN.md#网页控制) | 网页控制 → 允许浏览器麦克风 | 同一 Wi-Fi 下打开应用显示的 HTTPS 地址。可用本机模型，也可授权使用已配置的在线或局域网服务，无需 ADB |
| [监控设备和心率](docs/guide.zh-CN.md#监控与广播) | 监控 → 设备监控 | 用 ADB 查看 Android 设备负载，或单独连接蓝牙心率设备。可选模板广播读数 |
| [全身追踪](docs/guide.zh-CN.md#身体追踪) | 追踪 → 全身追踪 → 追踪点 | 可选仅腰部、3、5、6 点，或自定义八个部位，包括双肘。先用 MediaPipe Full 站直校准 |
| [面部捕捉](docs/guide.zh-CN.md#面部捕捉) | 追踪 → 面部捕捉 | 同时追踪脸、双手和上身。选「增强 · 吐舌」追踪舌头。可分别指定 Holistic 和 GLR 的处理器。支持原生面捕和 VRCFT v2。请核对[角色与手臂参数](docs/face-tracking.zh-CN.md) |

**用手机补双肘**时，在「全身追踪 → 追踪点 → 自定义」里保留左肘和右肘，再到游戏中重新校准。追踪数据来自手机相机。[Quest 3 的肘部追踪](docs/headsets.zh-CN.md#quest-3-的肘部追踪)

**头顶字幕对其他玩家可见，默认在游戏静音时也会发送。** 应用和浏览器麦克风均可在开启字幕前打开 **仅在 VRChat 开麦时识别**。检测有延迟，关麦前已确认的尾句会继续翻译和发送。私下交谈前请停止字幕。普通 HTTP 控制和 OSC 使用明文，请只在可信网络使用，结束后关闭网页控制。

## 模型与更新

- **本机推理**在模型中心查看所需流量和空间。低内存设备可先试 SenseVoiceSmall 和 Hy-MT3 1.8B Q3。支持的设备可对 GGUF 试用 Vulkan GPU 或骁龙 Hexagon NPU。见[兼容性](docs/components.zh-CN.md)和[测速](docs/offline-benchmark.zh-CN.md)。
- **[局域网模型](docs/guide.zh-CN.md#局域网模型)**让手机在后台完成离线识别和翻译。两端在 **设置 → 局域网模型** 中连接后，头显无需下载所选模型。请在两端安装相同版本，0.6.5 及更早版本不能与当前版本互连。
- **[扩展中心](docs/guide.zh-CN.md#扩展中心)**在 PocketOSC 内安装、更新和删除微信输入法普通话与 Vosk 中英离线识别。手机可以把识别服务共享给头显。扩展共享采用明文传输，只在可信局域网使用。
- **在线服务**可分别为语音识别和翻译选择百炼、硅基流动等平台。开启后，服务商会收到相应的语音片段或文字，可能计费。见[平台列表与隐私说明](docs/online.zh-CN.md)。
- 应用启动时会自动检查 GitHub 最新正式版。有更新时，底栏设置和「检查更新」入口显示红点。打开摘要后由你决定是否安装。运行库仍按需下载。

## 从源码构建

准备 JDK 21、Android SDK 37.2 和 Build-Tools 37.0.0，设置 `ANDROID_HOME`。在[开发环境](docs/development.zh-CN.md#从源码构建)的仓库根目录执行以下命令。

```sh
unset QAIRT_SDK_ROOT
bash tools/qnn-probe/fetch.sh
./gradlew :app:assembleDebug
```

普通构建无需模型权重或高通 SDK。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。

[开发与架构](docs/development.zh-CN.md) · [实机验收](docs/validation.zh-CN.md) · [模型来源与许可](docs/third-party.zh-CN.md) · [第三方声明](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC 是独立项目，与 VRChat 官方无关联。
