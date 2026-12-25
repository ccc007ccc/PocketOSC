#!/system/bin/sh
# Run on Android in Termux with sh tools/qnn-probe/run.sh, after prepare.sh in Ubuntu.
set -eu
cd "$(dirname "$0")/../../.local/qnn"
if [ "${1:-}" = --threads ]; then
    if [ "$#" -ne 3 ] || [ "$3" != mhr-body.onnx ]; then
        echo 'Usage: sh tools/qnn-probe/run.sh --threads N mhr-body.onnx' >&2
        exit 2
    fi
    echo 'eca2224d724f91b9e4f4bd7c86f6eafc74ab59ff0494bfb462e375cd04dac0fb  mhr-body.onnx' | sha256sum -c -
fi
lib="$PWD/jni/arm64-v8a"
# Keep system libraries ahead of vendor copies, and include the device DSP search paths.
LD_LIBRARY_PATH="$lib:/system/lib64:/vendor/lib64" \
ADSP_LIBRARY_PATH="$lib;/vendor/lib/rfsa/adsp;/vendor/dsp" \
QNN_EP_PATH="$lib/libonnxruntime_providers_qnn.so" \
./smoke "$@"
