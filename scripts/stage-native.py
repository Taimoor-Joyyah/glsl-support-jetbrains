"""Recheck the native builds before adding them to the release branch."""
import argparse
import hashlib
import io
import os
import shutil
import subprocess
import sys
from zipfile import ZipFile

from native_package import BASE, JAR, ROOT, TARGETS, VERSION, targeted_jar

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--verify", action="store_true", help="Validate the tagged installers without changing dist")
verify = parser.parse_args().verify
dist = ROOT / "dist"
build = ROOT / "build/distributions"
checksums = dist / "SHA256SUMS"
ref = ("v" if verify else "release/") + VERSION
if os.environ.get("GITHUB_REF_NAME", ref) != ref:
    raise ValueError("Release branch or tag does not match the descriptor version")
with ZipFile(dist / BASE.filename) as base:
    jar = base.read(JAR)
lines = checksums.read_text(encoding="utf-8").splitlines()
packages = []
verified = []
for target in TARGETS.values():
    package = (dist if verify or target == BASE else build) / target.filename
    subprocess.run([sys.executable, ROOT / "scripts/check-distribution.py", package], check=True)
    with ZipFile(package) as archive, ZipFile(io.BytesIO(archive.read(JAR))) as actual:
        with ZipFile(io.BytesIO(targeted_jar(jar, target))) as expected:
            if set(actual.namelist()) != set(expected.namelist()):
                raise ValueError(f"JAR contents differ in {package}")
            for entry in expected.namelist():
                if actual.read(entry) != expected.read(entry):
                    raise ValueError(f"Unexpected change to {entry} in {package}")
    checksum = hashlib.sha256(package.read_bytes()).hexdigest() + "  " + package.name
    if (verify or target == BASE) and [row for row in lines if row.endswith("  " + package.name)] != [checksum]:
        raise ValueError(f"Checksum mismatch for {package.name}")
    verified.append(checksum)
    lines = [line for line in lines if not line.endswith("  " + package.name)]
    lines.append(checksum)
    if verify or target != BASE:
        packages.append(package)
if verify:
    output = ROOT / "build/release"
    output.mkdir(parents=True, exist_ok=True)
    if set(output.glob("*.zip")) - {output / p.name for p in packages}:
        raise ValueError("Unexpected installer in the publication directory")
    for package in packages:
        shutil.copyfile(package, output / package.name)
    (output / "SHA256SUMS").write_text("\n".join(verified) + "\n", encoding="utf-8", newline="\n")
else:
    for package in packages:
        shutil.copyfile(package, dist / package.name)
    checksums.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
