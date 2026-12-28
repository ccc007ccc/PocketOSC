#!/usr/bin/env bash
# Recompress a verified Gradle release for direct download, then sign it again.
# The inference ZIP is checked alongside each APK. Never repack it or change its ranges.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${POCKETOSC_RELEASE_KEYSTORE:?Provide the same keystore used for assembleRelease}"
: "${POCKETOSC_RELEASE_PASSWORD:?Set the release password}"
tools="$ANDROID_HOME/build-tools/37.0.0"
original=app/build/outputs/apk/release/app-release.apk
output=app/build/outputs/compact
mkdir -p "$output"
work=$(mktemp -d "$output/.work.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
python3 tools/verify-apk.py --release "$@" "$original"
"$tools/zipalign" -z -P 16 4 "$original" "$work/aligned.apk"
# All supported OS versions verify APK signing blocks. Match the Gradle release's
# entry list and leave out the legacy JAR manifest and detached install sidecar.
"$tools/apksigner" sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --ks "$POCKETOSC_RELEASE_KEYSTORE" \
    --ks-key-alias "${POCKETOSC_RELEASE_ALIAS:-pocketosc}" \
    --ks-pass env:POCKETOSC_RELEASE_PASSWORD --key-pass env:POCKETOSC_RELEASE_PASSWORD \
    --out "$work/app-release.apk" "$work/aligned.apk"
python3 tools/verify-apk.py --release "$@" "$work/app-release.apk"

# Publishing a different signer would break updates. Keep the original release
# untouched and promote the candidate only after checking every unpacked byte.
python3 - "$tools/apksigner" "$original" "$work/app-release.apk" <<'PY'
import re
import subprocess
import sys
from pathlib import Path
from zipfile import ZipFile

signer, before, after = sys.argv[1:]

def certificates(path):
    detail = subprocess.check_output([signer, "verify", "--print-certs", path], text=True)
    matches = re.findall(r"certificate SHA-256 digest: ([a-fA-F0-9]{64})", detail)
    if not matches:
        sys.exit("Missing signing certificate")
    return sorted(matches)

if certificates(before) != certificates(after):
    sys.exit("The signing certificate changed")
with ZipFile(before) as original, ZipFile(after) as compact:
    if sorted(original.namelist()) != sorted(compact.namelist()):
        sys.exit("The file list changed")
    for entry in original.infolist():
        copy = compact.getinfo(entry.filename)
        if entry.compress_type != copy.compress_type or original.read(entry) != compact.read(copy):
            sys.exit(f"Changed entry {entry.filename}")
    print(f"PASS same signer, storage modes and {len(original.infolist())} identical entries")
    fields = compact.read("assets/inference.txt").decode("ascii").splitlines()[0].split("\t")
    source = "local import" if fields[5] == "-" else "HTTPS and local import"
    print(f"Optional inference pack for {source} · {fields[4]} · {int(fields[3]):,} bytes")
size = Path(after).stat().st_size
saved = Path(before).stat().st_size - size
if saved <= 0:
    sys.exit("No reduction. Use the Gradle release.")
print(f"{size:,} bytes after signing, saved {saved:,} bytes")
PY
mv -f -- "$work/app-release.apk" "$output/app-release.apk"
echo "$output/app-release.apk"
