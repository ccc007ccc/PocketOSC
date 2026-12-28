"""Build the standalone inference ZIP and its APK-pinned range manifest."""

import argparse
import hashlib
import io
import os
import re
import shutil
import struct
import subprocess
import tempfile
import zlib
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile, ZipInfo

INDEX = 'inference.txt'
ROOT = Path(__file__).resolve().parents[1]
PUBLISHED = ROOT / 'app/engines' / INDEX
NOTICES = ('THIRD_PARTY_NOTICES.txt', 'QNN-ASR-LICENSE.txt', 'QNN-ASR-NOTICE.txt')
VERSION = '1.0.0'
ARCHITECTURES = (73, 75, 79, 81, 85)
# Match EngineArchive and EngineCatalog on the phone.
MAX_ARCHIVE_BYTES = 32 * 1024 * 1024
MAX_LIBRARY_BYTES = 64 * 1024 * 1024


def sha(data):
    return hashlib.sha256(data).hexdigest()


def filename(digest):
    return f'PocketOSC-engine-{digest[:12]}-arm64.zip'


def check_public_build(native_dir, hexagon_dir):
    """An adapter built with the local QAIC stub must never acquire a public URL."""
    if hexagon_dir is not None:
        raise ValueError('Local Hexagon programs cannot be hosted')
    cache = (native_dir / 'CMakeCache.txt').read_text()
    graph = (native_dir / 'build.ninja').read_text()
    if ('POCKETOSC_HEXAGON:BOOL=OFF' not in cache.splitlines() or
            any(s in graph for s in ('htp_iface_stub.c', 'libpocketosc_hexagon.a', 'libggml-hexagon.a'))):
        raise ValueError('Hosted adapters require an SDK-free GGUF build')


def check_public_adapter(path, data):
    if any(s in data for s in (b'/home/', b'/tmp/', b'/root/', b'/mnt/', b'/data/data/',
                               b'htp_iface_', b'remote_handle64_invoke')):
        raise ValueError(f'Build path or local Hexagon stub in {path.name}')
    readelf = shutil.which('llvm-readelf') or shutil.which('readelf')
    if not readelf:
        raise ValueError('Checking hosted adapters requires llvm-readelf or readelf')
    deps = subprocess.check_output([readelf, '-dW', path], text=True, env={**os.environ, 'LC_ALL': 'C'})
    needed = set(re.findall(r'NEEDED.*?\[([^\]]+)\]', deps))
    if not needed or needed - {'libc.so', 'libdl.so', 'liblog.so', 'libm.so'}:
        raise ValueError(f'Unexpected native dependencies in {path.name}: {sorted(needed)}')


def source_files(native_dir, qnn_asr, hexagon_dir, hosted=False):
    """An explicit allowlist keeps stale objects and SDK files out of the ZIP."""
    if hosted:
        check_public_build(native_dir, hexagon_dir)
    libraries = [('gguf', 'libpocketosc_mt.so')]
    if qnn_asr:
        libraries.append(('qnn-asr', 'libpocketosc_qnn_asr.so'))
    for group, name in libraries:
        data = (native_dir / name).read_bytes()
        # ELF64, little-endian, ET_DYN, EM_AARCH64.
        if data[:6] != b'\x7fELF\x02\x01' or data[16:20] != b'\x03\x00\xb7\x00':
            raise ValueError(f'Invalid ARM64 adapter {name}')
        if hosted:
            check_public_adapter(native_dir / name, data)
        yield group, name, data
    if hexagon_dir is not None:
        for arch in ARCHITECTURES:
            name = f'libggml-htp-v{arch}.so'
            data = (hexagon_dir / name).read_bytes()
            # ELF32, little-endian, ET_DYN, EM_HEXAGON.
            if (data[:6] != b'\x7fELF\x01\x01' or data[16:20] != b'\x03\x00\xa4\x00' or
                    name.encode('ascii') + b'\x00' not in data or len(data) > 4 * 1024 * 1024):
                raise ValueError(f'Invalid Hexagon program {name}')
            if any(p in data for p in (b'/home/', b'/tmp/', b'/root/', b'/mnt/termux-home/')):
                raise ValueError(f'Host path leaked into {name}. Use tools/build-hexagon.sh.')
            yield f'gguf-htp-v{arch}', name, data
    for name in NOTICES:
        data = (ROOT / 'app/src/main/assets' / name).read_bytes()
        if not data.decode('utf-8').strip() or len(data) > 256 * 1024:
            raise ValueError(f'Invalid license or notice {name}')
        yield None, f'assets/{name}', data


def download_url(base, name):
    if not base:
        return '-'
    url = urlsplit(base)
    if (not base.startswith('https://') or not url.hostname or url.username is not None or
            not base.isascii() or url.port == 0 or
            re.search(r'[\x00-\x20\x7f?#\\<>"^\x60{|}]|%(?![0-9a-fA-F]{2})', base) or
            re.search(r'[\[\]]', url.path) or '_' in url.hostname):
        raise ValueError('engineBaseUrl requires an HTTPS prefix without credentials, query or fragment')
    return base.rstrip('/') + '/' + name


def build_zip(files):
    # Fixed order, metadata and timestamps. Each file is independently inflatable.
    buffer = io.BytesIO()
    with ZipFile(buffer, 'w', allowZip64=False) as archive:
        for _, name, data in files:
            info = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100444 << 16
            archive.writestr(info, data, compress_type=ZIP_DEFLATED, compresslevel=9)
    return buffer.getvalue()


def describe(payload, files, base):
    """Check local build bytes and independently decode the exact ranges used by Android."""
    if len(payload) > MAX_ARCHIVE_BYTES:
        raise ValueError('Inference ZIP exceeds the Android import limit')
    digest = sha(payload)
    bundle = filename(digest)
    rows = [('PocketOSC-engines-v1', 'arm64-v8a', digest, len(payload), bundle, download_url(base, bundle))]
    with ZipFile(io.BytesIO(payload)) as archive:
        if archive.namelist() != [name for _, name, _ in files] or archive.comment:
            raise ValueError('Unexpected inference ZIP entries or metadata')
        next_offset = 0
        for group, name, expected in files:
            info = archive.getinfo(name)
            if (info.compress_type != ZIP_DEFLATED or info.flag_bits or info.extra or info.comment or
                    info.file_size > MAX_LIBRARY_BYTES or info.file_size != len(expected) or
                    info.header_offset != next_offset):
                raise ValueError(f'Invalid ZIP entry {name}')
            # The HTTP Range response contains only the raw DEFLATE stream.
            encoded = name.encode('ascii')
            header = struct.pack('<4s5H3I2H', b'PK\x03\x04', 20, 0, ZIP_DEFLATED, 0, 33,
                                 info.CRC, info.compress_size, info.file_size, len(encoded), 0) + encoded
            offset = info.header_offset + len(header)
            if payload[info.header_offset:offset] != header:
                raise ValueError(f'Unexpected local ZIP header for {name}')
            next_offset = offset + info.compress_size
            packed = payload[offset:next_offset]
            decoder = zlib.decompressobj(-zlib.MAX_WBITS)
            if (decoder.decompress(packed, len(expected) + 1) != expected or not decoder.eof or
                    decoder.unused_data or decoder.unconsumed_tail or archive.read(info) != expected):
                raise ValueError(f'Inference range differs from local build for {name}')
            if group is not None:  # Notices travel with the ZIP and also ship in the APK.
                rows.append((group, VERSION, name, len(expected), sha(expected), offset, len(packed), sha(packed)))
        if next_offset != archive.start_dir:
            raise ValueError('Unexpected data before the ZIP directory')
    return bundle, ''.join('\t'.join(map(str, row)) + '\n' for row in rows).encode('ascii')


def verify_published(index, payload):
    """Check the fixed release independently of any stale local CMake output."""
    if index != PUBLISHED.read_bytes() or len(payload) > MAX_ARCHIVE_BYTES:
        raise ValueError('Expected the pinned public inference catalog')
    header = index.decode('ascii').partition('\n')[0].split('\t')
    if len(header) != 6 or header[2] != sha(payload) or int(header[3]) != len(payload):
        raise ValueError('Public inference ZIP does not match the signed application')
    base = header[5].rpartition('/')[0]
    expected = [('gguf', 'libpocketosc_mt.so'), ('qnn-asr', 'libpocketosc_qnn_asr.so')]
    expected.extend((None, 'assets/' + name) for name in NOTICES)
    with ZipFile(io.BytesIO(payload)) as archive:
        if (archive.namelist() != [name for _, name in expected] or
                any(entry.file_size > MAX_LIBRARY_BYTES for entry in archive.infolist())):
            raise ValueError('Unexpected public ZIP contents')
        files = [(group, name, archive.read(name)) for group, name in expected]
    _, actual = describe(payload, files, base)
    if actual != index:
        raise ValueError('Invalid public inference manifest or slice hashes')


def verify(index, native_dir, qnn_asr, hexagon_dir, output_dir, bundle=None):
    header = index.decode('ascii').partition('\n')[0].split('\t')
    if len(header) != 6 or not re.fullmatch('[0-9a-f]{64}', header[2]):
        raise ValueError('Invalid inference manifest header')
    name = filename(header[2])
    base = '' if header[5] == '-' else header[5].rpartition('/')[0]
    path = bundle or output_dir / name
    if index == PUBLISHED.read_bytes():
        if hexagon_dir is not None:
            raise ValueError('The published archive excludes local Hexagon kernels')
        if not path.is_file():
            raise ValueError(f'Missing {name}. Run python3 tools/verify-engine-host.py --save or use --engine-pack.')
        if path.stat().st_size != int(header[3]):
            raise ValueError('Wrong published inference ZIP length')
        verify_published(index, path.read_bytes())
        print(f'PASS {name}, pinned release, two runtime ranges and {len(NOTICES)} notices')
        return path
    if path.stat().st_size > MAX_ARCHIVE_BYTES:
        raise ValueError('Unexpected inference ZIP size')
    files = list(source_files(native_dir, qnn_asr, hexagon_dir, hosted=bool(base)))
    _, expected = describe(path.read_bytes(), files, base)
    if expected != index:
        raise ValueError('Inference ZIP does not match the APK manifest')
    print(f'PASS {name}, {len(files) - len(NOTICES)} runtime ranges and {len(NOTICES)} notices')
    return path


def package(args):
    files = list(source_files(args.native_dir, args.qnn_asr, args.hexagon_dir, hosted=bool(args.base_url)))
    payload = build_zip(files)
    name, index = describe(payload, files, args.base_url)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    args.assets_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output_dir) as work:
        temp = Path(work) / name
        temp.write_bytes(payload)
        temp.replace(args.output_dir / name)
        manifest = Path(work) / INDEX
        manifest.write_bytes(index)
        manifest.replace(args.assets_dir / INDEX)
    for old in args.output_dir.glob('PocketOSC-engine-*-arm64.zip'):
        if old.name != name and re.fullmatch(r'PocketOSC-engine-[0-9a-f]{12}-arm64\.zip', old.name):
            old.unlink()
    print(f'{name} · {len(files)} files · {len(payload):,} bytes')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--native-dir', type=Path, required=True)
    parser.add_argument('--assets-dir', type=Path, required=True)
    parser.add_argument('--output-dir', type=Path, required=True)
    parser.add_argument('--base-url', default='')
    parser.add_argument('--hexagon-dir', type=Path)
    parser.add_argument('--qnn-asr', action='store_true')
    try:
        package(parser.parse_args())
    except (ValueError, OSError, BadZipFile, zlib.error, subprocess.CalledProcessError) as error:
        parser.error(str(error))
