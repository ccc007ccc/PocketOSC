# Quest 与 PICO 的二维窗口兼容性

[开发指南](development.zh-CN.md) · [使用指南](guide.zh-CN.md) · [复验](validation.zh-CN.md#复验)

**建议两类头显继续共用一个 ARM64 APK。** PocketOSC 只需要 Android 二维窗口。2026 年 12 月 29 日根据厂商文档、0.6.5 发布包和当前源码核查。未在 PICO 实机上验证，尚不能确认用户反馈的闪退原因。

## 文档与清单

| 检查项 | 官方资料与结论 |
| --- | --- |
| 普通二维应用的历史故障 | [PICO OS 5.8.0 官方更新说明](https://developer-cn.picoxr.com/en/blog/en_os580/)记录修复了部分 Android 二维应用无法下载、安装或打开，以及部分应用显示异常的问题。这说明 PICO 系统层曾有影响普通侧载应用的兼容缺陷，但更新说明没有列出具体触发条件，也不能据此判断当前用户的固件仍有同一问题。 |
| PICO 的最低系统要求 | [PICO 首次发布规则](https://developer-cn.picoxr.com/document/distribute/app-publish-first-version/)将 Android 兼容应用、OpenXR 应用和 Spatial 应用分列。包含 PICO 4 或 Neo3 时，安装包的 `minSdkVersion` 须 ≤ 29，仅面向 PICO 4 Ultra 时须 ≤ 34。0.6.5 为 28，符合这两项门槛。商店的最低版本规则不能保证每个固件上的侧载应用都能启动。 |
| PICO 的应用类型 | [PICO OS 6 常见问题](https://developer-cn.picoxr.com/document/discover/faqs-for-project-swan-and-pico-os-6/)明确说明可直接运行标准 Android 应用。此结论只针对 OS 6。[迁移到 Spatial SDK](https://developer-cn.picoxr.com/document/spatial-sdk/port-android-apps/)时的 SDK 要求不适用于当前二维窗口。无需加入沉浸式入口、OpenXR 加载器或 VR 元数据。 |
| Quest 窗口 | [Meta 的 Android 应用移植指南](https://developers.meta.com/vr/documentation/android-apps/port-an-existing-app/)支持在同一 APK 中按运行环境调整。保留标准 `MAIN/LAUNCHER`、可调整大小的 1024 × 640 dp 初始窗口和自由旋转。此处讨论 GitHub 安装包，未申请商店审核。 |
| 硬件与 ABI | [清单](../app/src/main/AndroidManifest.xml)和 0.6.5 发布 APK 中相机、自动对焦、触摸屏与麦克风均为可选。APK 仅提供 `arm64-v8a` 原生库。需要系统支持 64 位 Android 应用。 |

## 当前源码的防护

- [设备判断](../app/src/main/kotlin/io/pocketosc/DeviceProfile.kt)在原有 Quest 识别上增加 PICO 品牌、制造商及部分零售型号。还检查 Android 的 [VR 头显界面模式](https://developer.android.com/reference/android/content/res/Configuration#UI_MODE_TYPE_VR_HEADSET)，或同时具备 [VR 头部跟踪](https://developer.android.com/reference/android/content/pm/PackageManager#FEATURE_VR_HEADTRACKING) 且没有触屏的设备。厂商字段与能力声明可能随固件变化。
- 头显使用大点击区域和手机追踪提示。PICO 与其他未实测头显使用实色控件，保留 Quest 已有的简化效果。低于 Android 12 的旧版原本就不启用玻璃主题，不能将所有闪退归因于图形效果。
- [主界面](../app/src/main/java/io/pocketosc/MainActivity.java)按需创建相机预览，仅在相机打开时订阅显示变化。系统无法提供 DNS-SD 服务时，保留手动地址输入。上述改动均为预防措施。
- Quest 的负载监控和 [Android 设置入口](../app/src/main/kotlin/io/pocketosc/AppSettings.kt)有特定平台条件。PICO 使用系统默认设置入口，无法打开应用详情时再试应用列表。PICO 上的后台麦克风、与游戏同时运行、服务发现和设备驱动均待实测。

## Quest 3 的肘部追踪

Quest 3 支持上半身追踪。[Meta Movement SDK](https://developers.meta.com/horizon/documentation/unity/move-body-tracking/) 说明，高精度的 Inside-Out Body Tracking（IOBT）可提供肘部和更准确的脊柱位置。系统负载较高时可能退回低精度，即使骨架接口可用，也可能缺少这些能力。

**在 VRChat 占用 XR 输入焦点时，没有找到公开、受支持的接口让另一个普通 Android 二维应用持续取得这套关节数据。** [XR_FB_body_tracking](https://raw.githubusercontent.com/KhronosGroup/OpenXR-Docs/main/specification/sources/chapters/extensions/fb/fb_body_tracking.adoc) 创建身体追踪器需要 `XrSession`。失去输入焦点时，`xrLocateBodyJointsFB` 可以返回 `isActive = false`，此时位置和旋转均无效。[OpenXR 的会话规范](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrSessionState.html)规定同一时刻只有一个会话能获得 XR 输入焦点。即使应用有身体追踪权限，或用前台服务维持进程，也无法借此取得另一个应用的 XR 会话。

[VRChat 的 OSC 追踪器接口](https://docs.vrchat.com/docs/osc-trackers)可以接收最多八个追踪器，包含双侧上臂。它没有说明每个客户端版本是否直接使用 Quest 的 IOBT。[全身追踪](guide.zh-CN.md#身体追踪) 的替代数据源是外部手机相机。只想补双肘时，选择自定义 7、8，保留肩、肘和髋部在画面中。在游戏内重新校准并检查角色。以上结论来自公开接口和本机回环，尚未实测 Quest 3 与 VRChat 同时运行时的骨架读取和角色表现。

## PICO 游戏后台字幕

2027 年 1 月 1 日核对了 [PICO 麦克风设计指南](https://developer-cn.picoxr.com/document/pico-unity-pico-xr-guide/improve-microphone-related-designs/)、Android 的[麦克风前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone)、[音频输入共享规则](https://developer.android.com/media/platform/sharing-audio-input)和[系统静音标记](https://developer.android.com/reference/android/media/AudioRecordingConfiguration#isClientSilenced())。PICO 指南强调由用户开启、提示收音状态和提供停止入口。Android 允许已获得权限的应用在窗口可见时启动麦克风前台服务。两个普通应用争用麦克风时，系统可能只给其中一个提供声音。没有查到普通侧载应用可保证持续收音的 PICO 接口。

- 0.7.1（27）仅为 PICO 应用内手动开启的自动字幕增加后台处理。前台服务启动后，尝试申请 30 分钟的 [CPU 唤醒锁](https://developer.android.com/develop/background-work/background-tasks/awake/wakelock)，在持续收音时每 20 分钟续期。系统暂停收音或用户停止时释放。唤醒锁不点亮屏幕，也无法阻止固件结束进程。已有的字幕会话会保留所用的本机模型。
- Android 10 及以上报告系统静音时，保留同一个录音器等待。暂停期间不提交新音频，恢复时清除旧缓冲和未发送的字幕。如果开启 **仅在 VRChat 开麦时识别**，还要重新确认游戏开麦区间。游戏正常关麦仍会完成已确认的尾句。已经上传的音频无法撤回。
- 没有系统静音标记时，若录音短暂停顿，或系统还未重新报告原来的输入设备，应用会等待约一秒。等待期间的音频不参与识别。超时、录音器报错、输入设备变化、服务被终止或用户主动停止时，需要重新开启。不会自动重启应用、抢占音频焦点或更改系统电池策略。部分固件可能只返回无声数据，且没有静音标记。此时无法从声音大小判断游戏是否独占麦克风。
- Quest、手机、按住听写和浏览器收音沿用原来的后台策略。当前仅在手机私有窗口进行了[模拟复验](validation.zh-CN.md#聊天布局和识别)。实机应分别检查游戏不开麦、开麦、释放麦克风、正常关麦和主动停止，确认没有漏发、重复发送或停止后补发。

## 收集闪退反馈

请反馈者提供头显型号、PICO OS 版本、PocketOSC 版本，以及闪退前最后一步，例如点图标、进入字幕、连接共享设备或切回游戏。如果有崩溃记录，仅需该次 `io.pocketosc` 的异常名、第一段 `Caused by` 和相关调用栈。原生崩溃可提供信号名和涉及的库名。请先遮掉账号、地址、配对码和语音内容，无需发送完整系统日志。
