#!/usr/bin/env bash
# Public MediaPipe photos and the public-domain CDC sign language video.
# Verify the original files here and again in the isolated Android test. No media enters the APK.
set -euo pipefail
cd "$(dirname "$0")/.."
folder=.local/face-replay
mkdir -p "$folder"

fetch() (
    local expected=$2 url=$3 file="$folder/$1" tmp
    if [[ ! -f "$file" ]]; then
        tmp=$(mktemp "$folder/sample.XXXXXXXX")
        trap 'rm -f "$tmp"' EXIT
        curl --fail --silent --show-error --location --max-time 120 --retry 2 \
            --user-agent 'PocketOSC test fixtures (https://github.com/ccc007ccc/PocketOSC)' "$url" -o "$tmp"
        echo "$expected  $tmp" | sha256sum --check
        mv "$tmp" "$file"
    fi
    echo "$expected  $file" | sha256sum --check
    chmod 0644 "$file"
)

source_url=https://storage.googleapis.com/mediapipe-assets
fetch portrait.jpg a6f11efaa834706db23f275b6115058fa87fc7f14362681e6abe14e82749de3e "$source_url/portrait.jpg"
fetch male_full_height_hands.jpg 8a7fe5be8b90d6078b09913ca28f7e5d342f8d3cde856ab4e3327d2970b887f8 "$source_url/male_full_height_hands.jpg"
fetch pose.jpg c8a830ed683c0276d713dd5aeda28f415f10cd6291972084a40d0d8b934ed62b "$source_url/pose.jpg"
fetch asl.webm b9a315c2c4f3e22eb072f0d20dca7df1c383ca254bceadd7d7de79f215e196be \
    https://upload.wikimedia.org/wikipedia/commons/9/92/COVID-19_Prevention_Tips_in_ASL.webm

# Google GNM's four short expressions clips. Originals only, never packaged.
if [[ ${1:-} == --glr ]]; then
    video=https://raw.githubusercontent.com/google/GNM/aa3c1150a8b0ab75304cd8784a840accb5a47f0c/gnm/prediction/fitter/sample_data/video
    fetch glr1.mp4 d956a3e23cd7ead4bb032182ff119a0dbf415ed803c93e6246f96b3c85bcc9e3 "$video/set_01/clip_01.mp4"
    fetch glr2.mp4 69db0a093568a01890af4e23d10c3853a9cd1d22f852ec1437dd6a094f2a48b7 "$video/set_02/clip_01.mp4"
    fetch glr3.mp4 de9e5a2e562ea67d542d807e345967a6355f0b3bb501c1a22353d946722c59c5 "$video/set_03/clip_01.mp4"
    fetch glr4.mp4 048f054b804fb68205739d21621ea324876a7bc59ee4731bbce05717edaf3940 "$video/set_04/clip_01.mp4"
fi
