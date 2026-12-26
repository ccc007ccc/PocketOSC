"""Check packaged assets, research runtimes and model digests before distribution."""

import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile

BASE = {
    'assets/pose_landmarker_full.task': '5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1',
    'assets/pose_landmarker_lite.task': '59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a',
}
RESEARCH = {
    'assets/efficientdet_lite0_fp16.tflite': '4b59100025bea1235a84c1038879a6cccc9f6c49f5e41144e91e74d99e780993',
    'assets/instanthmr-medium-fit1.onnx': '80ade00315dd38a3579c476a809efa3735374c0e127e9334d9cf05f5cf8a5311',
    'assets/mhr-body.onnx': 'eca2224d724f91b9e4f4bd7c86f6eafc74ab59ff0494bfb462e375cd04dac0fb',
}
LIBRARIES = {'libQnnHtp', 'libQnnHtpPrepare', 'libQnnHtpV79Skel', 'libQnnHtpV79Stub',
             'libQnnSystem', 'libonnxruntime', 'libonnxruntime4j_jni', 'libonnxruntime_providers_qnn'}
ASSETS = {'assets/controller.html', 'assets/THIRD_PARTY_NOTICES.txt',
          'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
PRIVATE = ('.mp4', '.webm', '.mov', '.mkv', '.avi', '.m4v', '.3gp', '.jpg', '.jpeg', '.heic',
           '.ass', '.srt', '.tsv', '.bin', '.log', '.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.pass')


def check(apk, research):
    expected = BASE | RESEARCH if research else BASE
    required = {'lib/arm64-v8a/' + name + '.so' for name in LIBRARIES} if research else set()
    with ZipFile(apk) as archive:
        entries = archive.namelist()
        if len(entries) != len(set(entries)):
            raise ValueError('duplicate entries')
        # Kotlin coroutines packages a class file under this name, unrelated to replay data.
        private = {s for s in entries if s != 'DebugProbesKt.bin' and s.lower().endswith(PRIVATE)}
        unknown = {s for s in entries if s.startswith('assets/') and not s.endswith('/')} - ASSETS - expected.keys()
        if private or unknown:
            raise ValueError(f'unexpected assets or private files {sorted(private | unknown)}')
        models = {s for s in entries if s.lower().endswith(('.onnx', '.onnx.data', '.task', '.tflite'))}
        runtime = {s for s in entries if Path(s).name.startswith(('libQnn', 'libonnxruntime'))}
        if models != expected.keys() or runtime != required:
            raise ValueError(f'unexpected or missing entries {sorted((models ^ expected.keys()) | (runtime ^ required))}')
        for path, expected_hash in expected.items():
            digest = hashlib.sha256()
            with archive.open(path) as stream:
                for block in iter(lambda: stream.read(65536), b''):
                    digest.update(block)
            if digest.hexdigest() != expected_hash:
                raise ValueError(f'invalid digest for {path}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('variant', choices=('standard', 'research'))
    parser.add_argument('apk', type=Path)
    args = parser.parse_args()
    try:
        check(args.apk, args.variant == 'research')
    except ValueError as error:
        parser.error(str(error))
    print(f'PASS {args.variant} {args.apk}')
