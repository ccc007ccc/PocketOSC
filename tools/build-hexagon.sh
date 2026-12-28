#!/usr/bin/env bash
# Build only the DSP side on an x86_64 Linux host with the licensed Hexagon
# Community SDK. Android JNI is built separately with the app's own NDK.
set -euo pipefail
: "${HEXAGON_SDK_ROOT:?Set HEXAGON_SDK_ROOT to the extracted 6.7.0.0 SDK}"
root=$(realpath "$HEXAGON_SDK_ROOT")
tools="$root/tools/HEXAGON_Tools/21.0.04"
test -x "$tools/Tools/bin/hexagon-clang"
archive=$(realpath "${1:-.local/translation/llama.tar.gz}")
out=$(realpath -m "${2:-.local/translation/hexagon}")
echo "1eb6dc85380053f94e4583895f6ef01fb12c0b0b0d0c7d3304c94d6e6a96e3bc  $archive" | sha256sum -c -
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$out/lib" "$out/interface" "$out/include" "$work/llama"
tar -xzf "$archive" -C "$work/llama" --strip-components 1
src="$work/llama/ggml/src/ggml-hexagon/htp"
# Remove host-specific linker metadata before the upstream SWIV post-build step.
cat > "$work/clean.cmake" <<'CMAKE'
list(APPEND CMAKE_C_CREATE_SHARED_LIBRARY
    "${HEXAGON_TOOLS_ROOT}/Tools/bin/hexagon-llvm-objcopy --remove-section=.comment --remove-section=.note.llvm.cgmdinfo <TARGET>")
CMAKE
for arch in v79 v73 v75 v81 v85; do
    build="$work/build/$arch"
    cmake -S "$src" -B "$build" -GNinja -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_TOOLCHAIN_FILE="$src/cmake-toolchain.cmake" -DCMAKE_INSTALL_LIBDIR="$out/lib" \
        -DCMAKE_C_FLAGS="-ffile-prefix-map=$work/= -ffile-prefix-map=$root/=hexagon/" \
        -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-s" -DCMAKE_PROJECT_INCLUDE="$work/clean.cmake" \
        -DHEXAGON_SDK_ROOT="$root" -DHEXAGON_TOOLS_ROOT="$tools" -DHEXAGON_HTP_DEBUG=OFF \
        -DDSP_VERSION="$arch" -DPython3_EXECUTABLE="$(command -v python3)" -DPREBUILT_LIB_DIR="toolv21_$arch"
    cmake --build "$build" --target install --parallel "${JOBS:-$(nproc)}"
done
# QAIC and headers are private build inputs. Never publish the staging directory.
cp "$work/build/v79/htp_iface.h" "$work/build/v79/htp_iface_stub.c" "$out/interface/"
cp -R "$root/incs/." "$out/include/"
sha256sum "$out"/lib/libggml-htp-v*.so
