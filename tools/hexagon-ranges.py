"""Verify the optional upstream GGML backend against llama.cpp's complete release.

Only offsets and digests go into the app. Do not repack the upstream libraries.
Use --write with a local, pinned archive after changing the engine version.
"""
import argparse
import hashlib
import io
from pathlib import Path
import tarfile
import zlib

ROOT = Path(__file__).resolve().parents[1]
CATALOG = ROOT / 'app/src/main/assets/hexagon.txt'
REV = '5ddea817bd72a4963cc769c8c81ca11a7e0a6b40'
TAG = 'b13726'
SIZE = 76_923_141
SHA = '007820b29425eba2ef84393fc40b5f71b83c772ab202ae999a0710ac957e54ab'
URL = f'https://github.com/ggml-org/llama.cpp/releases/download/{TAG}/llama-{TAG}-bin-android-arm64-snapdragon.tar.gz'
# Byte-aligned DEFLATE blocks in this gzip stream, located with inflate(Z_BLOCK).
# Each pair is the compressed offset and its corresponding tar stream offset.
# All references to earlier history must expire before the desired member starts.
BLOCKS = {
    'libggml-base.so': (66284205, 254809563),
    'libggml-hexagon.so': (24842424, 86188697),
    'libggml-htp-v73.so': (22747192, 80576229),
    'libggml-htp-v75.so': (64892176, 251941928),
    'libggml-htp-v79.so': (21586421, 78671305),
    'libggml-htp-v81.so': (20180986, 74973200),
    'libggml-htp-v85.so': (56814157, 221086094),
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def index(archive):
    if archive.stat().st_size != SIZE or sha(payload := archive.read_bytes()) != SHA:
        raise ValueError('Unexpected upstream archive')
    if f'set(rev {REV})' not in (ROOT / 'app/src/main/cpp/CMakeLists.txt').read_text():
        raise ValueError('GGML ABI must match the exact upstream revision')
    rows = [('PocketOSC-hexagon-v1', TAG, SIZE, SHA, URL)]
    with tarfile.open(fileobj=io.BytesIO(payload), mode='r|gz') as tar:
        entries = {}
        for entry in tar:
            name = Path(entry.name).name
            if name not in BLOCKS:
                continue
            if not entry.isfile() or entry.name != f'llama-{TAG}/lib/{name}' or name in entries:
                raise ValueError(f'Unexpected member {entry.name}')
            original = tar.extractfile(entry).read()
            offset, block = BLOCKS[name]
            skip = entry.offset_data - block
            if not 0 < skip <= 4 * 1024 * 1024 or not 0 < len(original) <= 16 * 1024 * 1024:
                raise ValueError(f'Invalid output window for {name}')
            window = payload[offset:offset + skip + len(original) + 65536]
            # Replaying with two different dictionaries checks that the raw
            # bytes of the member are independent of all discarded history.
            for fill in (0, 255):
                dec = zlib.decompressobj(-15, zdict=bytes([fill]) * 32768)
                data = dec.decompress(window, skip + len(original))
                if data[skip:] != original:
                    raise ValueError(f'Range did not reproduce the original {name}')
                # Spare input lets different zlib implementations read ahead.
                window = window[:len(window) - len(dec.unconsumed_tail) + 64]
            entries[name] = (name, len(original), sha(original), offset, len(window), sha(window), skip)
    rows.extend(entries[name] for name in BLOCKS)
    return ''.join('\t'.join(map(str, row)) + '\n' for row in rows).encode('ascii')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path, help=URL)
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    expected = index(args.archive)
    if args.write:
        CATALOG.write_bytes(expected)
    if CATALOG.read_bytes() != expected:
        parser.error('Mismatched upstream Hexagon catalog')
    print(f'PASS {TAG} · {len(BLOCKS)} ranges match the signed-in-app digests and original release contents')
