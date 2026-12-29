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
fixture_certificate() {
    local name=$1
    shift
    openssl req -x509 -days 1 -subj /CN=PocketOSC-Fixture -out "$work/$name.pem" "$@" \
        2>"$work/cert.log" || { cat "$work/cert.log" >&2; exit 1; }
}
# Mirror AOSP's signing usage and issue a separate certificate for the monitor.
fixture_certificate pair -newkey rsa:2048 -nodes -keyout "$work/pair.key" \
    -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign,digitalSignature"
fixture_certificate monitor -newkey rsa:2048 -nodes -keyout "$work/monitor.key" -addext extendedKeyUsage=serverAuth
fixture_certificate client -key "$work/pair.key" -addext extendedKeyUsage=clientAuth
fixture_certificate encipherment -key "$work/pair.key" -addext keyUsage=critical,keyEncipherment
fixture_certificate unknown -key "$work/pair.key" -addext 1.2.3.4=critical,DER:05:00
"$work/peer" "$work/pair.pem" "$work/pair.key" "$work/monitor.pem" "$work/monitor.key" \
    "$work/client.pem" "$work/encipherment.pem" "$work/unknown.pem"
