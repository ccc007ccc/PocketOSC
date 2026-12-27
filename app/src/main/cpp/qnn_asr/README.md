# Qwen3-ASR on Hexagon V79

The four C++ headers in this directory originate from the [Happenmasss QNN worker](https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP/tree/538f1c083fc6e00293e0864f74c4d5f842553dbe/worker). The app adapter accepts PCM in memory. It restricts the target to Hexagon V79 and checks for cancellation between QNN graph calls. The adapter can request the turbo profile for a single inference and drops its vote at the end of that inference.

The runtime maps context files read-only while QAIRT loads each graph. The default context configuration allows the mapping to be released after deserialization. Graphs that share FastRPC buffers reuse compatible KV history across decoder steps. Turbo is a best-effort hint. If the device declines it, inference continues under the device power policy.

The upstream Apache 2.0 license and notice are provided in [the app assets](../../assets). The Qualcomm SDK headers remain a local build input from the licensed Qualcomm SDK.
