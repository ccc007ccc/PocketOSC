"""Reproduce the ARM64 ranges from pinned public Maven archives, or sign an update offline."""
import argparse
import base64
import hashlib
import os
from pathlib import Path
import struct
import subprocess
import zlib
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
GOOGLE = 'https://dl.google.com/dl/android/maven2/'
CENTRAL = 'https://repo.maven.apache.org/maven2/'
# Keep the order of prerequisites within each component. The DSP skeleton and EP
# are loaded by FastRPC and ONNX Runtime, never by the Java native loader.
INPUTS = [
    ('litert', '2.4.2', GOOGLE, 'com.google.ai.edge.litert', 'litert', ['LiteRt']),
    ('litert', '2.4.2', GOOGLE, 'com.google.ai.edge.litert', 'litert-gpu', ['LiteRtClGlAccelerator']),
    ('litert', '2.4.2', GOOGLE, 'com.google.ai.edge.litert', 'litert-api', ['litert_jni']),
    ('mediapipe', '1.5.0', GOOGLE, 'com.google.mediapipe', 'tasks-core', ['mediapipe_tasks_jni']),
    ('onnx', '1.30.0', CENTRAL, 'com.microsoft.onnxruntime', 'onnxruntime-android',
     ['onnxruntime', 'onnxruntime4j_jni']),
    ('qnn', '2.53.0', CENTRAL, 'com.qualcomm.qti', 'qnn-runtime',
     ['QnnSystem', 'QnnHtpV79Stub', 'QnnHtp', 'QnnHtpPrepare', 'QnnHtpV79Skel']),
    ('qnn', '2.9.0', CENTRAL, 'com.qualcomm.qti', 'onnxruntime-android-qnn', ['onnxruntime_providers_qnn']),
    # ASR contexts use QNN directly. Only V79 also supplies the Fit1 ONNX EP.
    *[(f'qnn-v{arch}', '2.53.0', CENTRAL, 'com.qualcomm.qti', 'qnn-runtime',
       ['QnnSystem', f'QnnHtpV{arch}Stub', 'QnnHtp', 'QnnHtpPrepare', f'QnnHtpV{arch}Skel'])
      for arch in (75, 81, 85)],
]
GOOGLE_PINS = {
    'litert-2.4.2.aar': 'd57fc1475b85bad770c9cfd3cf6fecb75cb7d9b74029b9f1da3a7f9c314a9bd8',
    'litert-gpu-2.4.2.aar': 'f6355da6dc6205abb07bac0838b8d9c1615bcd9171b7f7c27baec9440be7b57a',
    'litert-api-2.4.2.aar': '8673db1ce926297c72cda5012a9b45d2e8af0ce83ffbac2e3a0282a2f12c3085',
    'tasks-core-1.5.0.aar': '4ea4ba0b16442161e1aefed42143ca0ba1fe95c1c34e4e35911444760dec1fef',
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def manifest():
    pins = GOOGLE_PINS.copy()
    for line in (ROOT / 'tools/qnn-probe/inputs.sha256').read_text().splitlines():
        checksum, name = line.split('  ')
        pins[name] = checksum
    cache = Path(os.getenv('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
    rows = ['PocketOSC-v1\tarm64-v8a']
    for component, version, repo, group, artifact, names in INPUTS:
        filename = f'{artifact}-{version}.aar'
        url = f'{repo}{group.replace(".", "/")}/{artifact}/{version}/{filename}'
        if repo == GOOGLE:
            candidates = (cache / group / artifact / version).glob('*/' + filename)
        else:
            candidates = [ROOT / '.local/qnn' / filename]
        aar = next((path for path in candidates if path.is_file() and sha(path.read_bytes()) == pins[filename]), None)
        if aar is None:
            raise ValueError(f'Missing pinned {filename}. Fetch probe inputs and build the app first.')
        with ZipFile(aar) as archive, aar.open('rb') as stream:
            for name in names:
                lib = 'lib' + name + '.so'
                info = archive.getinfo('jni/arm64-v8a/' + lib)
                stream.seek(info.header_offset)
                header = stream.read(30)
                if header[:4] != b'PK\x03\x04' or info.compress_type != ZIP_DEFLATED:
                    raise ValueError(f'Expected raw DEFLATE for {lib}')
                offset = stream.tell() + sum(struct.unpack_from('<HH', header, 26))
                stream.seek(offset)
                packed = stream.read(info.compress_size)
                binary = archive.read(info)
                if zlib.decompress(packed, -15) != binary:
                    raise ValueError(f'Range mismatch for {lib}')
                rows.append('\t'.join(map(str, (component, version, lib, len(binary), sha(binary), url,
                                               offset, len(packed), aar.stat().st_size, sha(packed)))))
    return ('\n'.join(rows) + '\n').encode()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sign', type=Path, help='P-256 private key outside the repository. Updates the catalog and trust anchor.')
    args = parser.parse_args()
    data = manifest()
    target = ASSETS / 'runtimes.txt'
    if args.sign:
        if ROOT in args.sign.resolve().parents:
            parser.error('Store the signing key outside the checkout')
        key = str(args.sign)
        pub = subprocess.check_output(['openssl', 'pkey', '-in', key, '-pubout'])
        sig = subprocess.check_output(['openssl', 'dgst', '-sha256', '-sign', key], input=data)
        target.write_bytes(data)
        target.with_suffix('.pub').write_bytes(pub)
        target.with_suffix('.sig').write_bytes(base64.b64encode(sig) + b'\n')
    elif target.read_bytes() != data:
        parser.error('Signed runtime catalog differs from pinned archives')
    sig = base64.b64decode(target.with_suffix('.sig').read_bytes().strip(), validate=True)
    subprocess.run(['openssl', 'dgst', '-sha256', '-verify', target.with_suffix('.pub'),
                    '-signature', '/dev/stdin', target], input=sig, check=True)
    print('PASS verified runtime ranges and expanded libraries')


if __name__ == '__main__':
    main()
