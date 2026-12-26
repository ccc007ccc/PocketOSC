# PocketFBT

English · [简体中文](README.zh-CN.md)

Use one Android phone as a body tracker for VRChat. Prop it up, stand in front of the camera, and send waist, foot, knee and chest poses over OSC. Your headset and controllers still track your head and hands.

## Choose an APK

| Download | Choose this edition if… |
| --- | --- |
| [PocketFBT-Fit1.apk](https://github.com/ccc007ccc/PocketFBT/releases/latest/download/PocketFBT-Fit1.apk) | You want **Fit1 · NPU** on Snapdragon 8 Elite (SM8750), especially when your head is out of frame. Includes Full and Lite. **Non-commercial use only.** [Terms and notices](app/src/instant/assets/FIT1-NOTICES.md) |
| [PocketFBT.apk](https://github.com/ccc007ccc/PocketFBT/releases/latest/download/PocketFBT.apk) | You want the smaller standard download with MediaPipe Full and Lite, or use a different chipset. |

Both editions target **ARM64 phones running Android 9 or later** and share a package name and release key. Install one. Either can update the v0.2.0 release. No root or PC relay is required. The phone and headset controls use Simplified Chinese. This guide includes their labels. [Release notes and checksums](https://github.com/ccc007ccc/PocketFBT/releases/latest)

**To enable Fit1**, tap the current model (initially **MediaPipe Full**) and choose **Fit1 · NPU**. The first load may take a few seconds. This build bundles the Qualcomm HTP V79 backend. If initialization fails, choose Full or Lite. The main network requires an available NPU. GPU person detection can fall back to the CPU. The body decoder uses six CPU threads.

## First session

1. **Frame your body.** Fix the phone at waist height. Try portrait in a small room or landscape for sideways movement. Tap **打开相机** (Open camera) and grant camera access. The first session prefers the rear ultrawide camera. Try 1× if your feet look too small.
2. **Test locally.** Enter your height in centimeters under **身高**, leave **VRChat IPv4** blank and tap **开始校准** (Calibrate). Face the camera with both feet flat and a little apart. Stand still for at least one second. For Full or Lite, try to fit your whole body in the frame for the first detection. With Fit1, keep both hips, knees and ankles visible.
3. **Check the result.** Lift each foot in turn. The lines show detected joints. The status lists the trackers currently available. If you lose both feet, visible shoulders and hips can keep the waist active using an estimated floor. An untracked waist pauses all output.
4. **Connect to VRChat.** Tap **停止追踪** (Stop tracking). Enable OSC in VRChat and enter the IPv4 address of the device running the game, usually your PC or standalone headset. Use the same trusted LAN and the game's receive port, normally UDP 9000. Tap **校准并发送 OSC** (Calibrate and send OSC). Grant local network access if prompted.
5. **Calibrate your avatar.** Check the messages in [OSC Debug](https://docs.vrchat.com/docs/osc-debugging), then complete [full-body calibration in VRChat](https://docs.vrchat.com/docs/full-body-tracking). The phone cannot confirm UDP delivery. Repeat calibration after changing tracker count or moving the phone. Changing lenses, models, orientation or putting the app in the background stops tracking.

## Tracking controls

| Control | What it does |
| --- | --- |
| **3 点** | Waist and both feet |
| **5 点** (default) | Adds both knees |
| **6 点** | Adds the chest when both shoulders are visible |
| **防抖** | Switch between 稳定 (steady), 均衡 (balanced) and 灵敏 (responsive) during tracking |
| **VR 网页** | Open the headset control panel over Wi-Fi |

Tracker IDs 1–6 correspond to the waist, left foot, right foot, left knee, right knee and chest. A missing tracker keeps its ID while its messages pause. The first valid output after calibration includes head position and yaw alignment. See [VRChat OSC Trackers](https://docs.vrchat.com/docs/osc-trackers).

## Control from a headset

With the camera on, tap **VR 网页** and **开启** (Enable). Enter the full HTTP address shown on the phone in your headset browser. You can watch the skeleton, change settings, recalibrate and stop tracking. Refreshing reconnects. Closing the browser leaves tracking active. To switch devices, close the panel on the phone with **关闭网页** and enable it again.

**Use a trusted Wi-Fi network.** The first controller IP gets access without a pairing code and can change the OSC destination. HTTP and OSC are unencrypted. The panel shares the skeleton, settings and status. Camera frames stay on the phone. PocketFBT stores your preferences locally and does not record video. MediaPipe Tasks sends usage and performance metrics to Google. See the [MediaPipe privacy notice](https://github.com/google-ai-edge/mediapipe#privacy-notice).

## What has been tested

All three models produced six tracker poses on all 65 frames of a public squat clip after calibration on a repeated standing frame. In a separate test with the head cropped out from the start, Fit1 tracked the waist and feet on 15/15 frames. Full and Lite needed an initial full-body view. Tests used a OnePlus PJZ110 and OSC loopback. In-game alignment and long-session thermals still need validation. A single camera can lose depth or swap legs during turns and occlusion.

## Build from source

Use JDK 21, the included Gradle wrapper, Android SDK 37.2 and Build-Tools 37.0.0. Set `ANDROID_HOME` to your SDK directory. The first build fetches dependencies and two [hash-checked model bundles](app/models.gradle). Run from the repository root.

    ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
    python3 tools/verify-apk.py standard app/build/outputs/apk/release/app-release-unsigned.apk

For the non-commercial Fit1 edition, read the [additional terms](app/src/instant/assets/FIT1-NOTICES.md) first. Run the following with Bash, curl, unzip and sha256sum available. Only the explicitly listed [inputs](tools/qnn-probe/inputs.sha256) are used from the ignored `.local/qnn/` directory. The Fit1 APK includes the SAM License, QNN terms and third-party notices under `assets/licenses/`.

    bash tools/qnn-probe/fetch.sh
    ./gradlew -PinstantHmr=true :app:lintFit1Release :app:assembleFit1Release
    python3 tools/verify-apk.py fit1 app/build/outputs/apk/fit1Release/app-fit1Release-unsigned.apk

The ordinary `assembleRelease` task always produces the standard edition. Both local release builds are unsigned. Debug and published APKs use different signing keys. Android cannot install one over the other. Uninstalling clears the settings.

[Architecture (Chinese)](PocketFBT-research.zh-CN.md) · [Validation and replay (Chinese)](docs/validation.zh-CN.md) · [Third-party notices](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketFBT is an independent project with no affiliation with VRChat.
