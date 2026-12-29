"""Check the public adapter download, including range and resume responses, without credentials."""
import argparse
from http.client import IncompleteRead
import io
import sys
import tempfile
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from zipfile import BadZipFile, ZipFile
import zlib

import engine_pack as pack


class ReleaseRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urlsplit(newurl)
        if url.scheme != 'https' or url.hostname not in {
            'github.com', 'release-assets.githubusercontent.com', 'objects.githubusercontent.com',
        }:
            raise ValueError('Unexpected GitHub release redirect')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def get(url, total, offset=None, end=None):
    first, last = (0, total - 1) if offset is None else (offset, end)
    data = bytearray()
    for attempt in range(3):
        try:
            # Bounded reads may return a short body without raising. Resume only
            # bytes from a validated response, and verify each new Content-Range.
            start = first + len(data) if data else offset
            data.extend(request_bytes(url, total, start, last if start is not None else None))
            missing = last - first + 1 - len(data)
            if not missing:
                return bytes(data)
            raise IncompleteRead(bytes(data), missing)
        except (OSError, IncompleteRead) as error:
            if attempt == 2 or (isinstance(error, HTTPError) and error.code not in (408, 429) and error.code < 500):
                raise
            print('Interrupted download, retrying from the pinned URL', file=sys.stderr)
            time.sleep(1 << attempt)


def request_bytes(url, total, offset, end):
    headers = {'Accept-Encoding': 'identity', 'User-Agent': 'PocketOSC-component-check'}
    length = total
    if offset is not None:
        headers['Range'] = f'bytes={offset}-{end}'
        length = end - offset + 1
    with build_opener(ReleaseRedirects()).open(Request(url, headers=headers), timeout=35) as r:
        if r.status != (200 if offset is None else 206) or r.headers.get('Content-Encoding', 'identity') != 'identity':
            raise ValueError(f'Unexpected response for {offset}-{end} (HTTP {r.status})')
        if offset is not None and r.headers.get('Content-Range') != f'bytes {offset}-{end}/{total}':
            raise ValueError(f'Bad Content-Range for {offset}-{end}')
        if int(r.headers.get('Content-Length', length)) != length:
            raise ValueError('Unexpected Content-Length')
        data = r.read(length + 1)
        if len(data) > length:
            raise ValueError('Oversized response')
        return data


def check(index, save):
    if index != pack.PUBLISHED.read_bytes():
        raise ValueError('This APK does not use the current public catalog')
    header, *rows = [line.split('\t') for line in index.decode('ascii').splitlines()]
    _, _, digest, size, name, url = header
    size = int(size)
    if (not 0 < size <= pack.MAX_ARCHIVE_BYTES or name != pack.filename(digest) or
            not url.startswith('https://github.com/ccc007ccc/PocketOSC/releases/download/') or
            url != pack.download_url(url.rpartition('/')[0], name)):
        raise ValueError('Invalid PocketOSC release URL or size')
    payload = get(url, size)
    pack.verify_published(index, payload)
    with ZipFile(io.BytesIO(payload)) as archive:
        for _, _, lib, length, sha, offset, count, compressed in rows:
            start = int(offset)
            end = start + int(count) - 1
            data = get(url, size, start, end)
            resume = start + int(count) // 2
            if (data != payload[start:end + 1] or pack.sha(data) != compressed or
                    get(url, size, resume, end) != data[resume - start:]):
                raise ValueError(f'Bad range or resume response for {lib}')
            raw = zlib.decompress(data, -zlib.MAX_WBITS)
            if len(raw) != int(length) or pack.sha(raw) != sha or raw != archive.read(lib):
                raise ValueError(f'Bad library digest for {lib}')
            print(f'PASS {lib} · HTTPS 206 · {count} bytes · resumed at {resume} · both SHA-256 digests')
    if save:
        out = pack.ROOT / 'app/build/outputs/engines'
        out.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=out) as tmp:
            path = Path(tmp) / name
            path.write_bytes(payload)
            path.replace(out / name)
    print(f'PASS {name} · {size:,} bytes · {digest}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', nargs='?', type=Path, default=pack.PUBLISHED, help='APK or inference.txt')
    parser.add_argument('--save', action='store_true', help='cache the verified archive for verify-apk.py')
    args = parser.parse_args()
    try:
        if args.source.suffix == '.apk':
            with ZipFile(args.source) as apk:
                index = apk.read('assets/inference.txt')
        else:
            index = args.source.read_bytes()
        check(index, args.save)
    except HTTPError as error:
        parser.error(f'GitHub download failed (HTTP {error.code})')
    except (ValueError, OSError, BadZipFile, KeyError, zlib.error, IncompleteRead) as error:
        parser.error(str(error))
