# PocketOSC

English · [简体中文](README.zh-CN.md)

Use your Android phone to post in VRChat, translate your speech into captions above your avatar, monitor a Quest or track your body with the camera. Once your headset is on, you can control the phone from a browser.

**[Download the latest release](https://github.com/ccc007ccc/PocketOSC/releases/latest)** · Android 9 or later · ARM64 · [Caption guide (Chinese)](docs/translation.zh-CN.md) · [Validation notes (Chinese)](docs/validation.zh-CN.md)

This guide covers the v0.5.0 source tree. Check the release page for the version and features available to download. Android treats `io.pocketosc` and the previous package as separate apps. You can keep both installed. Stop sending from the old app before trying the new one. Grant permissions again, set your target, download the models you need and approve the new ADB connection on your Quest. Preferences, phrases, drafts and downloads stay with the old installation. Check the new app before removing the old one.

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

Install a speech recognition model. In **Chat** on the phone, tap the mic icon. After granting mic access for the first time, hold again. Wait for recording to start, then keep holding as you speak. Release to put the text in an editable draft, or slide up and release to cancel. Haptic cues for recording, release and cancellation follow your Android touch feedback settings. Dictating a draft works without VRChat.

The preview scrolls to your latest words. Dictation keeps up to the most recent 512 UTF-16 units. Text already in your draft reduces the space available for insertion. For longer passages where every word matters, dictate in shorter sections and check each one.

**Live** posts the most recent page while you speak. **Auto-send** posts the retained text or its translation when you release. It preserves your existing draft and uses your page playback settings for longer messages. With only Live enabled, the final text goes into your draft. Both switches start off and can work together. Switching back to the keyboard, leaving Chat or changing the target, translation or page settings resets them.

## Continuous captions from the phone mic

**With captions on, your phone keeps listening, translating and posting to the VRChat chatbox. Nearby players may see captions even when you are muted in VRChat or PocketOSC is in the background.** Stop captions before a private conversation.

1. Open **Models → Speech** and tap **Get missing models**. In **Captions**, pick one or more languages. You can reorder them and add language labels or the original text. Enable **Show original** for captions in the language you speak.
2. Choose the device running VRChat. Tap **Start captions** on the phone, confirm the device and languages, and grant mic access. Speak near your phone once it starts listening. Discovered and manually entered targets both work without a mic status signal from VRChat.
3. Tap **Stop captions** on the phone, use the notification or stop from the connected browser. This stops recording and discards all unsent captions. Closing the browser or muting yourself in VRChat leaves captions running.

Finish dictation, live typing or broadcasting before starting captions. You can still post a manual message while captions are running. It takes priority and clears older speech in the queue while the mic keeps listening. See the [caption guide (Chinese)](docs/translation.zh-CN.md) for timing, privacy and troubleshooting.

## Web control

Tap **Web control → Start web control** on the phone. In a headset or computer browser on the same trusted Wi-Fi, open the complete HTTP address shown. If port 8765 is busy, the app picks a free port. On the phone itself use the loopback address shown, which may have a different port.

| Access | Available actions |
| --- | --- |
| First connected controller | Set the OSC target, edit and post messages, manage phrases, use live typing and translation, configure or stop page playback, connect to Quest, edit broadcast templates, change caption languages and formatting, check if the phone is listening for captions and read the latest sent caption, stop captions, manage tracking models and unused runtimes |
| Camera permission granted on the phone with PocketOSC in the foreground | Open the camera, choose lenses, view the skeleton, calibrate and control tracking |
| **Allow offline model controls** enabled on the phone | For this session, manage speech and translation downloads, switch installed recognizers and warm up models |
| Phone only | Start recording, start captions, remove speech or translation models, configure automatic warm-up and run performance tests |

Use **Sync to phone** before refreshing an edited draft. Sending also syncs it. If both devices edit the text, choose which version to keep. The first controller's IP address can reconnect after a refresh. To switch devices, stop and restart web control. Closing the tab leaves the service running. Use **End web control** in the browser or **Stop web control** on the phone. A Wi-Fi address change also closes the service. Stop monitoring, captions, broadcasts and tracking separately.

**HTTP and OSC are unencrypted.** The controller can read drafts, sent text and skeleton data and post publicly on your behalf. Use a trusted network and turn off web control when done. Raw audio, camera frames and unpublished caption transcripts stay on the phone. Once dictation enters a shared draft, the browser can read it. MediaPipe Tasks sends usage and performance metrics to Google. See the [MediaPipe privacy notice](https://github.com/google-ai-edge/mediapipe#privacy-notice).

## Quest monitoring and broadcasts

1. Enable developer mode and network ADB on the headset. To switch from USB to TCP, an authorized computer can run `adb -s <serial> tcpip 5555`. PocketOSC uses traditional ADB over TCP. Wireless debugging pairing ports are incompatible. Turn off network debugging when done.
2. In **Quest → Monitor**, enter the headset's IPv4 address and TCP port, usually 5555. Tap **Connect headset** and approve the first connection inside the headset. The app stores the ADB address separately from the OSC target and keeps its own ADB key in private storage excluded from backups.
3. Allow two samples for CPU usage. PocketOSC compares consecutive `/proc/stat` readings and counts iowait as idle. GPU usage comes from KGSL's `gpu_busy_percentage`, and used RAM is total minus available. These are headset-wide readings. Firmware support varies.
4. In **Quest → Broadcast**, try `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}`. Limits apply to the expanded preview. Templates are saved separately. The same `{cpu}` typed in Chat goes out literally.

A disconnect clears readings, stops the telemetry broadcast and triggers up to three reconnect attempts. Restart the broadcast manually after reconnecting. Plain text broadcasts run independently. Monitoring, broadcasts, captions and web control can continue in the background. Allow notifications for quick controls. If locking the phone interrupts monitoring, check **Quest → Connection and background help**. Allowing more background activity can increase battery use. Broadcasts do not restart after Android kills the app.

## Models

Plain chat, Quest monitoring and web control work immediately. Download models for other tools as needed. Inference runs on the phone without an online model API. Speech and translation sizes below cover model files. Tracking sizes are first downloads including dependencies.

| Use | Model | Approximate size | Choosing a model |
| --- | --- | ---: | --- |
| Translation | Hy-MT3-1.8B Q4_K_M | 1.26 GiB | CPU translation shared by Chat and Captions |
| Speech | Qwen3-ASR-1.7B Q8_0 | 2.35 GiB | General CPU recognition including the audio projector |
| Speech | Qwen3-ASR-1.7B QNN HTP | 2.23 GiB | Requires SM8750, a build with QNN speech support and additional shared runtimes. See [QNN notes (Chinese)](docs/qnn-asr.zh-CN.md) |
| Tracking | MediaPipe Full | 18.4 MiB | Start here to check framing and calibration |
| Tracking | MediaPipe Lite | 15.0 MiB | Lower load. Compare frame rate and foot tracking on your phone |
| Tracking | Fit1 · NPU | 165.1 MiB | Requires Qualcomm HTP V79. **Noncommercial use only**. See [license and notices](app/src/main/assets/FIT1-NOTICES.md) |

On the phone, the **Speech**, **Tracking** and **Runtimes** tabs stay at the top of **Models**. Tap a tab or swipe across the list. Each tab remembers its scroll position. Tap **File details** or the storage amount on a card to see file names, sizes and available source and license links. Removal controls for unused items appear here too.

Before downloading, review missing dependencies, transfer size, added storage and space needed for temporary files. The app uses HTTPS and verifies the runtime catalog signature, file sizes and SHA-256 digests. Some runtimes need servers with byte-range support. Pausing keeps progress. Cancelling discards unfinished files used only by that download. Interrupted downloads can resume, though a server without resume support requires restarting the affected file. Removing a model keeps its shared dependencies. Clean up unused ones in **Runtimes**.

Use **Settings → Warm-up** to load speech or translation models early. **Performance test** uses a built-in synthetic English recording or fixed phrase. It runs without the mic, network or OSC. See [benchmark details](docs/offline-benchmark.zh-CN.md) and [component management](docs/components.zh-CN.md) in Chinese.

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

The scripts verify [pinned AARs and licenses](tools/qnn-probe/inputs.sha256) and the llama.cpp source archive. Building requires no model weights. To include the QNN speech adapter, set `QAIRT_SDK_ROOT` to the QAIRT 2.53.0 SDK before building and pass `--qnn-asr` to the APK verifier. Debug builds use `io.pocketosc.debug` by default or `io.pocketosc.check` with `-PcomponentCheck`.

For a signed release, configure `POCKETOSC_RELEASE_KEYSTORE` and `POCKETOSC_RELEASE_PASSWORD` locally. `POCKETOSC_RELEASE_ALIAS` defaults to `pocketosc`. Upgrades of the same package require a matching signature. Use `--release` for the final signature, manifest, language, JNI and 16 KiB alignment checks. These require the SDK Build-Tools and `llvm-readelf` or `readelf` on PATH. To inspect an unsigned build, omit `--release` and use `app-release-unsigned.apk`.

```sh
./gradlew :app:assembleRelease
python3 tools/verify-apk.py --release app/build/outputs/apk/release/app-release.apk
```

For a smaller direct download, keep the signing environment set and run `bash tools/compact-apk.sh` after the signed build. Add `--qnn-asr` for builds with the QNN speech adapter. This runs the SDK's Zopfli recompressor, signs the result and checks the certificate, compression methods and uncompressed bytes of every entry. It writes `app/build/outputs/compact/app-release.apk` and preserves the Gradle APK.

On the project's Termux development phone, dependency installation, compilation and verification run inside a real Ubuntu chroot. Reuse an existing session. Android binaries run on Android. See the [project conventions (Chinese)](docs/development.zh-CN.md), [validation steps (Chinese)](docs/validation.zh-CN.md#复验) and [native probe](tools/qnn-probe/README.md).

## Code map

- [Toolbox](app/src/main/kotlin/io/pocketosc/ui/Toolbox.kt) hosts the screens and dialogs. [PocketSession](app/src/main/kotlin/io/pocketosc/PocketSession.kt) shares state between the phone, notifications and [web controls](app/src/main/kotlin/io/pocketosc/web/WebControls.kt). The phone serves the [browser interface](app/src/main/assets/web/controller.html).
- [ChatSession](app/src/main/kotlin/io/pocketosc/chat/ChatSession.kt) schedules messages. [OfflineModels](app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) manages model selection, warm-up and release. [VoiceTranslation](app/src/main/kotlin/io/pocketosc/translation/VoiceTranslation.kt) handles continuous phone capture, translation and caption delivery.
- [QuestMonitor](app/src/main/kotlin/io/pocketosc/quest/QuestMonitor.kt) handles sampling and reconnection. [MainActivity](app/src/main/java/io/pocketosc/MainActivity.java) owns the camera and permissions. [PoseEngine](app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt), [PoseSolver](core/src/main/java/io/pocketosc/solve/PoseSolver.java) and [TrackerOutput](core/src/main/java/io/pocketosc/osc/TrackerOutput.java) handle inference, pose solving and output.

[Tracking research (Chinese)](docs/tracking-research.zh-CN.md) · [Third-party notices](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC is an independent project unaffiliated with VRChat.
