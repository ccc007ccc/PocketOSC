# Face tracking and avatar parameters

[Phone setup](guide.md#face-tracking) · [简体中文](face-tracking.zh-CN.md) · [Body tracking](guide.md#body-tracking)

Mount one Android phone near your monitor to send eye, expression, finger and upper-body data to desktop VRChat. You can stay seated. Face tracking and Full body share the camera and operate one at a time. Start with **Disable OSC** and check the blink, jaw, smile, grip and arm meters. Then select the PC's LAN IPv4 address and VRChat's UDP port (default `9000`).

## Choosing a mode

Open **Tracking → Face tracking**, select a mode and tap **Get the face model**. The phone and web controller share this setting. Stop sending before changing modes.

- **Basic** uses MediaPipe Holistic for the face, hands and upper body. It does not estimate tongue motion.
- **Enhanced · Tongue** also runs [Google GLR v4 Small](https://huggingface.co/google/glr-v4) on the same frame. It estimates 729 points, including 66 on the tongue. PocketOSC uses eyelid, lip, tooth and tongue positions and model uncertainty to infer motion. A small face, a profile view or a partially hidden tongue can cause missed detections. Opening your mouth may sometimes trigger a false reading.

Choose processors on the Face tracking tab or in Models. The phone and browser share the same settings.

| Model | Processors | Applies to |
| --- | --- | --- |
| Holistic | CPU, GPU | Basic and Enhanced |
| GLR | CPU, GPU, NPU on supported phones | Enhanced only |

Both default to GPU. If **NPU** shows a download icon, tap it to review and install QNN, then tap it again to select it. Installation keeps your current choice. The app loads only the selected processors and skips speed comparisons. If one fails, choose another. Stop sending or finish centering first. Changing processors during preview resets the neutral reference.

Watch the **Tongue out** meter as you extend and retract your tongue. If it moves but your avatar does not, check its `TongueOut` binding and look for input in the game debug panel. Preview alone sends no OSC.

## What does my avatar need?

| Motion | Required support |
| --- | --- |
| Blinking and gaze | VRChat accepts [native eye OSC](https://docs.vrchat.com/docs/osc-eye-tracking). Your avatar needs matching eye and eyelid setup |
| Winking, smiling, mouth shapes and brows | **VRChat native face tracking** is on by default. Configure **Face Tracking → Use All Tracking Keys** in the VRC Avatar Descriptor and map the desired blendshapes |
| Tongue extension and approximate direction | Use **Enhanced · Tongue** with native `TongueOut` and directional keys or the legacy parameters below |
| Older expression setups or head rotation | Enable **VRCFT v2 compatibility** and use an avatar with the [VRCFT Unified Expressions](https://docs.vrcft.io/docs/tutorial-avatars/tutorial-avatars-extras/parameters) parameters listed below |
| Finger curls and fists | Enable **Finger curls and grip** and bind custom floats under `PocketOSC/Hand/` |
| Shoulders, arms and wrists | Enable **Upper body and arms** and bind custom floats under `PocketOSC/Upper/` |

The phone sends OSC directly. Avoid running two senders for the same addresses. Enabling every group does not automatically add hand or body IK to a desktop avatar. The head parameters do not move the game camera.

## Test one movement at a time

1. Open [OSC Debug](https://docs.vrchat.com/docs/osc-debugging) in VRChat. Tap **Start and send OSC** on the phone. Blink and check `/tracking/eye/EyesClosedAmount`. If nothing arrives, check the in-game OSC switch, destination IP, port and LAN firewall rules. On the phone, `127.0.0.1` points back to the phone.
2. With native face tracking, open **Toggle Debug UI → Face Tracking** in VRChat. Open your mouth and check `JawOpen`. For legacy mode, check `/avatar/parameters/v2/JawOpen`, a matching Float input and any manual tracking toggle. Avatars with custom prefixes or binary encodings require additional mapping.
3. For a simple fist test on your own avatar, add a Float named `PocketOSC/Hand/Left/Grip` to the expression parameters and corresponding animator controller. Use a default of `0`. Drive a blend tree from an open hand (0) to a fist (1). Mask it to the left fingers and check that gestures and other layers do not override it. Include `/avatar/parameters/` in the OSC address only.
4. Start with a few parameters. Choose which ones to sync to other players within the avatar's budget. Arm and head motion require suitable animation layers, masks and tracking control. See [VRChat avatar parameters and configuration](https://docs.vrchat.com/docs/osc-avatar-parameters) for input names and types.

## Parameter reference

Addresses are case-sensitive. Substitute `Left` or `Right` for `{Side}`, from the player's perspective. The front camera mirrors only the preview. All numeric values are OSC float32. Activity flags are booleans.

### Native eyes

While sending, any detected face supplies both addresses even with all optional groups off.

| Address | Type and range |
| --- | --- |
| `/tracking/eye/EyesClosedAmount` | `,f`. Mean closure of both eyes, 0 open to 1 closed |
| `/tracking/eye/CenterPitchYaw` | `,ff`. Pitch then yaw in degrees. Positive down (±25°) and right (±35°) |

Gaze is estimated from camera blendshapes. Jaw opening also uses the gap between the inner lips, scaled by the distance between the outer eye corners. When the model detects a blink, eyelid separation helps estimate closure. Backlighting, glare on glasses, masks and hands covering the face can affect the readings. To correct a neutral offset, stop sending, tap **Center gaze and head** and relax your face. After about 0.8 seconds the app averages six steady samples. Blinks, a wide-open mouth and large movements restart sampling. You can retry after five seconds. Resetting, closing or switching cameras clears the reference. Hands and upper-body controls are unaffected.

### Native VRChat face tracking

[VRChat 2026.4.1](https://docs.vrchat.com/docs/vrchat-202641#updated-face-tracking) added native face OSC. Following the [official specification](https://creators.vrchat.com/avatars/face-tracking/osc) ([source](https://github.com/vrchat-community/creator-docs/blob/6540022ad9769df96f6aa815c1b4a3599ad3618b/Docs/docs/avatars/face-tracking/osc.md)), every valid face frame sends a single `/tracking/face/v1` message. The only argument is an OSC blob (`,b`) with length 102. Bytes 0 through 101 follow the Unified Expressions order. Each unsigned byte is a strength multiplied by 255 and rounded. The final two alignment bytes are outside the blob. See the [encoding tests](../core/src/test/java/io/pocketosc/osc/FaceTrackingV1Test.java).

| Zero-based indices | Estimates |
| --- | --- |
| 0–9, 14–17 | Gaze directions, separate eye closure, squint and widening |
| 20–25, 30–33 | Brow lowering, inner and outer brow lift, cheek squint and puff |
| 36–39, 43 | Jaw opening and direction, lip closure |
| 44–47, 50–59, 62–71 | Lip roll, funnel, pucker, upper lip lift, nose sneer, lower lip drop, lateral mouth movement and corner pull |
| 74–83 | Frown, stretch, dimples, lip raising and press |
| 86–90 | Enhanced only, in order `TongueOut`, `TongueUp`, `TongueDown`, `TongueRight`, `TongueLeft` |

Basic maps 63 slots and Enhanced maps up to 68. Some slots share estimates, such as cheek puff and funnel. The other 34 slots in Enhanced stay zero, including pupil, tongue curls and twists, and throat controls. Native sync uses no custom synced parameter budget. Remote fidelity may vary with distance. See [avatar setup](https://creators.vrchat.com/avatars/face-tracking).

While sending native face data, PocketOSC can read `/avatar/avatarfullfacetracking?VALUE` through OSCQuery from a unique discovered VRChat service matching the selected address and UDP port. The UI displays explicit true and false responses and leaves the status blank for unknown or missing responses. An avatar change can take a few seconds to appear. This flag describes avatar configuration and cannot confirm UDP reception. PocketOSC never writes this flag, `UserFaceTracking` or `UserEyeTracking`.

### Legacy VRCFT v2 expressions and head

This option is off by default and independent of native tracking. Prefix every name below with `/avatar/parameters/`. These are camera estimates for a subset of VRCFT v2.

| Parameter | Range and meaning |
| --- | --- |
| `v2/EyeX`, `v2/EyeY`, `v2/Eye{Side}X`, `v2/Eye{Side}Y` | −1 to 1. Positive right and up. Y has the opposite sign from native eye pitch |
| `v2/EyeLid`, `v2/EyeLid{Side}` | 0 closed, 0.75 naturally open, 1 wide |
| `v2/EyeClosed{Side}`, `v2/EyeWide{Side}` | 0 to 1 for individual closure and widening |
| `v2/EyeSquint{Side}`, `v2/BrowLowerer{Side}`, `v2/BrowInnerUp`, `v2/BrowInnerUp{Side}`, `v2/BrowOuterUp{Side}` | 0 to 1. Both inner brows use the same estimate |
| `v2/CheekSquint{Side}`, `v2/NoseSneer{Side}`, `v2/CheekPuffSuck` | 0 to 1. Cheek puff only |
| `v2/JawOpen`, `v2/JawZ`, `v2/MouthClosed`, `v2/LipPucker`, `v2/LipFunnel` | 0 to 1. Jaw opening, protrusion, lip closure, pucker and funnel |
| `v2/TongueOut` | Enhanced only. 0 retracted, 1 extended |
| `v2/TongueX`, `v2/TongueY` | Enhanced only. −1 to 1, positive to your right and up. Scaled by tongue extension |
| `v2/JawX`, `v2/MouthX` | −1 to 1. Positive right |
| `v2/MouthCornerPull{Side}`, `v2/MouthSmile{Side}`, `v2/MouthFrown{Side}`, `v2/MouthUpperUp{Side}`, `v2/MouthLowerDown{Side}` | 0 to 1. Corner pull and smile share a coefficient |
| `v2/LipSuckUpper`, `v2/LipSuckLower`, `v2/MouthRaiserUpper`, `v2/MouthRaiserLower` | 0 to 1 for lip roll and lift |
| `v2/MouthStretch{Side}`, `v2/MouthDimple{Side}`, `v2/MouthPress{Side}` | 0 to 1 for stretch, dimples and lip press |
| `v2/SmileFrown` | −1 to 1, frown to smile |
| `v2/Head/Yaw`, `v2/Head/Pitch`, `v2/Head/Roll` | −1 to 1 for about ±90°. Positive turns right, looks down or tilts right. See [head names](https://github.com/benaclejames/VRCFaceTracking/blob/master/VRCFaceTracking.Core/Params/Expressions/UnifiedHeadParameters.cs) |

With legacy expressions enabled and a face detected, `EyeTrackingActive`, `ExpressionTrackingActive` and `LipTrackingActive` are set to true. They go directly under `/avatar/parameters/` and use `,T` or `,F`. The app refreshes these flags about once a second while the face remains visible. Sustained face loss or stopping sets them to false. The avatar can also provide a manual toggle.

### Fingers and upper body

Use the same `/avatar/parameters/` prefix for these custom inputs.

| Parameter | Range and meaning |
| --- | --- |
| `PocketOSC/Hand/{Side}/{Thumb,Index,Middle,Ring,Little}` | Five separate addresses, 0 straight to 1 curled |
| `PocketOSC/Hand/{Side}/Grip` | Average curl of the four fingers excluding the thumb |
| `PocketOSC/Upper/Lean`, `PocketOSC/Upper/Turn` | Shoulder tilt (about ±60°) and turn (about ±90°), normalized to −1 to 1 |
| `PocketOSC/Upper/{Side}/Raise`, `PocketOSC/Upper/{Side}/Bend` | 0 to 1 for about 0° to 180°. Upper arm hanging down to raised overhead, elbow straight to bent |
| `PocketOSC/Upper/{Side}/Out` | −1 to 1. Positive for an upper arm pointing outward |
| `PocketOSC/Upper/{Side}/{WristX,WristY,WristZ}` | Three separate addresses relative to the midpoint of the shoulders. When facing the camera, positive right, up and forward from the player's perspective. Estimated meters, clipped at ±1 per axis |

## Signal loss and privacy

Keep one person in view. Avoid covering your face or one hand with the other. Loss of a wrist pauses that wrist and elbow-bend estimate while shoulders and other visible parts can continue. After about 0.2 seconds of loss, the sender attempts to return previously driven channels to neutral. Stopping also resets them. Similar values are coalesced and refreshed periodically. UDP delivery is best-effort. VRChat reverts to automatic eye behavior after roughly ten seconds without native eye input.

[Google MediaPipe Holistic](https://ai.google.dev/edge/mediapipe/solutions/vision/holistic_landmarker) analyzes the face, upper body and both hands in the same frame on the phone. PocketOSC does not save images or the neutral reference or send the raw mesh to the PC. A connected web controller can see a coarse skeleton, detection status, selected processors and eight activity values. Tongue activity stays at zero in Basic mode. MediaPipe sends usage and performance statistics. Use OSC and web control only on a trusted network.
