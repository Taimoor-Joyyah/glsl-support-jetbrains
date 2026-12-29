"""Recheck the native builds before adding them to the release branch."""
import hashlib
import io
import os
import shutil
import subprocess
import sys
from zipfile import ZipFile

from native_package import BASE, JAR, ROOT, TARGETS, VERSION, targeted_jar

dist = ROOT / "dist"
build = ROOT / "build/distributions"
checksums = dist / "SHA256SUMS"
if os.environ.get("GITHUB_REF_NAME", "release/" + VERSION) != "release/" + VERSION:
    raise ValueError("Release branch does not match the descriptor version")
with ZipFile(dist / BASE.filename) as base:
    jar = base.read(JAR)
lines = checksums.read_text(encoding="utf-8").splitlines()
packages = []
for target in TARGETS.values():
    package = (dist if target == BASE else build) / target.filename
    subprocess.run([sys.executable, ROOT / "scripts/check-distribution.py", package], check=True)
    with ZipFile(package) as archive, ZipFile(io.BytesIO(archive.read(JAR))) as actual:
        with ZipFile(io.BytesIO(targeted_jar(jar, target))) as expected:
            if set(actual.namelist()) != set(expected.namelist()):
                raise ValueError(f"JAR contents differ in {package}")
            for entry in expected.namelist():
                if actual.read(entry) != expected.read(entry):
                    raise ValueError(f"Unexpected change to {entry} in {package}")
    checksum = hashlib.sha256(package.read_bytes()).hexdigest() + "  " + package.name
    if target == BASE and checksum not in lines:
        raise ValueError("Windows x64 checksum mismatch")
    lines = [line for line in lines if not line.endswith("  " + package.name)]
    lines.append(checksum)
    if target != BASE:
        packages.append(package)
for package in packages:
    shutil.copyfile(package, dist / package.name)
checksums.write_text("\n".join(lines) + "\n", encoding="utf-8")
