# 离线模型测速

从「语音翻译 → 离线模型 → 测试离线性能」打开面板。可以单测语音识别、文字翻译，也可以用识别得到的原文继续翻译。手动输入打开的离线翻译面板只提供文字翻译测试。

当前 GGUF 引擎的音频编码、语音识别和文字翻译均在 CPU 上执行，最多使用 6 个线程。当前没有可选的 GPU 或 NPU 翻译后端。

每项运行四轮。首轮可能包括装载模型，后三轮显示中位数与最大值。语音识别还显示处理耗时除以样音时长，一次测量的比值低于 1.00 代表识别这段样音所用的时间短于样音本身。游戏里还会受到分句、排队、翻译字数、目标语言数量、发送节流及设备负载的影响。固定样例的结果仅用于对比同一设备的离线推理性能。

## 合成样音来源

样句为 “Please wait for me next to the blue portal.”。音频由 Ubuntu 中 FFmpeg 8.0.1-3ubuntu2 的 Flite 2.2 滤镜使用内置 `slt` 音色合成。测试全程不打开麦克风，也不联网或发送 OSC。

```sh
ffmpeg -nostdin -hide_banner -loglevel error -n -f lavfi \
  -i 'flite=text=Please wait for me next to the blue portal.:voice=slt' \
  -ar 16000 -ac 1 -c:a pcm_s16le -f s16le app/src/main/res/raw/offline_benchmark_speech.pcm
```

结果为 16 kHz 单声道 PCM16 LE，2.955 秒，共 94,560 字节。SHA-256 为 `c2bc16d40d5ea85099cf630bebf936a39784425746b4ad6f2c9a5cad449c20fa`。APK 校验脚本会检查资源包只有这一份音频，并验证类型、长度和摘要。
