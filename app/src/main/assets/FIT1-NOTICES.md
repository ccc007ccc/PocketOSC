# PocketOSC Fit1 · 仅限非商业使用 / Non-commercial use only

选择下载 Fit1 时，应用会获取 InstantHMR Medium Fit1 非商用权重、共享的 MHR 身体图和人体检测模型。使用或再分发这些模型须遵守相应许可。请保留随附的协议、用途限制和第三方声明。高通运行库按需从 Maven Central 下载，仅用于本应用。APK 内的 `assets/licenses/` 目录包含以下组件的协议和声明。通用组件见 `assets/THIRD_PARTY_NOTICES.txt`。

Choosing to download Fit1 retrieves the non-commercial InstantHMR Medium Fit1 weights and the shared MHR body graph, along with a person detector. Keep the licenses, use restrictions and third-party notices with these files. PocketOSC retrieves the required Qualcomm runtime files from Maven Central for use within the app. See `assets/licenses/` inside the APK for the copies listed below and `assets/THIRD_PARTY_NOTICES.txt` for shared components.

- [InstantHMR v1.1](https://github.com/Naturalpad-studio/InstantHMR#licence) uses Meta SAM 3D Body annotations and the [MHR body model](https://github.com/facebookresearch/MHR). The [model card](https://huggingface.co/momolesang/InstantHMR/blob/fcde80ffe1181c946ef99251484c80083e8faede/README.md) covers `instanthmr-medium-fit1.onnx` and `mhr-body.onnx`. Both graphs are downloaded unmodified under the [SAM License](https://huggingface.co/momolesang/InstantHMR/blob/fcde80ffe1181c946ef99251484c80083e8faede/LICENSE) (`SAM-LICENSE.txt`). Medium Fit1 has the additional non-commercial restriction.
- [EfficientDet Lite0 FP16 v1](https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/float16/1/efficientdet_lite0.tflite) from Google MediaPipe runs person detection.
- [ONNX Runtime 1.30.0](https://github.com/microsoft/onnxruntime/tree/v1.30.0) by Microsoft ships with `ONNXRuntime-LICENSE.txt` (MIT) and `ONNXRuntime-ThirdPartyNotices.txt`.
- [ONNX Runtime QNN EP 2.9.0](https://github.com/onnxruntime/onnxruntime-qnn/tree/v2.9.0) by Qualcomm Technologies and Microsoft ships with `ONNXRuntime-QNN-LICENSE.txt` (MIT) and `ONNXRuntime-QNN-ThirdPartyNotices.txt`.
- [Qualcomm QNN Runtime 2.53.0](https://central.sonatype.com/artifact/com.qualcomm.qti/qnn-runtime/2.53.0) includes the AI Stack License (`QNN-LICENSE.pdf`) and `QNN-NOTICE.txt` from the Android archive.
