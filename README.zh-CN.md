# PocketFBT

[English](README.md) · 简体中文

固定一部 Android 手机，用单目摄像头追踪一个人，通过局域网 OSC 把腰、双脚、双膝和可选的胸口位置与旋转发送给 VRChat。头和双手继续由头显和手柄追踪。当前原型支持 Android 9 及以上 ARM64 手机，实测机为一加 PJZ110（SM8750，Android 16）。

## 选择安装包

| 下载 | 适用场景 |
| --- | --- |
| [PocketFBT-Fit1.apk 完整版](https://github.com/ccc007ccc/PocketFBT/releases/latest/download/PocketFBT-Fit1.apk) | 骁龙 8 Elite（SM8750）用户想用 **Fit1 · NPU**，尤其适合拍不到头的小空间。同时内置 Full 和 Lite。**仅限非商业使用**，见[许可与声明](app/src/instant/assets/FIT1-NOTICES.md)。 |
| [PocketFBT.apk 标准版](https://github.com/ccc007ccc/PocketFBT/releases/latest/download/PocketFBT.apk) | 使用其他芯片，或希望安装更小的版本。内置 MediaPipe Full 和 Lite。 |

两版均无需 root 或电脑中转。手机和头显网页界面为简体中文。两个发布包使用同一包名和签名，任选一个安装即可，都能更新 v0.2.0 公开版。调试版签名不同，无法直接覆盖安装，卸载会清空设置。[更新说明和校验文件](https://github.com/ccc007ccc/PocketFBT/releases/latest)

**启用 Fit1** 时，点当前模型名（首次为 **MediaPipe Full**），选择 **Fit1 · NPU**，首次加载可能需要几秒。完整版配套高通 HTP V79 后端，其他机型的兼容性尚未验证。若初始化失败，可切回 Full 或 Lite。

## 第一次使用

1. **摆好手机**。小空间优先竖放，镜头对准腰部，退到能拍到双髋、膝和脚的位置。横放更方便左右移动。点 **打开相机**，首次优先后置超广角，找不到时尝试后置 1×。手选镜头出帧后会记住选择，也可以恢复自动选镜。
2. **先在本机试**。输入实际身高（厘米），VRChat IPv4 留空，选好模型和追踪点后点 **开始校准**。面向镜头站直，双脚略分并平放，保持静止至少一秒。短暂丢点会暂停计时，移动、明显转身或长时间丢点会使进度重置。手机和网页会提示需要调整的部位。
3. **看追踪结果**。预览线条表示看到了哪些关节，状态栏列出当前实际输出的追踪点。轮流抬脚、下蹲、转身，观察腰脚是否跟随。脚部太小可增加照明、适当靠近或换 1×。旋转手机、切镜头或模型、退到后台会停止追踪。移动支架或重置头显空间后也要重新校准。
4. **接入 VRChat**。停止追踪，确认手机与运行游戏的电脑或一体机网络互通，游戏已启用 OSC。填写目标单播 IPv4 和接收端口（默认 UDP 9000）。Android 17 及以上还会请求局域网权限。点 **校准并发送 OSC**，重新站好。
5. **在游戏里确认**。用 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 和 Tracker System 检查各点，再按 [VRChat FBT 指南](https://docs.vrchat.com/docs/full-body-tracking) 完成角色校准。更改点数后重新做游戏内校准。UDP 没有接收确认，停发某个点后游戏端多久释放仍需实测。

### 场地小或戴头显时

- **拍不到头**时，尽量保留双髋、双膝和双踝。解算器可用腿部建立站姿，完整版 Fit1 已通过从第一帧就不拍头的裁剪回放。Full 和 Lite 在同一测试中需要先拍到完整人体，再靠近镜头。
- **拍不到脚**时，双肩和双髋可用于估算地面并追踪腰部。站姿应尽量直立。界面会标注估算地面，精度受体型与视角影响。脚重新入镜后可恢复输出，条件允许时建议全身重新校准。
- **选择点数**时，3 点为腰和双脚，默认 5 点加双膝，6 点再加胸口，胸口需要双肩可见。单个脚或膝丢失会暂停该点，腰部无法定位时整帧停发。防抖默认“稳定”，也可在追踪中切换“均衡”或“灵敏”。

### 用头显浏览器控制

打开相机，点 **VR 网页**，确认后在同一可信 Wi-Fi 的头显浏览器里输入手机显示的完整 HTTP 地址。网页可以看骨架与状态、调镜头和模型、选点数、改防抖、开始和重做校准、停止追踪。无需配对码，当前网页服务只接受首个控制端 IP，刷新可以重连。换设备时在手机上关闭并重新开启网页。

网页传输骨架、状态和设置，不传相机原图。网页控制和 OSC 都是明文，开启期间同一局域网内抢先连接的人可以控制追踪和修改目标地址。断开浏览器后手机仍可继续追踪，结束时点 **停止追踪** 并关闭网页。关闭相机、切到后台或 Wi-Fi 地址改变会关闭网页服务。

应用在手机前台处理图像，不录制画面。身高、地址、镜头、模型、点数和防抖选项保存在手机上。MediaPipe Tasks 会向 Google 发送使用和性能统计，详见 [MediaPipe 隐私说明](https://github.com/google-ai-edge/mediapipe#privacy-notice)。

## 模型和输出

| 选项 | 当前用途 | 注意事项 |
|---|---|---|
| MediaPipe Full | 首次使用的基线 | 带人体检测和连续追踪，先检查机位与校准 |
| MediaPipe Lite | 低开销对照 | 远距离脚部和遮挡要实测 |
| Fit1 · NPU | 非商业完整版，已在 SM8750 验证 | 首次加载约数秒，NPU 不可用时可手动切回 Full 或 Lite |

Fit1 用 EfficientDet Lite0 FP16 检测人体，GPU 检测与当前帧姿态估计可以并行。短时复用的是裁剪框，每帧姿态仍由当前图像推理。检测器遇到可捕获的 GPU 初始化或运行异常会改用 CPU。Medium Fit1 主网络经 ORT QNN HTP 运行并禁用主图 CPU 回退，MHR 身体图默认由 6 个 CPU 线程解码。Fit1 用检测分数、画面边界和重投影误差筛选关节，多人同框时可能切换目标。

协议按 [VRChat OSC Trackers](https://docs.vrchat.com/docs/osc-trackers) 组织。每次校准首次有效输出时发送一次头部位置和偏航对齐。各点独立发送位置（米）和旋转（度），编号固定为腰 1、左脚 2、右脚 3、左膝 4、右膝 5、胸口 6。丢失的点不占用其他编号。

**当前限制**包括单目深度漂移、相机内参近似、遮挡下的推测关节和足部滚转欠约束。当前使用站姿和身高估计地面与朝向，没有持久化精确畸变标定、重力融合、多机同步或头腕回传。[架构与选型](PocketFBT-research.zh-CN.md) 给出长期方案，[验收记录](docs/validation.zh-CN.md) 区分已验证功能、性能读数和后续实测。

## 从源码构建

在常规 Android 开发环境中，将 ANDROID_HOME 指向 SDK 目录，使用 JDK 21、SDK 37.2 和 Build-Tools 37.0.0。在仓库根目录运行以下命令。首次构建会下载依赖和两个经过 SHA-256 校验的模型。本地生成的 Release 需要自行签名。

    ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
    python3 tools/verify-apk.py standard app/build/outputs/apk/release/app-release-unsigned.apk

如需非商业完整版，请先阅读[附加许可](app/src/instant/assets/FIT1-NOTICES.md)。下载脚本需要 Bash、curl、unzip 和 sha256sum。Gradle 只从已忽略的 `.local/qnn/` 目录取用[校验清单](tools/qnn-probe/inputs.sha256)中列出的文件。APK 的 `assets/licenses/` 内附 SAM 协议、高通许可及第三方声明。两个 Release 构建任务分别输出到各自的目录。

    bash tools/qnn-probe/fetch.sh
    ./gradlew -PinstantHmr=true :app:lintFit1Release :app:assembleFit1Release
    python3 tools/verify-apk.py fit1 app/build/outputs/apk/fit1Release/app-fit1Release-unsigned.apk

### 在 ARM64 手机的 Ubuntu chroot 中构建

以下命令在项目根目录的 Termux 发起，Gradle、下载及交叉编译由真实 Ubuntu chroot 执行。已有 chroot 会话时直接在其中执行对应的内部命令。开发环境用 JDK 21、Gradle 9.8.0、AGP 9.4.1、SDK 37.2 和 Build-Tools 37.0.0。沿用工具链设置的本机 ARM64 AAPT2。未跟踪的 local.properties 指向共享 SDK 和 /usr 下的 CMake。首次构建需要联网获取依赖及经 SHA-256 校验的两个 MediaPipe 模型。

    ubuntu gradle --no-daemon :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
    ubuntu python3 tools/verify-apk.py standard app/build/outputs/apk/debug/app-debug.apk

完整版调试包使用相同的 Debug 输出位置。请保留许可文件，勿将本机素材、模型权重、运行库或签名密钥提交到 Git。只编译 APK 时，下载构建输入即可。另做[原生探针测试](tools/qnn-probe/README.md)时才需要 prepare.sh 和 NDK。

    ubuntu bash tools/qnn-probe/fetch.sh
    ubuntu gradle --no-daemon -PinstantHmr=true :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
    ubuntu python3 tools/verify-apk.py fit1 app/build/outputs/apk/debug/app-debug.apk

旧版开发环境也需执行一次 fetch.sh 来补齐许可文件。完整版可用 `-PdetectorGpu=false` 单独将人体检测改用 CPU，用 `-PbodyThreads=6` 指定身体解码线程数。`assembleRelease` 始终使用标准模型。构建后可按[真机测试步骤](docs/validation.zh-CN.md)运行回放和相机检查。

## 代码入口

- [MainActivity](app/src/main/java/io/pocketfbt/MainActivity.java) 管理前台、权限、配置与会话。CameraX 只保留待分析的最新图像。预览镜像留在绘制层。
- [PoseEstimator](app/src/main/java/io/pocketfbt/pose/PoseEstimator.java) 将竖直、未镜像的帧转为统一的 Observation。研究适配器在 [src/instant](app/src/instant)。
- [PoseSolver](core/src/main/java/io/pocketfbt/solve/PoseSolver.java) 拟合根平移，固定标定比例，处理足接触和滤波。[TrackerOutput](core/src/main/java/io/pocketfbt/osc/TrackerOutput.java) 在独立线程处理新鲜位姿和一次性对齐。

PocketFBT 是独立项目，与 VRChat 官方无关联。模型及依赖的相关说明见[第三方组件声明](app/src/main/assets/THIRD_PARTY_NOTICES.txt)。
