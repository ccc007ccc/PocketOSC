# PocketFBT 研究报告｜用安卓手机为 VRChat 做全身追踪

**调研日期 2026-12-25**　·　面向单人、固定机位、实时交互　·　首台目标设备为一加 PJZ110（骁龙 8 Elite / SM8750，Android 16）

## 1　选型结论

**值得做。个人非商用版先做单目，首选 InstantHMR v1.1 Medium Fit1。** 首次启动优先选应用可用的后置超广角，没有就回退到 1× 主摄。允许手动换镜头，之后记住上次选择。手机本地估计人体姿态，解算腰、左脚、右脚三个虚拟追踪器，通过局域网 OSC 直接发给运行 VRChat 的电脑或一体机。这里假设玩家已有头显和两只手柄，头和双手继续由 VR 设备追踪。先把这六个点配合好，胸、膝、肘按实测收益逐步开放。

| 要做的决定 | 我的建议 | 改变决定的条件 |
|---|---|---|
| 镜头怎么选 | 小房间优先保证双脚、头和举起的手都能入镜，手动选择优先 | 1× 也能拍全身且光线偏暗，或超广角下脚太小、边缘变形时，建议用户试 1× |
| 第一版用什么模型 | 目标模型用 Medium Fit1，另接 MediaPipe Pose Landmarker Full 做同场对照，平时只跑一个 | 如果 MediaPipe 的脚滑、丢脚和延迟相当且耗电更低，就让它做默认 |
| 需要电脑中转吗 | 先支持安卓直发。PCVR 填运行 VRChat 的电脑地址，Quest 独立运行就填头显地址 | 旧手机算力不足或要接电脑上的 USB 相机时，再提供电脑处理节点 |
| 要不要第二个摄像头 | 暂缓购买。先在同一部手机上验证正面站立、走动、蹲起和小幅舞步 | 侧身、交叉腿、转背时反复丢脚或换腿，优先增加侧前方视角 |
| 低功耗怎么选 | 先争取每秒稳定输出 30 帧新姿态，比较每分钟耗电、温升和延迟 | 过热先减预览和采集负载，再评估 MediaPipe Lite。降分辨率或换模型后复测 |
| 如果要收费或随商业产品发布 | 先测试 MediaPipe Full 与 InstantHMR Medium Commercial Fit1 | 常规 Medium 有非商用限制，商用版需要单独验收追踪质量 |

**最接近“架好就用”的体验**是首次输入身高、让头和脚完整入镜、站直正视几秒、在 VRChat 做一次 FBT 校准。之后可以复用机位、人体和网络配置。手机移动、头显重置空间、换镜头或角色比例明显改变时，提供快速重新对齐。目标是能自然地聊天、摆姿势、抬腿和轻舞。持续背身、盘腿、躺卧及快速旋转是单目的高风险场景。

**优先验证摄像头延迟和遮挡。** 作者用 Galaxy S23 实测约 30 FPS，传感器到手机预览绘制的中位延迟仍有 124 ms。首轮测试要同时看脚滑、掉点、动作滞后和半小时耗电。

本报告记录开发前的方案与验收目标。随后已在这台一加上验证相机、三种模型、公开视频回放和本机 OSC 回环。最新结果见[原型验收记录](docs/validation.zh-CN.md)，实际 VRChat 联机体验仍待验证。

### 可行性有三类证据

- **手机到游戏的路径已有产品先例。** [Driver4VR 的 Quest 设置说明](https://support.driver4vr.com/faq/body-tracking-on-meta-quest-in-vrchat-with-iphone-and-android/)展示了手机拍摄、同一局域网、OSC Debug 和游戏内校准的完整流程。其公开说明足以支持产品形态，无法据此判定所用模型或精度。
- **指定模型有安卓实机数据。** [InstantHMR 论文 v2](https://arxiv.org/abs/2611.09195v2)在 Galaxy S23 上用实时相机跑了 342 秒。下面给出处理、功耗和延迟的不同口径。
- **模型转成追踪器已有社区实践。** [HMR_FBT](https://github.com/Pufulete39/HMR_FBT)实现了 InstantHMR 到 VRChat OSC 的桌面路径，包含[地面处理与锁脚](https://github.com/Pufulete39/HMR_FBT/blob/HEAD/docs/architecture.md)。该开发者报告自己的手机 NPU 尝试失败，未提供一加 PJZ110 的测试结果。

## 2　为什么首选 Medium Fit1

Fit1 对一个人的**单个裁剪区域**推理，用网络估计的 2D 关键点修正 3D 姿态。Fit2 用同一帧的两个不同缩放区域，仍然只用一台摄像头。两者都逐帧估计，时序稳定性需要另外处理。

下表取自 [InstantHMR 论文第 4、5 节和对比表](https://arxiv.org/pdf/2611.09195v2)及[作者发布的模型卡](https://huggingface.co/momolesang/InstantHMR)。两列误差均为对齐后平均关节位置误差（PA-MPJPE），单位为毫米，越低越好。耗时来自作者通过 Qualcomm AI Hub 对 S23 NPU 的单人测试，不含相机取帧、人体检测、裁剪、OSC 和游戏。模型计时从已裁剪的人像到生成至多 6,890 顶点的网格。精度取自独立的基准评测，作者没有在手机上重跑整套精度数据集。

| 模型 | EMDB-1 | 3DPW | S23 NPU 耗时 | 对 PocketFBT 的意义 |
|---|---:|---:|---:|---|
| InstantHMR Nano Fit1 | 57.2 | 44.5 | 5.49 ms | 只比 Medium Fit1 快 0.91 ms |
| InstantHMR Small Fit1 | 49.2 | 40.3 | 6.37 ms | 耗时差仅 0.03 ms，不能据此断定省电 |
| InstantHMR Medium 无拟合 | 48.8 | 40.0 | 5.49 ms | Fit1 算子无法部署时的对照 |
| **InstantHMR Medium Fit1** | **45.2** | **39.4** | **6.40 ms** | 优先验证，有作者安卓应用实测 |
| InstantHMR Medium Fit2 | 44.4 | 39.3 | 10.22 ms | 相比 Fit1 耗时增加约 60%，两项误差仅降 0.8 和 0.1 mm |
| InstantHMR Medium Commercial Fit1 | 68.8 | 47.7 | 6.40 ms | 在 EMDB-1 上比常规 Fit1 高 23.6 mm |
| SMPLer-X-S32 | 71.0 | 62.1 | 11.12 ms | 在 30 FPS 帧预算内，两项误差均高于 Medium Fit1 |
| NLF-S | 45.0 | 39.4 | 67.97 ms | 完整网格流程超出 30 FPS 的帧预算 |
| NLF-L | 39.3 | 35.1 | 125 ms | 精度有优势，完整流程过慢 |

### 怎样读这些数字

[PA-MPJPE 的计算](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/benchmark/benchlib/metrics.py)会先对齐平移、旋转和尺度。[作者的评测](https://github.com/Naturalpad-studio/InstantHMR/tree/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/benchmark)还使用标注人体框与已校准焦距。即使把整个人的预测位置平移 20 厘米，这个指标也可以不变。**45.2 mm 不能当作 VRChat 中脚的位置误差。** 这些数据也没有覆盖佩戴头显后的整套追踪体验。

### 跑到 30 FPS 时，动作会滞后多少

[论文附录 N 的安卓实测](https://arxiv.org/pdf/2611.09195v2)使用 Galaxy S23、骁龙 8 Gen 2、Android 16、ONNX Runtime 1.29 与 QNN 2.42。作者在 NPU 上用 FP16 运行 Medium Fit1，采用高优先级和 burst 性能模式，关闭 CPU 自动回退。手机应用输出关键点和 595 顶点的简化网格。

作者用 5 分钟视频回放测量各阶段耗时。 输入为硬件解码的 720 × 960 视频，30 FPS。P50 为中位数，P95 表示 95% 的帧耗时不超过该值。

| 作者测的阶段 | P50 | P95 |
|---|---:|---:|
| 288 px 人像裁剪与归一化，CPU 四线程 | 5.21 ms | 5.62 ms |
| NPU 模型、拟合、3D 关键点和 595 顶点，含张量拷贝 | 7.41 ms | 7.77 ms |
| 无新人体检测的已跟踪帧整体 | 12.73 ms | 13.46 ms |
| 每秒一次人体重检测本身 | 19.6 ms | 20.8 ms |
| 含一次人体重检测的帧整体 | 31.4 ms | 33.8 ms |

**另一次测试使用实时相机。** 一人在手机前 2–3 米做深蹲、举臂和转身，342 秒内维持 30.0 FPS，10,409 帧丢 1 帧，热状态正常。按秒统计的单帧处理时间中位数为 12.17 ms。传感器到手机预览叠加绘制的中位延迟却达到 **124 ms**，其中 **94 ms 在相机交帧之前**。作者没有测 OSC 到 VRChat 的显示延迟。这几组耗时有重叠，不能相加。

举例说，脚以 1 m/s 移动，采集后过 94 ms 才拿到图像，脚已移动约 9.4 cm。即使没有任何模型误差，虚拟角色的脚也可能跟不上真实动作。先量采集延迟，再决定是否值得省去一两毫秒的推理。

**实时相机测试的整机平均功率为 4.47 W**，应用开着但空闲时为 0.79 W，回放时为 2.46 W。作者没有单独测相机或 NPU 功耗，每种模式各测一次。这个测试支持短时 30 FPS 的可行性，一小时后的温升、耗电及头显遮脸时的表现仍待验证。

### 其他模型各适合什么任务

| 候选 | 已有证据与代价 | 建议用途 |
|---|---|---|
| [MediaPipe Pose Landmarker](https://developers.google.com/edge/mediapipe/solutions/vision/pose_landmarker) | 安卓有现成实时接口，33 点含脚踝、脚跟、前脚掌方向点和可见度。3D 以双髋中点为原点，走近镜头时需要另求整个人的平移。[Full](https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Full) 约 9.4 MB，[Lite](https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Lite) 约 5.8 MB，均含检测器 | Full 做首个端到端基线及兼容后端。Lite 做低负载候选。模型卡标注 Apache-2.0 |
| [RTMPose-s Halpe26](https://github.com/open-mmlab/mmpose/tree/main/projects/rtmpose) | 2D 模型，5.70M 参数，[26 点定义](https://github.com/open-mmlab/mmpose/blob/main/configs/_base_/datasets/halpe26.py)含左右大脚趾、小脚趾和脚跟。普通 COCO 17 点版本缺这些信息 | 双机时用作副机的轻量检测模型，匹配足部语义后参与三角测量 |
| [MoveNet Lightning](https://www.tensorflow.org/hub/tutorials/movenet) | 速度优先，17 个 2D 点，脚部只有踝，难以独立解算脚尖方向和脚掌翻转 | 可做粗定位，首版价值低于带足部点的方案 |
| [RTMW3D-L / X](https://github.com/open-mmlab/mmpose/tree/main/projects/rtmpose3d) | 直接回归全身 3D 点，[BodyLink](https://github.com/Bytehaven-dev/BodyLink) 有桌面 OSC 先例。官方 H3WB 指标和上表口径不同，未找到同条件安卓持续运行数据 | 以后接电脑推理时再评估 |
| [NLF](https://github.com/isarandi/nlf)、SAM 3D Body 系列 | NLF-S 缩减至 1,024 个顶点和 24 个关节的网络在论文附录 M 的 S23 NPU 上耗时 8.13 ms，省掉了完整拟合，不能沿用完整流程精度。SAM 3D Body 和 Fast SAM 3D Body 在该论文两台手机的 NPU 测试中均未跑通 | NLF 稀疏输出值得保留为研究候选。大模型更适合作离线参照 |
| [WHAM](https://arxiv.org/abs/2312.07531)、[GVHMR](https://github.com/zju3dv/GVHMR) | 利用视频信息恢复全局运动，WHAM 有足接触修正。公开演示面向视频，未找到与目标机匹配的在线延迟和功耗证据 | 借鉴接触约束和重力对齐，先避免让视频模型成为必需依赖 |

上述 Full 和 Lite 模型卡引用的 Pixel 3 数据约为 Full GPU 40 FPS、Lite GPU 49 FPS，只能说明移动端有运行基础。[高通的另一套 MediaPipe 实现](https://huggingface.co/qualcomm/MediaPipe-Pose-Estimation)在 8 Elite for Galaxy 上标出的亚毫秒单模型时间，也不能作为 Google 33 点 Tasks 的实测。[对应版本](https://github.com/qualcomm/ai-hub-models/blob/v0.70.0/src/qai_hub_models/models/mediapipe_pose/model.py)默认仅保留 25 个点。选择默认模型时应比较腰脚误差、延迟和功耗，避免跨设备、跨输出拿 FPS 排名。

## 3　镜头可选，首次优先超广角

**InstantHMR 没有指定必须使用哪颗镜头。** [Fit1 输入规格](https://huggingface.co/momolesang/InstantHMR/blob/fcde80ffe1181c946ef99251484c80083e8faede/README.md)要求 RGB 人像裁剪、裁剪位置、人体框条件以及相机的像素焦距和主点。只要预处理能提供匹配的成像几何，就可以尝试不同镜头。没有找到作者针对一加 13 超广角，或佩戴 VR 头显时按镜头分组的误差数据。

根据[一加 13 国行参数](https://www.oneplus.com/cn/13/specs)和[全球规格页](https://www.oneplus.com/global/13/specs)，两颗后置镜头的取舍如下。官网标称视场角没有指明有效视频流的水平或垂直视角。

| 后置镜头 | 等效焦距 | 标称视场角 | 光圈与传感器规格 | 适用情况 |
|---|---:|---:|---|---|
| 超广角 | 15 mm | 120° | f/2.0，1/2.75 英寸 | 小房间、手机无法再后退、抬手或横移容易出画 |
| 1× 主摄（普通广角） | 23 mm | 85° | f/1.6，1/1.4 英寸 | 可以退远、光线偏暗，或同机位下需要更清楚的脚部细节 |

**默认超广角是为了让玩家在有限空间里拍全身体。** 如果 1× 下举手或侧跨一步就出画，超广角更有机会保留这些动作。空间够大、两颗镜头都能拍全时，主摄在同一机位通常能让脚部占据更多像素，暗光下也更有利。

以这台手机为例，假设两路输出宽高比和分辨率相同、采用理想透视投影且没有额外裁切，画面中央同一个人的像高之比可粗估为 15 ÷ 23 ≈ 65%。如果 1× 下人体高 900 像素，原地换超广角约为 590 像素。两路最终都裁到 288 × 288，放大无法恢复原图里丢掉的脚尖细节。这个例子只说明取舍，实际像高要看分析画面。

### 选镜规则

1. **首次启动**时查找应用真正能打开、能为图像分析提供稳定帧的后置超广角。可用就选它，否则选后置 1×。如果 1× 也不可用，展示系统提供的其他可用镜头。
2. **用户选择优先**，预览页可切换超广角、1×、前摄或其他可用镜头。再次启动先恢复用户上次手选的镜头。若暂时不可用，按首次启动顺序回退并显示原因，保留原偏好。可选“恢复自动选择”清除偏好。不要把倍率写死为 0.5×，也不要假设某个摄像头编号恒为超广角。
3. **追踪中保持选定镜头**。人在画面里太小或暗光下脚部抖动时，只提示增加照明、调整距离或改用 1×。手动切换或系统实际换镜后，暂停发布旧姿态，加载新标定，丢弃切换前的在途帧，清空旧人体框、锁脚和滤波状态。确认地面、左右和前方后恢复。切到前摄时若翻转了手机，需重新对齐房间坐标。已有匹配配置且机位未动时只需快速复核。
4. **预览提供动作检查**。站直、双臂展开、举手、跨一步，检查头和双脚是否持续入镜、鞋底是否留有边距。优先让人站在画面中央，再测试边缘迈步。可试竖屏争取上下空间，横向移动多时再试横屏。以分析帧的实际取景范围画提示框。

[CameraX 的 CameraInfo](https://developer.android.com/reference/androidx/camera/core/CameraInfo)可查询厂商公开的物理镜头与原生倍率。原生倍率小于 1 的后置镜头可列为超广角候选。该值为估算，缺少信息时也可能返回 1。[CameraSelector.Builder](https://developer.android.com/reference/androidx/camera/core/CameraSelector.Builder)支持按物理 ID 选镜。若厂商仅开放逻辑相机，可检查[最小变焦倍率](https://developer.android.com/reference/androidx/camera/core/ZoomState)是否小于 1，再尽可能利用[实际物理镜头 ID](https://developer.android.com/reference/android/hardware/camera2/CaptureResult#LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)核实。请求倍率不保证切到指定镜头，元数据也可能缺失。无法识别镜头时，默认用 1×，允许用户在预览中手选系统提供的更宽倍率，界面只标实际倍率。

### 超广角需要额外处理的几何问题

- **每个镜头分别保存标定。** 关联设备、物理镜头或可验证的变焦档、分辨率、宽高比、旋转、数码裁剪、防抖和畸变校正状态。手机固定时尽量避免自动变焦和动态防抖裁剪。前摄可以镜像预览，解算始终保留人体自己的左右。
- **从传感器换算到分析画面。** [Camera2 内参](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#LENS_INTRINSIC_CALIBRATION)以传感器像素坐标给出，需计入裁剪、缩放、旋转和系统校正。15 mm、23 mm 是等效焦距，不能填进模型的像素焦距，也不能从宣传的 120° 直接算出摆放距离。
- **避免重复校正畸变。** 若相机已经输出几何校正后的图像，先验证残余畸变。若边缘仍有明显弯曲，按内参和畸变参数重新投影到适合透视模型的画面，同时更新坐标映射。可将校正与人像裁剪合并，省去整帧重复采样。内参缺失时用近似值先预览，提供可选棋盘格校准。
- **相机配置与模型配置分开。** [官方推理实现](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/instanthmr/inference.py)默认用单一焦距并假定主点在画面中心。偏心裁剪或明显不同的横纵焦距需要规范到相符的投影，同时保持人体框条件、裁剪框和相机参数一致。Fit1 没有直接输入鱼眼畸变系数的字段。

## 4　在这台安卓手机上运行 InstantHMR

### 先核对公开模型与论文应用的差异

我核对了[作者的源码快照](https://github.com/Naturalpad-studio/InstantHMR/tree/6b187eada5cf1deac6a2eaa1a85edcad7bfba660)、[发布记录](https://github.com/Naturalpad-studio/InstantHMR/releases)和[权重目录](https://huggingface.co/momolesang/InstantHMR/tree/fcde80ffe1181c946ef99251484c80083e8faede)。能取得 ONNX 模型、导出工具和 Python 参考实现，未见与附录 N 完全对应的安卓工程或可直接复用的精简图。根目录不带型号的 `instanthmr.onnx` 是旧版，选型时应锁定具体文件和版本。

| 环节 | 公开实现 | PocketFBT 建议 |
|---|---|---|
| 找到玩家 | 桌面演示使用 RF-DETR。论文安卓应用用 [NanoDet-Plus-m](https://github.com/RangiLyu/nanodet) 416 × 416 | 先复用论文思路，启动、丢失时找人，稳定后约每秒复检一次，中间用 2D 点跟随人体框。检测框边距按所用检测器验证 |
| 单人估计 | `instanthmr-medium-fit1.onnx` 约 83.2 MB，输出 204 维 MHR 参数、45 维体型、相机平移和 70 个 2D 点 | 输入为 288 × 288 的 uint8 RGB 裁剪和相机信息。由 Fit1 图内部归一化，避免重复处理。保留原图 2D 点供双机融合、裁剪和质量检查 |
| 人体解码 | `mhr-body.onnx` 约 12.7 MB，输出人体局部的 70 个 3D 点及 18,439 顶点。将 `cam_trans` 加一次，得到相机空间点 | 先用公开身体图作数值参照，单独测耗时。后续只保留所需关节、旋转与足部表面点，省去完整网格输出和渲染 |
| 可信度 | 论文应用有逐点置信信息。公开 Fit1 的四组输出没有单列逐点置信度，[示例的 confidence](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/instanthmr/inference.py)来自人体框 | 未知就标记未知。结合画面边界、骨长、运动连续性、重投影残差和跨视角一致性推算质量。投影吻合也可能深度错误 |

**足部是精简解码时最容易误删的部分。** [关键点表](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/instanthmr/skeleton.py)列出两脚的踝、大脚趾尖、小脚趾尖和脚跟。[身体图](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/training/mhr_body.py)从骨骼与表面顶点共同生成关键点，[作者的关键点工具](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/tools/build_landmark_assets.py)说明精确读出只引用 468 个顶点，部分脚趾点完全依赖表面。先验证精简前后脚尖和胸髋朝向的偏差，再决定是否替换。单纯隐藏网格预览仍可能执行完整解码。

### 安卓推理后端

- 目标机先试 **ONNX Runtime + QNN HTP（骁龙 NPU）+ FP16**。[高通维护的 QNN 插件文档](https://github.com/onnxruntime/onnxruntime-qnn/blob/v2.9.0/docs/execution_providers/QNN-ExecutionProvider.md)说明了 Android ARM64 的 Maven 依赖，列出一组经过验证的组合，包括 ORT Android 1.30.0、QNN 插件 2.9.0、QNN Runtime 2.53.0。文档支持 SM8750 标识。原型已验证 Fit1 主网络可全部分配到 HTP，身体解码采用 CPU，见[原生探针结果](tools/qnn-probe/README.md)。
- QNN 要求静态形状。[上游导出脚本](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/tools/export_onnx.py)中 Fit1 按单人单裁剪固定导出，普通网络和身体图使用动态批次。先检查实际文件，仅把需要送上 QNN 的动态批次固定成 1。该脚本重新导出 FP16 Fit 图时要求 CUDA，首轮优先使用现成图。
- 分开核验检测器、Fit1、身体解码。诊断时关掉静默 CPU 回退，检查算子分配、张量复制、首帧编译与热启动时间。若只有身体图不适合 NPU，可单独试精简的 CPU 解码，保留 NPU 主网络。若拟合部分阻塞，比较无拟合 Medium 与 MediaPipe Full。论文 S23 CPU 上 Medium Fit1 单模型约 96.4 ms，全图回退有掉帧风险。
- 省电先关无用的分割、网格和常亮高帧预览，避免每帧拷贝整张 RGB。比较持续工作模式与短时高性能模式，监测[安卓热状态](https://developer.android.com/games/optimize/adpf/thermal)。只有测量表明推理是主要耗电项时，才把降低模型档位放在首位。

### 许可会改变首选

普通 Nano、Tiny、Small、Medium 权重限非商业使用。作者主体代码采用 Apache-2.0，部分训练资产、模型权重和共享身体图适用 [SAM License](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/LICENSE-SAM)。[作者许可说明](https://github.com/Naturalpad-studio/InstantHMR#licence)将 Medium Commercial 列为可在 SAM 条款下商用的版本，再分发需遵守条款并附协议。收费或商业发布时重新比较 Commercial Fit1 和 MediaPipe Full，分别核对检测器、模型、运行库的分发许可。

## 5　让换镜头、换模型和加相机彼此独立

建议先做一个安卓应用，模块在同一进程内传数据。即使只有一台手机，融合层也接收带来源标记的观测列表。以后第二台手机只需增加一个来源。首版无需模型插件商店、常驻电脑服务或云端推理。

**每个视角单独处理**　相机或回放 → 校正与时间戳 → 人体定位与模型适配 → 带来源的观测

**全系统只做一次**　时间配对 → 单目或多目解算 → 人体约束与稳定处理 → 腰脚等虚拟追踪器 → VRChat OSC

**可选的反向输入**　VRChat 头显与手腕 → 时间和坐标对齐 → 辅助人体解算

| 边界 | 最少保留的数据 | 设计理由 |
|---|---|---|
| 图像帧 | 来源、镜头、帧号、采集时刻和时钟域、像素尺寸、方向、裁剪变换、标定版本 | 同一模型能处理不同镜头和回放，同一个镜头也能换模型 |
| 单视角观测 | 人体 ID、模型与关键点定义版本、原分析帧 2D 点、可选 3D 点和旋转、坐标原点、单位、尺度可信度、可见度来源 | 允许只有 2D、以髋为原点的 3D、相机空间 3D 共存。缺失项留空 |
| 世界空间人体 | 同一采集时刻的骨盆位置、命名关节、骨段旋转、接地点、各点质量、测量或预测标记 | 在此统一坐标系和骨长。2D 与模型估计的 3D 都能参与求解 |
| 追踪器帧 | 固定角色与编号、米制位置、单位四元数、有效期、跟踪或失效状态 | VRChat 适配层只在最后转换轴、欧拉角和 OSC 地址。质量字段留在本地 |
| 标定配置 | 镜头内参与畸变、相机相对房间的位置和朝向、人体尺寸、VR 空间对齐，分开存储 | 换模型时保留镜头内参，挪手机时重求外参，头显重置时只重做必要的空间对齐 |

**每个模型先声明能输出哪些数据。** 适配器说明能否提供脚跟、双趾、骨段朝向、相机平移和可见度，预处理和模型专属解码留在内部。MediaPipe 内置检测和跟踪，避免再跑一次外部检测。不同模型的点按解剖语义映射，不能按数组编号对应。MediaPipe 的一个前脚掌方向点也不能同时充当大、小脚趾。

换模型先结束旧会话，清掉人体框、足接触和滤波状态，预热新会话，检查新模型是否仍能解算当前追踪点。保留真实身高和机位，重验尺度与脚底偏移。若切到纯 2D 模型且没有第二视角或其他深度来源，界面明确提示只能预览或作为副机。避免让原始模型张量、MHR 参数或某个 33 点索引成为系统通用协议。

### 单目下怎样把姿态变成腰和脚

1. **建立房间坐标。** 手机固定后读取[重力方向](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)，结合镜头朝向估计俯仰与横滚。让玩家输入真实身高，面朝手机站直、双脚落地，用稳定的多帧估计尺度、骨长、前向和地面。重力只能给出上下方向，不能单独确定地板高度与玩家朝向。
2. **估计整个人的位置。** InstantHMR 用相机平移作为初值，结合身高、投影、头部和接地信息校正。MediaPipe 的 3D 以双髋中点为原点，需用已定尺度的骨架对齐原图 2D 点，配合内参估计根平移。用向前走一步、再退回的动作验证深度比例。蹲下时保持已校准骨长，不按每帧外接框高度重新缩放人体。
3. **构造 6 自由度追踪器。** 腰部用双髋中点和骨盆方向，肩线只作辅助，保留转腰。脚的位置用踝与足底的固定偏移，足跟指向趾尖中点给前向，两趾间方向辅助判断脚掌翻转。关键点不够时用骨段旋转、地面方向与上一帧姿态约束，避免在成线或遮挡时突然翻转。追踪器中心通常高于鞋底，落地约束作用于鞋底。
4. **只锁住真的支撑脚。** 足底接近地面、速度低且连续可信时进入接触状态，限制水平滑移。抬脚或移动时解除，进入与退出用不同阈值。踮脚允许脚跟抬起，转身允许绕支撑点旋转。静止锁得过紧会让迈步拖脚。
5. **控制抖动与丢失。** 按相邻帧的采集时间差做 [One Euro 滤波](https://gery.casiez.net/1euro/)。论文附录 K 中，Fit1 的 EMDB-1 抖动指标从 115 降至 74（单位为 10 m/s³），约降 36%，该设置仍有约 13 ms 跟随滞后。姿态、根平移和足旋转分开调，避免模型与输出层重复强滤波。遮挡先短暂预测或保持，超时停止发布无效点，重获后检查左右和跳变，再平滑恢复。游戏收到停发后的表现需实测，不能假设立刻切回 IK。

### 实时调度与隐私

首轮采用 720p 级别、30 FPS。[CameraX 图像分析](https://developer.android.com/media/camera/camerax/analyze)使用只保留最新帧的策略，及时释放图像。采集、推理和发送独立调度，过期姿态直接丢弃。稳定后再比较 60 FPS 采集配 30 FPS 推理能否拿到更新的帧，同时测功耗。多发几次同一帧不会提高测量频率。

默认把原图留在手机，局域网只传必要的观测或追踪器位姿，只向用户选定的接收端发送。录像仅在用户主动开启诊断时保存。首版从可见界面启动相机。若支持切后台继续拍摄，遵守[相机前台服务限制](https://developer.android.com/develop/background-work/services/fgs/service-types)。在 Android 17 及以上系统、应用目标 SDK 至少 37 时，直接访问局域网 UDP 和服务发现还涉及[本地网络权限](https://developer.android.com/privacy-and-security/local-network-permission)，需要按直连或系统选择器方案处理。

## 6　把腰和双脚送给 VRChat

**基本模式只需要手机向游戏发包。** PCVR 选择运行 VRChat 的电脑，Quest 独立运行选择头显。两端在可互访的局域网内，在 VRChat 启用 OSC。按[官方 OSC 概览](https://docs.vrchat.com/docs/osc-overview)，游戏默认接收 UDP 9000，发送端保留手填 IP 与端口的选项。后续通过 OSCQuery 发现接收端和实际端口。发送成功只能说明手机交出了数据包，需在游戏内确认收到。

### 发送规则

依据 [VRChat OSC Trackers](https://docs.vrchat.com/docs/osc-trackers)，首版每个新姿态发三组位置和旋转，保持同一帧、同一坐标系。表中编号是 PocketFBT 的约定，VRChat 文档没有规定 1 必须代表腰。追踪中保持编号稳定，校准后也不因某个脚被挡住而重新编号。

| 角色 | 位置地址 | 旋转地址 |
|---|---|---|
| 腰 | `/tracking/trackers/1/position` | `/tracking/trackers/1/rotation` |
| 左脚 | `/tracking/trackers/2/position` | `/tracking/trackers/2/rotation` |
| 右脚 | `/tracking/trackers/3/position` | `/tracking/trackers/3/rotation` |

- 每个地址接受三个浮点数，按 X、Y、Z 传。位置为统一追踪空间的米制坐标，Unity 左手系，Y 向上。旋转用欧拉角，单位为度。VRChat 内部以 Z、X、Y 顺序应用旋转，发包字段仍按 X、Y、Z 排列。
- [InstantHMR 相机坐标](https://github.com/Naturalpad-studio/InstantHMR#use-it-from-python)是 X 向右、Y 向下、Z 向前。先按手机方向和外参变换到房间，完成轴系转换、尺度与前向对齐。旋转也要转换基底并校正追踪器安装方向。用抬左脚、前进一步、向右转身三个动作查左右、深度和旋转符号。
- 最多支持 8 个额外身体点。腰和双脚稳定后，按胸、双膝、双上臂的顺序逐组试。新增点让膝盖反折或躯干扭动时，保留较少的点，让游戏的逆运动学系统（IK）补全姿态。

### 两种空间对齐方式

**首版推荐单次对齐。** 玩家面向手机站直，等估计稳定后，将同一追踪空间内估计的头骨根部位置和前向分别向 `/tracking/trackers/head/position` 与 `/tracking/trackers/head/rotation` 发送一次。头骨根部可由颈部、躯干方向和校准偏移近似，不能直接使用鼻尖或头显中心。位置估计不可靠时，只发可信的朝向并检查平移。根据 [2026.1.2 更新](https://docs.vrchat.com/docs/vrchat-202612)，位置也支持单次对齐，旋转只对齐偏航。连续发送头位置会逐帧平移整个追踪空间，可能让原本贴地的脚随头部噪声晃动。官方已将旧版 Auto-center 说明标为过时。

**增强模式由手机接收真实头腕数据。** 根据 [VRChat 2023.3.1 说明](https://docs.vrchat.com/docs/vrchat-202331)，需用户启用 `Allow Sending Head and Wrist VR Tracking OSC Data`，手机还要用 OSCQuery 声明接收端点。只在手机监听 9001 无法完成这一步。[官方接收示例](https://github.com/vrchat-community/vrc-oscquery-lib/blob/main/Examples/OSCQueryExplorer-Unity/Assets/OSCQuery/Samples/Tracking/HeadAndWristsReceiver.cs)为 `/tracking/vrsystem/head/pose`、`/tracking/vrsystem/leftwrist/pose` 和 `/tracking/vrsystem/rightwrist/pose` 各接收六个浮点数，也读取 OSC 包时间戳。

校准头显中心与人体头部参考点的偏移，估算两个时钟的差值，把头腕历史数据插值到图像采集时刻。包时间戳的含义和时差要实测。头显能帮助约束整个人的位置，手腕能辅助判断身体朝向。双脚被遮住时，头显无法直接测到脚。每次只让一端负责全局平移和朝向校正，避免手机和 VRChat 同时纠偏。反向数据中断时沿用最近有效的空间变换并提示用户。

**最后完成游戏内校准。** 在 [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) 看数据，启用 `Tracker: System` 检查三个追踪器的位置。核对身高与地面，按 [VRChat FBT 校准指南](https://docs.vrchat.com/docs/full-body-tracking)站直、双脚略分、目视前方并确认校准。空间对齐解决房间与游戏坐标的关系，FBT 校准解决追踪器与当前角色骨骼的对应。

## 7　什么时候需要第二个视角

**镜头切换解决取景，分开摆放的相机解决遮挡和深度。** 同一部手机的主摄、超广角相距很近，从两三米外看过去，躲在另一条腿后面的脚很可能在两幅画面中都被挡住。[Android 多摄像头说明](https://developer.android.com/media/camera/camera2/multi-camera)也说明了相机组合受硬件与厂商实现限制。可以把同机双摄保留为特殊输入，不建议作为首个双目方案。

### 推荐的双机分工

| 节点 | 工作 | 发给谁 |
|---|---|---|
| 主手机 | 正面拍摄，保留 InstantHMR 的 2D、3D 和骨段信息，负责对时、融合、人体约束和网络发送 | 只由主机给 VRChat 发一组最终追踪器 |
| 副手机 | 侧前方先试与主视线成 45°–75°，保证两机都能看到脚。先试带足部点的 RTMPose-s Halpe26，配合人体检测器或跟踪框 | 给主机发带采集时间的 2D 点、质量和标定版本。默认不传视频 |
| 可选电脑 | 接收同一格式的观测，或为 USB 相机、算力较弱的设备提供推理和融合 | 接管主机职责后，手机停止向游戏重复发送 |

角度是起始摆位建议。用一次转身和交叉步找出两个视角都看不到的区域，再挪副机。每个采集节点都能独立选择自己的镜头与模型。副机只需要看清关键活动区域，距离够时也可以选 1×。

### 从两幅图得到一套骨架

1. **统一空间。** 各镜头先有内参和畸变配置。让两台相机同时拍到尺寸已知的标定板，覆盖活动区多个位置与角度，求相机间外参和米制比例。用未参与标定的画面验重投影误差。任一相机换镜或被挪动，暂停使用它的旧外参。
2. **统一时间。** 读取[相机时间戳来源](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#SENSOR_INFO_TIMESTAMP_SOURCE)，核实传感器时钟和本机计时时钟能否比较。两台手机周期性测时钟差、往返用时和漂移，用同时拍到的闪光或快速动作复核。按采集时刻配对。若一只脚以 2 m/s 移动，错开 20 ms 就会相差 4 cm。初试时间差上限 15 ms，超限就用主机单目，避免为等副机拖慢整条链路。
3. **统一点的含义。** 通过来源、会话、帧号、人体 ID 和标定版本区分数据。把网络裁剪坐标映射回对应的分析图像，注明点是否已经去畸变。只对定义相容的点做三角测量。先以双髋、膝、踝验算，再加入脚跟、脚趾。不同网络的分数分别校准后再加权。
4. **按关节取舍。** 两路都可信且视线夹角合适时用几何求深度，检验重投影误差、正深度、骨长和动作连续性。只有一路可见时，用该路的 2D 约束、主机的 3D 估计与上一帧骨架共同求解，降低被挡视角的权重。避免直接平均两套相机坐标中的 3D 点。
5. **失效时维持连续。** 副机断线、失去同步或标定过期，主机继续单目输出。恢复时先复核标定和左右脚，再逐步恢复权重。若主机失去画面且只剩一个 2D 视角，则短暂保持后标记失效。三台以上沿用同一观测接口，按关节挑选可用组合。

[OpenCap 的多手机研究](https://journals.plos.org/ploscompbiol/article?id=10.1371/journal.pcbi.1011462)验证了同步、标定和按置信度加权的三角测量路线。[vr-body-tracking](https://github.com/Artemidiuss/vr-body-tracking)已有两部安卓手机用后置超广角拍摄、电脑融合、向独立 Quest 发送 OSC 的社区实现。这里建议把推理分给各台手机，融合放到主手机，能省去视频编码与传输。该组合的延迟、温升及交叉步改善幅度仍需测量。

## 8　原型验证顺序与决策标准

**第一轮只用现有的一加和支架。** 本节数字是建议的原型目标，用于指导后续优化。已完成的短测和仍需实测的项目见[验收记录](docs/validation.zh-CN.md)。

### 先排除硬件和协议问题

1. **选镜和帧时间。** 验证首开优先超广角、无权限或镜头占用时的提示、缺少超广角时回退、用户选择记忆，以及换镜后旧姿态不会再发。两颗镜头分别测实际输出尺寸、视场、采集帧率和图像交付延迟。若传感器与系统时间基准不一致，单列应用收到画面之后的耗时。
2. **分开验证两个风险。** 用 MediaPipe Full 先走通一条摄像头到腰脚、再到 VRChat 的路径。另用少量固定输入验证 Medium Fit1 和身体解码能否在 QNN 上运行，比较参考输出和端侧输出。两个模型分开跑，记录实际后端、首次加载耗时、峰值内存和每阶段耗时。
3. **再进行同场比较。** 同一段有真实镜头参数的录像依次交给各模型。保留用户输入身高、地面、追踪器定义和判分方式，允许各自使用匹配的检测器和预处理。回放用于比较模型，实时相机用于评估取帧延迟、发热和功耗。

### 两种镜头怎样公平比较

- **同一支架位置**拍超广角和 1×。固定照明、相机方向、输出分辨率、帧率、玩家站位与活动范围。记下每颗镜头能容纳的前后左右步幅、头脚出画次数、脚部有效像素和重复丢脚次数。这回答房间里哪颗镜头最容易用。
- **人体在图中高度相近**时再比一次。分别移动支架或站位，重新对齐，记录所需距离。让人先站画面中央，再靠边迈步，比较脚底漂移、前后距离和脚向误差。这能分辨人物太小与镜头边缘误差各自的影响。空间不足就如实标记该组合无法拍全。
- 每组在正常室内光和偏暗环境各做一次。先不戴头显，再戴头显、握手柄复测。站直、举手、双臂展开、左右横移、前后走、蹲起、交叉步、转身、抬脚、踮脚，再离开画面并回来。用地面胶带标出已知的站位和步距，以便看清深度误差。首次追踪时可以把这套检查简化为站直、举手和跨一步。

### 建议记录的结果

| 指标 | 第一轮目标或记录方法 |
|---|---|
| 画面覆盖 | 预定活动区内，站直、蹲起和横移时头与两脚全程在画面内。单列手部出画和人已入镜却丢点的次数 |
| 速度与持续性 | 以 30 FPS 输入连续跑 30 分钟，平均每秒至少 28 个新姿态。分别记录开始与最后 5 分钟的有效腰脚帧率和 P95 耗时，预测帧、重复发包另计 |
| 延迟 | 先争取图像交给应用至 OSC 发出 P95 ≤ 33 ms，采集至发包 P50 ≤ 100 ms、P95 ≤ 150 ms。超过目标时先定位取帧、推理、滤波和排队各占多少 |
| 支撑脚稳定性 | 两脚静立 10 秒，各脚底估计接触点相对自身中位位置的水平偏移 P95 ≤ 2 cm。另测 50 cm 前后步距的落点间距误差，首轮目标中位数 ≤ 5 cm。记录抬脚解锁延迟，防止把锁死当稳定 |
| 左右与恢复 | 正面踏步 20 次无左右互换。交叉步和转背各 10 次，分别记录持续换脚、失效时长和重获跳变。重新完整入镜后争取 1 秒内恢复正确左右 |
| 热和耗电 | 固定环境、屏幕亮度和充电状态，各组合至少跑 30 分钟。记录热状态、平均功率或电量下降、预览开关的影响和有效姿态数。优先比较同等追踪质量下每分钟耗电。优选组合再跑 60 分钟 |
| 游戏体验 | 另用高速录像同时观察真实抬脚与本地游戏镜像中角色抬脚，报告帧率和多次延迟分布。镜像延迟含渲染与镜像路径，只作体验代理。记录角色穿地、扭膝、拖脚及停止发包后游戏行为 |

### 结果如何改变选型

- **镜头选择看活动范围。** 首次优先超广角。两颗镜头都能拍全且 1× 明显更稳时，在预览建议改用 1×，尊重手动选择。
- **模型选择看腰脚表现与耗电。** 若 Medium Fit1 能持续运行且腰脚表现更好，就将它设为目标机的非商用默认模型。若 Full 在相同动作下通过相同稳定性与延迟门槛、耗电又更低，则改用 Full。Lite 和 Fit2 分别留给确有省电或精度需求的设备。
- **第二机位看遮挡测试。** 若两种模型都在同一动作下丢脚，先确认内参、时间、拍摄范围和左右映射。仍然反复换脚时再接第二机位，复用同一套动作，量化换脚次数、丢失时长和新增延迟。改善足以抵消双机摆放与标定成本时再推广双机模式。

最终要选的组合取决于戴上头显后，玩家能在多大的范围内活动、脚能否在该离地时抬起和该站稳时贴地，以及连续玩半小时后动作是否仍跟得上。
