# 骁龙 8 Elite 离线语音识别

PocketOSC 可在骁龙 8 Elite（SM8750）使用 [Qwen3-ASR-1.7B QNN HTP](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/sm8750-o3)。模型文件固定到该版本，安装时逐个校验 SHA-256。应用需要约 2.39 GB 的识别组件，并复用 Fit1 身体追踪的 QNN 2.53.0 组件。QNN 负责在 Hexagon V79 NPU 上运行声学模型和解码器，音频特征提取、部分张量操作和文本解析在 CPU 上完成。Hy-MT3 翻译仍在 CPU 上运行。

## 构建

使用随 QAIRT 2.53.0 SDK 提供的头文件。手机上的真实 Ubuntu chroot 可执行以下构建命令。

```sh
QAIRT_SDK_ROOT=/mnt/termux-home/code/vela-frame-sdk/external/qairt \
  gradle --no-daemon :app:assembleRelease
python3 tools/verify-apk.py --qnn-asr app/build/outputs/apk/release/app-release-unsigned.apk
```

未提供 `QAIRT_SDK_ROOT` 时生成仅支持 CPU 识别的版本。两种构建都通过组件管理器下载模型和 QNN 运行库，APK 内只包含适配器和相应的许可文件。

## 真机固定样音对照

2026 年 12 月 27 日在 OnePlus PJZ110 上运行隔离包的无界面测试。测试输入为内置的 2.955 秒合成英文 PCM。两种后端均识别出 “Please wait for me next to the blue portal.”，CPU 翻译得到「请在蓝色传送门旁等我。」。

| 指标 | CPU 识别与 CPU 翻译 | QNN HTP 识别与 CPU 翻译 |
| --- | ---: | ---: |
| 首轮识别 | 6101 ms | 5750 ms |
| 后三轮识别中位数 | 1580 ms | 793 ms |
| 后三轮识别与翻译中位数 | 2556 ms | 1641 ms |
| 独立识别预热 | — | 4703 ms |
| 预热后首条识别 | — | 833 ms |

这组数据来自应用进程，不计录音、VAD 切句、VRChat 聊天框显示和 OSC 发送。两个后端共用同一翻译模型。单次运行中 CPU 与 QNN 阶段的翻译耗时会有波动。测试期间仅恢复过隔离包自身的系统冻结，未打开麦克风、相机或应用前台。实际 VRChat 长时间开麦、与身体追踪并发、Quest 设备和热降频场景仍需分别实测。
