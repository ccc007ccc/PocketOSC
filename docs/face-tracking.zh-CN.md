# 面部捕捉与角色参数

[手机操作](guide.zh-CN.md#面部捕捉) · [English](face-tracking.md) · [身体追踪](guide.zh-CN.md#身体追踪)

一台固定的 Android 手机就能给 PC 版 VRChat 发送眼部、表情、手指和上身数据。桌面模式可以坐着使用。面捕与全身追踪共用相机，一次选一个分页。先用 **不发送 OSC** 检查取景，观察眨眼、张嘴、微笑、左右握拳和抬臂，再选电脑的局域网 IPv4 和 VRChat 的 UDP 端口（默认 `9000`）。

## 选择模式

在 **追踪 → 面部捕捉** 选模式，再点 **下载面部捕捉模型**。手机与网页控制页使用同一个设置，停止发送后可以切换。

- **轻量** 使用 MediaPipe Holistic 追踪脸、双手和上身，适合只需要眨眼、表情、手指和手臂的情况。此模式没有舌头读数。
- **增强 · 吐舌** 在同一帧上加用 [Google GLR v4 Small](https://huggingface.co/google/glr-v4)。它估算 729 个关键点，其中 66 个位于舌头。应用利用眼睑、嘴唇、牙齿和舌头的位置以及模型的不确定度来估算动作。距离过远、侧脸、舌尖被牙齿遮住时可能漏检，普通张嘴也可能误判。

**处理器** 在面部捕捉页和模型中心都能选择，手机和网页共用设置。

| 模型 | 可选处理器 | 使用范围 |
| --- | --- | --- |
| Holistic | CPU、GPU | 轻量和增强共用此选择 |
| GLR | CPU、GPU、兼容设备上的 NPU | 仅增强模式 |

两项默认均为 GPU。点有下载图标的 **NPU**，确认安装 QNN 运行库，安装后再点一次选用。下载不会改变当前选择。应用直接加载指定处理器，不会在启动时比速度或自动换设备。如果加载失败，手动换一个处理器再试。发送或正视校准期间需先停止，预览中切换会清除正视校准。

先看手机的 **吐舌** 条。伸舌时应上升，收回后应回落。手机有读数而角色没有反应时，检查角色是否绑定 `TongueOut`，再到游戏的调试面板检查输入。点 **开始并发送 OSC** 后才会发包。

## 先确认角色支持什么

| 想看到的效果 | 角色端要求 |
| --- | --- |
| 眨眼和视线 | VRChat 提供独立的[原生眼部 OSC](https://docs.vrchat.com/docs/osc-eye-tracking)。角色需配置相应的眼睛和眼皮 |
| 左右眼分别闭合、微笑、嘴型、眉毛 | 默认开启 **VRChat 原生面部捕捉**。角色在 VRC Avatar Descriptor 中开启 **Face Tracking → Use All Tracking Keys** 并绑定相应表情 |
| 吐舌及大致方向 | **增强 · 吐舌** 配合原生角色的 `TongueOut` 和方向键，或下方兼容参数 |
| 旧角色的表情或头部旋转 | 打开 **VRCFT v2 兼容**，角色接收下表列出的 [VRCFT Unified Expressions](https://docs.vrcft.io/docs/tutorial-avatars/tutorial-avatars-extras/parameters) 子集 |
| 左右手指弯曲、握拳 | 打开 **手指弯曲和握拳**，角色绑定 `PocketOSC/Hand/` 下的自定义浮点参数 |
| 肩膀、手臂和手腕 | 打开 **上半身和手臂**，角色绑定 `PocketOSC/Upper/` 下的自定义浮点参数 |

手机直接发送 OSC。无需在电脑上启动另一个发送器。避免两个发送器同时控制相同地址。打开全部开关也不会让普通桌面角色自动获得手指或身体 IK，头部参数也不会移动游戏摄像机。

## 验证一个动作

1. 在游戏里打开 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging)，在手机点 **开始并发送 OSC**。眨眼时先看 `/tracking/eye/EyesClosedAmount`。如果完全没有数据，请核对游戏的 OSC 开关、手机的目标地址和端口，以及电脑的局域网防火墙规则。手机上的 `127.0.0.1` 指手机自己。
2. 用原生面捕时，打开游戏的 **Toggle Debug UI → Face Tracking**，张嘴并观察 `JawOpen`。如果使用兼容模式，检查 `/avatar/parameters/v2/JawOpen`、角色同名 Float 参数和菜单中的面捕开关。使用其他前缀或二进制压缩参数的旧角色需另做映射。
3. 给自制角色测试握拳时，在表达式参数和对应的动画控制器中添加 Float `PocketOSC/Hand/Left/Grip`，默认值 `0`。用它控制从张手（0）到握拳（1）的混合树，将动画限制到左手手指。确认手势层或其他动画没有覆盖手指。OSC 输入地址加上 `/avatar/parameters/`，参数名本身不加这个前缀。
4. 先用少量参数调试，再按角色预算选择要同步给其他玩家的参数。处理手臂旋转和头部动作时，需要角色作者设置动画层、遮罩与追踪控制。[VRChat 角色参数与配置](https://docs.vrchat.com/docs/osc-avatar-parameters)说明如何匹配输入名和类型。

## 地址与数值

OSC 地址区分大小写。`{Side}` 替换为 `Left` 或 `Right`，以玩家自己的身体为准。前置相机只在预览中镜像。所有数值均为 float32，布尔状态除外。

### 原生眼部

发送期间只要检测到脸，就会发送以下两条消息。只需要眨眼和视线时，关闭四个可选组。

| 地址 | 类型和范围 |
| --- | --- |
| `/tracking/eye/EyesClosedAmount` | `,f`，双眼平均闭合量。睁眼 0，闭眼 1 |
| `/tracking/eye/CenterPitchYaw` | `,ff`，先俯仰后偏航，单位为度。向下为正，范围 ±25°。向右为正，范围 ±35° |

视线根据相机表情系数估算。张嘴幅度还会参考上下唇间距，以双眼外眼角距离归一化，避免离镜头越近数值越大。模型检测到闭眼趋势时，会结合眼睑间距估算闭合程度。逆光、镜片反光、口罩和手部遮挡会影响读数。需要更正中性偏移时，先停止发送，点 **校准正视**。应用等待约 0.8 秒，再取六个稳定的样本。闭眼、张嘴过大或明显转头时重新取样。五秒内没有稳定结果时可重试。清除、关闭或切换镜头会重置参考。此校准不改变手和上身参数。

### VRChat 原生面捕

[VRChat 2026.4.1](https://docs.vrchat.com/docs/vrchat-202641#updated-face-tracking) 加入独立的面捕 OSC 通道。按[官方 OSC 格式](https://creators.vrchat.com/avatars/face-tracking/osc)（[源码](https://github.com/vrchat-community/creator-docs/blob/6540022ad9769df96f6aa815c1b4a3599ad3618b/Docs/docs/avatars/face-tracking/osc.md)），每个有效人脸帧发送一条 `/tracking/face/v1` 消息。参数是单个 OSC blob（`,b`），长度字段为 102。第 0 到 101 字节依次为 Unified Expressions 键，每个字节是强度乘以 255 后取整的无符号值。末尾两个对齐字节不计入长度。例子见[编码测试](../core/src/test/java/io/pocketosc/osc/FaceTrackingV1Test.java)。

| 从零开始的索引 | 手机估算值 |
| --- | --- |
| 0–9、14–17 | 双眼各方向视线、左/右眼闭合、眯眼、睁大 |
| 20–25、30–33 | 眉毛下压、眉头与眉尾上抬、提颊、鼓腮 |
| 36–39、43 | 张嘴、下颌右移/左移/前伸、合唇 |
| 44–47、50–59、62–71 | 上下唇内卷、圆唇、噘嘴、上唇抬起、皱鼻、下唇下拉、嘴巴左右移动、嘴角拉起 |
| 74–83 | 嘴角下垂、嘴部拉伸、酒窝、上下唇抬起、抿嘴 |
| 86–90 | 仅增强模式，按顺序为 `TongueOut`、`TongueUp`、`TongueDown`、`TongueRight`、`TongueLeft` |

轻量模式映射 63 个位置，增强模式最多映射 68 个位置。部分位置共用同一估计，例如鼓腮和圆唇。增强模式其余 34 个位置填零，含瞳孔、卷舌、扭舌和喉部等。原生同步不占用自定义角色参数预算，远端精度可能随距离变化。参阅[角色配置](https://creators.vrchat.com/avatars/face-tracking)。

发送原生面捕时，若已发现与目标地址及端口唯一匹配的 VRChat 服务，应用会通过 OSCQuery 只读查询 `/avatar/avatarfullfacetracking?VALUE`。明确为真时提示角色已启用，明确为假时提示检查角色。没有响应或无法确认来源时不显示结论。切换角色后可能需要几秒刷新。这个值说明角色配置，无法证明 UDP 数据已经到达。应用不会写入此状态或 `UserFaceTracking`、`UserEyeTracking`。

### VRCFT v2 兼容表情与头部

默认关闭，可与原生面捕独立使用。以下每个名字都加上 `/avatar/parameters/`。同名 v2 接口只覆盖一部分 VRCFT 参数。取值是从相机推算的近似值。

| 参数 | 范围与含义 |
| --- | --- |
| `v2/EyeX`、`v2/EyeY`、`v2/Eye{Side}X`、`v2/Eye{Side}Y` | −1 至 1，向右和向上为正。注意 Y 与原生俯仰方向相反 |
| `v2/EyeLid`、`v2/EyeLid{Side}` | 0 闭眼，0.75 自然睁眼，1 瞪大 |
| `v2/EyeClosed{Side}`、`v2/EyeWide{Side}` | 0 至 1。单眼闭合与睁大 |
| `v2/EyeSquint{Side}`、`v2/BrowLowerer{Side}`、`v2/BrowInnerUp`、`v2/BrowInnerUp{Side}`、`v2/BrowOuterUp{Side}` | 0 至 1。眉头上抬使用同一个估计值 |
| `v2/CheekSquint{Side}`、`v2/NoseSneer{Side}`、`v2/CheekPuffSuck` | 0 至 1。只估计鼓腮 |
| `v2/JawOpen`、`v2/JawZ`、`v2/MouthClosed`、`v2/LipPucker`、`v2/LipFunnel` | 0 至 1。依次为下颌张开、前伸、合唇、噘嘴、圆唇 |
| `v2/TongueOut` | 仅增强模式，0 收回，1 伸出 |
| `v2/TongueX`、`v2/TongueY` | 仅增强模式，−1 至 1，向玩家右侧和上方为正。随伸舌程度衰减 |
| `v2/JawX`、`v2/MouthX` | −1 至 1，向右为正 |
| `v2/MouthCornerPull{Side}`、`v2/MouthSmile{Side}`、`v2/MouthFrown{Side}`、`v2/MouthUpperUp{Side}`、`v2/MouthLowerDown{Side}` | 0 至 1。嘴角拉起与微笑共用系数 |
| `v2/LipSuckUpper`、`v2/LipSuckLower`、`v2/MouthRaiserUpper`、`v2/MouthRaiserLower` | 0 至 1。上下唇内卷与抬起 |
| `v2/MouthStretch{Side}`、`v2/MouthDimple{Side}`、`v2/MouthPress{Side}` | 0 至 1。拉伸、酒窝、抿嘴 |
| `v2/SmileFrown` | −1 至 1，从皱嘴到微笑 |
| `v2/Head/Yaw`、`v2/Head/Pitch`、`v2/Head/Roll` | −1 至 1，对应约 ±90°。右转、低头、向右侧倾为正。见[头部参数名](https://github.com/benaclejames/VRCFaceTracking/blob/master/VRCFaceTracking.Core/Params/Expressions/UnifiedHeadParameters.cs) |

启用兼容组且检测到人脸时，还会把 `EyeTrackingActive`、`ExpressionTrackingActive`、`LipTrackingActive` 置为真。它们直接接在 `/avatar/parameters/` 后面，类型标记为 `,T` 或 `,F`。检测到脸期间约每秒刷新一次，持续丢脸或停止后置为假。角色可以同时提供手动开关。

### 手指与上身

以下自定义名字也加上 `/avatar/parameters/`。

| 参数 | 范围与含义 |
| --- | --- |
| `PocketOSC/Hand/{Side}/{Thumb,Index,Middle,Ring,Little}` | 五个独立地址。0 伸直，1 弯曲 |
| `PocketOSC/Hand/{Side}/Grip` | 除拇指外四指弯曲量的平均值 |
| `PocketOSC/Upper/Lean`、`PocketOSC/Upper/Turn` | 肩线侧倾约 ±60°、转向约 ±90°，归一化到 −1 至 1 |
| `PocketOSC/Upper/{Side}/Raise`、`PocketOSC/Upper/{Side}/Bend` | 0 至 1 对应约 0 至 180°。上臂从下垂到举起，肘从伸直到弯曲 |
| `PocketOSC/Upper/{Side}/Out` | −1 至 1，上臂向身体外侧为正 |
| `PocketOSC/Upper/{Side}/{WristX,WristY,WristZ}` | 三个独立地址。以双肩中点为原点，相机正对玩家时向玩家右、上、前为正。估计单位为米，各轴限于 ±1 |

## 失去检测和数据范围

镜头内只留一个人。不要让手长时间盖住脸或互相遮挡。手腕不可见时对应的手腕、屈肘参数暂停，肩部和其他可见部位可继续。短暂丢失约 0.2 秒后，发送器尝试把曾发送的相关参数恢复到中性。停止时同样回中。变化很小时会合并重复数据并周期刷新。UDP 可能丢包，VRChat 接收原生眼部数据超时约十秒后恢复自动行为。

[Google MediaPipe Holistic](https://ai.google.dev/edge/mediapipe/solutions/vision/holistic_landmarker) 在手机分析同一帧里的脸、上身和双手。PocketOSC 不保存原始画面或正视参考，也不把原始网格发给电脑。开启网页控制后，连接的控制端可以看到简化骨架、各部位检测状态、处理器选择，以及八个预览值。轻量模式的吐舌值为零。MediaPipe 会发送使用和性能统计。仅在可信网络开启控制和 OSC。
