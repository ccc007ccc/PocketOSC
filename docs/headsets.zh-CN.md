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
- Quest 的负载监控和 [Android 设置入口](../app/src/main/kotlin/io/pocketosc/AppSettings.kt)有特定平台条件。PICO 使用系统默认设置入口。PICO 上的后台麦克风、与游戏同时运行、服务发现和设备驱动均待实测。

## 收集闪退反馈

请反馈者提供头显型号、PICO OS 版本、PocketOSC 版本，以及闪退前最后一步，例如点图标、进入字幕、连接共享设备或切回游戏。如果有崩溃记录，仅需该次 `io.pocketosc` 的异常名、第一段 `Caused by` 和相关调用栈。原生崩溃可提供信号名和涉及的库名。请先遮掉账号、地址、配对码和语音内容，无需发送完整系统日志。
