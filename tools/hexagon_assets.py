"""Package locally built DSP code. No Qualcomm SDK files are distributed."""

import argparse
import hashlib
import lzma
from pathlib import Path

# One LZMA2 stream shares code across targets. Decode v79 first on the validated device.
ARCHITECTURES = (79, 75, 73, 81, 85)
INDEX = 'hexagon/index.txt'
BUNDLE = 'hexagon/kernels.xz'


def read_kernels(root):
    rows, pieces = [], []
    for arch in ARCHITECTURES:
        name = f'libggml-htp-v{arch}.so'
        data = (root / name).read_bytes()
        # ELF32, little-endian, ET_DYN, EM_HEXAGON.
        if (data[:6] != b'\x7fELF\x01\x01' or data[16:20] != b'\x03\x00\xa4\x00' or
                name.encode('ascii') + b'\x00' not in data or len(data) > 4 * 1024 * 1024):
            raise ValueError(f'Invalid Hexagon program {name}')
        if any(path in data for path in [b'/home/', b'/tmp/', b'/root/', b'/mnt/termux-home/']):
            raise ValueError(f'Host path leaked into {name}. Use tools/build-hexagon.sh.')
        rows.append(f'{arch} {len(data)} {hashlib.sha256(data).hexdigest()}\n')
        pieces.append(data)
    return ''.join(rows).encode('ascii'), b''.join(pieces)


def pack(root, dest):
    index, payload = read_kernels(root)
    (dest / INDEX).parent.mkdir(parents=True, exist_ok=True)
    (dest / INDEX).write_bytes(index)
    # Cap memory to an 8 MiB dictionary on low-memory phones.
    blob = lzma.compress(payload, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC32, preset=6)
    (dest / BUNDLE).write_bytes(blob)
    print(f'Compressed {len(payload):,} DSP bytes to {len(blob):,}')


def verify(root, archive):
    index, payload = read_kernels(root)
    if archive.read('assets/' + INDEX) != index:
        raise ValueError('Hexagon manifest differs from the local build')
    unpack = lzma.LZMADecompressor(lzma.FORMAT_XZ, memlimit=12 * 1024 * 1024)
    actual = unpack.decompress(archive.read('assets/' + BUNDLE), max_length=len(payload) + 1)
    if not unpack.eof or unpack.unused_data or actual != payload:
        raise ValueError('Hexagon kernels differ from the local build')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('input', type=Path)
    parser.add_argument('dest', type=Path)
    args = parser.parse_args()
    pack(args.input, args.dest)
