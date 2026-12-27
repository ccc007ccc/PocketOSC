"""Reject bundled model weights, private files and unexpected native runtimes."""

import argparse
import base64
import hashlib
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

LICENSES = {'SAM-LICENSE.txt', 'QNN-LICENSE.pdf', 'QNN-NOTICE.txt',
            'ONNXRuntime-LICENSE.txt', 'ONNXRuntime-ThirdPartyNotices.txt',
            'ONNXRuntime-QNN-LICENSE.txt', 'ONNXRuntime-QNN-ThirdPartyNotices.txt'}
BASE_LIBRARIES = {'libpocketosc_mt.so', 'libandroidx.graphics.path.so', 'libimage_processing_util_jni.so',
                  'libsurface_util_jni.so', 'libglasmio_liquid_menu_sdf.so'}
SOURCE_ASSETS = {'assets/runtimes.txt', 'assets/runtimes.sig', 'assets/runtimes.pub',
                 'assets/web/controller.html', 'assets/web/controller.js', 'assets/web/controller-i18n.js', 'assets/web/controller.css',
                 'assets/THIRD_PARTY_NOTICES.txt', 'assets/FIT1-NOTICES.md',
                 'assets/QNN-ASR-LICENSE.txt', 'assets/QNN-ASR-NOTICE.txt'}
QNN_ASR_LIBRARY = 'lib/arm64-v8a/libpocketosc_qnn_asr.so'
PROFILES = {'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
BENCHMARK_PCM_SHA256 = 'c2bc16d40d5ea85099cf630bebf936a39784425746b4ad6f2c9a5cad449c20fa'
BENCHMARK_PCM_BYTES = 94_560
MEDIA = ('.aac', '.aif', '.aiff', '.amr', '.flac', '.m4a', '.mp3', '.oga', '.ogg', '.opus', '.pcm', '.wav')
PRIVATE = ('.mp4', '.webm', '.mov', '.mkv', '.avi', '.m4v', '.3gp', '.jpg', '.jpeg', '.heic',
           '.ass', '.srt', '.tsv', '.bin', '.log', '.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.pass')


def check(apk, qnn_asr=False):
    manifest = Path(__file__).parent / 'qnn-probe/inputs.sha256'
    expected = {}
    for line in manifest.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ')
        if name.startswith('licenses/'):
            expected['assets/' + name] = digest
    if expected.keys() != {'assets/licenses/' + name for name in LICENSES}:
        raise ValueError('License list differs from the pinned inputs')
    for name in SOURCE_ASSETS:
        expected[name] = hashlib.sha256((manifest.parents[2] / 'app/src/main' / name).read_bytes()).hexdigest()
    assets = set(expected)
    required = {'lib/arm64-v8a/' + name for name in BASE_LIBRARIES}
    if qnn_asr:
        required.add(QNN_ASR_LIBRARY)
    with ZipFile(apk) as archive:
        entries = archive.namelist()
        if len(entries) != len(set(entries)):
            raise ValueError('duplicate entries')
        # Kotlin coroutines packages a class file under this name, unrelated to replay data.
        private = {s for s in entries if s != 'DebugProbesKt.bin' and s.lower().endswith(PRIVATE)}
        actual = {s for s in entries if s.startswith('assets/') and not s.endswith('/')} - PROFILES
        if private or actual != assets:
            raise ValueError(f'private, unexpected or missing files {sorted(private | (actual ^ assets))}')
        fixtures = {s for s in entries if s.lower().endswith(MEDIA)}
        if len(fixtures) != 1:
            raise ValueError(f'unexpected or missing benchmark audio {sorted(fixtures)}')
        # Release builds shorten resource file names. Pin the content and file type.
        (fixture,) = fixtures
        if not fixture.startswith('res/') or not fixture.endswith('.pcm') or archive.getinfo(fixture).file_size != BENCHMARK_PCM_BYTES:
            raise ValueError(f'invalid benchmark audio entry {fixture}')
        expected[fixture] = BENCHMARK_PCM_SHA256
        models = {s for s in entries if s.lower().endswith(('.onnx', '.onnx.data', '.task', '.tflite', '.gguf', '.i32', '.f32', '.int8', '.sfc'))}
        runtime = {s for s in entries if s.lower().endswith(('.so', '.aar', '.task', '.apk'))}
        if models or runtime != required:
            raise ValueError(f'unexpected or missing entries {sorted(models | (runtime ^ required))}')
        with tempfile.TemporaryDirectory() as temporary:
            catalog = Path(temporary) / 'catalog.txt'
            key = Path(temporary) / 'runtime.pub'
            catalog.write_bytes(archive.read('assets/runtimes.txt'))
            key.write_bytes(archive.read('assets/runtimes.pub'))
            signature = base64.b64decode(archive.read('assets/runtimes.sig').strip(), validate=True)
            result = subprocess.run(['openssl', 'dgst', '-sha256', '-verify', key, '-signature', '/dev/stdin', catalog],
                                    input=signature, capture_output=True)
            if result.returncode:
                raise ValueError('invalid runtime catalog signature')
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
    parser.add_argument('--qnn-asr', action='store_true', help='require the optional QNN ASR adapter')
    args = parser.parse_args()
    try:
        check(args.apk, qnn_asr=args.qnn_asr)
    except ValueError as error:
        parser.error(str(error))
    print(f'PASS {args.apk}')
