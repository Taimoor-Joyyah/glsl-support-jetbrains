"""Check an installable universal ZIP, or an explicitly named Windows development input."""
import argparse
import io
from pathlib import Path
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from native_package import (BASE, DESCRIPTOR, JAR, ROOT, TARGETS, UNIVERSAL, VERSION, WINDOWS,
                            read_package, validate_native, verify_checksum)

if not __debug__:
    raise RuntimeError("Distribution validation requires Python assertions")

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("package", type=Path)
parser.add_argument("--windows-only", action="store_true", help="Validate a Windows beta or native build input")
args = parser.parse_args()
package = args.package
windows_only = args.windows_only or "-" in VERSION
targets = [BASE] if windows_only else TARGETS.values()
if package.is_dir():
    package = package / (WINDOWS if windows_only else UNIVERSAL)
    verify_checksum(package)
if package.name != (WINDOWS if windows_only else UNIVERSAL):
    raise ValueError(f"Wrong distribution name for {VERSION}: {package.name}")
files = read_package(package)
validate_native(files, targets)
expected = {"GLSLSupport/LICENSE", JAR, *(target.entry for target in targets)}
expected.update("GLSLSupport/licenses/" + f.name for f in (ROOT / "licenses").glob("*.txt"))
assert set(files) == expected, set(files) ^ expected
assert files["GLSLSupport/LICENSE"].replace(b"\r\n", b"\n") == (ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n")
for file in (ROOT / "licenses").glob("*.txt"):
    assert files["GLSLSupport/licenses/" + file.name] == file.read_bytes()
with ZipFile(io.BytesIO(files[JAR])) as jar:
    entries = set(jar.namelist())
    assert len(entries) == len(jar.namelist()), "Duplicate JAR entry"
    descriptor = jar.read(DESCRIPTOR)
    source = (ROOT / "intellij-plugin/src/main/resources" / DESCRIPTOR).read_bytes()
    assert descriptor.replace(b"\r\n", b"\n") == source.replace(b"\r\n", b"\n"), "Stale plugin descriptor"
    plugin = ET.fromstring(descriptor)
    assert plugin.findtext("version") == VERSION
    assert plugin.findtext("id") == "com.glslsupport.language"
    assert plugin.findtext("name") == "GLSL Support (OpenGL/Vulkan)"
    assert plugin.find("vendor").get("email") and plugin.find("vendor").get("url", "").startswith("https://")
    assert plugin.get("url") == "https://github.com/Taimoor-Joyyah/glsl-support-jetbrains"
    assert plugin.find("idea-version").get("since-build") == "261"
    for restriction in (b"com.intellij.modules.os.", b"com.intellij.modules.arch."):
        assert restriction not in descriptor, "Platform-specific plugin descriptor"
    icon = ET.fromstring(jar.read("META-INF/pluginIcon.svg"))
    assert icon.get("width") == icon.get("height") == "40"
    manifest = [line.split("\t") for line in jar.read("reference/files.tsv").decode().splitlines()]
    expected = {"reference/" + row[0] for row in manifest if row[1] in {"bundled","math"}}
    assert {n for n in entries if n.startswith("reference/") and not n.endswith("/") and n != "reference/files.tsv"} == expected
    assert sum(n.endswith(".xhtml") for n in entries) == 45
    assert sum(row[1] == "upstream" for row in manifest) == 499
    for file in ("com/glslsupport/reference/ReferenceLibrary.class", "com/glslsupport/ide/ReferenceAccess.class"):
        assert b"Taimoor-Joyyah" not in jar.read(file) and b"glsl.reference.repository" not in jar.read(file), "Personal repository lookup present"
    assert not any(n.endswith((".pdf", ".zip", ".dll", ".so", ".dylib")) or n.startswith("com/glslsupport/tests/") for n in entries)
print(f"Verified metadata, {len(targets)} native libraries, licenses and 45 bundled supplements in {package.name} ({package.stat().st_size:,} bytes).")
