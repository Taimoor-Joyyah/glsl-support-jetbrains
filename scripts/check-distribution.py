"""Check the user-installable ZIP, including its nested plugin JAR."""
import io
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile
from native_package import JAR, VERSION, target_for

root = Path(__file__).resolve().parents[1]
package = Path(sys.argv[1])
target = target_for(package)
with zipfile.ZipFile(package) as outer:
    names = {n.replace("\\", "/"): n for n in outer.namelist()}
    assert len(names) == len(outer.namelist()), "Duplicate ZIP entry"
    expected = {"GLSLSupport/LICENSE", JAR, target.entry}
    expected.update("GLSLSupport/licenses/" + f.name for f in (root / "licenses").glob("*.txt"))
    assert set(names) == expected, set(names) ^ expected
    assert outer.read(names["GLSLSupport/LICENSE"]).replace(b"\r\n", b"\n") == (root / "LICENSE").read_bytes().replace(b"\r\n", b"\n")
    for file in (root / "licenses").glob("*.txt"):
        assert outer.read(names["GLSLSupport/licenses/" + file.name]) == file.read_bytes()
    target.check_binary(outer.read(names[target.entry]))
    jar = zipfile.ZipFile(io.BytesIO(outer.read(names[JAR])))
    entries = set(jar.namelist())
    assert len(entries) == len(jar.namelist()), "Duplicate JAR entry"
    plugin = ET.fromstring(jar.read("META-INF/plugin.xml"))
    assert plugin.findtext("version") == VERSION
    assert plugin.findtext("id") == "com.glslsupport.language"
    assert plugin.findtext("name") == "GLSL Support (OpenGL/Vulkan)"
    assert plugin.find("vendor").get("email") and plugin.find("vendor").get("url", "").startswith("https://")
    assert plugin.get("url") == "https://github.com/Taimoor-Joyyah/glsl-support-jetbrains"
    assert plugin.find("idea-version").get("since-build") == "261"
    assert {d.get("id") for d in plugin.findall("dependencies/plugin")} == set(target.modules)
    icon = ET.fromstring(jar.read("META-INF/pluginIcon.svg"))
    assert icon.get("width") == icon.get("height") == "40"
    manifest = [line.split("\t") for line in jar.read("reference/files.tsv").decode().splitlines()]
    expected = {"reference/" + row[0] for row in manifest if row[1] in {"bundled","math"}}
    assert {n for n in entries if n.startswith("reference/") and not n.endswith("/") and n != "reference/files.tsv"} == expected
    assert sum(n.endswith(".xhtml") for n in entries) == 45
    assert sum(row[1] == "upstream" for row in manifest) == 499
    for file in ("com/glslsupport/reference/ReferenceLibrary.class", "com/glslsupport/ide/ReferenceAccess.class"):
        assert b"Taimoor-Joyyah" not in jar.read(file) and b"glsl.reference.repository" not in jar.read(file), "Personal repository lookup present"
    assert not any(n.endswith((".pdf", ".zip")) or n.startswith("com/glslsupport/tests/") for n in entries)
print(f"Verified marketplace metadata, {target.os} {target.cpu} native code, licenses and 45 bundled supplements in {package.name} ({package.stat().st_size:,} bytes).")
