# 离线模型测速

在手机打开 **设置 → 性能测试**。先在 **模型中心 → 语音翻译** 安装所需模型，等校验完成，再停止听写、字幕、追踪、实时显示和发送任务。测试使用内置样例，不打开麦克风、不联网，也不会向 VRChat 发送内容。

## 选择测试

| 模式 | 输入与输出 | 所需模型 |
| --- | --- | --- |
| 语音识别 | 识别一段 2.955 秒的合成英文录音 | 一种 Qwen3-ASR |
| 文字翻译 | 将固定英文样句译成中文 | Hy-MT3 |
| 语音 → 文字 → 翻译 | 每轮将实际识别结果译成中文，分别计时并记录总耗时 | 一种 Qwen3-ASR 和 Hy-MT3 |

识别使用 Qwen3-ASR-1.7B。通用 CPU 版读取 GGUF 模型和音频投影文件，最多使用 6 个线程。在支持 QNN 识别的构建和骁龙 8 Elite（SM8750）设备上，模型中心优先推荐 **NPU · QNN HTP**。该后端用 Hexagon V79 执行音频编码和模型解码，特征提取及部分处理仍由 CPU 完成。Hy-MT3 文字翻译始终使用 CPU。详见 [QNN 构建与早期实测](qnn-asr.zh-CN.md)。

**测试后端** 初始跟随日常使用的识别后端。可为本次测速单独选择其他已安装且兼容的后端，语音输入和字幕的日常选择保持不变。点 **开始测试** 后可在面板内取消，正在执行的推理可能需要片刻才能结束。

## 如何读结果

- 每项运行四轮。测速前会卸载参与测试的模型。首轮包含装载和推理，系统文件缓存、同进程内模型文件的校验状态仍可能保留。后三轮复用推理上下文，界面显示中位数和最慢一次。
- **识别耗时 ÷ 音频时长** 取后三轮识别中位数除以样音时长。低于 1 表示这段录音通常能在短于录音时长的时间内识别完毕。
- **识别到译文** 从开始识别计到翻译结束，逐轮测得，再单独计算中位数。各阶段的中位数可能来自不同轮次。对比不同识别后端时，优先看识别耗时和输出文本。
- 样音读取、麦克风收音、分句等待、发送排队、网络和游戏显示不在计时范围内。多语种字幕、长句、与身体追踪并行及持续发热都可能增加实际等待时间。

## 一加 PJZ110 的一次复测

2026-12-27，Android 16，SM8750，v0.5.0 开发阶段的 `io.pocketosc.check` 隔离包。[设备检查](../app/src/androidTest/kotlin/io/pocketosc/QnnAsrCheck.kt) 依次运行 CPU 和 QNN 识别，各自接同一款 CPU 翻译模型。两组最后一轮的识别文本均为 “Please wait for me next to the blue portal.”，译文均为「请在蓝色传送门旁等我。」。

| 识别后端 | 项目 | 首轮（毫秒） | 后三轮中位数（毫秒） | 后三轮最慢（毫秒） |
| --- | --- | ---: | ---: | ---: |
| CPU | 识别 | 7,846 | 1,588 | 1,592 |
| CPU | 翻译 | 2,220 | 954 | 983 |
| CPU | 识别到译文 | 10,066 | 2,546 | 2,565 |
| QNN HTP | 识别 | 3,327 | 811 | 828 |
| QNN HTP | 翻译 | 1,989 | 920 | 945 |
| QNN HTP | 识别到译文 | 5,316 | 1,748 | 1,756 |

此次 CPU 和 QNN 的识别耗时比分别约为 0.54 和 0.27。另一次单独卸载并预热 QNN 识别模型耗时 2,393 毫秒，预热后首轮识别耗时 799 毫秒。数据来自同一台手机的一段固定录音，无法据此判断其他设备、真实口音或长时间使用的延迟和准确率。

## 合成样音来源

在 Ubuntu 中使用 FFmpeg 8.0.1-3ubuntu2 和 Flite 2.2 的 `slt` 音色生成。仓库已有该资源，以下命令保留生成参数，`-n` 防止覆盖已有文件。

```sh
ffmpeg -nostdin -hide_banner -loglevel error -n -f lavfi \
  -i 'flite=text=Please wait for me next to the blue portal.:voice=slt' \
  -ar 16000 -ac 1 -c:a pcm_s16le -f s16le app/src/main/res/raw/offline_benchmark_speech.pcm
```

资源为 16 kHz 单声道 PCM16 LE，共 94,560 字节。SHA-256 为 `c2bc16d40d5ea85099cf630bebf936a39784425746b4ad6f2c9a5cad449c20fa`。[APK 校验脚本](../tools/verify-apk.py) 核对该资源的类型、长度和摘要。

[面板与结果展示](../app/src/main/kotlin/io/pocketosc/ui/models/OfflinePerformance.kt) · [后端选择](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) · [计时实现](../app/src/main/kotlin/io/pocketosc/translation/OfflineBenchmark.kt) · [复验步骤](validation.zh-CN.md#复验)
