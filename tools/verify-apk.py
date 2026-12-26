"""Check packaged assets, research runtimes and model digests before distribution."""

import argparse
import hashlib
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

BASE = {
    'assets/pose_landmarker_full.task': '5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1',
    'assets/pose_landmarker_lite.task': '59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a',
}
FIT1_MODELS = {'efficientdet_lite0_fp16.tflite', 'instanthmr-medium-fit1.onnx', 'mhr-body.onnx'}
LICENSES = {'SAM-LICENSE.txt', 'QNN-LICENSE.pdf', 'QNN-NOTICE.txt',
            'ONNXRuntime-LICENSE.txt', 'ONNXRuntime-ThirdPartyNotices.txt',
            'ONNXRuntime-QNN-LICENSE.txt', 'ONNXRuntime-QNN-ThirdPartyNotices.txt'}
LIBRARIES = {'libQnnHtp', 'libQnnHtpPrepare', 'libQnnHtpV79Skel', 'libQnnHtpV79Stub',
             'libQnnSystem', 'libonnxruntime', 'libonnxruntime4j_jni', 'libonnxruntime_providers_qnn'}
PROFILES = {'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
PRIVATE = ('.mp4', '.webm', '.mov', '.mkv', '.avi', '.m4v', '.3gp', '.jpg', '.jpeg', '.heic',
           '.ass', '.srt', '.tsv', '.bin', '.log', '.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.pass')


def fit1_assets():
    manifest = Path(__file__).parent / 'qnn-probe/inputs.sha256'
    pinned = {}
    for line in manifest.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ')
        if not name.endswith('.aar'):
            pinned[name] = digest
    if pinned.keys() != FIT1_MODELS | {'licenses/' + name for name in LICENSES}:
        raise ValueError('Fit1 model or license list differs from the pinned inputs')
    return {'assets/' + name: digest for name, digest in pinned.items()}


def check(apk, fit1):
    expected = BASE | fit1_assets() if fit1 else BASE
    assets = {'assets/controller.html', 'assets/THIRD_PARTY_NOTICES.txt'} | expected.keys()
    if fit1:
        assets.add('assets/FIT1-NOTICES.md')
    required = {'lib/arm64-v8a/' + name + '.so' for name in LIBRARIES} if fit1 else set()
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
        expected_models = expected.keys() - {'assets/licenses/' + name for name in LICENSES}
        if models != expected_models or runtime != required:
            raise ValueError(f'unexpected or missing entries {sorted((models ^ expected_models) | (runtime ^ required))}')
        for path in models:
            if archive.getinfo(path).compress_type != ZIP_STORED:
                raise ValueError(f'model must be uncompressed for direct access: {path}')
        for path, expected_hash in expected.items():
            digest = hashlib.sha256()
            with archive.open(path) as stream:
                for block in iter(lambda: stream.read(65536), b''):
                    digest.update(block)
            if digest.hexdigest() != expected_hash:
                raise ValueError(f'invalid digest for {path}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('variant', choices=('standard', 'fit1', 'research'))
    parser.add_argument('apk', type=Path)
    args = parser.parse_args()
    try:
        check(args.apk, args.variant != 'standard')
    except ValueError as error:
        parser.error(str(error))
    print(f'PASS {args.variant} {args.apk}')
