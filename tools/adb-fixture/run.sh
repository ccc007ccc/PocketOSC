#!/usr/bin/env bash
# Build an independent, one-shot localhost peer. Do not use a real adbd or device key.
set -euo pipefail
umask 077
include=${BORINGSSL_INCLUDE:-/usr/include/android}
lib=${BORINGSSL_LIB:-/usr/lib/$(gcc -print-multiarch)/android}
if [[ ! -f $include/openssl/curve25519.h || ! -f $lib/libssl.so.0 || ! -f $lib/libcrypto.so.0 ]]; then
    echo "Set BORINGSSL_INCLUDE and BORINGSSL_LIB to the Android BoringSSL headers and shared libraries." >&2
    exit 1
fi
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
"${CXX:-g++}" -std=c++17 -Wall -Wextra -I"$include" "$(dirname "$0")/peer.cpp" \
    -L"$lib" -Wl,-rpath,"$lib" -l:libssl.so.0 -l:libcrypto.so.0 -o "$work/peer"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=PocketOSC-Fixture \
    -keyout "$work/key.pem" -out "$work/cert.pem" 2>"$work/cert.log" || { cat "$work/cert.log" >&2; exit 1; }
"$work/peer" "$work/cert.pem" "$work/key.pem"
