# PocketFBT 验收记录

2026-12-25，OnePlus PJZ110，Android 16，SM8750。以下为原型的本机记录。测试只向 127.0.0.1 发送 OSC，没有向外部设备发送，没有保存相机图像。真人 VRChat、佩戴头显的遮挡、步距精度及半小时热稳定性尚未验收。

## 已执行的检查

- 普通版干净构建、研究版调试构建和未签名 Release 构建成功。普通版与研究版各自的调试 APK 已通过 apksigner 验证。Release 和普通版均不含 ONNX 权重或 QNN 运行库。30 项 JVM 单测全部通过。最后一次离线 Android Lint 为 0 个错误，保留仅提供 ARM64 导致的 ChromeOS x86_64 警告。Gradle 提示存在未来版本弃用项，联网检查也会提示 CameraX 新版本。
- 手机前台短测确认首开选择物理超广角 3，能切到主摄 0，重开恢复手动选项。切换 Full、Lite、Fit1 后可以切回 Full，切换中终止先前会话。CameraX 输出旋转后 720 × 1280，前台短测界面上依次读到 29、29、31 分析 FPS。这是短窗口取样，可能包含无人帧，没有证明持续 28 个有效腰脚帧每秒。相机检查后改进了冷启动过期帧丢弃和状态文字，最终包重新做了回放测试。
- 仅在相机声明 REALTIME 且确认时间基准时显示从传感器时间戳到分析回调的交付时间。分析耗时从应用开始处理到推理、解算与提交完成，界面中的有效 FPS 只计入及时生成完整腰脚数据的帧。250 毫秒为原型过期保护阈值，未知时钟的来源从应用收到画面开始计时。工作线程发包前再次检查期限。该阈值高于性能目标，不能据此认定延迟达标。

## 公开深蹲样片回放

使用 [TensorFlow.js pose_squats.mp4](https://github.com/tensorflow/tfjs-models/blob/master/pose-detection/test_data/pose_squats.mp4)，720 × 1280、5 FPS、65 帧。用同一个第 21 号站立帧重复 12 次完成校准，随后按原采集时间间隔标记输入，尽快处理全部 65 帧。测试身高 170 cm、焦距 1200 px 均为假定值。每帧检查 OSC 地址和有限数，首次含头部对齐，最后输入空白图并检查停发。视频未包含独立的空间真值。

| 最终研究版中的模型 | 有效帧 | 模型适配器 P50 / P95，ms | 输入至本机收齐 OSC P50 / P95，ms | 腰高范围，m |
|---|---:|---:|---:|---:|
| MediaPipe Full | 65/65 | 23.0 / 29.1 | 23.7 / 30.5 | 0.45–0.91 |
| MediaPipe Lite | 65/65 | 21.2 / 25.7 | 21.9 / 26.6 | 0.45–0.88 |
| InstantHMR Medium Fit1 | 65/65 | 30.1 / 32.8 | 30.8 / 34.0 | 0.47–0.88 |

表中耗时含模型所需预处理，Fit1 还包含人体检测、裁剪和 CPU 身体解码。本机回环列另含解算、线程调度、编码、UDP 收取和验证。两列都不含视频解码、取景交付、Wi-Fi 或 VRChat 渲染。正式输出质量仍需实测。普通调试版的 Full 和 Lite 也分别通过了 65/65 帧回放。

在三个抽样帧上比对 Fit1 的 CPU 与 NPU 路径，39 个命名点的髋相对 3D 坐标最大差 6.5 mm，原图 2D 最大差 1.0 px。两种后端可能存在相同的估计误差。[独立原生探针](../tools/qnn-probe/README.md) 的约 3.2 ms 只反映合成输入的主网络推理。

## 复验

构建与安装同一配置的 app-debug.apk 和 app-debug-androidTest.apk。手机本机通过系统安装器或 pm install -r -t 安装，安装相同包名会覆盖当前版本。以下从仓库根目录的 Termux 发起。默认真机检查只跑四向旋转与 Full、Lite 空图测试。

    su -c 'am instrument -w io.pocketfbt.test/io.pocketfbt.DeviceChecks'

回放需要先取得固定样片，放进调试包的私有 files 目录，再在本机运行。仅用于有权限的本地调试设备。下载和校验在 Ubuntu 中执行。

    ubuntu bash tools/prepare-replay.sh
    su -c 'run-as io.pocketfbt sh -c "mkdir -p files && cat >files/pose_squats.mp4"' < .local/pose_squats.mp4
    su -c 'am instrument -w -e replay yes io.pocketfbt.test/io.pocketfbt.DeviceChecks'
    su -c 'run-as io.pocketfbt rm -f files/pose_squats.mp4'

前台检查会短暂打开相机。先在应用中允许相机，保持手机解锁，确认当前可占用前台后再单独运行。检查在本地模式进行，完成后恢复原来的镜头和输入项。查看输出中的 result=PASS 及 INSTRUMENTATION_CODE 为 -1。该自定义测试入口直接用 am instrument 调用。

    su -c 'am instrument -w -e camera yes io.pocketfbt.test/io.pocketfbt.DeviceChecks'

## 下一轮验收

先在 VRChat 的 OSC Debug 中核对一次性头部对齐和六个腰脚地址。完成游戏内校准后正面踏步 20 次，分别抬左右脚，前进 50 cm 再退回，观察扭膝、脚滑和转身后的左右恢复。超广角与 1× 在同一机位各试一次，再调整距离保持人体像高相近，分别戴和不戴头显。至少 30 分钟测开始与最后 5 分钟的有效帧率、温升、耗电和延迟分布。原始目标与多机决策条件见[研究报告第 8 节](../PocketFBT-research.zh-CN.md)。
