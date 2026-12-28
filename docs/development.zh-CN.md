# PocketOSC 开发约定

[使用与构建](../README.zh-CN.md) · [组件管理](components.zh-CN.md) · [验收记录](validation.zh-CN.md)

## 工程目录

| 位置 | 职责 |
| --- | --- |
| `core/src` | 姿态数据、解算、OSC 编解码及 JVM 单测 |
| `app/src/main/{java,kotlin}/io/pocketosc` | 手机会话、硬件、网络、模型和界面 |
| `app/src/main/cpp` | GGUF 文字翻译和识别、可选 Vulkan 与 Hexagon 支持、QNN 识别适配器 |
| `app/src/main/aidl/io/pocketosc/translation` | GPU 和 NPU 私有进程的模型会话接口 |
| `app/src/main/assets/web` | 可离线使用的网页控制端 |
| `app/src/test`、`app/src/androidTest` | JVM 测试、Android 隔离包实机检查 |
| `tools`、`docs` | 依赖准备和复验脚本、架构与使用说明 |
| `.local` | 本地依赖缓存、临时回放和验收输出，Git 忽略 |

环境准备见[构建指南](../README.zh-CN.md#从源码构建)。签名信息通过环境变量传入。`local.properties`、签名文件、真实设备数据、回放和下载缓存留在版本库外。

## 代码边界

- 包名、命名空间用 `io.pocketosc`，包路径与源码目录一致。应用私有 JNI 库以 `libpocketosc_` 开头。改动 JNI 接口时同步核对 Kotlin 声明、C++ 导出、R8 规则和打包检查。
- `core` 只放 JVM 可独立测试的位姿数据、解算与 OSC 编码。Android 权限、相机和服务由 `app` 接入。按功能放置业务代码和对应测试。`PocketSession` 协调手机、通知与网页，发送和推理共用会话规则。
- 视图放在 `ui` 的对应功能目录。页面横滑让标题与选中块跟随同一分页进度，直接拖动导航才触发镜片形变。玻璃控件的采样层应独立于控件自身。保留低版本系统、减少透明效果和 Quest 窗口路径。
- 网页资源集中于 `app/src/main/assets/web`。增减资源时同步 `RemotePanel` 和 APK 清单。手机与网页的语言选项保持一致，文案和格式参数覆盖所有语言。
- [在线账号](online.zh-CN.md)由手机管理，语音和文字任务分别取得本次会话的授权。控制网页不能改账号、读取密钥、启动录音或代为调用在线推理。网络适配测试应使用合成请求及模拟服务，检查异常信息、日志和网页状态不含凭据或服务商返回的原始错误。
- 模型与可选运行库由组件中心按需获取、验证、租用和释放。变更版本时核对来源、许可证、摘要和依赖，更新签名清单与测试。合成测速样音的内容固定，设备录音、照片、视频、模型文件、外部 SDK 和构建产物不得入库。
- [公开回放](validation.zh-CN.md#公开样片)只放在 `.local` 和隔离包的私有目录。不得将个人素材、截帧、原始转写或可识别个人的测试输出放入 Git、APK 或运行库 ZIP。文档中的两张界面预览使用隔离包的模拟数据，更新前逐张检查内容。
- Git 忽略规则不影响 Android 的资源收集。工程检查、`:app:checkMediaInputs` 和 [APK 校验](../tools/verify-apk.py)共用[媒体扩展名清单](../tools/media-extensions.txt)。增补格式时同步更新 `.gitignore`。构建前检查应用和核心库的资源目录，唯一允许的样音按长度和摘要核对。正式包校验还会用 AAPT2 将压缩后的图片文件名映射回资源名，核对仅保留 AppCompat 控件图片。

## 可选原生后端

[Gradle 构建脚本](../app/translation.gradle)调用 [CMake](../app/src/main/cpp/CMakeLists.txt) 编译 Android ARM64 原生库。在仓库根目录先完成[基础构建准备](../README.zh-CN.md#从源码构建)。默认 GGUF 使用 CPU。下列选项独立生效，每次运行 Gradle 都要传入需要的属性。切换配置后核对 APK 索引与运行库 ZIP，二者需要来自同一次构建。

### 按需分发

`:app:packageInference` 使用 [engine_pack.py](../tools/engine_pack.py) 生成 `app/build/outputs/engines/PocketOSC-engine-…-arm64.zip` 和签入 APK 的 `assets/inference.txt`。前者包含本次启用的适配器与 DSP 程序。后者列出文件名、版本、长度、偏移以及压缩前后的 SHA-256。应用无法用其他构建的不同内容替代对应文件。切换构建选项前请另存需要保留的配套产物。

- 本地开发默认使用文件导入，索引首行的来源为 `-`。把配套 ZIP 交给设备即可。不要在测试时将下载目录中的同名文件直接当作已安装组件。
- 有权分发且已准备好托管时，给 Gradle 传入 `-PengineBaseUrl`，值为无凭据、查询串和片段的 HTTPS 目录地址。脚本追加 ZIP 文件名。服务器需能按原始字节响应单个 Range 请求，保留各版本的文件。发布前用实际地址核验压缩区间和 SHA-256。
- `verify-apk.py` 默认从输出目录查找索引指定的 ZIP，也可用 `--engine-pack` 指定副本。保留相同的编译参数与本机输出以便检查各段。构建和校验均不会自动创建 GitHub Release。

### Vulkan

运行 `bash tools/fetch-translation.sh --vulkan` 取得固定版本的 llama.cpp、Vulkan-Headers、Shaderc、glslang、SPIRV-Tools 和 SPIRV-Headers。构建时添加 `-Pvulkan=true`。[Vulkan.cmake](../app/src/main/cpp/Vulkan.cmake) 校验本地源码，手机运行时由系统提供 Vulkan 驱动。验证设备需支持 Vulkan 1.2 和 SPIR-V 1.5。

### Hexagon

[GGUF 的 Hexagon 后端](../app/src/main/cpp/Hexagon.cmake)分成 DSP 程序和 Android 适配代码。前者需要 x86_64 Linux 主机上的 Qualcomm Hexagon SDK 6.7.0.0 和 Tools 21.0.04。后者使用构建应用的 Android NDK。

1. 在已获 SDK 使用授权的 x86_64 Linux 构建环境中，将 `HEXAGON_SDK_ROOT` 指向 SDK 根目录。本项目使用 DECK 时，这一步和 DSP 编译都在该机的 `dev` 容器内执行。
2. 在同版本仓库根目录运行 `bash tools/fetch-translation.sh`，再运行 `bash tools/build-hexagon.sh`。[脚本](../tools/build-hexagon.sh)会核对归档摘要，生成 V73、V75、V79、V81、V85 的 DSP 程序、QAIC 接口和本地编译所需头文件。可通过前两个位置参数分别指定 llama.cpp 归档和输出目录。
3. 如果在另一个有权使用这些输入的环境中构建 Android 应用，请把生成目录下的 `include`、`interface`、`lib` 放到该环境仓库的 `.local/translation/hexagon/`。Android 依赖及工具链仍由该主机自行准备。不要将整个 SDK、头文件、接口或二进制产物提交到仓库。
4. 构建时加 `-Phexagon=true`。[打包脚本](../tools/engine_pack.py)检查 ELF 和路径信息，将五个 DSP 程序作为独立条目加入运行库 ZIP。校验和重压缩时加 `--hexagon`，保留同一构建的本地 DSP 文件，以便逐项比对解压内容。

**含 Hexagon 的构建用于本地验证。** 公开分发前须另行确认适用的 Qualcomm 许可和再分发范围。[第三方许可](third-party.zh-CN.md)列出模型、推理引擎和依赖的来源。

### QNN 识别

将 `QAIRT_SDK_ROOT` 指向有权使用的 Qualcomm QAIRT 2.53.0 SDK，其中应有 `include/QNN/QnnInterface.h`。Gradle 检测到该变量时编译 [QNN 适配器](../app/src/main/cpp/qnn_asr/README.md)。未启用时请取消该环境变量。适配器进入单独的运行库 ZIP。高通运行库和按芯片预编译的识别模型在应用内按需下载，无需构建 GGUF 的 Hexagon 后端。校验和重压缩时加 `--qnn-asr`。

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
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
git diff --check
```

涉及网页时用 Chromium 验证回环服务。涉及交互时检查明暗主题、窄窗、软键盘、触控和方向键。使用 `-PcomponentCheck` 的隔离包，默认采用本机 OSC 回环、合成音频和公开回放。单独记录实体头显、真人收音、相机与真实游戏接收的实测范围。交付前检查正式签名、包名、四语资源、原生库和安装包内容。
