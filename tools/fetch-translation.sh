#!/usr/bin/env bash
# Only fetch pinned source. No model weights, generated binaries or private data.
# Pass --vulkan to include headers and the runtime shader compiler used on Android.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .local/translation
cd .local/translation
rev=5ddea817bd72a4963cc769c8c81ca11a7e0a6b40
sha=1eb6dc85380053f94e4583895f6ef01fb12c0b0b0d0c7d3304c94d6e6a96e3bc
if ! echo "$sha  llama.tar.gz" | sha256sum -c --status - 2>/dev/null; then
    curl -fLSs --proto '=https' --retry 3 "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/$rev" -o llama.tar.gz.part
    echo "$sha  llama.tar.gz.part" | sha256sum -c -
    mv llama.tar.gz.part llama.tar.gz
fi
echo "Verified llama.cpp $rev"

if [[ ${1:-} == --vulkan ]]; then
    mkdir -p vulkan
    cd vulkan
    # Match ggml-vulkan/cmake/shaderc/sources.json in the verified llama.cpp archive.
    fetch_source() {
        local name=$1 path=$2 sha=$3
        if ! echo "$sha  $name.tar.gz" | sha256sum -c --status - 2>/dev/null; then
            curl -fsSL --proto '=https' --retry 3 "https://codeload.github.com/$path" -o "$name.tar.gz.part"
            echo "$sha  $name.tar.gz.part" | sha256sum -c -
            mv "$name.tar.gz.part" "$name.tar.gz"
        fi
    }
    fetch_source vulkan-headers KhronosGroup/Vulkan-Headers/tar.gz/refs/tags/v1.4.350 6dd105e5cc7ddab6e7b611ae2c1872740d1727557cc8bf9daf13d6de1e4b3999
    fetch_source shaderc google/shaderc/tar.gz/b64fd42c4a2a9d501c47aca5d3571f7673a5e9cc b0f73c2f50df5f24e78fae6d04f1e95131c65ea3ea13fd8998a317a5d632a51f
    fetch_source glslang KhronosGroup/glslang/tar.gz/e1b562a8bed273a02f30b59b66a5d499793cede5 907174a24713c6202c146f164bf81783f1fbc79c8cb821a30f18f159eb980312
    fetch_source spirv-tools KhronosGroup/SPIRV-Tools/tar.gz/ef96ed763b43b59b33b31b362f09a02b729fa1c9 82c62146083fd558735a3171cf97cfc47903ca7d368482e87f94bd44883c0f00
    fetch_source spirv-headers KhronosGroup/SPIRV-Headers/tar.gz/04fd3caa1e8267e4d95c806cad901181728e1006 392f4801409aad9c4f1b77745f179952fd6264e4c8bd0fc1bc45dfa6807bf6d0
    echo "Verified Vulkan headers and Shaderc sources"
fi
