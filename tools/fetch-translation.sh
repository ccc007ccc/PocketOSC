#!/usr/bin/env bash
# Only fetch pinned source. No model weights, generated binaries or private data.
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
