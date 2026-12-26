#!/usr/bin/env bash
# Ubuntu chroot. Personal, non-commercial experiment. See README before use.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p .local/qnn
cd .local/qnn
maven=https://repo.maven.apache.org/maven2
weights=https://huggingface.co/momolesang/InstantHMR/resolve/fcde80ffe1181c946ef99251484c80083e8faede
fetch() {
    local file=$1 hash=$2 url=$3
    if [[ ! -e $file ]]; then
        curl --retry 2 --max-time 300 --fail --location --show-error --silent -o "$file.part" "$url"
        echo "$hash  $file.part" | sha256sum --check
        mv "$file.part" "$file"
    fi
    echo "$hash  $file" | sha256sum --check
}
fetch efficientdet_lite0_fp16.tflite 4b59100025bea1235a84c1038879a6cccc9f6c49f5e41144e91e74d99e780993 \
    "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/float16/1/efficientdet_lite0.tflite"
fetch onnxruntime-android-1.30.0.aar e7fb945e402205f6db858d65bb78d2bdb0812317b383976c9e3bceb4862c73f1 \
    "$maven/com/microsoft/onnxruntime/onnxruntime-android/1.30.0/onnxruntime-android-1.30.0.aar"
fetch onnxruntime-android-qnn-2.9.0.aar a232f448629c0207532193d72d16640c6f46eb5712cc5cdcfb63681278b2133a \
    "$maven/com/qualcomm/qti/onnxruntime-android-qnn/2.9.0/onnxruntime-android-qnn-2.9.0.aar"
fetch qnn-runtime-2.53.0.aar 19145be81c2a0d9d067a8b9570dbda29686946757f482337cff25fd8126bccb7 \
    "$maven/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar"
fetch instanthmr-medium-fit1.onnx 80ade00315dd38a3579c476a809efa3735374c0e127e9334d9cf05f5cf8a5311 \
    "$weights/instanthmr-medium-fit1.onnx"
fetch mhr-body.onnx eca2224d724f91b9e4f4bd7c86f6eafc74ab59ff0494bfb462e375cd04dac0fb \
    "$weights/mhr-body.onnx"
unzip -oq onnxruntime-android-1.30.0.aar 'headers/*'
for archive in onnxruntime-android-1.30.0.aar onnxruntime-android-qnn-2.9.0.aar qnn-runtime-2.53.0.aar; do
    unzip -oq "$archive" 'jni/arm64-v8a/*.so'
done
"$NDK_LLVM_HOME/bin/aarch64-linux-android28-clang++" -std=c++17 -O2 -Wall -Wextra -static-libstdc++ \
    -Iheaders ../../tools/qnn-probe/smoke.cpp -Ljni/arm64-v8a -lonnxruntime -o smoke
