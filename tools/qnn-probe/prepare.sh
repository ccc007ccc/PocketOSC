#!/usr/bin/env bash
# Ubuntu chroot. Personal, non-commercial experiment. See README before use.
set -euo pipefail
cd "$(dirname "$0")/../.."
bash tools/qnn-probe/fetch.sh --probe
cd .local/qnn
unzip -oq onnxruntime-android-1.30.0.aar 'headers/*'
for archive in onnxruntime-android-1.30.0.aar onnxruntime-android-qnn-2.9.0.aar qnn-runtime-2.53.0.aar; do
    unzip -oq "$archive" 'jni/arm64-v8a/*.so'
done
"$NDK_LLVM_HOME/bin/aarch64-linux-android28-clang++" -std=c++17 -O2 -Wall -Wextra -static-libstdc++ \
    -Iheaders ../../tools/qnn-probe/smoke.cpp -Ljni/arm64-v8a -lonnxruntime -o smoke
