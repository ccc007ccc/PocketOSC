# PocketOSC

English · [简体中文](README.zh-CN.md)

PocketOSC is an Android toolbox for VRChat. Monitor a Quest headset, edit OSC chatbox messages and track your body with one phone camera. The app and web controller open on **OSC 文本** (OSC text), followed by **Quest 监控** (monitoring), **身体追踪** (tracking) and **设置** (settings). Select a tab to switch tools. You can also swipe between pages on the phone. Orientation and colors follow the system settings, and wider windows support a two-column layout. The interface uses Simplified Chinese.

**[Download PocketOSC v0.3.0](https://github.com/ccc007ccc/PocketOSC/releases/download/v0.3.0/PocketOSC.apk)** · [Release notes and checksums](https://github.com/ccc007ccc/PocketOSC/releases/tag/v0.3.0) · Android 9 or later, ARM64.

This guide covers the current branch. The download above is the last published version. On supported systems, only the toolbar and dialog backgrounds use blur.

One APK includes all three tools. Quest monitoring and OSC text work without downloading any AI components. The signed release updates either edition of PocketFBT v0.2.1 in place. Its bundled models are replaced by optional downloads, so install a model before going offline. Build the single release APK with the official package name and signing identity.

## Set one OSC destination

1. Enable OSC in VRChat and put your phone and the device running the game on the same trusted network. Grant local network access if prompted.
2. Tap **OSC 目标** in the header. Use the headset IPv4 address for standalone VRChat or your computer's LAN IPv4 for PC VRChat. **使用头显 IP** copies the Quest address. Automatic selection discovers VRChat over mDNS. A single result is filled in automatically. With multiple results, the last device is preferred and you can switch in the list. The OSC UDP advertisement takes priority over the OSCQuery `HOST_INFO` port. The default is UDP 9000.
3. **保存** saves a manual destination for both chat and tracking. **使用自动选择** follows a discovered VRChat device and remembers the last choice. **仅本机** sends to the phone, while **不发送 OSC** enables local tracking without UDP output. Stop active tracking and broadcasting before changing the destination. UDP gives no delivery confirmation.

## Quest monitoring

Enable developer mode and network ADB on the headset. If you need to switch from USB to TCP, run `adb -s <serial> tcpip 5555` on a computer already authorized by the headset. PocketOSC uses classic ADB over TCP. Wireless debugging pairing-code ports are unsupported. Turn off network debugging after use.

Under **Quest 监控**, enter the headset's private IPv4 and ADB port (default TCP 5555). **填入 OSC IP** copies only the address, preserving the ADB port. Tap **连接头显** and approve the new key inside the headset. PocketOSC stores its ADB key in private non-backup storage. The Quest connection is independent of the OSC destination. Monitoring needs no camera permission.

Allow two samples for the first CPU reading. The dashboard shows model, chipset, GPU, core count, Android version and whole-device load. CPU uses successive `/proc/stat` samples with iowait counted as idle. RAM is total minus available. GPU uses the KGSL busy percentage when available. A dash indicates missing data.

## OSC text and chatbox

Open **OSC 文本 → 手动输入** to compose a message before setting an OSC destination. You can type without a headset connection or model download. Text such as `{cpu}` is sent literally. Manual input and telemetry templates can be switched at any time while keeping their contents.

- The phone and browser show line and UTF-16 counts. Messages can contain up to nine lines and 144 UTF-16 code units. Some emoji take two units. You can edit longer drafts. A paste that would exceed the editor’s 512-unit limit leaves the previous text intact and shows a warning.
- Enter adds a line. Once a destination is set, **Ctrl + Enter** or **⌘ + Enter** sends the manual message immediately.
- Manual drafts stay in memory. **发送一次** clears the draft when the UDP send succeeds. Canceling, a failed send, filling a game draft, broadcasting and switching modes all preserve it. Use **同步到手机** to keep unsent browser edits on the phone before reloading the page.
- **设置** stores up to 30 quick phrases and the broadcast interval or sound preference. Tap a phrase to send it immediately while keeping your draft. The phone and web controller share the last 100 manual posts in memory, including quick phrases. Each has a copy button. Drafts, templates and broadcasts stay out of the history.

Choose **监控模板** for a saved template with live fields. Tap a field to insert it at the cursor, or try `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}`. The same message limits apply to the rendered preview.

| Control | Effect |
| --- | --- |
| **填入草稿** | Request a [chatbox draft](https://docs.vrchat.com/docs/osc-as-input-controller) for manual confirmation in VRChat |
| **发送一次** | Post once, visible to other players |
| **定时广播** | Confirm and post immediately, then repeat every 3, 5, 10, 15, 30 or 60 seconds (default 5) |
| **停止广播** | Stop repeating from the app or notification while keeping monitoring and web control active |

The editor has independent switches for **实时显示** (live display), **翻译** (translation) and **智能拆分** (smart splitting). Tap live display to start or stop public updates in VRChat. With live display off, translation starts after you press send. Smart splitting keeps complete graphemes and follows sentence, punctuation and word boundaries where possible. Each page still fits within 144 UTF-16 code units and nine lines.

Manual translation runs Hy-MT3 1.8B on your phone's CPU. Download the 1.26 GiB model from **发送选项 → 翻译设置** to enable translation into Chinese, English, Japanese or Korean. Manual translation needs no microphone permission or online translation service. If inference fails, the draft remains available to retry.

### Voice input in Manual Input

In **OSC 文本 → 手动输入**, tap the microphone icon beside the input field. Hold to speak for up to eight seconds and release to transcribe the full clip into your editable draft. Slide up before releasing to cancel. Tap the keyboard icon to switch back. Dictation into a draft only needs the offline speech recognition model and works without a VRChat device.

- **实时显示** (Live display) starts with one tap once you have chosen a VRChat destination. While you hold the button, provisional results update the chatbox over your avatar. With live display alone, the full transcript still goes into your draft on release.
- **自动发送** (Auto-send) posts the final result for the current utterance when you release. It keeps your existing draft. Both switches can be used together and respect the translation and smart splitting settings.
- Both switches start off. Leaving Manual Input, switching back to the keyboard, or changing the destination or translation settings resets them. Cancelling stops future updates. Other players may already have seen a published update, which cannot reliably be recalled.

### Show translated speech above your VRChat avatar

1. Open **OSC 文本 → 语音翻译 → 离线模型** and install the speech recognition and translation models. Enable OSC in VRChat and select the PC or Quest running the game on your trusted LAN.
2. Choose the subtitle languages and confirm **开启头顶字幕** (start overhead captions). Speak near the phone with the in-game mic open. The app reads the current state from a discovered OSCQuery device, so an already open mic works without toggling it. PocketOSC uses the phone's microphone and sends translated text to your avatar's chatbox without a notification sound. Other players can see it.
3. Use **停止翻译** or the notification to stop. The microphone remains on during the session. Muting discards new audio and lets the app finish the last words it already captured. Losing game status, changing avatars, or reopening the mic discards unsent text from the previous turn. For targets with only mute-change events, speech intake pauses after 12 seconds of continuous open mic until another status update.

Audio and model inference stay on the phone. The app can show the latest text sent, and VRChat controls its display. The [implementation plan](docs/translation-plan.zh-CN.md) tracks the remaining PC and Quest validation.

## Background and lock screen

Quest monitoring, repeated posts and the web controller use a foreground service. Allow notifications to access **停止广播** (mute) or **全部停止** (stop all). Switching tool tabs keeps active tracking running. Leaving the app or locking the screen closes the camera and stops tracking. Preview may resume when you return. Recalibrate before sending poses again.

If ADB drops, the app clears the readings and stops telemetry broadcasts. It tries to restore a previously live connection up to three times. Restart the broadcast manually after reconnecting. Literal text broadcasts work independently. A killed process never resumes public posts on its own.

If monitoring stalls with the screen off, expand the help in **Quest 监控** and open **应用设置**. Allow background use under battery management. On the tested OnePlus phone the relevant ColorOS option was **耗电管理 → 完全允许后台行为**. Settings vary by device. Keeping sessions alive can use more battery.

## Control from a headset or computer

The Quest Android window supports tab selection by pointer and reflows as the window narrows. For body tracking, run PocketOSC on a phone positioned to see your full body and open its web controller in the headset browser. The native app window still needs verification on a physical Quest.

Tap **网页 → 开启网页** on the phone. Open the full HTTP address on the same trusted Wi-Fi. The first device connects automatically and keeps control until the panel closes. On the phone itself, use the address marked **本机**. If port 8765 is busy, the app chooses a free port. The loopback and Wi-Fi ports can differ. The controller can change the global address, monitor Quest, edit and send chat, manage tracking models, view the skeleton and control tracking. You can start the panel with the camera closed. Grant camera access on the phone first and keep PocketOSC in the foreground to use the camera.

**同步到手机** saves web edits to the phone. Sending also syncs changes. Concurrent edits trigger a conflict prompt. The current controller IP can reconnect by refreshing. Closing a browser tab leaves phone sessions running. Use **关闭网页** on the phone or **断开** in the browser to revoke access. A Wi-Fi address change also closes the controller.

**Use only your own device on a trusted network.** HTTP and OSC are unencrypted. The connected controller can read messages, post publicly, operate the camera and remove downloaded components. The phone sends skeleton data and status to the browser. It does not record or upload raw camera frames. MediaPipe Tasks sends usage and performance metrics to Google. See the [MediaPipe privacy notice](https://github.com/google-ai-edge/mediapipe#privacy-notice).

## Body tracking

Under **身体追踪**, choose one model. The app downloads only missing components. Tap the model name to return to **模型与运行库**. The phone and browser show remaining bytes, speed, progress and installed size. You can pause, resume, cancel or retry. Downloads can continue in the background. If Android stops the process, reopen the app and tap **继续**.

| Model | First download | Installed files | When to use it |
| --- | ---: | ---: | --- |
| MediaPipe Full | 18.4 MiB | 30.3 MiB | Start here with a full-body view |
| MediaPipe Lite | 15.0 MiB | 26.8 MiB | Smaller and lighter, test distant feet and occlusion |
| Fit1 · NPU | 165.1 MiB | 272.8 MiB | Best pose quality. Requires Qualcomm HTP V79, found on Snapdragon 8 Elite and similar flagship platforms. Older Snapdragon devices are generally incompatible. Tested on Snapdragon 8 Elite. **Non-commercial use only.** [Terms and notices](app/src/main/assets/FIT1-NOTICES.md) |

Each row assumes a fresh installation. All three share LiteRT and MediaPipe. Adding Lite after Full needs only 5.5 MiB. Fit1 also installs ONNX Runtime and QNN. Removing a model keeps its runtimes. Expand **共享运行库** to remove unused ones. Active or required components are protected.

The phone retrieves model files from Google and Hugging Face, and ARM64 library ranges from Google Maven and Maven Central. It verifies a signed runtime catalog, file lengths and SHA-256 digests before use. Allow HTTPS byte ranges on your network and extra space for temporary files. Installed models can run offline.

1. **Frame your body.** Fix the phone at waist height and keep both hips, knees and feet in view. Try portrait in a small room or landscape for side steps. Tap **打开相机** and grant access. The app prefers the rear ultrawide lens and remembers a working manual selection. Try 1× if your feet look too small.
2. **Test locally.** Select **仅本机** in the target dialog. Enter your height in centimeters under **身高**, choose the tracker count and tap **开始校准**. Stand facing the camera with both feet flat and a little apart. Hold still for at least one second.
3. **Check the result.** Lift each foot in turn, squat and turn. The lines show detected joints. The status lists output trackers. Changing lenses, models or phone orientation stops tracking. Recalibrate after moving the phone or resetting the headset space.
4. **Connect to VRChat.** Stop tracking, set the global OSC destination and tap **校准并发送 OSC**. Check messages in [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) and complete [full-body calibration in VRChat](https://docs.vrchat.com/docs/full-body-tracking). Repeat in-game calibration after changing tracker count.

The headset and controllers still track your head and hands. Three trackers cover the waist and feet, five add the knees (default), and six include the chest. [OSC tracker](https://docs.vrchat.com/docs/osc-trackers) IDs 1–6 stay fixed in that order, left before right. The first valid output after calibration includes head position and yaw alignment. A missing tracker pauses its own messages. Losing the waist pauses the entire frame. Change **防抖** (smoothing) during tracking to choose 稳定 (steady), 均衡 (balanced) or 灵敏 (responsive).

Visible shoulders and hips can keep the waist active using an estimated floor when feet are missing. A single camera can lose depth or swap legs during turns and occlusion. Fit1 runs person detection on the GPU with a CPU fallback, the main graph on the NPU and the body decoder on six CPU threads by default. Allow a few seconds for the first load. Switch to Full or Lite if the NPU is unavailable.

## Build from source

Use JDK 21, Android SDK 37.2, Build-Tools 37.0.0, NDK r30, CMake 3.22 or later, and Ninja. Set `ANDROID_HOME` to the SDK and `ANDROID_NDK_HOME` to the NDK if it lives outside the default SDK path. Run from the repository root with Bash, curl, unzip, sha256sum, Python 3 and OpenSSL available.

    bash tools/qnn-probe/fetch.sh
    bash tools/fetch-translation.sh
    export POCKETOSC_RELEASE_KEYSTORE=/path/to/release.p12
    export POCKETOSC_RELEASE_PASSWORD='keystore password'
    ./gradlew :app:assembleRelease
    python3 tools/verify-apk.py app/build/outputs/apk/release/app-release.apk

The QNN fetch script verifies [pinned](tools/qnn-probe/inputs.sha256) archives and notices in the ignored `.local/qnn/` directory. The catalog check recreates the signed byte ranges from those archives and the Gradle cache. The translation fetch script verifies the pinned llama.cpp source archive. The build compiles the arm64 offline engine from that source. No model weights are needed to build the app. The APK includes SAM, Qualcomm and ONNX Runtime terms under `assets/licenses/`. Release builds use the official signing identity. Set `POCKETOSC_RELEASE_KEYSTORE` and `POCKETOSC_RELEASE_PASSWORD` before building. Use a keystore with alias `pocketfbt`. Only the original certificate can upgrade the published app. Without signing credentials, Release produces an unsigned file. Use `-PdetectorGpu=false` for CPU person detection or `-PbodyThreads=6` to set the body decoder thread count. The optional [native probe](tools/qnn-probe/README.md) has its own setup.

[Component architecture (Chinese)](docs/components.zh-CN.md) · [Tracking research (Chinese)](PocketFBT-research.zh-CN.md) · [Validation and replay (Chinese)](docs/validation.zh-CN.md) · [Third-party notices](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC is an independent project with no affiliation with VRChat.
