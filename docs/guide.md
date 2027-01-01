# PocketOSC user guide

[Home](../README.md) · [简体中文](guide.zh-CN.md) · [Get the APK](https://github.com/ccc007ccc/PocketOSC/releases/latest)

[Chat](#chat) · [Captions](#continuous-captions-from-the-phone-mic) · [Web control](#web-control) · [Monitor](#monitoring-and-broadcasts) · [Models](#models) · [Extensions](#extensions) · [LAN models](#lan-models) · [Online services](#online-services) · [Body tracking](#body-tracking) · [Face tracking](#face-tracking)

## Send your first message

1. Connect your phone and the device running VRChat to the same trusted local network. Enable OSC in the VRChat Quick Menu. On Android 17 and later, allow local network access when prompted.
2. Tap **Choose device** at the top and use **Discover**. Select the Quest for standalone play or the computer running VRChat for PC VR or desktop play. **Select automatically** prefers the last device you used. If discovery fails, choose **Manual** and enter the local IPv4 address and UDP port. VRChat listens on 9000 by default.
3. In **Chat**, type a short message and tap **Send once**. Other players may see it. To review the message on the [in-game keyboard](https://docs.vrchat.com/docs/osc-as-input-controller) first, open the extra actions and use **Fill in-game draft**. Plain text works without models, microphone access or an ADB connection.

Chat, captions and tracking share the **OSC target**. **This device** means the device running PocketOSC. If PocketOSC and VRChat run on the same Quest, discovery shows `127.0.0.1` and the game's advertised UDP port. From a phone, choose the headset’s LAN address. Choose **Disable OSC** for calibration and preview without sending packets. Stop tasks that use the target before switching devices. OSC uses UDP, so the app cannot confirm delivery or visibility. Check [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) in VRChat.

Both the app and the browser offer **Chat**, **Captions**, **Monitor**, **Body**, **Settings** and a shared model manager. The interface is available in Simplified Chinese, English, Japanese and Korean. Navigation fits at the bottom of narrow screens. Wide layouts make room for side navigation and multiple columns. The app uses [Glasmio](https://github.com/NEORUAA/Glasmio) on Android 12 and later, with simpler visuals on older versions. Swipe between pages to move the title and navigation indicator together. On Android 13 and later, press and drag the selected tab to lift and stretch the glass lens. **Settings** lets you choose a light or dark theme and reduce transparency. Opening the camera also reduces effects.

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

With TalkBack, open the microphone button’s actions and choose **Start dictation**. Check whether it will post live, send on completion or use online recognition before confirming. When you finish, activate the button to keep a draft or send. You can also cancel from the actions menu.

## Continuous captions from the phone mic

**With captions on, your phone keeps listening in the background. By default, nearby players may see new captions even when you are muted in VRChat.** Stop captions before a private conversation.

1. Open **Models → Speech** and check your choices for recognition and translation. Tap **Get missing models** if needed. In **Captions**, pick one or more languages. You can reorder them and add language labels or the original text. Enable **Show original** for captions in the language you speak.
2. Choose the device running VRChat. In **Captions** on the phone or connected browser, you can enable **Only transcribe when unmuted in VRChat**. The setting defaults to off. Your choice persists and stays in sync. Stop captions before changing it. Reading mic status requires discovery of the matching OSCQuery service, even if you entered the target manually.
3. On the phone, tap **Start captions**, confirm the target, languages and mic setting, then grant mic access. If following the game mic, wait for the phone or browser to show **VRChat mic on** before speaking. Muting pauses recognition of new speech and lets the last confirmed phrase finish. Recognition also pauses when mic status is unavailable. Polling can lag or miss brief changes.
4. Tap **Stop captions** on the phone, use the notification or stop from the connected browser. This stops recording and discards all unsent captions. Closing the browser or muting yourself in VRChat leaves the phone mic on.

If online recognition or translation loses its connection, times out or encounters a server error, your device plays a short chime at the current media volume. PocketOSC retries the failed request up to twice within the original time limit. **Each attempt may incur a charge.** Captions skip missed speech and keep listening for the next phrase. For authentication, credit or rate limit errors, resolve the issue and restart captions.

Finish dictation, live typing or broadcasting before starting captions. You can still post a manual message while captions are running. It takes priority and clears older speech in the queue while the mic keeps listening. See the [caption guide (Chinese)](translation.zh-CN.md) for timing, privacy and troubleshooting.

## Web control

**Install PocketOSC on one Android device.** The Android host manages the same chat, captions, monitoring and tracking sessions for both screens. It checks the game mic state and sends OSC. The other device only needs a browser on the same trusted Wi-Fi. No companion app or ADB is required.

1. Open **Web control → Start web control**. You can type without a model or microphone. For browser audio, turn on **Allow browser microphone**. Three other permissions are listed below. You can revoke each one at any time. Stopping web control clears all four.
2. The browser and app share the same speech and translation choices. In **Settings → Speech and translation**, choose a recognizer for dictation and add a translator for captions. Use local models, installed offline extensions, configured online services or nearby devices. Online and LAN services require a separate grant. Selecting a service does not start capture or send anything.
3. On the headset, PC or phone, open the full **HTTPS** address shown in the app (usually port 8766). The app uses a local self-signed certificate. If prompted, tap **Check certificate fingerprint** in the app and compare the address and SHA-256 fingerprint. Stop if they differ or cannot be verified. Use a browser with secure contexts, microphone access and AudioWorklet support. Allow the site to use your microphone. Some browsers reject local certificates or restrict capture. You can still use the app microphone in that case. Plain **HTTP** (usually port 8765) supports text controls. Ports may change if busy. A browser on the app device can also use the displayed loopback address.
4. In **Chat**, tap the microphone beside the editor. Speak, then tap **Finish**. Interim words stay in the preview. The final text replaces your selection or appears at the cursor. It stays in the browser draft until you sync or send. Copy it manually if the draft changed or reached its limit. Cancel discards the take.
5. In **Captions**, choose the device running VRChat. **Use browser device IP** fills in the current browser's address. **App host** means `127.0.0.1` on the device running PocketOSC. Check the UDP port (usually 9000), languages and original text option. Optionally enable **Only transcribe when unmuted in VRChat**. Tap **Use browser microphone → Start public captions**. With this option enabled, the Android host reads the discovered OSCQuery service. Wait for the unmuted status before speaking. Muting blocks new speech. Speech confirmed before muting still finishes transcription, translation and posting. **Stop captions** ends capture and cancels unsent captions. If mic status is lost, only fresh speech is accepted after recovery. With the option off, muted speech is public. Stop before private conversations.
6. By default, hiding the page stops browser capture. For captions you may opt into **Keep listening when I switch apps**. The browser or OS may still suspend the page or give the mic to the game. Restart manually after an interruption. Closing the tab, revoking access, stopping web control or losing audio stops this session. The browser cannot start the app's microphone.

| Access | Available actions |
| --- | --- |
| First connected controller | Set the OSC target, edit and post messages, manage phrases, live display and page playback, find paired devices, connect to Android devices, view live heart rate, edit broadcast templates and manage tracking models and unused runtimes |
| Captions in the browser | Set whether to follow the game mic before starting. Adjust languages and formatting when both services are accessible. View capture and mic status, retry and skip notices and the latest sent caption. Stop captions |
| Camera permission granted on the phone with PocketOSC in the foreground | Open the phone camera, select lenses and trackers, view the skeleton and face indicators, calibrate and control tracking |
| **Allow model and extension management** | Download, pause, select and warm up speech and translation models and choose processors. Over HTTPS, run tests, remove models, browse configured catalogs, install or update extensions and manage language packs. Changes persist |
| **Allow online services and LAN sharing** | Over HTTPS, select and use configured services, connect to or share models and discover LAN extensions. Hosting an installed extension also requires model and extension access. Check where audio or text will go and review possible charges before confirming |
| **Allow Bluetooth heart sensor controls** | Over HTTPS, use the app device to find, connect or disconnect a sensor. Grant Android Bluetooth permissions on that device first |
| App only | Grant system permissions, enter a wireless debugging pairing code, import local files, manage catalogs and accounts, edit credentials and start the app microphone |

Under **Settings → Web theme**, follow the browser or select Light or Dark. **Reduce transparency** is available on the same page. These choices are saved in this browser and leave the app appearance unchanged.

The loopback address on the app device also supports features marked HTTPS. Closing web control or revoking the relevant grant disconnects sharing or heart sensor connections opened from the browser. Service selections persist. If a service becomes unavailable, reconnect or choose a local model under **Speech and translation**.

Use **Sync to phone** before refreshing an edited draft. Sending also syncs it. If both devices edit the text, choose which version to keep. The first controller's IP address can reconnect after a refresh. To switch devices, stop and restart web control. Closing the tab leaves the service running. Use **End web control** in the browser or **Stop web control** on the phone. A Wi-Fi address change also closes the service. Stop monitoring, app microphone sessions, broadcasts and tracking separately.

Ordinary screens allow screenshots, recording and casting. Check for private drafts and messages before sharing. The API key editor and the optional black screen restrict capture.

**Plain HTTP and OSC are unencrypted.** The controller can read drafts, sent text, heart rate and skeleton data and post publicly on your behalf. Use a trusted network and turn off web control when done. The browser never receives the app microphone audio, camera frames or unpublished caption transcripts. Browser audio is buffered in memory at 16 kHz mono. Once dictation enters a shared draft, the browser can read it. If you enable an online model, its provider receives audio clips or text for the task you selected. MediaPipe Tasks sends usage and performance metrics to Google. See the [MediaPipe privacy notice](https://github.com/google-ai-edge/mediapipe#privacy-notice).

## Monitoring and broadcasts

**Heart rate** works independently of ADB. Turn on standard Bluetooth heart rate broadcasting on your watch or chest strap. In the app, open **Monitor → Bluetooth heart rate → Find sensors**, grant Nearby devices access and select your own sensor. Android 11 and earlier also require Location access and the location switch. The device must advertise the Bluetooth LE Heart Rate Service (180D). ANT+, proprietary apps and history-only sync are unsupported.

The web controller can see live readings. After granting Android permissions in the app, you can allow the browser to control Bluetooth connections on the app device from **Monitor**. In **Monitor → Broadcast**, select **Heart rate only** or insert **Heart rate** (`{hr}`, a number). **Heart rate + usage** and **All readings** require a sensor and an Android device. **Default** and **Compact** require only Android readings. Review the preview before posting. Posts and repeated broadcasts share the readings with other players. Loss of contact, six seconds without a reading or a disconnect clears the value and stops any broadcast that uses it. Restart it manually.

**To control your phone from the headset**, open [Web control](#web-control) in the Quest browser. No ADB connection is required. When installed on Quest, PocketOSC requests a resizable 1024 × 640 dp landscape panel. The headset layout has larger targets, simpler effects and support for pointer and directional navigation. For body tracking, use a stationary phone facing you. PocketOSC disables the tracking camera on the headset. The initial window size and local VRChat mic status queries were verified on a Quest 3.

The first time you open PocketOSC, you can review or skip the background settings guide. Quest and PICO each have their own instructions. Ordinary foreground use requires no battery changes.

**Before switching back to the game on Quest**, go to **Settings → Quest background use and permissions → Open Android app settings**. Under PocketOSC, select **App battery usage → Unrestricted**. If the app list opens, choose PocketOSC first. You only need to change this once. Background use consumes more battery. To use the headset mic, allow it under **Permissions → Microphone** and start captions in PocketOSC before switching to the game. The shortcut is also available on the Captions page.

**On PICO**, select the speech and translation models and the destination in PocketOSC. Choose **This device** if VRChat runs on the headset. Allow microphone access, start captions and check that the mic is working. Switch to the game and leave the PocketOSC window open. If the system offers a background activity or battery setting, allow PocketOSC to run in the background. This uses more power.

When the system gives the game priority, PocketOSC may show **Waiting for microphone input**. It discards the interrupted phrase. **Public captions resume with your current settings when microphone input returns.** Stop captions in the app or notification before private conversations. If the system ends the service, the recorder fails or your input device changes, start captions again in the app. If the game keeps exclusive access to the mic, try running PocketOSC on a phone with the headset as the OSC destination. This behavior still needs testing on PICO hardware. See [headset compatibility notes in Chinese](headsets.zh-CN.md).

**To monitor performance**, enable debugging on your own Android phone or headset. Use the same trusted local network on both devices. The available options depend on the device's firmware.

1. On the phone, open **Monitor → Device**. Choose the option the device you want to monitor supports.
   - **Wireless debugging with a pairing code**. Open **Wireless debugging → Pair device with pairing code** on the target device and leave the dialog open. On the phone, tap **Enter pairing code**, check the pairing address, enter all six digits and tap **Pair and connect**. If discovery fails, use **Enter pairing address** and paste the dialog's `IP:port`. If the phone requests a connection port after pairing, use the one on the **main Wireless debugging screen**. The pairing port is temporary.
   - **Classic network ADB**. Enable developer mode and network ADB on the target device. Tap **Find devices** to select an advertised TCP service or enter the target device's IPv4 address and port, usually 5555. Tap **Connect device** and approve the first connection on the target device. An authorized computer can use `adb -s <serial> tcpip 5555` to switch from USB to TCP.
2. Next time, tap **Find devices** on the phone or **Find paired devices** in the browser. Check the address and select your device. Discovery relies on local service announcements. If the address changes or discovery is unavailable, paste the current connection address. **TLS** indicates an encrypted connection. PocketOSC saves the ADB address separately from the OSC target.
3. Allow two samples for CPU usage. PocketOSC compares consecutive `/proc/stat` readings and counts iowait as idle. Used RAM is total minus available. These are device-wide readings.
   - For GPU usage, PocketOSC first reads Qualcomm KGSL's `gpu_busy_percentage`, then tries the ratio of busy to total time from `gpubusy`. Zero percent is a valid reading.
   - If both fail and the monitored device provides `su`, PocketOSC tries one root request per ADB connection. The same process only reads these GPU counters and the GPU model. Your root manager may ask to grant **Shell** root access. The scope of that grant depends on the manager. You can decline. There is no need to root your device for monitoring.
   - If access is denied, the request times out or the device lacks usable counters, **GPU —** remains visible. CPU and RAM readings continue. Some phones and headsets do not provide KGSL data.
4. In **Monitor → Broadcast**, try `{model} · CPU {cpu} · GPU {gpu} · RAM {ram}`. Limits apply to the expanded preview. Templates are saved separately. The same `{cpu}` typed in Chat goes out literally.

The phone keeps the wireless key in Android Keystore and the classic TCP key in private storage excluded from backups. It does not store the pairing code or temporary port or send them to the browser. **ADB grants broad access.** PocketOSC runs a fixed read-only sampling command. Turn off debugging when finished and revoke the authorization on the target device if needed.

An ADB disconnect clears device readings, stops broadcasts using those readings and triggers up to three reconnect attempts. Restart the broadcast manually after reconnecting. Heart-rate-only and plain text broadcasts continue. Monitoring, broadcasts, captions and web control can continue in the background. Allow notifications for quick controls. If locking the phone interrupts monitoring, check **Monitor → Connection and background help**. Allowing more background activity can increase battery use. Broadcasts do not restart after Android kills the app.

## Models

Plain text chat, device monitoring and heart rate readings work without models. **Typed translation** only needs a translator. **Dictation** only needs speech recognition. **Captions** use both. Processing runs on your device by default with no API key required. Each task can use [LAN models](#lan-models), [online processing](#online-services) or [an extension](#extensions).

In **Models → Speech**, tap either task at the top to jump to its active on-device model. To choose a pair, open **Processing**. **Recommended** uses the standard Hy-MT3 1.8B Q4 translator. **Low memory** pairs SenseVoiceSmall with the more compressed Q3 version. Downloading a pair only fetches missing files. Return here and tap **Use** once installed.

The phone shows missing files, download size and storage requirements before installing local dictation, translation or captions. GGUF speech and translation share a 4.04 MiB adapter. QNN speech uses a separate 132 KiB adapter and the matching vendor runtime. PocketOSC downloads only the necessary ranges and reuses existing files. Manual import is available under **File details**.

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
| Face | MediaPipe Holistic | 22.5 MiB | Face, hands and upper body for one person. About 13.1 MiB with the shared runtime installed |
| Face | Google GLR v4 Small + Holistic | 54.3 MiB | Enhanced adds 31.8 MiB. The optional NPU on compatible HTP V79 phones needs another 57.3 MiB for ONNX Runtime and QNN unless already installed |
| Tracking | Fit1 · NPU | 165.1 MiB | Requires Qualcomm HTP V79. **Noncommercial use only**. See [license and notices](../app/src/main/assets/FIT1-NOTICES.md) |

### Choosing CPU, GPU or NPU

1. Choose CPU, GPU (Vulkan) or NPU (Hexagon) on a selected **GGUF** model card. All three use the same weights. On supported devices, the first tap on NPU offers a separate extension (6.00 MiB on SM8750). Once installed, tap again to run the built-in check. The app saves your choice only if the check passes.
2. **QNN HTP** uses separate speech models and runtimes. It requires an exact match for SM8650, SM8750, SM8850, SM8950 or SM8975. The GGUF Hexagon option also covers SM8550. Both NPU implementations have been tested on SM8750 only. Other phones, including MediaTek Dimensity devices, can use CPU and try Vulkan where available. MediaTek NPU support is still unavailable.
3. Open **Settings → Performance test** or tap **Test** on an installed model. Test a ready speech, translation or full-body model on its own. If you have a recognizer and translator, you can also pair them. Pick a processor for each GGUF model without changing your everyday settings. GPU can be slower than CPU. Use **Settings → Warm-up** to load local models before your first request.

Speech and translation use a synthetic English clip and a reference sentence. Tracking uses a full-body photo you select. For a web test, the browser scales it to at most 1280 pixels on the long edge and sends a re-encoded JPEG over the secure connection to the app device. The app processes the photo in memory without saving a copy. Tests leave the camera and microphone off, skip online accounts and send no OSC messages. Still-image timing does not predict live camera frame rates.

The **Speech**, **Tracking** and **Runtimes** tabs stay at the top of **Models**. Tap or swipe between them. Each remembers its scroll position. Tap **File details** or a card’s storage amount to inspect files, follow available source and license links or remove unused items. Downloads use HTTPS. The app checks the runtime catalog signature, file sizes and SHA-256 digests. Pausing saves progress. Cancelling discards unfinished files used only by that download. Removing a model keeps its shared dependencies. Clean up unused ones in **Runtimes**.

Further reading in Chinese includes [components and compatibility](components.zh-CN.md), [CPU speech](cpu-asr.zh-CN.md), [QNN speech](qnn-asr.zh-CN.md) and [benchmark details](offline-benchmark.zh-CN.md).

## Extensions

**Requires PocketOSC 0.6.8 or later.** Open **Settings → Extension center** or use the shortcut in Models. Installation, configuration and deletion all happen within PocketOSC.

1. Open **Catalog** to load the default PocketOSC catalog. Tap a title to inspect its author, source, license, version requirements and tested devices. You can also add a trusted HTTPS catalog.
2. Choose the language and tap **Download and install** once. WeType Mandarin and Vosk include the selected model and runtime in this step. You can follow or cancel the download on the same page.
3. Under **Installed**, select the extension for speech recognition or translation. Each task keeps its own selection. Use **Manage models** to add, switch or delete a model. For cloud services enter your own account on the card. Providers may charge for requests. Credentials stay separate from accounts in Models. An authorized browser can also install, update, disable and remove packages in **Extensions** and switch providers in **Speech and translation**. Switch away from an active extension before removing it. Cloud and LAN extensions require online and LAN access. Standalone LAN extensions use unencrypted TCP.
4. For local files, use **Installed → Import extension package** and choose a `.pocketoscx` file. You can then import or download the original model archive from the extension card. Initial runtime setup needs internet access. To update a local extension, import a newer version.
5. Refresh the catalog to check for updates. Compatible updates from the original catalog show a dot on Settings and Extension center. Updates preserve accounts, models and disabled status. Removing a catalog only removes its listing and cache. Deleting an extension also removes its models, credentials and task selections after confirmation inside PocketOSC. Disabling it or losing a LAN connection preserves the selection. You can switch back to Models at any time.

Selecting an installed offline recognizer starts loading it on that device. You can speak while it loads, though the first preview may arrive late. After about 90 seconds of inactivity the worker releases the model. Tap the selected speech option again to load it. This step uses no microphone or cloud account. Restoring a saved selection alone does not load a model.

**Run recognition on a phone.** Choose the offline language on the phone, tap **Share this model on the LAN** and allow PocketOSC to run in the background. In **Extension center → LAN** on the headset, search and select the phone’s engine. The headset captures and sends audio, then receives text. It needs no local copy of the model. Choose a translation service separately before starting captions. When the headset detects that the phone has stopped sharing, it stops the affected captions and audio capture but keeps your selection. Restart captions manually once sharing resumes. Use a trusted subnet because this channel sends unencrypted audio and text without pairing. The built-in LAN models below use a separate device list.

## LAN models

**Use the same version on both devices.** These direct connection steps apply to 0.8.0. [Version 0.6.5](https://github.com/ccc007ccc/PocketOSC/blob/v0.6.5/docs/guide.md#lan-models) uses a different protocol and cannot connect to this build. Connect both devices to the same trusted IPv4 subnet over Wi-Fi or Ethernet. Allow local network access and notifications when prompted.

1. **On the phone**, install and select the offline models you want to share. Go to **Settings → Models & services → LAN models → Share on this device**. Check the list and tap **Start sharing**. The phone offers one ready local model per task. Stop sharing before changing models.
2. **On the headset**, open **Settings → LAN models → Find a device** and select the phone. You can also open **LAN models** from **Captions** when models are missing. If discovery fails, enter the phone’s displayed `IP:port`. Guest Wi-Fi may block connections between devices.
3. **Selecting a device connects directly.** No pairing or confirmation on the phone is needed. Up to four devices can connect at once. Any device on the same subnet can use the shared models while sharing is on. Only share on trusted networks. Stop sharing when you are done.
4. Select recognition, translation or both on the headset and tap **Use selected models**. Unchecked tasks retain their current settings, including paid accounts. Typed translation only needs the translator. Selecting both tasks lets the headset skip both model downloads, warm-up and inference.
5. For captions from the headset mic, choose your VRChat destination on the headset. Use **This device** if the game runs there too. Allow mic access and start captions before switching back to the game. The headset still captures and segments audio, transfers data, renders the interface and sends OSC. Background mic access depends on the OS and the game.

Sharing uses an Android foreground service and needs no mic access on the phone. If locking the display interrupts a session, check battery and background restrictions on both devices. Disconnect or stop sharing in **LAN models**. A connection loss or network change stops captions using the shared models. Reconnect and select the tasks again, or switch to local models under **Processing**. There is no automatic switch to local or paid services during the session.

Discovery advertises the endpoint and a certificate fingerprint. Choose a device you trust. The advertisement cannot establish who owns it. PocketOSC sends the selected audio clips or text to the other device over an encrypted connection and receives the results. Model files stay on the phone. An authorized web controller can also find, connect to, select or share models. OSC and web connections retain their existing transport settings.

## Online services

On your phone, open **Settings → Processing → Online accounts**. Choose Alibaba Cloud (Beijing or Singapore), SiliconFlow, OpenAI, DeepSeek, Moonshot, Zhipu, Groq, OpenRouter or a compatible custom HTTPS service. Each supports a different set of tasks. Enter a model ID or request the provider’s catalog. Save the account, return to **Processing** and confirm the provider for each task. Saving an account alone keeps processing local. The app remembers each confirmed choice across restarts. Reopening the app leaves recording, chat translation and sending off. Editing an account or deleting its key returns the affected tasks to on-device processing.

**Online recognition uploads audio clips. Online translation uploads text**, including transcripts produced by a local recognizer. Live updates and multiple caption languages may incur repeated charges. Cancellation cannot recall data already sent. An authorized web controller can use configured services through the app. It cannot read or modify API keys. Without this permission, it can still sync drafts, send original text and stop live display or captions. A successful catalog lookup does not establish model access or free credit. See [provider setup and privacy (Chinese)](online.zh-CN.md).

Dictation and automatic captions share your speech model. Chat and captions also share your translation model, with separate target languages. For Alibaba Cloud, choose a synchronous speech model such as `qwen-audio-3.1-asr-flash` or `qwen3-asr-flash`. You can pair it with `qwen-mt-flash`. If the service reports an empty clip or a clip length error, captions skip that clip and keep listening. Turn on **Show original** to send speech in the same language as your target.

The model picker filters known models by task. You can still enter private deployment IDs. New Groq accounts start with `openai/gpt-oss-120b`. Existing accounts keep their saved models. If your model has been retired, review pricing and access before changing it, then select the service again.

## Body tracking

1. In **Tracking → Full body**, select a pose model. Tap **Open camera** and grant access. Adjust your position and the camera to fit the space. Frame your whole body from head to feet, with room to lift a foot and squat. MediaPipe can miss you if your head is out of view on the first scan. Keep your hips and selected body parts visible as you move. In tight spaces, try a wide-angle lens or raise the phone and tilt it down slightly. The app prefers the rear ultrawide lens. Try 1× if your feet look too small, or add light if they are hard to see.
2. Choose **Disable OSC** to preview locally. Enter your height in centimeters and choose your trackers. Tap **Calibrate** and face the camera. Stand still for about a second with feet slightly apart and flat. Lift each foot and squat to check the skeleton and active trackers.
3. Stop tracking, select your VRChat target and tap **Calibrate and send OSC**. Complete [full-body calibration in VRChat](https://docs.vrchat.com/docs/full-body-tracking). Repeat in-game calibration after changing any tracker, even if the count stays the same. Recalibrate after changing the lens, model or phone orientation, moving the mount or resetting your headset space.
4. Keep PocketOSC in the foreground on the phone. Locking the screen or switching apps closes the camera and stops tracking. For a dark display, use **Settings → Keep screen black and awake**. Hold for one second to exit. You can view the skeleton in the headset browser.

Use **Tracking mode** before opening the camera or after stopping tracking. The phone and web controller share one layout.

| Layout | Continuous output |
| --- | --- |
| Waist only | Waist. After calibration, your feet may leave the frame if the camera can still resolve your hips and torso |
| 3 trackers | Waist and both feet |
| 5 trackers (default) | Waist, feet and knees |
| 6 trackers | Add the chest. Keep both shoulders in view |
| Custom | Toggle any of eight body parts. Select at least one and tap **Save selection**. Close to cancel. Presets preserve your last custom layout |

To add just elbows, select **Custom** and enable only **7 Left elbow** and **8 Right elbow**. Keep shoulders, elbows and hips visible. Calibrate as above. PocketOSC places the trackers slightly above the elbows on the upper arms. For Quest standalone use the headset address. For PC VR use the computer address. The camera on the phone supplies the data. See [Quest 3 and 2D apps](headsets.zh-CN.md#quest-3-的肘部追踪) (Chinese).

PocketOSC assigns [OSC tracker](https://docs.vrchat.com/docs/osc-trackers) IDs 1 through 8 to the waist, left foot, right foot, left knee, right knee, chest, left elbow and right elbow. Left and right always refer to your body. Selecting only your right foot and right elbow still sends IDs 3 and 8. The first valid output after calibration also sends a one-time `head` position and yaw for alignment. The headset and controllers track your head and hands. VRChat assigns body parts during calibration. Results for a particular layout depend on the avatar and IK.

Missing points pause individually. Loss of the hip reference pauses all trackers, even if the waist is deselected. If the solver estimates the floor from your shoulders and hips, recalibrate when your feet return to view. Depth from one camera, occlusion, turning and other people in the frame can affect the results. The selected FPS counter counts only frames with all selected points available.

## Face tracking

For VRChat desktop players on PC, no headset is required. Enable OSC on the computer and connect the phone and PC to the same trusted network.

1. Open **Tracking → Face tracking**, choose **Basic** or **Enhanced · Tongue**, then tap **Get the face model**. Both modes track the face, hands and upper body. Choose CPU or GPU for Holistic. Enhanced also lets you select CPU, GPU or a compatible NPU for GLR. Both default to GPU. If NPU has a download icon, tap it to install the runtime, then tap it again to select it. The phone and browser share these choices.
2. Mount the phone near the monitor at eye level. Tap **Open camera**. Keep your face and both shoulders in view, with your hands near your chest. Blink, open your mouth, clench a fist and lift an arm to check the four detection indicators and activity meters. In Enhanced mode, stick out your tongue and check the **Tongue out** meter. Preview alone sends no OSC.
3. If the head or gaze appears off-center, tap **Center gaze and head**. Look at the center of the monitor, keep your eyes open and relax your expression. This step is optional. Closing or switching cameras clears it. No height entry or standing calibration is needed.
4. Select the **computer running VRChat**, check the port and tap **Start and send OSC**. Choose **Disable OSC** for local use. On the PC, check [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) before troubleshooting the avatar.
5. **VRChat native face tracking** is on by default. Your avatar needs **Face Tracking → Use All Tracking Keys** in the VRC Avatar Descriptor. When OSCQuery reports avatar support, the phone and web controller display the result. For older avatars enable **VRCFT v2 compatibility** for VRCFT v2. **Finger curls and grip** and **Upper body and arms** have separate switches. Stop tracking before changing the outputs or switching tabs. Switching tabs closes the camera. With all four groups off, native blink and gaze stay on.

Native face tracking sends all 102 bytes to `/tracking/face/v1`. Basic maps 63 slots and Enhanced maps 68. Your avatar needs a `TongueOut` binding to show tongue motion. Fingers, arms and torso use custom PocketOSC parameters. Desktop avatars do not automatically gain hand and body IK. See [parameter reference and setup](face-tracking.md).

The phone processes camera frames locally. Keep PocketOSC in the foreground. Web control can show a coarse upper-body skeleton, detection status, calibration progress and meters. Camera images, the face mesh and finger coordinates stay off the web controller. MediaPipe sends usage and performance statistics to Google. Use OSC and web control on a trusted network. Stop sending and close the camera when finished.

## Check for updates

The app checks the latest stable GitHub release on startup. If an update is available, a dot appears on Settings and Check for updates. Open **Settings → Check for updates** on the phone to read the summary and open the release page. The app never installs updates automatically. Download `PocketOSC.apk` to install the app. Use `SHA256SUMS` to verify the download. The web settings page links to the latest release.
