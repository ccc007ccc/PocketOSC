# Building PocketOSC

[Home](../README.md) · [简体中文](development.zh-CN.md#从源码构建) · [Release checks](validation.zh-CN.md#复验)

Use JDK 21, Android SDK 37.2, Build-Tools 37.0.0, Bash, curl, unzip, sha256sum, Python 3 and OpenSSL. Set `ANDROID_HOME` to the SDK and run from the repository root.

```sh
bash tools/qnn-probe/fetch.sh
./gradlew :app:assembleDebug
```

The setup script checks [pinned AARs and licenses](../tools/qnn-probe/inputs.sha256). No model weights are needed. Debug builds use `io.pocketosc.debug` by default or `io.pocketosc.check` with `-PcomponentCheck`.

The `prepareProviders` task [fetches](../tools/extension-sources.py) the selected Kotlin sources from a [pinned revision](../app/engines/extensions.json) of [PocketOSC-extensions](https://github.com/ccc007ccc/PocketOSC-extensions). To avoid a network fetch, place a matching checkout at `../PocketOSC-extensions`. Gradle verifies each file against the pinned SHA-256. Android runs these providers inside PocketOSC. The downloadable extension packages contain data only.

Gradle restricts JitPack to the standalone [spake2-kt v1.0.2](https://github.com/rhythmcache/spake2-kt/tree/v1.0.2) JAR and checks its SHA-256 before use. Conscrypt Android 2.10.0 comes from Maven Central. Both dependencies support wireless ADB. LAN model sharing also uses Conscrypt for TLS 1.3. The optional [loopback test](../tools/adb-fixture/run.sh) also needs Android BoringSSL on the build host.

Default builds use the [published download catalog](../app/engines/inference.txt). The APK signature protects the URLs, offsets, sizes and SHA-256 digests. You can build the APK without the Qualcomm SDK or native compilation. Unset `QAIRT_SDK_ROOT` to use this default.

To rebuild the adapters, install NDK r30, CMake 3.22 or later and Ninja, set `ANDROID_NDK_HOME` and run `bash tools/fetch-translation.sh`. Use `-PlocalEngines` for a CPU build or select the options below. These options generate a separate ZIP for local import by default.

| Optional feature | Preparation | Gradle option | APK verification and compression flag |
| --- | --- | --- | --- |
| GGUF · Vulkan | `bash tools/fetch-translation.sh --vulkan` includes Shaderc sources | `-Pvulkan=true` | None |
| GGUF · upstream Hexagon | Use the upstream index matching the llama.cpp revision | `-PupstreamHexagon=true` | None |
| GGUF · local SDK for testing | On Linux x86_64 set `HEXAGON_SDK_ROOT`, then run `bash tools/build-hexagon.sh` | `-Phexagon=true` | `--hexagon` |
| QNN speech | Point `QAIRT_SDK_ROOT` at the QAIRT 2.53.0 SDK | Enabled by that variable | `--qnn-asr` |

The private SDK mode uses Qualcomm Hexagon SDK 6.7.0.0 and Tools 21.0.04. It cannot be combined with upstream Hexagon or `-PengineBaseUrl`. See the [distribution workflow](development.zh-CN.md#按需分发) and [Qualcomm license review](third-party.zh-CN.md#高通运行库与分发范围) in Chinese.

For a signed release, configure `POCKETOSC_RELEASE_KEYSTORE` and `POCKETOSC_RELEASE_PASSWORD` locally. `POCKETOSC_RELEASE_ALIAS` defaults to `pocketosc`. Upgrades of the same package require a matching signature. Use `--release` for the final signature, manifest, language, JNI and 16 KiB alignment checks. These require the SDK Build-Tools and `llvm-readelf` or `readelf` on PATH. To inspect an unsigned build, omit `--release` and use `app-release-unsigned.apk`.

```sh
./gradlew :app:assembleRelease
# Check and cache the public archive. Skip this line when building your own adapters.
python3 tools/verify-engine-host.py --save app/build/outputs/apk/release/app-release.apk
python3 tools/verify-apk.py --release app/build/outputs/apk/release/app-release.apk
```

For a smaller direct download, keep the signing environment set and run `bash tools/compact-apk.sh`. Pass the flags from the table to both verification and compression. The script runs the SDK’s Zopfli recompressor, signs the result and checks the certificate, storage methods and uncompressed bytes of every entry. It writes `app/build/outputs/compact/app-release.apk` and preserves the Gradle APK.

On the project's Termux development phone, dependency installation, compilation and verification run inside a real Ubuntu chroot. Reuse an existing session. Android binaries run on Android. See the [project conventions (Chinese)](development.zh-CN.md), [validation steps (Chinese)](validation.zh-CN.md#复验) and [native probe](../tools/qnn-probe/README.md).

## Code map

- [Toolbox](../app/src/main/kotlin/io/pocketosc/ui/Toolbox.kt) hosts the screens and dialogs. [PocketSession](../app/src/main/kotlin/io/pocketosc/PocketSession.kt) shares state between the phone, notifications and [web controls](../app/src/main/kotlin/io/pocketosc/web/WebControls.kt). The phone serves the [browser interface](../app/src/main/assets/web/controller.html). Browser audio and the app microphone use the same caption pipeline and host-side OSCQuery checks. [WebServices](../app/src/main/kotlin/io/pocketosc/web/WebServices.kt) validates per-session grants and service selections for remote processing, sharing, sensors, extensions and benchmarks. API keys and Android permission prompts stay on the host.
- [ChatSession](../app/src/main/kotlin/io/pocketosc/chat/ChatSession.kt) schedules messages. [OfflineModels](../app/src/main/kotlin/io/pocketosc/translation/OfflineModels.kt) manages model selection, warm-up and release. [VoiceTranslation](../app/src/main/kotlin/io/pocketosc/translation/VoiceTranslation.kt) handles continuous phone capture, translation and caption delivery.
- [QuestMonitor](../app/src/main/kotlin/io/pocketosc/quest/QuestMonitor.kt) handles sampling and reconnection. [MainActivity](../app/src/main/java/io/pocketosc/MainActivity.java) owns the camera and permissions. [PoseEngine](../app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt), [PoseSolver](../core/src/main/java/io/pocketosc/solve/PoseSolver.java) and [TrackerOutput](../core/src/main/java/io/pocketosc/osc/TrackerOutput.java) handle inference, pose solving and output.

[Tracking research (Chinese)](tracking-research.zh-CN.md) · [Model sources and licenses (Chinese)](third-party.zh-CN.md) · [Third-party notices](../app/src/main/assets/THIRD_PARTY_NOTICES.txt)
