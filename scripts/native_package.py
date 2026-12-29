"""Shared layout, binary validation and assembly for the universal plugin ZIP."""
from dataclasses import dataclass
import hashlib
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET
from tempfile import NamedTemporaryFile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
DESCRIPTOR = "META-INF/plugin.xml"
JAR = "GLSLSupport/lib/glsl-support.jar"
SOURCE = ET.parse(ROOT / "intellij-plugin/src/main/resources" / DESCRIPTOR)
VERSION = SOURCE.findtext("version")
NAME = re.sub(r"[^A-Za-z0-9.-]+", "-", SOURCE.findtext("name")).strip("-")


@dataclass(frozen=True)
class Target:
    os: str
    cpu: str

    @property
    def library(self):
        return {"windows": "glsl_support.dll", "linux": "libglsl_support.so", "mac": "libglsl_support.dylib"}[self.os]

    @property
    def entry(self):
        system = "win" if self.os == "windows" else self.os
        arch = "x64" if self.cpu == "x86_64" else "arm64"
        return f"GLSLSupport/lib/native/{system}-{arch}/{self.library}"

    def check_binary(self, data):
        # Reject static archives, executables and mismatched or fat libraries.
        arm = self.cpu == "arm64"
        if self.os == "windows":
            offset, = struct.unpack_from("<I", data, 60)
            signature, machine = struct.unpack_from("<4sH", data, offset)
            flags, magic = struct.unpack_from("<HH", data, offset + 22)
            valid = (data[:2] == b"MZ" and signature == b"PE\0\0" and magic == 0x20B
                     and flags & 0x2000 and machine == (0xAA64 if arm else 0x8664))
        elif self.os == "linux":
            kind, machine = struct.unpack_from("<HH", data, 16)
            valid = data[:6] == b"\x7fELF\x02\x01" and kind == 3 and machine == (183 if arm else 62)
        else:
            magic, machine, _, kind = struct.unpack_from("<IIII", data)
            valid = magic == 0xFEEDFACF and kind == 6 and machine == (0x100000C if arm else 0x1000007)
        if not valid:
            raise ValueError(f"Expected a 64-bit {self.os} {self.cpu} shared library")


TARGETS = {f"{os}-{cpu}": Target(os, cpu)
           for os in ("windows", "linux", "mac") for cpu in ("x86_64", "arm64")}
BASE = TARGETS["windows-x86_64"]
UNIVERSAL = f"{NAME}-{VERSION}.zip"
WINDOWS = f"{NAME}-{VERSION}-windows-x86_64.zip"
DIST = ROOT / "dist"
BUILD = ROOT / "build/distributions"


def checksum(path):
    return hashlib.sha256(path.read_bytes()).hexdigest() + "  " + path.name


def verify_checksum(path):
    lines = (path.parent / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
    if [line for line in lines if line.split()[-1:] == [path.name]] != [checksum(path)]:
        raise ValueError(f"Missing, duplicate or invalid checksum for {path.name}")


def read_package(path):
    with ZipFile(path) as archive:
        names = archive.namelist()
        if len(set(names)) != len(names):
            raise ValueError("Duplicate ZIP entry")
        return {name: archive.read(name) for name in names}


def validate_native(files, targets):
    expected = {target.entry for target in targets}
    present = {name for name in files if name.startswith("GLSLSupport/lib/native/")}
    if present != expected:
        raise ValueError(f"Unexpected or missing native entries: {present ^ expected}")
    for target in targets:
        target.check_binary(files[target.entry])


def write_package(path, files, targets):
    validate_native(files, targets)
    path.parent.mkdir(parents=True, exist_ok=True)
    # Stable entry order and dates keep the archive independent of the assembly host.
    with NamedTemporaryFile(dir=path.parent, delete=False) as stream:
        temp = Path(stream.name)
    try:
        with ZipFile(temp, "w") as out:
            for name in sorted(files):
                entry = ZipInfo(name)
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                out.writestr(entry, files[name], compress_type=ZIP_DEFLATED, compresslevel=9)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def build_local(directory, path):
    """Use a freshly built JAR and Windows DLL. Only reuse ports from the same verified version."""
    files = {p.relative_to(directory).as_posix(): p.read_bytes() for p in directory.rglob("*") if p.is_file()}
    if path.name == WINDOWS:
        write_package(path, files, [BASE])
        return
    if path.name != UNIVERSAL or "-" in VERSION:
        raise ValueError(f"Unexpected output {path.name}")
    published = DIST / UNIVERSAL
    if not published.is_file():
        raise ValueError("No staged universal ZIP. Use package.ps1 -WindowsOnly to start a native release.")
    verify_checksum(published)
    staged = read_package(published)
    validate_native(staged, TARGETS.values())
    for target in TARGETS.values():
        if target != BASE:
            files[target.entry] = staged[target.entry]
    write_package(path, files, TARGETS.values())


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    build_local(args.directory, args.output)
