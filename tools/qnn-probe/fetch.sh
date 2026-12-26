#!/usr/bin/env bash
# The app only needs the runtimes and notices. The local probe uses model weights too.
set -euo pipefail
cd "$(dirname "$0")/../.."
manifest="$PWD/tools/qnn-probe/inputs.sha256"
mkdir -p .local/qnn/licenses
cd .local/qnn
maven=https://repo.maven.apache.org/maven2
weights=https://huggingface.co/momolesang/InstantHMR/resolve/fcde80ffe1181c946ef99251484c80083e8faede
sources=https://raw.githubusercontent.com

fetch() {
    local file=$1 url=$2 hash
    hash=$(awk -v path="$file" '$2 == path {print $1}' "$manifest")
    [[ $hash =~ ^[0-9a-f]{64}$ ]] || { echo "No pinned SHA-256 for $file" >&2; exit 1; }
    if [[ ! -e $file ]]; then
        curl --retry 2 --max-time 300 --fail --location --show-error --silent -o "$file.part" "$url"
        echo "$hash  $file.part" | sha256sum --check
        mv "$file.part" "$file"
    fi
    echo "$hash  $file" | sha256sum --check
}

fetch onnxruntime-android-1.30.0.aar \
    "$maven/com/microsoft/onnxruntime/onnxruntime-android/1.30.0/onnxruntime-android-1.30.0.aar"
fetch onnxruntime-android-qnn-2.9.0.aar \
    "$maven/com/qualcomm/qti/onnxruntime-android-qnn/2.9.0/onnxruntime-android-qnn-2.9.0.aar"
fetch qnn-runtime-2.53.0.aar \
    "$maven/com/qualcomm/qti/qnn-runtime/2.53.0/qnn-runtime-2.53.0.aar"
fetch licenses/SAM-LICENSE.txt "$weights/LICENSE"
fetch licenses/ONNXRuntime-LICENSE.txt "$sources/microsoft/onnxruntime/v1.30.0/LICENSE"
fetch licenses/ONNXRuntime-ThirdPartyNotices.txt "$sources/microsoft/onnxruntime/v1.30.0/ThirdPartyNotices.txt"
fetch licenses/ONNXRuntime-QNN-LICENSE.txt "$sources/onnxruntime/onnxruntime-qnn/v2.9.0/LICENSE"
fetch licenses/ONNXRuntime-QNN-ThirdPartyNotices.txt "$sources/onnxruntime/onnxruntime-qnn/v2.9.0/ThirdPartyNotices.txt"
unzip -p qnn-runtime-2.53.0.aar LICENSE.pdf > licenses/QNN-LICENSE.pdf
unzip -p qnn-runtime-2.53.0.aar NOTICE.txt > licenses/QNN-NOTICE.txt
if [[ ${1:-} == --probe ]]; then
    fetch instanthmr-medium-fit1.onnx "$weights/instanthmr-medium-fit1.onnx"
    fetch mhr-body.onnx "$weights/mhr-body.onnx"
fi
grep -E '  licenses/|[.]aar$' "$manifest" | sha256sum --check --strict
