# PocketOSC

English · [简体中文](README.zh-CN.md)

Use your Android phone to post in VRChat, translate your speech into captions above your avatar, monitor a Quest or track your body with the camera. Once your headset is on, you can control the phone from a browser.

**[Download the latest release](https://github.com/ccc007ccc/PocketOSC/releases/latest)** · Android 9 or later · ARM64 · [Caption guide (Chinese)](docs/translation.zh-CN.md) · [Validation notes (Chinese)](docs/validation.zh-CN.md)

This guide covers **v0.6.0** in development. Check the release page for published features. **For typed chat, install just the APK.** Local inference libraries, models and tracking components are optional. If your build comes with a `PocketOSC-engine-…-arm64.zip` file, select it when prompted on your phone. Keep the ZIP intact.

Open **Settings → Check for updates** to compare your version with the latest stable GitHub release. When an update is available, you can read a short summary or open the release page. Checks run only on request and never install updates automatically. The web settings page links to the latest release.

[Chat](#chat) · [Captions](#continuous-captions-from-the-phone-mic) · [Web control](#web-control) · [Quest](#quest-monitoring-and-broadcasts) · [Models](#models) · [Online services](#online-services) · [Body tracking](#body-tracking) · [Build](#build-from-source)

![PocketOSC on Android in light and dark themes, showing chat, captions, Quest, tracking and settings](docs/images/android-en.webp)

## Send your first message

1. Connect your phone and the device running VRChat to the same trusted local network. Enable OSC in the VRChat Quick Menu. On Android 17 and later, allow local network access when prompted.
2. Tap **Choose device** at the top and use **Discover**. Select the Quest for standalone play or the computer running VRChat for PC VR. **Select automatically** prefers the last device you used. If discovery fails, choose **Manual** and enter the local IPv4 address and UDP port. VRChat listens on 9000 by default.
3. In **Chat**, type a short message and tap **Send once**. Other players may see it. To review the message on the [in-game keyboard](https://docs.vrchat.com/docs/osc-as-input-controller) first, open the extra actions and use **Fill in-game draft**. Plain text works without models, microphone access or an ADB connection.

Chat, captions and tracking share the **OSC target**. **This device** sends to `127.0.0.1` on the phone. Choose **Disable OSC** for calibration and preview without sending packets. Stop tasks that use the target before switching devices. OSC uses UDP, so the app cannot confirm delivery or visibility. Check [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) in VRChat.

Both the app and the browser offer **Chat**, **Captions**, **Quest**, **Body**, **Settings** and a shared model manager. The interface is available in Simplified Chinese, English, Japanese and Korean. Navigation fits at the bottom of narrow screens. Wide layouts make room for side navigation and multiple columns. The app uses [Glasmio](https://github.com/NEORUAA/Glasmio) on Android 12 and later, with simpler visuals on older versions. Swipe between pages to move the title and navigation indicator together. On Android 13 and later, press and drag the selected tab to lift and stretch the glass lens. **Settings** lets you choose a light or dark theme and reduce transparency. Opening the camera also reduces effects.

## Chat

- Enter adds a line. Ctrl+Enter or ⌘+Enter sends. Drafts hold up to 512 UTF-16 units. Each page fits 144 units and 9 lines including page numbers. Some emoji use several units.
- Turn on **Translate** and choose Chinese, English, Japanese or Korean in **Settings → Translation settings**. You can include the original text. If translation fails, the app keeps the draft and skips the post.
- **Live makes your typing or its translation public.** It waits for your input method to commit the text. Long drafts show only the last page while you type. Send the message to post all pages in order. Stopping cannot recall text already shown.
- Save up to 30 phrases in **Settings → Phrases**. Tapping a phrase in Chat sends it as written and keeps your draft. The app and browser share the last 100 sent chat messages in this session, including phrases and auto-sent dictation. Live updates, in-game drafts, templates, broadcasts and automatic captions stay out of this history.

### Send a long message in pages

1. In **Chat → Send options → Page playback**, turn on **Split**. Choose **3, 5, 7, 10 or 15 seconds** per page and **1 to 5 cycles**. The default is 5 seconds per page for one cycle. The phone and browser share these saved settings.
2. Use the regular send button. If the message or translation needs multiple pages, the app posts numbered pages in sequence. The optional sound plays on the first page of each cycle. **A single page posts just once.** You can keep typing the next message during playback.
3. Once the first page goes out, sending a new message, tapping a phrase or starting dictation cancels the remaining pages and cycles. You can also tap **Stop** on the playback bar. A completed sequence adds one history entry and leaves any newer draft intact.

For an ongoing broadcast of a short message, choose **Repeat** in **Send options**. Both **Repeat** and **Fill in-game draft** require a one-page original with live typing and translation off. After confirmation, a broadcast posts immediately, then every 3, 5, 10, 15, 30 or 60 seconds. The default is 5 seconds. Stop it from the page or notification.

### Hold to talk

Install a [speech model](#models) or authorize [online recognition](#online-services). In **Chat** on the phone, tap the mic icon. After granting mic access for the first time, hold again. Wait for recording to start, then keep holding as you speak. Release to put the text in an editable draft, or slide up and release to cancel. Haptic cues follow Android’s touch feedback settings. The phone vibrates when you start recording, release, cancel or lose the first words of a long dictation. It also warns you if recognition is interrupted. Dictating a draft works without VRChat.

The phone recognizes speech in segments and scrolls the preview to your latest words. Online recognition may upload audio while you are still holding the button. Dictation keeps up to the most recent 512 UTF-16 units. Text already in your draft reduces the space available for insertion. For longer passages where every word matters, dictate in shorter sections and check each one.

**Live** posts the most recent page while you speak. **Auto-send** posts the retained text or its translation when you release. It preserves your existing draft and uses your page playback settings for longer messages. With only Live enabled, the final text goes into your draft. Both switches start off and can work together. Switching back to the keyboard, leaving Chat or changing the target, translation or page settings resets them.

## Continuous captions from the phone mic

**With captions on, your phone keeps listening, translating and posting to the VRChat chatbox. Nearby players may see captions even when you are muted in VRChat or PocketOSC is in the background.** Stop captions before a private conversation.

1. Open **Models → Speech** and check your choices for recognition and translation. Tap **Get missing models** if needed. In **Captions**, pick one or more languages. You can reorder them and add language labels or the original text. Enable **Show original** for captions in the language you speak.
2. Choose the device running VRChat. Tap **Start captions** on the phone, confirm the device and languages, and grant mic access. Speak near your phone once it starts listening. Discovered and manually entered targets both work. The game’s mic state has no effect on recording.
3. Tap **Stop captions** on the phone, use the notification or stop from the connected browser. This stops recording and discards all unsent captions. Closing the browser or muting yourself in VRChat leaves captions running.

Finish dictation, live typing or broadcasting before starting captions. You can still post a manual message while captions are running. It takes priority and clears older speech in the queue while the mic keeps listening. See the [caption guide (Chinese)](docs/translation.zh-CN.md) for timing, privacy and troubleshooting.

## Web control

Tap **Web control → Start web control** on the phone. In a headset or computer browser on the same trusted Wi-Fi, open the complete HTTP address shown. If port 8765 is busy, the app picks a free port. On the phone itself use the loopback address shown, which may have a different port.

| Access | Available actions |
| --- | --- |
| First connected controller | Set the OSC target, edit and post messages, manage phrases, post live text or on-device translations, configure or stop page playback, connect to Quest, edit broadcast templates, adjust caption preferences when both tasks run locally, check if the phone is listening for captions and read the latest sent caption, stop captions, manage tracking models and unused runtimes |
| Camera permission granted on the phone with PocketOSC in the foreground | Open the camera, choose lenses, view the skeleton, calibrate and control tracking |
| **Allow offline model controls** enabled on the phone | Manage speech and translation downloads for this session. For on-device tasks, switch installed models, choose a supported processor and warm up models |
| Phone only | Import the runtime ZIP, start recording or captions, manage and use online accounts, remove speech or translation models, configure automatic warm-up and run performance tests |

Use **Sync to phone** before refreshing an edited draft. Sending also syncs it. If both devices edit the text, choose which version to keep. The first controller's IP address can reconnect after a refresh. To switch devices, stop and restart web control. Closing the tab leaves the service running. Use **End web control** in the browser or **Stop web control** on the phone. A Wi-Fi address change also closes the service. Stop monitoring, captions, broadcasts and tracking separately.

Ordinary screens allow screenshots, recording and casting. Check for private drafts and messages before sharing. The API key editor and the optional black screen restrict capture.

**HTTP and OSC are unencrypted.** The controller can read drafts, sent text and skeleton data and post publicly on your behalf. Use a trusted network and turn off web control when done. The browser never receives raw audio, camera frames or unpublished caption transcripts. Once dictation enters a shared draft, the browser can read it. If you enable an online model, its provider receives audio clips or text for the task you selected. MediaPipe Tasks sends usage and performance metrics to Google. See the [MediaPipe privacy notice](https://github.com/google-ai-edge/mediapipe#privacy-notice).

## Quest monitoring and broadcasts

**To control your phone from the headset**, open [Web control](#web-control) in the Quest browser. No ADB connection is required. When installed on Quest, PocketOSC uses a 2D window. The headset layout has larger targets, simpler effects and support for pointer and directional navigation. For body tracking, use a stationary phone facing you. PocketOSC disables the tracking camera on the headset. The window layout was checked in a simulated panel on Android. Testing on physical headsets is still needed.

**To monitor headset performance**, connect over network ADB.

1. Enable developer mode and network ADB on the headset. To switch from USB to TCP, an authorized computer can run `adb -s <serial> tcpip 5555`. PocketOSC uses traditional ADB over TCP. Wireless debugging pairing ports are incompatible. Turn off network debugging when done.
2. In **Quest → Monitor**, enter the headset's IPv4 address and TCP port, usually 5555. Tap **Connect headset** and approve the first connection inside the headset. The app stores the ADB address separately from the OSC target and keeps its own ADB key in private storage excluded from backups.
3. Allow two samples for CPU usage. PocketOSC compares consecutive `/proc/stat` readings and counts iowait as idle. GPU usage comes from KGSL's `gpu_busy_percentage`, and used RAM is total minus available. These are headset-wide readings. Firmware support varies.
4. In **Quest → Broadcast**, try `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}`. Limits apply to the expanded preview. Templates are saved separately. The same `{cpu}` typed in Chat goes out literally.

A disconnect clears readings, stops the telemetry broadcast and triggers up to three reconnect attempts. Restart the broadcast manually after reconnecting. Plain text broadcasts run independently. Monitoring, broadcasts, captions and web control can continue in the background. Allow notifications for quick controls. If locking the phone interrupts monitoring, check **Quest → Connection and background help**. Allowing more background activity can increase battery use. Broadcasts do not restart after Android kills the app.

## Models

Plain text chat, Quest monitoring and web control work without models. **Typed translation** only needs a translator. **Dictation** only needs speech recognition. **Captions** use both. Processing runs on your device by default with no API key required. You can choose [online processing](#online-services) separately for each task.

In **Models → Speech**, tap either task at the top to jump to its active on-device model. To choose a pair, open **Processing**. **Recommended** uses the standard Hy-MT3 1.8B Q4 translator. **Low memory** pairs SenseVoiceSmall with the more compressed Q3 version. Downloading a pair only fetches missing files. Return here and tap **Use** once installed.

The first time you use on-device dictation, translation or captions, the phone lists missing files, download size and storage requirements before asking for confirmation. GGUF speech and translation share a runtime. QNN speech uses a separate adapter. Hosted builds fetch just the library ranges required for your device. For local builds, import the matching ZIP on the phone. The app reuses any installed models.

Speech and translation sizes cover model files. Tracking sizes include dependencies on the first download. Check the download confirmation for the actual transfer and temporary space required.

| Task | On-device model | Approximate size | When to use it |
| --- | --- | ---: | --- |
| Translation | Hy-MT3-1.8B · Q4_K_M | 1.26 GiB | Default Tencent GGUF for both Chat and Captions |
| Translation | Hy-MT3-1.8B · Q3_K_M | 907 MiB | Community quantization of the same model. Saves about 379 MiB and may reduce accuracy |
| Speech | SenseVoiceSmall · INT8 | 228 MiB | CPU. Mandarin, Cantonese, English, Japanese and Korean. Requires ONNX Runtime |
| Speech | Qwen3-ASR-0.6B · Q8_0 | 972 MiB | Compact multilingual GGUF including the audio projector |
| Speech | Qwen3-ASR-1.7B · Q8_0 | 2.35 GiB | Multilingual GGUF for higher accuracy, including the audio projector |
| Speech | Qwen3-ASR-0.6B · QNN HTP | 920–923 MiB | Precompiled for select Snapdragon chips. Requires matching runtimes |
| Speech | Qwen3-ASR-1.7B · QNN HTP | 2.23 GiB | For compatible Snapdragon phones with more memory. Requires matching runtimes |
| Tracking | MediaPipe Full | 18.4 MiB | Start here to check framing and calibration |
| Tracking | MediaPipe Lite | 15.0 MiB | Lower load. Compare frame rate and foot tracking on your phone |
| Tracking | Fit1 · NPU | 165.1 MiB | Requires Qualcomm HTP V79. **Noncommercial use only**. See [license and notices](app/src/main/assets/FIT1-NOTICES.md) |

### Choosing CPU, GPU or NPU

1. Choose a processor on the selected **GGUF** model card. Start with CPU. Compatible devices and builds also offer GPU (Vulkan) or NPU (Hexagon). All three use the same files for a given model and quantization. A built-in sample tests acceleration before the phone saves your choice. A failed or cancelled test keeps the previous setting.
2. **QNN HTP** uses separate speech models and runtimes. It requires an exact match for SM8650, SM8750, SM8850, SM8950 or SM8975. The GGUF Hexagon option also covers SM8550. Both NPU implementations have been tested on SM8750 only. Other phones, including MediaTek Dimensity devices, can use CPU and try Vulkan where available. MediaTek NPU support is still unavailable.
3. Open **Settings → Performance test** or tap **Test** on an installed model. Test any ready speech, translation or tracking model on its own. If you have a recognizer and translator, you can also pair them. Pick a processor for each GGUF model without changing your everyday settings. GPU can be slower than CPU. Use **Settings → Warm-up** to load local models before your first request.

Speech and translation use a synthetic English clip and a reference sentence. Tracking uses a local full-body photo that you select. PocketOSC processes it in memory without saving or uploading it. Tests leave the camera and microphone off, skip online accounts and send no OSC messages. Still-image timing does not predict live camera frame rates.

The **Speech**, **Tracking** and **Runtimes** tabs stay at the top of **Models**. Tap or swipe between them. Each remembers its scroll position. Tap **File details** or a card’s storage amount to inspect files, follow available source and license links or remove unused items. Downloads use HTTPS. The app checks the runtime catalog signature, file sizes and SHA-256 digests. Pausing saves progress. Cancelling discards unfinished files used only by that download. Removing a model keeps its shared dependencies. Clean up unused ones in **Runtimes**.

Further reading in Chinese includes [components and compatibility](docs/components.zh-CN.md), [CPU speech](docs/cpu-asr.zh-CN.md), [QNN speech](docs/qnn-asr.zh-CN.md) and [benchmark details](docs/offline-benchmark.zh-CN.md).

## Online services

On your phone, open **Settings → Processing → Online accounts**. Choose Alibaba Cloud (Beijing or Singapore), SiliconFlow, OpenAI, DeepSeek, Moonshot, Zhipu, Groq, OpenRouter or a compatible custom HTTPS service. Each supports a different set of tasks. Enter a model ID or request the provider’s catalog. Save the account, return to **Processing** and confirm the provider for each task. Saving an account alone keeps processing local. Both tasks return to your device when the app process restarts.

**Online recognition uploads audio clips. Online translation uploads text**, including transcripts produced by a local recognizer. Live updates and multiple caption languages may incur repeated charges. Cancellation cannot recall data already sent. The browser cannot read API keys or run requests with the phone’s accounts. It can still sync drafts, send original text and stop live display or captions. A successful catalog lookup does not establish model access or free credit. See [provider setup and privacy (Chinese)](docs/online.zh-CN.md).

## Body tracking

1. In **Body**, select a pose model. Tap **Open camera** and grant access. Adjust your position and the camera to fit the space. Frame your whole body from head to feet, with room to lift a foot and squat. MediaPipe can miss you if your head is out of view on the first scan. Keep your hips, knees and feet visible as you move. In tight spaces, try a wide-angle lens or raise the phone and tilt it down slightly. The app prefers the rear ultrawide lens. Try 1× if your feet look too small, or add light if they are hard to see.
2. Choose **Disable OSC** to preview locally. Enter your height in centimeters and choose the tracker count. Tap **Calibrate** and face the camera. Stand still for about a second with feet slightly apart and flat. Lift each foot and squat to check the skeleton and active trackers.
3. Stop tracking, select your VRChat target and tap **Calibrate and send OSC**. Complete [full-body calibration in VRChat](https://docs.vrchat.com/docs/full-body-tracking). Repeat in-game calibration after changing the tracker count. Recalibrate after changing the lens, model or phone orientation, moving the mount or resetting your headset space.
4. Keep PocketOSC in the foreground on the phone. Locking the screen or switching apps closes the camera and stops tracking. For a dark display, use **Settings → Keep screen black and awake**. Hold for one second to exit. You can view the skeleton in the headset browser.

Three trackers cover the waist and feet. The default five add knees. Six add the chest. The headset and controllers track your head and hands. [OSC tracker](https://docs.vrchat.com/docs/osc-trackers) IDs 1–6 correspond to waist, left foot, right foot, left knee, right knee and chest. The first valid output after calibration includes a one-time head position and yaw alignment. Missing points pause individually. Losing the waist pauses the entire frame. If the solver uses the shoulders and hips to estimate the floor, recalibrate when your feet return to view. Monocular depth, occlusion, foot rotation and multiple people in frame can affect results.

## Build from source

Use JDK 21, Android SDK 37.2, Build-Tools 37.0.0, NDK r30, CMake 3.22 or later, Ninja, Bash, curl, unzip, sha256sum, Python 3 and OpenSSL. Set `ANDROID_HOME` to the SDK and `ANDROID_NDK_HOME` if the NDK is outside the default location. Run from the repository root.

```sh
bash tools/qnn-probe/fetch.sh
bash tools/fetch-translation.sh
./gradlew :app:assembleDebug
```

The scripts verify [pinned AARs and licenses](tools/qnn-probe/inputs.sha256) and the llama.cpp source archive. No model weights are needed. Debug builds use `io.pocketosc.debug` by default or `io.pocketosc.check` with `-PcomponentCheck`.

Gradle produces the APK and a matching `app/build/outputs/engines/PocketOSC-engine-…-arm64.zip`. The signed APK pins the archive name, length, byte ranges and digests. The default build supports file import on the phone. To host the ZIP on an HTTPS server with HTTP Range support, add `-PengineBaseUrl=https://example.org/releases/v0.6.0` with your own directory URL. Building never uploads files. Keep the matching APK, ZIP and native build outputs for verification.

GGUF runtimes use CPU by default. You can combine these options. Repeat the relevant Gradle flags for every build.

| Optional feature | Preparation | Gradle option | APK verification and compression flag |
| --- | --- | --- | --- |
| GGUF · Vulkan | `bash tools/fetch-translation.sh --vulkan` includes Shaderc sources | `-Pvulkan=true` | None |
| GGUF · Hexagon | On Linux x86_64 set `HEXAGON_SDK_ROOT`, then run `bash tools/build-hexagon.sh` | `-Phexagon=true` | `--hexagon` |
| QNN speech | Point `QAIRT_SDK_ROOT` at the QAIRT 2.53.0 SDK | Enabled by that variable | `--qnn-asr` |

Hexagon requires Qualcomm Hexagon SDK 6.7.0.0 and Tools 21.0.04. If your Android build runs on another host, stage the private inputs in `.local/translation/hexagon` there. See [native build details (Chinese)](docs/development.zh-CN.md#可选原生后端). Keep Hexagon builds for local evaluation until you have verified the relevant Qualcomm redistribution rights.

For a signed release, configure `POCKETOSC_RELEASE_KEYSTORE` and `POCKETOSC_RELEASE_PASSWORD` locally. `POCKETOSC_RELEASE_ALIAS` defaults to `pocketosc`. Upgrades of the same package require a matching signature. Use `--release` for the final signature, manifest, language, JNI and 16 KiB alignment checks. These require the SDK Build-Tools and `llvm-readelf` or `readelf` on PATH. To inspect an unsigned build, omit `--release` and use `app-release-unsigned.apk`.

```sh
./gradlew :app:assembleRelease
python3 tools/verify-apk.py --release app/build/outputs/apk/release/app-release.apk
```

For a smaller direct download, keep the signing environment set and run `bash tools/compact-apk.sh`. Pass the flags from the table to both verification and compression. The script runs the SDK’s Zopfli recompressor, signs the result and checks the certificate, storage methods and uncompressed bytes of every entry. It writes `app/build/outputs/compact/app-release.apk` and preserves the Gradle APK.

On the project's Termux development phone, dependency installation, compilation and verification run inside a real Ubuntu chroot. Reuse an existing session. Android binaries run on Android. See the [project conventions (Chinese)](docs/development.zh-CN.md), [validation steps (Chinese)](docs/validation.zh-CN.md#复验) and [native probe](tools/qnn-probe/README.md).

## Code map

- [Toolbox](app/src/main/kotlin/io/pocketosc/ui/Toolbox.kt) hosts the screens and dialogs. [PocketSession](app/src/main/kotlin/io/pocketosc/PocketSession.kt) shares state between the phone, notifications and [web controls](app/src/main/kotlin/io/pocketosc/web/WebControls.kt). The phone serves the [browser interface](app/src/main/assets/web/controller.html).
- [ChatSession](app/src/main/kotlin/io/pocketosc/chat/ChatSession.kt) schedules messages. [OfflineModels](app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) manages model selection, warm-up and release. [VoiceTranslation](app/src/main/kotlin/io/pocketosc/translation/VoiceTranslation.kt) handles continuous phone capture, translation and caption delivery.
- [QuestMonitor](app/src/main/kotlin/io/pocketosc/quest/QuestMonitor.kt) handles sampling and reconnection. [MainActivity](app/src/main/java/io/pocketosc/MainActivity.java) owns the camera and permissions. [PoseEngine](app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt), [PoseSolver](core/src/main/java/io/pocketosc/solve/PoseSolver.java) and [TrackerOutput](core/src/main/java/io/pocketosc/osc/TrackerOutput.java) handle inference, pose solving and output.

[Tracking research (Chinese)](docs/tracking-research.zh-CN.md) · [Model sources and licenses (Chinese)](docs/third-party.zh-CN.md) · [Third-party notices](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC is an independent project unaffiliated with VRChat.
