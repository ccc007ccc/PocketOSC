#!/usr/bin/env bash
# Run inside the Ubuntu chroot. The clip stays outside the APK and Git.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .local
clip=.local/pose_squats.mp4
expected=ea9151e447b301985d5d65666551ef863b369a2e0f3a71ddd58abef2e722f96a
if [[ ! -f $clip ]]; then
    tmp=$(mktemp .local/squats.XXXXXXXX)
    trap 'rm -f "$tmp"' EXIT
    curl --fail --silent --show-error --location --max-time 90 --retry 2 \
        https://raw.githubusercontent.com/tensorflow/tfjs-models/master/pose-detection/test_data/pose_squats.mp4 -o "$tmp"
    echo "$expected  $tmp" | sha256sum --check
    mv "$tmp" "$clip"
fi
echo "$expected  $clip" | sha256sum --check
# mktemp uses 0600. The Android test launcher may run as a different user
# from the build environment. Only expose the verified public fixture.
chmod 0644 "$clip"
