#!/usr/bin/env python3
"""Materialize only the Android provider sources pinned by this checkout. Never execute remote build scripts."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
REPO = "ccc007ccc/PocketOSC-extensions"
LOCK = ROOT / "app" / "engines" / "extensions.json"
PREFIXES = ("engine/src/main/kotlin/", "providers/src/main/kotlin/")


def digest(value):
    return hashlib.sha256(value).hexdigest()


def selected(path):
    return path.startswith(PREFIXES) and re.fullmatch(r"[a-zA-Z0-9_/]+\.kt", path) and "/io/pocketosc/extension/" in path


def pin(source):
    def git(*args):
        return subprocess.check_output(["git", "-c", f"safe.directory={source}", "-C", source, *args])
    revision = git("rev-parse", "HEAD").decode().strip()
    names = git("ls-tree", "-r", "--name-only", revision).decode().splitlines()
    files = {name: digest(git("show", f"{revision}:{name}")) for name in names if selected(name)}
    if not files or not all(any(name.startswith(p) for name in files) for p in PREFIXES):
        raise ValueError("Missing provider modules")
    print(json.dumps({"revision": revision, "files": files}, indent=2))


def materialize(target, local):
    lock = json.loads(LOCK.read_text(encoding="utf-8"))
    files = lock["files"]
    revision = lock["revision"]
    if not re.fullmatch("[a-f0-9]{40}", revision) or not files or not all(map(selected, files)):
        raise ValueError("Malformed extension source lock")
    contents = {}
    if all((local / name).is_file() for name in files):
        contents = {name: (local / name).read_bytes() for name in files}
    if any(digest(contents.get(name, b"")) != value for name, value in files.items()):
        url = f"https://codeload.github.com/{REPO}/tar.gz/{revision}"
        with urllib.request.urlopen(url, timeout=60) as response:
            archive = response.read(32 * 1024 * 1024)
        contents = {}
        with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as source:
            for entry in source:
                name = entry.name.partition("/")[2]
                if name in files and entry.isfile() and entry.size < 1024 * 1024:
                    if name in contents:
                        raise ValueError("Duplicate provider file")
                    contents[name] = source.extractfile(entry).read()
    if {name: digest(data) for name, data in contents.items()} != files:
        raise ValueError("Extension sources do not match app/engines/extensions.json")
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as directory:
        output = Path(directory) / "kotlin"
        for name, data in contents.items():
            path = output / name.split("/kotlin/", 1)[1]
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as writer:
                writer.write(data)
        if target.is_dir():
            shutil.rmtree(target)
        output.rename(target)
    print(f"Verified {len(files)} extension sources at {revision}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--pin", action="store_true", help="Print the lock for a reviewed local commit")
    cli.add_argument("--source", type=Path, default=ROOT.parent / "PocketOSC-extensions")
    args = cli.parse_args()
    if args.pin:
        pin(args.source.resolve())
    else:
        materialize(ROOT / "app/build/generated/extension-sources/kotlin", args.source.resolve())
