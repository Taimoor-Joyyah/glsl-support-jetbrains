"""Build a target-specific ZIP from the tested Windows x64 package without recompiling Java."""
from dataclasses import dataclass
import io
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile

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
    def filename(self):
        return f"{NAME}-{VERSION}-{self.os}-{self.cpu}.zip"

    @property
    def library(self):
        return {"windows": "glsl_support.dll", "linux": "libglsl_support.so", "mac": "libglsl_support.dylib"}[self.os]

    @property
    def entry(self):
        system = "win" if self.os == "windows" else self.os
        arch = "x64" if self.cpu == "x86_64" else "arm64"
        return f"GLSLSupport/lib/native/{system}-{arch}/{self.library}"

    @property
    def modules(self):
        return (f"com.intellij.modules.os.{self.os}", f"com.intellij.modules.arch.{self.cpu}")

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


def target_for(package):
    for target in TARGETS.values():
        if package.name == target.filename:
            return target
    raise ValueError(f"Expected a {VERSION} GLSL Support distribution, got {package.name}")


def targeted_jar(data, target):
    result = io.BytesIO()
    with ZipFile(io.BytesIO(data)) as source, ZipFile(result, "w") as out:
        for item in source.infolist():
            body = source.read(item)
            if item.filename == DESCRIPTOR:
                for original, module in zip(BASE.modules, target.modules):
                    key = f'id="{original}"'.encode()
                    if body.count(key) != 1:
                        raise ValueError(f"Missing or repeated platform dependency {original}")
                    body = body.replace(key, f'id="{module}"'.encode())
            out.writestr(item, body)
    return result.getvalue()


def package_native(base, target, library, directory):
    if target_for(base) != BASE or target == BASE or library.name != target.library:
        raise ValueError("Expected the Windows x64 base package and a matching experimental library")
    binary = library.read_bytes()
    target.check_binary(binary)
    directory.mkdir(parents=True, exist_ok=True)
    dest = directory / target.filename
    with ZipFile(base) as source, ZipFile(dest, "w", ZIP_DEFLATED) as out:
        for item in source.infolist():
            name = item.filename.replace("\\", "/")
            if name == BASE.entry:
                out.writestr(target.entry, binary)
            elif name == JAR:
                out.writestr(JAR, targeted_jar(source.read(item), target))
            else:
                out.writestr(name, source.read(item))
    return dest
