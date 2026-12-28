# Qwen3-ASR with Qualcomm QNN HTP

The optional Android adapter runs Qwen3-ASR 0.6B and 1.7B with precompiled QNN graphs. It accepts 16 kHz mono PCM16 in memory, up to 16 seconds per request. [GGUF inference](../translation.cpp) has its own files and build options.

## Device selection

On Android 12 and later, [the Kotlin adapter](../../kotlin/io/pocketosc/translation/QnnAsr.kt) matches `Build.SOC_MODEL` to a [pinned bundle and runtime](../../kotlin/io/pocketosc/translation/QnnAsrCatalog.kt). SM8650 uses HTP V75, SM8750 uses V79, SM8850 uses V81 and SM8950 and SM8975 both use V85. Even chips with a shared HTP generation need their own model bundles. PocketOSC has been tested on SM8750. See [the device matrix and validation notes (Chinese)](../../../../../docs/qnn-asr.zh-CN.md).

Before loading a context, the adapter checks the QNN API versions and verifies that the on-chip HTP generation matches the selected bundle. The runtime maps context files read-only for graph loading. Compatible graphs share FastRPC buffers for decoder history. The adapter checks cancellation between graph calls. When thermal and power conditions allow, it can request a performance boost for one inference. The request ends with that inference. If the device declines it, the normal power policy applies.

## Building and licensing

Ordinary builds use the [published adapter index](../../../../engines/inference.txt). To rebuild the adapter, set `QAIRT_SDK_ROOT` to a licensed QAIRT 2.53.0 SDK. Gradle uses its `include/QNN` declarations to build `libpocketosc_qnn_asr.so`. Keep the SDK local. PocketOSC retrieves QNN runtime files directly from Qualcomm’s Maven Central distribution after confirmation. The adapter works independently of GGUF Hexagon acceleration. For locally built adapters, pass `--qnn-asr` to the APK verifier and recompression script.

The four C++ headers in this directory originate from the [Happenmasss QNN worker](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/worker). The [upstream Apache 2.0 license](../../assets/QNN-ASR-LICENSE.txt) and [notice](../../assets/QNN-ASR-NOTICE.txt) ship in the app assets. Qualcomm SDK and runtime terms apply separately.
