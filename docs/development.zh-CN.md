# PocketOSC 开发约定

[使用与构建](../README.zh-CN.md) · [组件管理](components.zh-CN.md) · [验收记录](validation.zh-CN.md)

## 工程目录

| 位置 | 职责 |
| --- | --- |
| `core/src` | 姿态数据、解算、OSC 编解码及 JVM 单测 |
| `app/src/main/{java,kotlin}/io/pocketosc` | 手机会话、硬件、网络、模型和界面 |
| `app/src/main/cpp` | 文字翻译、CPU 语音识别与可选 QNN 语音识别适配器 |
| `app/src/main/assets/web` | 可离线使用的网页控制端 |
| `app/src/test`、`app/src/androidTest` | JVM 测试、Android 隔离包实机检查 |
| `tools`、`docs` | 依赖准备和复验脚本、架构与使用说明 |
| `.local` | 本地依赖缓存、临时回放和验收输出，Git 忽略 |

- 环境准备见[构建指南](../README.zh-CN.md#从源码构建)。签名信息通过环境变量传入。`local.properties`、签名文件、真实设备数据、回放和下载缓存留在版本库外。

## 代码边界

- 包名、命名空间用 `io.pocketosc`，包路径与源码目录一致。应用私有 JNI 库以 `libpocketosc_` 开头。改动 JNI 接口时同步核对 Kotlin 声明、C++ 导出、R8 规则和打包检查。
- `core` 只放 JVM 可独立测试的位姿数据、解算与 OSC 编码。Android 权限、相机和服务由 `app` 接入。按功能放置业务代码和对应测试。`PocketSession` 协调手机、通知与网页，发送和推理共用会话规则。
- 视图放在 `ui` 的对应功能目录。页面横滑让标题与选中块跟随同一分页进度，直接拖动导航才触发镜片形变。玻璃控件的采样层应独立于控件自身。保留低版本系统、减少透明效果和 Quest 窗口路径。
- 网页资源集中于 `app/src/main/assets/web`。增减资源时同步 `RemotePanel` 和 APK 清单。手机与网页的语言选项保持一致，文案和格式参数覆盖所有语言。
- 模型与可选运行库由组件中心按需获取、验证、租用和释放。变更版本时核对来源、许可证、摘要和依赖，更新签名清单与测试。合成测速样音的内容固定，设备录音、模型文件、外部 SDK 和构建产物不得入库。

## 提交前检查

在 Git 工作区根目录运行与改动相关的检查。结构检查只需要 Git 和 Python 3，运行库检查需要先准备固定版本的 AAR。复验条件和命令见[验收记录](validation.zh-CN.md#复验)。

```sh
python3 tools/check-project.py
python3 tools/runtime-catalog.py
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
git diff --check
```

涉及网页时用 Chromium 验证回环服务。涉及交互时检查明暗主题、窄窗、软键盘、触控和方向键。使用 `-PcomponentCheck` 的隔离包，默认采用本机 OSC 回环、合成音频和公开回放。单独记录实体头显、真人收音、相机与真实游戏接收的实测范围。交付前检查正式签名、包名、四语资源、原生库和安装包内容。
