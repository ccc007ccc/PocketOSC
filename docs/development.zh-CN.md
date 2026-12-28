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

完成[基础构建准备](../README.zh-CN.md#从源码构建)后，普通 Gradle 构建仅把[已部署的清单](../app/engines/inference.txt)复制为 `assets/inference.txt`。它声明 GGUF CPU、可选 Vulkan、可选上游 Hexagon 和 QNN 语音识别支持，无需编译原生库。默认运行设备仍是 CPU。

### 按需分发

应用 v0.6.1 的适配器托管在 [engines-b13726-1](https://github.com/ccc007ccc/PocketOSC/releases/tag/engines-b13726-1)，仅用于组件下载。该预发布标签指向已有公开提交，不代表对应开发版源码或 APK 已发布。检查更新只看最新正式版。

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
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
git diff --check
```

涉及网页时用 Chromium 验证回环服务。涉及交互时检查明暗主题、窄窗、软键盘、触控和方向键。使用 `-PcomponentCheck` 的隔离包，默认采用本机 OSC 回环、合成音频和公开回放。单独记录实体头显、真人收音、相机与真实游戏接收的实测范围。交付前检查正式签名、包名、四语资源、原生库和安装包内容。
