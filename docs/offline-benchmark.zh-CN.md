# 离线模型测速

从「语音翻译 → 离线模型 → 测试离线性能」打开面板。可以单测语音识别、文字翻译，也可以用识别得到的原文继续翻译。手动输入打开的离线翻译面板只提供文字翻译测试。

文字翻译始终使用 Hy-MT3 的 CPU 后端。语音识别默认使用 Qwen3-ASR 的 GGUF CPU 后端，最多使用 6 个线程。在支持 QNN 的骁龙 8 Elite（SM8750）设备安装并校验相应模型后，可选择 QNN HTP 后端。QNN 将音频编码与模型解码交给 Hexagon V79 NPU，音频预处理与文字处理仍使用 CPU。当前没有 GPU 推理后端。设备实测和构建条件见[骁龙 8 Elite 离线语音识别](qnn-asr.zh-CN.md)。

测速时可以独立选择识别后端，语音输入和语音翻译日常使用的选择保持不变。测试开始前会卸载参与测速的模型。每项运行四轮，首轮计入模型装载，后三轮复用推理上下文并显示中位数与最大值。系统文件缓存可能仍然保留。识别耗时与样音时长的比值低于 1.00，表示后三轮的识别耗时中位数小于音频时长。游戏里的实际延迟还受到分句、排队、翻译字数、目标语言数量、发送节流及设备负载的影响。

## 合成样音来源

样句为 “Please wait for me next to the blue portal.”。音频由 Ubuntu 中 FFmpeg 8.0.1-3ubuntu2 的 Flite 2.2 滤镜使用内置 `slt` 音色合成。测试全程不打开麦克风，也不联网或发送 OSC。

```sh
ffmpeg -nostdin -hide_banner -loglevel error -n -f lavfi \
  -i 'flite=text=Please wait for me next to the blue portal.:voice=slt' \
  -ar 16000 -ac 1 -c:a pcm_s16le -f s16le app/src/main/res/raw/offline_benchmark_speech.pcm
```

结果为 16 kHz 单声道 PCM16 LE，2.955 秒，共 94,560 字节。SHA-256 为 `c2bc16d40d5ea85099cf630bebf936a39784425746b4ad6f2c9a5cad449c20fa`。APK 校验脚本会检查资源包只有这一份音频，并验证类型、长度和摘要。
