"""Verify the lightweight APK and the matching standalone inference ZIP."""

import argparse
import base64
import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import zlib
from pathlib import Path
from zipfile import BadZipFile, ZipFile

import engine_pack

LICENSES = {'SAM-LICENSE.txt', 'QNN-LICENSE.pdf', 'QNN-NOTICE.txt',
            'ONNXRuntime-LICENSE.txt', 'ONNXRuntime-ThirdPartyNotices.txt',
            'ONNXRuntime-QNN-LICENSE.txt', 'ONNXRuntime-QNN-ThirdPartyNotices.txt'}
BASE_LIBRARIES = {'libandroidx.graphics.path.so', 'libimage_processing_util_jni.so', 'libconscrypt_jni.so',
                  'libsurface_util_jni.so', 'libglasmio_liquid_menu_sdf.so'}
SOURCE_ASSETS = {'assets/runtimes.txt', 'assets/runtimes.sig', 'assets/runtimes.pub', 'assets/hexagon.txt',
                 'assets/web/controller.html', 'assets/web/controller.js', 'assets/web/controller-i18n.js', 'assets/web/controller.css',
                 'assets/web/controller-library.js', 'assets/web/controller-services.js', 'assets/web/controller-mic.js', 'assets/web/controller-pcm.js',
                 'assets/THIRD_PARTY_NOTICES.txt', 'assets/FIT1-NOTICES.md',
                 'assets/QNN-ASR-LICENSE.txt', 'assets/QNN-ASR-NOTICE.txt'}
ENGINE_INDEX = 'assets/' + engine_pack.INDEX
PROFILES = {'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
BENCHMARK_PCM_SHA256 = 'c2bc16d40d5ea85099cf630bebf936a39784425746b4ad6f2c9a5cad449c20fa'
BENCHMARK_PCM_BYTES = 94_560
ROOT = Path(__file__).resolve().parents[1]
MEDIA = set((ROOT / 'tools/media-extensions.txt').read_text(encoding='ascii').split())
# Libraries supply PNG controls and the unshrunk debug APK includes Glasmio WebP animations.
PRIVATE = tuple(MEDIA - {'.png', '.webp', '.pcm'}) + (
    '.ass', '.srt', '.tsv', '.bin', '.log', '.jks', '.keystore', '.p12', '.pfx', '.pem', '.key', '.pass')
BUILD = ROOT / 'app/build'
BRIDGES = {'libpocketosc_mt.so': ('CpuNative', 'OfflineCpu.kt'),
           'libpocketosc_qnn_asr.so': ('QnnAsrNative', 'QnnAsr.kt')}


def check_native(archive, lib, directory, readelf):
    path = Path(directory) / Path(lib).name
    contents = archive.read(lib)
    # ELFCLASS64, little-endian, ET_DYN and EM_AARCH64.
    if contents[:6] != b'\x7fELF\x02\x01' or contents[16:20] != b'\x03\x00\xb7\x00':
        raise ValueError(f'{lib}: expected an AArch64 shared object')
    path.write_bytes(contents)
    headers = subprocess.check_output([readelf, '-lW', path], text=True)
    loads = [line.split() for line in headers.splitlines() if line.strip().startswith('LOAD ')]
    if not loads or any(int(row[-1], 0) < 16384 for row in loads):
        raise ValueError(f'{lib}: requires 16 KiB LOAD segment alignment')
    if path.name not in BRIDGES:
        return
    if path.name == 'libpocketosc_mt.so':
        dependencies = subprocess.check_output([readelf, '-dW', path], text=True)
        if re.search(r'NEEDED.*\[(?:libvulkan|libcdsprpc|libadsprpc)\.so\]', dependencies):
            raise ValueError(f'{lib}: optional accelerators must not prevent CPU startup')
    cls, file = BRIDGES[path.name]
    source = (ROOT / 'app/src/main/kotlin/io/pocketosc/translation' / file).read_text(encoding='utf-8')
    methods = re.findall(r'\bexternal\s+fun\s+(\w+)\(', source)
    expected = {f'Java_io_pocketosc_translation_{cls}_{name}' for name in methods}
    exports = subprocess.check_output([readelf, '--dyn-syms', '-W', path], text=True)
    actual = {line.split()[-1] for line in exports.splitlines()
              if ' Java_' in line and ' UND ' not in line}
    if not expected or actual != expected:
        raise ValueError(f'{lib}: JNI exports differ from {file}: {sorted(actual ^ expected)}')


def check_release_images(archive, resources):
    # AAPT2 shortens filenames. Resolve each packaged bitmap back to its resource name.
    # PocketOSC uses vector icons. The release only retains AppCompat control drawables.
    images = {name for name in archive.namelist() if name.lower().endswith(('.png', '.webp'))}
    controls = set()
    current = ''
    for line in resources.splitlines():
        entry = re.match(r'\s*resource 0x[0-9a-fA-F]+ (\S+)', line)
        if entry:
            current = entry[1]
        elif current.startswith('drawable/abc_'):
            image = re.search(r'\(file\) (res/\S+\.png)\b', line)
            if image:
                controls.add(image[1])
    if images != controls:
        raise ValueError(f'unexpected or missing release images {sorted(images ^ controls)}')


def check_release(apk, engines):
    """Check the final, signed distribution with the same SDK used to build it."""
    gradle = (ROOT / 'app/build.gradle').read_text(encoding='utf-8')

    def setting(name):
        match = re.search(rf"(?m)^\s*{name}\s*=\s*['\"]?([\w.-]+)", gradle)
        if not match:
            raise ValueError(f'Missing build setting: {name}')
        return match[1]

    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk:
        raise ValueError('--release requires ANDROID_HOME')
    tools = Path(sdk) / 'build-tools' / setting('buildToolsVersion')
    subprocess.run([tools / 'apksigner', 'verify', apk], check=True)
    subprocess.run([tools / 'zipalign', '-c', '-P', '16', '4', apk], check=True)
    info = subprocess.check_output([tools / 'aapt2', 'dump', 'badging', apk], text=True)
    expected = [
        f"package: name='io.pocketosc' versionCode='{setting('versionCode')}' versionName='{setting('versionName')}'",
        f"minSdkVersion:'{setting('minSdk')}'", f"targetSdkVersion:'{setting('targetSdk')}'",
        "native-code: 'arm64-v8a'", "launchable-activity: name='io.pocketosc.MainActivity'",
    ]
    for prefix in expected:
        if not any(line.startswith(prefix) for line in info.splitlines()):
            raise ValueError(f'Unexpected release manifest, expected {prefix}')
    if 'application-debuggable' in info or 'application-testOnly' in info:
        raise ValueError('Debug or test APK')
    locales = next((line for line in info.splitlines() if line.startswith('locales:')), '')
    if set(re.findall(r"'([^']+)'", locales)) - {'--_--'} != {'zh', 'en', 'ja', 'ko'}:
        raise ValueError(f'Unexpected packaged languages: {locales}')
    readelf = shutil.which('llvm-readelf') or shutil.which('readelf')
    if not readelf:
        raise ValueError('--release requires llvm-readelf or readelf')
    with ZipFile(apk) as archive, ZipFile(engines) as pack, tempfile.TemporaryDirectory() as directory:
        resources = subprocess.check_output([tools / 'aapt2', 'dump', 'resources', apk], text=True)
        check_release_images(archive, resources)
        for lib in archive.namelist():
            if lib.endswith('.so'):
                check_native(archive, lib, directory, readelf)
        for lib in pack.namelist():
            # Hexagon DSP images are validated as ELF32 by engine_pack.verify.
            if lib in BRIDGES:
                check_native(pack, lib, directory, readelf)
    print('PASS release signature, manifest, packaged locales, UI images, JNI exports and 16 KiB alignment')


def check(apk, qnn_asr=False, hexagon=False, engines=None):
    manifest = ROOT / 'tools/qnn-probe/inputs.sha256'
    expected = {}
    for line in manifest.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ')
        if name.startswith('licenses/'):
            expected['assets/' + name] = digest
    if expected.keys() != {'assets/licenses/' + name for name in LICENSES}:
        raise ValueError('License list differs from the pinned inputs')
    for name in SOURCE_ASSETS:
        expected[name] = hashlib.sha256((ROOT / 'app/src/main' / name).read_bytes()).hexdigest()
    assets = set(expected) | {ENGINE_INDEX}
    required = {'lib/arm64-v8a/' + name for name in BASE_LIBRARIES}
    with ZipFile(apk) as archive:
        entries = archive.namelist()
        if len(entries) != len(set(entries)):
            raise ValueError('duplicate entries')
        # Kotlin coroutines packages a class file under this name, unrelated to replay data.
        private = {s for s in entries if s != 'DebugProbesKt.bin' and s.lower().endswith(PRIVATE)}
        actual = {s for s in entries if s.startswith('assets/') and not s.endswith('/')} - PROFILES
        if private or actual != assets:
            raise ValueError(f'private, unexpected or missing files {sorted(private | (actual ^ assets))}')
        fixtures = {s for s in entries if s.lower().endswith('.pcm')}
        if len(fixtures) != 1:
            raise ValueError(f'unexpected or missing benchmark audio {sorted(fixtures)}')
        # Release builds shorten resource file names. Pin the content and file type.
        (fixture,) = fixtures
        if not fixture.startswith('res/') or not fixture.endswith('.pcm') or archive.getinfo(fixture).file_size != BENCHMARK_PCM_BYTES:
            raise ValueError(f'invalid benchmark audio entry {fixture}')
        expected[fixture] = BENCHMARK_PCM_SHA256
        models = {s for s in entries if s.lower().endswith(('.onnx', '.onnx.data', '.task', '.tflite', '.gguf', '.i32', '.f32', '.int8', '.sfc'))}
        runtime = {s for s in entries if s.lower().endswith(('.so', '.aar', '.task', '.apk', '.xz', '.zip'))}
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
        if archive.getinfo(ENGINE_INDEX).file_size > 16 * 1024:
            raise ValueError('Unexpected inference manifest size')
        index = archive.read(ENGINE_INDEX)
        return engine_pack.verify(index, BUILD / 'pocketosc-native', qnn_asr,
                                  ROOT / '.local/translation/hexagon/lib' if hexagon else None,
                                  BUILD / 'outputs/engines', engines)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--engine-pack', type=Path, help='ZIP path, defaults to the APK-pinned file in app/build/outputs/engines/')
    parser.add_argument('--hexagon', action='store_true', help='verify GGUF DSP kernels in the inference ZIP')
    parser.add_argument('--qnn-asr', action='store_true', help='require the optional QNN ASR adapter')
    parser.add_argument('--release', action='store_true', help='also check the signed release using SDK tools and readelf')
    args = parser.parse_args()
    try:
        engines = check(args.apk, qnn_asr=args.qnn_asr, hexagon=args.hexagon, engines=args.engine_pack)
        if args.release:
            check_release(args.apk, engines)
    except (ValueError, OSError, BadZipFile, zlib.error, subprocess.CalledProcessError) as error:
        parser.error(str(error))
    print(f'PASS {args.apk}')
