# PocketFBT

用一部固定的 Android 手机追踪一个人的腰和双脚，通过局域网 OSC 发送给 VRChat。头和双手继续由头显与手柄追踪。当前原型支持 Android 9 及以上 ARM64 手机，实测机为一加 PJZ110（SM8750，Android 16）。

## 第一次使用

1. 固定手机并点 **打开相机**。首次优先可用的后置超广角，找不到时尝试后置 1×。点镜头按钮可以手动切换或恢复自动选镜。手动选择会在新镜头出帧后记住。
2. 先用默认的 **MediaPipe Full**，填实际身高，单位厘米。保持 VRChat IPv4 为空，点 **开始校准**，走到画面中央，朝镜头站直，双脚略分，静止至少一秒。肩、髋、膝、脚踝、脚跟和前脚掌都需要清楚入镜。戴头显不要求鼻尖可见。
3. 进度满后，尝试抬左脚、抬右脚和下蹲。画面中的线条表示模型观测。状态栏会显示是否得到完整的腰脚位姿。脚部太小时可增加照明、适当靠近或换 1×。换镜头、换模型、退到后台都会停止追踪。移动支架或重置头显空间后需手动停止并重新校准。
4. 准备联机时点 **停止追踪**。确认手机与运行 VRChat 的电脑或一体机在可互访的网络，游戏已启用 OSC。填写运行游戏的设备的单播 IPv4 地址和接收端口，默认 UDP 9000。Android 17 及以上还会请求局域网权限。点 **校准并发送 OSC**，重新站好。只有校准完成且腰脚有效时才发送。
5. 在游戏内用 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 和 Tracker System 检查三个点的位置，再按 [VRChat FBT 指南](https://docs.vrchat.com/docs/full-body-tracking) 完成角色校准。手机发出 UDP 包没有接收确认。丢脚会暂停输出，游戏端是否及时释放追踪器仍需实测。

应用前台处理图像，不录制相机画面。目标地址、身高、镜头和模型选择保存在手机上。协议按 [VRChat OSC Trackers](https://docs.vrchat.com/docs/osc-trackers) 组织，每次校准首次出帧发送一次头部位置和偏航对齐，之后每个有效帧发送腰 1、左脚 2、右脚 3 各自的位置和旋转。位置用米，旋转用度。请只在可信的局域网使用，OSC 数据没有加密。

## 选哪个模型

| 选项 | 当前用途 | 注意事项 |
|---|---|---|
| MediaPipe Full | 首次使用的基线 | 带人体检测和连续追踪，先检查机位与校准 |
| MediaPipe Lite | 需要较低推理耗时时对照 | 远距离脚部和遮挡要实测 |
| Fit1 · NPU | 本地非商业研究版，供 SM8750 验证 | 首次加载约数秒，NPU 不可用时可手动切回 Full 或 Lite |

Fit1 取 Lite 模型包中的人体检测器，逐帧选得分最高的一人。Medium Fit1 经 ORT QNN HTP 运行并禁用主图 CPU 回退，MHR 身体图由 CPU 解码。采用两趾中点和脚跟估计前向。Fit1 没有逐点可见度，使用检测分数、画面边界和重投影误差筛选。多人同框可能切换目标。

**当前限制**包括单目深度漂移、相机内参近似、遮挡下的推测关节和足部滚转欠约束。当前使用站姿和身高估计地面与朝向，没有持久化精确畸变标定、重力融合、多机同步或头腕回传。[架构与选型](PocketFBT-research.zh-CN.md) 给出长期方案，[验收记录](docs/validation.zh-CN.md) 区分已验证功能、性能读数和后续实测。

## 在本机构建

以下命令在项目根目录的 Termux 发起，Gradle、下载及交叉编译由真实 Ubuntu chroot 执行。已有 chroot 会话时直接在其中执行对应的内部命令。开发环境用 JDK 21、Gradle 9.8.0、AGP 9.4.1、SDK 37.2 和 Build-Tools 37.0.0。沿用工具链设置的本机 ARM64 AAPT2。未跟踪的 local.properties 指向共享 SDK 和 /usr 下的 CMake。首次构建需要联网获取依赖及经 SHA-256 校验的两个 MediaPipe 模型。

    ubuntu gradle --no-daemon :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
    ubuntu python3 tools/verify-apk.py standard app/build/outputs/apk/debug/app-debug.apk

常规构建仅带 Full 和 Lite。研究版使用同一包名和输出位置，构建前请先阅读 [非商用权重及运行库说明](tools/qnn-probe/README.md)。模型和运行库保存在已忽略的 .local/qnn 目录。不要上传研究版 APK 或将这些资源提交到仓库。

    ubuntu bash tools/qnn-probe/prepare.sh
    ubuntu gradle --no-daemon -PinstantHmr=true :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
    ubuntu python3 tools/verify-apk.py research app/build/outputs/apk/debug/app-debug.apk

Release 即使开启该属性也采用标准模型。签名和分发许可需在发布前单独处理。构建后可按[真机测试步骤](docs/validation.zh-CN.md)运行回放和相机检查。

## 代码入口

- [MainActivity](app/src/main/java/io/pocketfbt/MainActivity.java) 管理前台、权限、配置与会话。CameraX 只保留待分析的最新图像。预览镜像留在绘制层。
- [PoseEstimator](app/src/main/java/io/pocketfbt/pose/PoseEstimator.java) 将竖直、未镜像的帧转为统一的 Observation。研究适配器在 [src/instant](app/src/instant)。
- [PoseSolver](core/src/main/java/io/pocketfbt/solve/PoseSolver.java) 拟合根平移，固定标定比例，处理足接触和滤波。[TrackerOutput](core/src/main/java/io/pocketfbt/osc/TrackerOutput.java) 在独立线程处理新鲜位姿和一次性对齐。
