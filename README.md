# PocketOSC

English · [简体中文](README.zh-CN.md)

Send messages to VRChat from an Android phone. Translate speech into captions, track your body and facial expressions with the camera or check device performance and heart rate. With the app on one device, a headset, PC or phone browser can use its own microphone for dictation and translated captions.

**[Download PocketOSC.apk](https://github.com/ccc007ccc/PocketOSC/releases/latest/download/PocketOSC.apk)** · [Release notes and checksum](https://github.com/ccc007ccc/PocketOSC/releases/latest) · [User guide](docs/guide.md)

PocketOSC runs on ARM64 devices with Android 9 or later. The app and web controls support English, Simplified Chinese, Japanese and Korean. **Install just the APK to start typing.** On-device speech recognition, translation and tracking download their files when you confirm.

![PocketOSC chat, captions, device monitor, full-body tracking, face tracking and settings in light and dark themes](docs/images/android-en.webp)

## Send your first message

1. Connect your phone and the device running VRChat to the same trusted local network. Enable OSC in the VRChat Quick Menu. On Android 17 or later, allow local network access when prompted.
2. Tap **Choose device → Discover**. Pick your Quest for standalone play or the computer running VRChat for PC VR or desktop play. You can also enter its local IPv4 address and UDP port manually. The default port is `9000`.
3. In **Chat**, type a short message and tap **Send once**. Other players may see it. Choose **Fill in-game draft** to review the text in VRChat first.

**This device** means the device running PocketOSC. When both apps run on the same Quest, discovery uses the local address `127.0.0.1`. When sending from a phone to a Quest, select the headset’s LAN address. If nothing appears, check that **Disable OSC** is off and use [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) to inspect incoming packets. UDP provides no delivery receipt.

## Choose a feature

| Goal | Where to start | What you need |
| --- | --- | --- |
| [Post long messages](docs/guide.md#send-a-long-message-in-pages) | Chat → Send options | Set a duration per page and a repeat count. A new message interrupts playback |
| [Dictate a draft](docs/guide.md#hold-to-talk) | Chat → Microphone | Mic access and speech recognition. Release to edit your text |
| [Translate text](docs/guide.md#models) | Chat → Translate | A translator. You can include the original |
| [Show captions](docs/guide.md#continuous-captions-from-the-phone-mic) | Captions → Start captions | Mic access, speech recognition and translation. Pick one or more languages |
| [Browser dictation and captions](docs/guide.md#web-control) | Web control → Allow browser microphone | Open the displayed HTTPS address on the same Wi-Fi. Use local models or allow configured online and LAN services. No ADB required |
| [Monitor performance and heart rate](docs/guide.md#monitoring-and-broadcasts) | Monitor → Device | Connect Android devices via ADB or use a Bluetooth heart rate sensor independently. Choose which readings to share |
| [Track your body](docs/guide.md#body-tracking) | Tracking → Full body → Tracking mode | Choose waist only, 3, 5 or 6 trackers, or any subset of eight including both elbows. Start with MediaPipe Full |
| [Face tracking](docs/guide.md#face-tracking) | Tracking → Face tracking | Track your face, hands and upper body together. **Enhanced · Tongue** adds tongue tracking. Pick a processor for Holistic and GLR separately. Supports native VRChat face tracking and VRCFT v2. Check [avatar and arm bindings](docs/face-tracking.md) |

**For elbow tracking**, choose **Custom** in the full-body tracking settings, enable just the two elbows and recalibrate in VRChat. PocketOSC estimates their positions with the phone camera.

**Captions are public. By default, they appear even when muted in VRChat.** Before starting either microphone, you can enable **Only transcribe when unmuted in VRChat**. Detection can lag. The last confirmed phrase still gets translated and posted after muting. Stop captions before a private conversation. Plain HTTP control and OSC are unencrypted. Use a trusted network and turn off web control when done.

## Models and updates

- **On-device processing** shows the download size and free space required before installation. On phones with less memory, try SenseVoiceSmall and Hy-MT3 1.8B Q3. Compatible devices can run GGUF models on a Vulkan GPU or Snapdragon Hexagon NPU. See [model selection](docs/guide.md#models).
- **[LAN models](docs/guide.md#lan-models)** lets a phone run recognition and translation in the background. Use the same version on both devices and open **Settings → LAN models**. The headset can skip those model downloads.
- **[Extension center](docs/guide.md#extensions)** lets you install, update and remove WeType Mandarin and Vosk English or Mandarin recognition inside PocketOSC. You can share recognition from a phone to a headset. Use a trusted LAN because extension traffic is unencrypted.
- **Online services** let you choose speech recognition and translation providers separately. Providers receive the audio clips or text for their task and may charge for usage. See [providers and privacy](docs/guide.md#online-services).
- The app checks for a stable release on startup. When one is available, a dot appears on Settings and Check for updates. Open the update summary when you are ready to install. Optional runtimes download separately.

## Build from source

Set `ANDROID_HOME` and prepare JDK 21, Android SDK 37.2 and Build-Tools 37.0.0 as described in the [build guide](docs/build.md). Run these commands from the project root.

```sh
unset QAIRT_SDK_ROOT
bash tools/qnn-probe/fetch.sh
./gradlew :app:assembleDebug
```

The default build needs no model weights or Qualcomm SDK. The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`.

[Code map](docs/build.md#code-map) · [Validation notes (Chinese)](docs/validation.zh-CN.md) · [Model sources and licenses (Chinese)](docs/third-party.zh-CN.md) · [Third-party notices](app/src/main/assets/THIRD_PARTY_NOTICES.txt)

PocketOSC is an independent project unaffiliated with VRChat.
