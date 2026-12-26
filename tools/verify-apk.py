"""Reject bundled model weights, private files and unexpected native runtimes."""

import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile

LICENSES = {'SAM-LICENSE.txt', 'QNN-LICENSE.pdf', 'QNN-NOTICE.txt',
            'ONNXRuntime-LICENSE.txt', 'ONNXRuntime-ThirdPartyNotices.txt',
            'ONNXRuntime-QNN-LICENSE.txt', 'ONNXRuntime-QNN-ThirdPartyNotices.txt'}
LIBRARIES = {'libQnnHtp', 'libQnnHtpPrepare', 'libQnnHtpV79Skel', 'libQnnHtpV79Stub',
             'libQnnSystem', 'libonnxruntime', 'libonnxruntime4j_jni', 'libonnxruntime_providers_qnn'}
PROFILES = {'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
PRIVATE = ('.mp4', '.webm', '.mov', '.mkv', '.avi', '.m4v', '.3gp', '.jpg', '.jpeg', '.heic',
           '.ass', '.srt', '.tsv', '.bin', '.log', '.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.pass')


def check(apk):
    manifest = Path(__file__).parent / 'qnn-probe/inputs.sha256'
    expected = {}
    for line in manifest.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ')
        if name.startswith('licenses/'):
            expected['assets/' + name] = digest
    if expected.keys() != {'assets/licenses/' + name for name in LICENSES}:
        raise ValueError('License list differs from the pinned inputs')
    assets = {'assets/controller.html', 'assets/controller.js', 'assets/controller.css',
              'assets/THIRD_PARTY_NOTICES.txt', 'assets/FIT1-NOTICES.md'} | expected.keys()
    required = {'lib/arm64-v8a/' + name + '.so' for name in LIBRARIES}
    with ZipFile(apk) as archive:
        entries = archive.namelist()
        if len(entries) != len(set(entries)):
            raise ValueError('duplicate entries')
        # Kotlin coroutines packages a class file under this name, unrelated to replay data.
        private = {s for s in entries if s != 'DebugProbesKt.bin' and s.lower().endswith(PRIVATE)}
        actual = {s for s in entries if s.startswith('assets/') and not s.endswith('/')} - PROFILES
        if private or actual != assets:
            raise ValueError(f'private, unexpected or missing files {sorted(private | (actual ^ assets))}')
        models = {s for s in entries if s.lower().endswith(('.onnx', '.onnx.data', '.task', '.tflite'))}
        runtime = {s for s in entries if Path(s).name.startswith(('libQnn', 'libonnxruntime'))}
        if models or runtime != required:
            raise ValueError(f'unexpected or missing entries {sorted(models | (runtime ^ required))}')
        for path, expected_hash in expected.items():
            digest = hashlib.sha256()
            with archive.open(path) as stream:
                for block in iter(lambda: stream.read(65536), b''):
                    digest.update(block)
            if digest.hexdigest() != expected_hash:
                raise ValueError(f'invalid digest for {path}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    args = parser.parse_args()
    try:
        check(args.apk)
    except ValueError as error:
        parser.error(str(error))
    print(f'PASS {args.apk}')
