"""Check the PocketOSC checkout without building the app or fetching any dependencies."""

import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from functools import lru_cache
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
MAIN = Path("app/src/main")
WEB = MAIN / "assets/web"
APP = MAIN / "kotlin/io/pocketosc"
FIXTURES = {Path("examples/extension-demo/dictionary.pocketoscx"), Path("gradle/wrapper/gradle-wrapper.jar"), MAIN / "res/raw/offline_benchmark_speech.pcm",
            Path("docs/images/android-en.webp"), Path("docs/images/android-zh.webp")}
SCHEMAS = ("extension-channel.schema.json", "extension-index-entry.schema.json",
           "extension-index.schema.json", "extension-manifest.schema.json")
MEDIA = (ROOT / "tools/media-extensions.txt").read_text(encoding="ascii").split()
LOCAL = (".apk .pocketoscx .idsig .apks .aab .aar .so .jar .gguf .tflite .task .onnx .onnx.data .bin .safetensors "
         ".srt .ass .tsv .jks .keystore .p12 .pfx .pem .key .pass .log .pyc").split() + MEDIA


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def checkout():
    listing = subprocess.check_output(
        ["git", "-c", f"safe.directory={ROOT}", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT,
    )
    return {Path(name.decode("utf-8")) for name in listing.split(b"\0") if name}


def package_errors(path):
    parts = path.parts
    language = "kotlin" if path.suffix == ".kt" else "java"
    try:
        source_index = parts.index("src")
    except ValueError:
        source_index = -1
    if (source_index < 1 or source_index + 3 >= len(parts) or
            parts[source_index + 2] != language or not parts[source_index + 3:-1]):
        yield f"{path}: expected <module>/src/<sourceSet>/{language}/<package path>/"
        return
    module = parts[:source_index]
    if module in {("app",), ("core",), ("extension-protocol",)}:
        if parts[source_index + 3:source_index + 5] != ("io", "pocketosc"):
            yield f"{path}: expected io.pocketosc package in {module[0]}"
    elif module != ("examples", "lan-extension-server"):
        yield f"{path}: unrecognized source module"
    source = read(path)
    expected = ".".join(parts[source_index + 3:-1])
    if re.findall(r"(?m)^package\s+([\w.]+)", source) != [expected]:
        yield f"{path}: expected package {expected}"
    if module in {("core",), ("extension-protocol",)} and re.search(r"\b(?:androidx?|com\.android)\.", source):
        yield f"{path}: keep Android code in app"


@lru_cache(maxsize=None)
def heading_ids(path):
    """GitHub-style anchors for the ATX headings used in the project guides."""
    anchors = set()
    fence = None
    for line in read(path).splitlines():
        if fence:
            if line.strip().startswith(fence):
                fence = None
            continue
        if line.strip().startswith(("```", "~~~")):
            fence = line.strip()[:3]
            continue
        heading = re.match(r"^#{1,6}\s+(.+)", line)
        if not heading:
            continue
        base = re.sub(r"[^\w -]", "", heading[1].strip().lower()).replace(" ", "-")
        anchor = base
        suffix = 0
        while anchor in anchors:
            suffix += 1
            anchor = f"{base}-{suffix}"
        anchors.add(anchor)
    return anchors


def broken_links(path, files):
    for link in re.findall(r"\]\(([^)\s]+)\)", read(path)):
        url = urlsplit(link)
        if url.scheme or url.netloc:
            continue
        target = (ROOT / path.parent / unquote(url.path)).resolve() if url.path else ROOT / path
        if ROOT not in target.parents or target.relative_to(ROOT) not in files:
            yield f"{path}: missing or untracked link {link}"
        elif url.fragment and target.suffix == ".md" and target.is_file():
            if unquote(url.fragment) not in heading_ids(target.relative_to(ROOT)):
                yield f"{path}: missing section {link}"


def project_errors(files):
    for name in SCHEMAS:
        guide_schema = ROOT / "docs" / name
        template_schema = ROOT / "extension-index-template/schema" / name
        if not guide_schema.is_file() or not template_schema.is_file() or guide_schema.read_bytes() != template_schema.read_bytes():
            yield f"docs/{name}: schema differs from extension-index-template/schema/{name}"

    # Test ordinary and uppercase filenames even when no replay files exist locally.
    probes = {f"frame{suffix}" for ext in MEDIA for suffix in (ext, ext.upper())}
    ignored = subprocess.run(
        ["git", "-c", f"safe.directory={ROOT}", "check-ignore", "--no-index", "--stdin"],
        cwd=ROOT, input="\n".join(sorted(probes)) + "\n", text=True, stdout=subprocess.PIPE,
    )
    if ignored.returncode not in (0, 1):
        ignored.check_returncode()
    for name in sorted(probes - set(ignored.stdout.splitlines())):
        yield f".gitignore: missing media rule for {name}"

    tracked = files | {parent for path in files for parent in path.parents}
    for path in sorted(files):
        if not (ROOT / path).is_file() or (ROOT / path).is_symlink():
            yield f"{path}: missing source file or symbolic link"
            continue
        if path not in FIXTURES and (path.name.lower().endswith(tuple(LOCAL)) or
                path.match("PocketOSC-engine-*.zip") or path.match("app/src/*/assets/inference.txt") or
                path.name in {"local.properties", "keystore.properties", ".env"} or path.name.startswith(".env.") or
                {".local", ".gradle", ".kotlin", "build", ".cxx"} & set(path.parts)):
            yield f"{path}: private data or build output in checkout"
        if path.suffix in {".java", ".kt"}:
            yield from package_errors(path)
        elif path.suffix == ".md":
            yield from broken_links(path, tracked)

    gradle = read("app/build.gradle")
    if not all(re.search(rf"\b{key}\s*=\s*['\"]io\.pocketosc['\"]", gradle) for key in ("namespace", "applicationId")):
        yield "app/build.gradle: expected io.pocketosc namespace and applicationId"
    if not re.search(r"\benableSplit\s*=\s*false\b", gradle):
        yield "app/build.gradle: offline language switching requires bundled language resources"

    panel = read(MAIN / "java/io/pocketosc/web/RemotePanel.java")
    html = read(WEB / "controller.html")
    assets = {str(p.relative_to(WEB)) for p in files if WEB in p.parents}
    served = set(re.findall(r'"(controller[\w.-]*)"', panel))
    linked = {"controller.html", *re.findall(r'(?:src|href)="/([^"]+)"', html)}
    for script in WEB.glob("*.js"):
        linked.update(re.findall(r"""audioWorklet\.addModule\(['"]/([^'"]+)['"]\)""", read(script)))
    packaged = set(re.findall(r"'assets/web/([^']+)'", read("tools/verify-apk.py")))
    if not assets == linked == served == packaged or 'open("web/" + name)' not in panel:
        yield f"Web files, HTML references, server and APK checks disagree: {assets}, {linked}, {served}, {packaged}"

    pages = re.findall(r"(?m)^\s*(\w+)\(R\.string\.nav_", read(APP / "TrackingState.kt"))
    if not pages or [page.lower() for page in pages] != re.findall(r'<button data-page="(\w+)"', html):
        yield "Web and Android navigation differ in page names or order"
    locales = ET.parse(ROOT / MAIN / "res/xml/locales_config.xml").getroot()
    languages = [locale.attrib["{http://schemas.android.com/apk/res/android}name"] for locale in locales]
    codes = [tag.split("-")[0] for tag in languages]
    choices = re.findall(r'(?m)^\s*"([a-zA-Z-]+)" to "', read(APP / "i18n/LocalePreferences.kt"))
    declaration = re.search(r"const languages\s*=\s*\[([^\]]+)\]", read(WEB / "controller-i18n.js"))
    web = re.findall(r"['\"]([\w-]+)['\"]", declaration[1]) if declaration else []
    picker = re.search(r'<select id="interfaceLanguage">(.*?)</select>', html, re.S)
    options = re.findall(r'<option value="([^"]+)"', picker[1]) if picker else []
    if not codes or languages != choices or not codes == web == options:
        yield f"Language lists disagree: Android {languages} / {choices}, web {web} / {options}"
    for code in codes:
        if MAIN / f"res/values-{code}/strings.xml" not in files:
            yield f"Missing translated Android strings for {code}"


def main():
    files = checkout()
    errors = list(project_errors(files))
    if errors:
        sys.exit("\n".join(errors))
    sources = sum(p.suffix in {".kt", ".java"} for p in files)
    print(f"PASS {sources} Java/Kotlin packages, module boundaries, local links, web assets, navigation and locales")


if __name__ == "__main__":
    main()
