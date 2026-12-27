# PocketOSC 验收记录

[使用指南](../README.zh-CN.md) · [组件管理](components.zh-CN.md) · [离线测速](offline-benchmark.zh-CN.md) · [复验步骤](#复验)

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

按[构建说明](../README.zh-CN.md#从源码构建)准备依赖。手机开发环境中的依赖、Gradle 任务、样片下载和浏览器脚本均在同一个真实 Ubuntu chroot 会话中运行。涉及 QNN 识别时，构建前还要配置 [QAIRT SDK](qnn-asr.zh-CN.md)。在仓库根目录构建隔离包和仪器测试包。

```sh
./gradlew -PcomponentCheck :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

在 Android 设备上安装对应的 `io.pocketosc.check` 和 `io.pocketosc.check.test`。普通 Debug 的包名为 `io.pocketosc.debug`。以下 `su` 命令从手机 Termux 的仓库根目录运行，调用 Android 自带的仪器测试。每项检查应返回 `result=PASS` 和 `INSTRUMENTATION_CODE: -1`。测试入口见 [DeviceChecks](../app/src/androidTest/java/io/pocketosc/DeviceChecks.java)。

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

### 聊天、布局和识别

手机解锁后逐项执行。布局检查会占用前台。手动翻译需先在隔离包安装 Hy-MT3。固定样音对照另需 SM8750、含 QNN 识别适配器的构建、CPU 与 QNN 两套识别模型及依赖。最后一条命令用前台窗口避免系统冻结长时间运行的检查，并等待组件扫描完成。

```sh
su -c 'am instrument -w -e layout yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e manualSpeech yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e manualMt yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'am instrument -w -e foreground yes -e qnnAsr yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

### 网页

先在 Termux 启动临时回环服务。要覆盖离线中译英，请先在隔离包安装 Hy-MT3，否则浏览器脚本会跳过该项。

```sh
su -c 'am instrument -w -e controller yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
```

保持上面的仪器测试运行。在同一部手机的 Ubuntu chroot 中，使用已经准备好 Playwright 和 Chromium 的 Python 环境，运行 `python3 tools/check-controller.py http://127.0.0.1:<端口>`，将 `<端口>` 替换为此轮控制服务输出的端口。服务等待窗口为 120 秒，同时核对浏览器脚本与手机仪器测试的结果。

### 公开样片

在 Ubuntu chroot 内执行 `bash tools/prepare-replay.sh`。[准备脚本](../tools/prepare-replay.sh) 会下载并核对公开样片的 SHA-256。先在隔离包中安装 Full、Lite 和 Fit1，再从 Termux 放入样片并执行回放。测试完成后可以清除该份样片副本。

```sh
su -c 'run-as io.pocketosc.check sh -c "mkdir -p files && cat >files/pose_squats.mp4"' < .local/pose_squats.mp4
su -c 'am instrument -w -e foreground yes -e replay yes -e partial yes -e headless yes -e stability yes io.pocketosc.check.test/io.pocketosc.DeviceChecks'
su -c 'run-as io.pocketosc.check rm -f files/pose_squats.mp4'
```

### 可选的前台检查

以下参数可分别传给 `am instrument -w`，放在测试包名之前。运行前请确认设备可用于前台检查。

| 参数 | 范围和条件 |
| --- | --- |
| `-e questWindow yes` | 在手机上模拟紧凑窗口、指针和方向键，真实头显仍需实测 |
| `-e quest <头显 IPv4>` | 连接已开启网络 ADB 的 Quest，需在头显授权。监控数据通过手机本机 OSC 回环检查 |
| `-e camera yes` | 会打开真实相机、切换镜头与模型。请先在隔离包授权并安装三种追踪模型 |

## 仍需实机验收

- 分别在 PC 和 Quest 验证游戏已开麦启动、开关麦、只收到事件时连续开麦、换装、断线和重连。用另一台客户端确认字幕可见性、覆盖顺序和限速。记录真实语音、不同口音与多语种下的等待时间。
- 用实体头显浏览器验证长时间跨设备操作、重连、权限变更和触控。复测 Quest 监控在锁屏及网络切换后的行为。
- 用 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 核对头部对齐和追踪点地址。完成游戏内校准后，踏步、抬脚、前后移动和转身，比较超广角与 1× 的遮挡和脚滑。至少持续 30 分钟，对比开始及最后 5 分钟的有效帧率、延迟、温升和耗电，并观察同时开启字幕、监控和追踪的影响。见[追踪研究报告](tracking-research.zh-CN.md)。
