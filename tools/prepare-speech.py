"""Verify public sherpa-onnx examples and extract 16 kHz mono PCM for isolated tests."""

import hashlib
import io
from pathlib import Path
import urllib.request
import wave

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / '.local' / 'speech'
BASE = ('https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17'
        '/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/test_wavs')
FILES = {
    'zh': 'b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373',
    'en': 'eb1eb008904465b74c304aad8342e8c7d3c6e61ffe9f66adcaca9cf0f76a93f4',
    'ja': '460bd8dccb0d2a5f4e29c628f837be4082d13defc64c3fc21dd1b6bb0e119095',
    'ko': '0dc797a5c81ed30fc339d91f3da718ab02854e17ffa37cb93c4c039ac5c6bb9c',
    'yue': '0960b2db54ae202071d250e6462fbf74a3c863f0e3e7f01273e4939c996875a0',
}


def prepare(tag, sha256):
    with urllib.request.urlopen(f'{BASE}/{tag}.wav', timeout=45) as response:
        data = response.read(512_001)
    if hashlib.sha256(data).hexdigest() != sha256:
        raise ValueError(f'Unexpected {tag} sample')
    with wave.open(io.BytesIO(data)) as audio:
        if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate()) != (1, 2, 16_000):
            raise ValueError(f'Unexpected {tag} format')
        samples = audio.readframes(audio.getnframes())
    (DEST / f'sense-{tag}.pcm').write_bytes(samples)
    print(f'PASS {tag} {len(samples) / 32_000:.3f} s')


if __name__ == '__main__':
    DEST.mkdir(parents=True, exist_ok=True)
    for code, expected in FILES.items():
        prepare(code, expected)
