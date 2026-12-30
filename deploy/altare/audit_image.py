"""Fail-closed publish audit: exact Git archive context + saved final image layers.
Reports only paths/categories, never matched credential bytes.
"""
import argparse
import hashlib
import io
import json
import re
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path, PurePosixPath

SECRET_PATTERNS = {
    "PEM private key": rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\s+[A-Za-z0-9+/=\r\n]{48,}-----END (?:[A-Z0-9 ]+ )?PRIVATE KEY-----",
    "GitHub token": rb"(?<![A-Za-z0-9_])(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,})\b",
    "API credential": rb"(?<![A-Za-z0-9_])(?:sk-[A-Za-z0-9_-]{32,}|AIza[A-Za-z0-9_-]{30,}|AKIA[A-Z0-9]{16}|xox[baprs]-[A-Za-z0-9-]{20,})\b",
}
SOURCE_PII = {
    "phone-like": rb"(?<![0-9])1[3-9][0-9]{9}(?![0-9])",
    "identity-like": rb"(?<![0-9])[1-9][0-9]{5}(?:19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx](?![0-9])",
    "email-like": rb"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}",
}
SOURCE_PREFIXES = ("demo1/src/", "frontend/", "ai-service/app/")
EXACT_SOURCE = {
    ".dockerignore", "demo1/pom.xml", "ai-service/requirements-prod.txt",
    "ai-service/data/knowledge/rules.json", "ai-service/data/knowledge/guides.json",
    "ai-service/data/knowledge/faq.json", "ai-service/data/knowledge/campus.json",
    "ai-service/data/knowledge/reference.json", "deploy/altare/Dockerfile",
    "deploy/altare/runtime.py", "deploy/altare/entrypoint.sh",
    "deploy/nginx/nginx.conf", "deploy/nginx/docker-http.conf",
    "deploy/nginx/security-headers.conf",
}
PRIVATE_PARTS = {".git", ".ssh", ".aws", "node_modules", "uploads", "private-evidence", "__pycache__", ".venv"}
PRIVATE_SUFFIXES = (".pem", ".key", ".p12", ".jks", ".sqlite", ".sqlite3", ".db", ".log", ".bak")

def source_allowed(name):
    return name in EXACT_SOURCE or name.startswith(SOURCE_PREFIXES)

def forbidden_file(name):
    path = PurePosixPath(name)
    return (any(p in PRIVATE_PARTS for p in path.parts)
            or path.name.startswith(".env")
            or path.name.lower().endswith(PRIVATE_SUFFIXES)
            or path.name in ("application.properties", "application-local.properties", "id_rsa", "id_ed25519"))

def matches(data, patterns):
    return [label for label, pattern in patterns.items() if re.search(pattern, data)]

def scan_file(data, name, issues, personal=False):
    for category in matches(data, SECRET_PATTERNS):
        issues.add((name, category))
    if personal:
        for category in matches(data, SOURCE_PII):
            issues.add((name, category))

def audit_source(context):
    issues = set()
    count = 0
    for path in sorted(context.rglob("*")):
        if path.is_dir(): continue
        name = path.relative_to(context).as_posix()
        count += 1
        if path.is_symlink() or not source_allowed(name) or forbidden_file(name):
            issues.add((name, "non-allowlisted or sensitive context path"))
            continue
        data = path.read_bytes()
        # Test fixtures and lockfile are public and not copied into runtime
        # app classes; their numeric placeholders/integrity strings are not
        # live users. Never exempt credential signatures.
        test = "/src/test/" in name or "/tests/" in name
        text = b"\0" not in data[:2048]
        scan_file(data, name, issues, personal=text and not test and not name.endswith("package-lock.json"))
    ensure_clean(issues)
    print(f"Source context audit passed: {count} allowlisted tracked files; no known secret signatures or non-fixture personal-data patterns")

def useful_path(name):
    return name.startswith(("opt/secondhand/", "usr/share/nginx/html/"))

def scan_stream(stream, name, issues):
    tail = b""
    while True:
        piece = stream.read(1024 * 1024)
        if not piece:
            break
        scan_file(tail + piece, name, issues)
        tail = (tail + piece)[-8192:]

def audit_jar(data, name, issues):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for member in archive.infolist():
            if member.is_dir() or not member.filename.startswith("BOOT-INF/classes/"):
                continue
            childname = name + ":" + member.filename
            if forbidden_file(member.filename):
                issues.add((childname, "sensitive packaged application file"))
            body = archive.read(member)
            scan_file(body, childname, issues, personal=b"\0" not in body[:2048])

def ensure_clean(issues):
    if issues:
        for path, category in sorted(issues):
            print(f"REJECT {category}: {path}")
        raise SystemExit(f"Publication blocked: {len(issues)} suspicious entries")

def verify_vendor_test_vector(image):
    """Permit the GnuTLS embedded public test-vector only in the identical
    official signed Debian package binary, checked independently of the build.
    Never waive scans on an arbitrary OS path or application content.
    """
    vendor_path = "/usr/lib/x86_64-linux-gnu/libgnutls.so.30.34.3"
    script = r'''
set -eu
path=/usr/lib/x86_64-linux-gnu/libgnutls.so.30.34.3
case "$(dpkg-query -S "$path")" in libgnutls30:amd64:*) ;; *) exit 1;; esac
version=$(dpkg-query -W -f='${Version}' libgnutls30:amd64)
work=$(mktemp -d)
cd "$work"
apt-get update -qq >&2
apt-get download "libgnutls30:amd64=$version" >&2
set -- ./*.deb
test "$#" -eq 1
mkdir reference
dpkg-deb -x "$1" reference
cmp "$path" "reference$path"
sha256sum "$path" | cut -d' ' -f1
'''
    digest = subprocess.check_output(["docker", "run", "--rm", "--entrypoint", "/bin/sh",
                                      image, "-ec", script], text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise SystemExit("Unable to attest the GnuTLS vendor library")
    return vendor_path.lstrip("/"), digest

def audit_image(image):
    issues = set()
    info = subprocess.check_output(["docker", "image", "inspect", image])
    inspect = json.loads(info)[0]
    if inspect["Os"] != "linux" or inspect["Architecture"] != "amd64":
        raise SystemExit("Publication requires linux/amd64")
    scan_file(info, "<image metadata>", issues)
    for assignment in inspect.get("Config", {}).get("Env", []):
        key = assignment.split("=",1)[0]
        if re.search(r"PASSWORD|SECRET|TOKEN|API_KEY|PRIVATE_KEY|DATA_KEY", key, re.I):
            issues.add(("<image metadata>", f"embedded sensitive environment key {key}"))
    vendor_path, vendor_digest = verify_vendor_test_vector(image)
    layers_scanned = regular_files = app_files = 0
    with tempfile.TemporaryDirectory(prefix="campus-image-audit-") as temp:
        saved = Path(temp) / "saved-image.tar"
        subprocess.run(["docker", "image", "save", "-o", str(saved), image], check=True)
        with tarfile.open(saved, "r:*") as export:
            manifest = json.load(export.extractfile("manifest.json"))
            if len(manifest) != 1:
                raise SystemExit("Expected one image in the audit export")
            for layer_name in manifest[0]["Layers"]:
                layers_scanned += 1
                with tarfile.open(fileobj=export.extractfile(layer_name), mode="r|*") as layer:
                    for entry in layer:
                        name = entry.name.lstrip("./")
                        if not name or entry.isdir(): continue
                        app_path = useful_path(name)
                        if app_path:
                            app_files += 1
                            if forbidden_file(name) or not entry.isfile():
                                issues.add((name, "sensitive or irregular application image entry"))
                        if name.startswith("data/") and entry.isfile():
                            issues.add((name, "prepopulated persistent data"))
                        if name.startswith(("root/.ssh/", "home/campus/.ssh/", "root/.aws/")) and entry.isfile():
                            issues.add((name, "personal credential path"))
                        if not entry.isfile(): continue
                        regular_files += 1
                        body = layer.extractfile(entry)
                        if name == vendor_path:
                            binary = body.read()
                            if binary.startswith(b"\x7fELF") and hashlib.sha256(binary).hexdigest() == vendor_digest:
                                # All credential classes except the attested, built-in
                                # vendor PEM test vector remain subject to the gate.
                                for category in matches(binary, {k:v for k,v in SECRET_PATTERNS.items() if k != "PEM private key"}):
                                    issues.add((name, category))
                                print("Verified signed Debian GnuTLS library bytes; embedded vendor test-vector not project credential")
                            else:
                                scan_file(binary, name, issues)
                        elif name == "opt/secondhand/app.jar":
                            jar = body.read()
                            audit_jar(jar, name, issues)
                        elif app_path and entry.size <= 32 * 1024 * 1024:
                            scan_file(body.read(), name, issues)
                        else:
                            scan_stream(body, name, issues)
    ensure_clean(issues)
    print(f"Final image audit passed: {layers_scanned} layers, {regular_files} regular entries, {app_files} application entries; no persistent data, embedded credential env or known secret signatures")

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--context", required=True, type=Path)
    parser.add_argument("--image")
    args = parser.parse_args()
    audit_source(args.context)
    if args.image:
        audit_image(args.image)
