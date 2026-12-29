"""Package a native build and run the bridge tests against the actual ZIP without an IDE."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import urllib.request
from zipfile import ZipFile

from native_package import BASE, JAR, ROOT, TARGETS, package_native

JUNIT = "junit-platform-console-standalone-6.1.3.jar"
JUNIT_SHA = "e62b96ac475dbcde8599ea905d088f65d90778f86e259b856a49fa5c4ea256ec"


def run(*args):
    subprocess.run(args, cwd=ROOT, check=True)


def inspect_library(path, system):
    if system == "windows":
        tools = Path(os.environ["ProgramFiles"]) / "Microsoft Visual Studio"
        dumpbin = shutil.which("dumpbin") or next(tools.glob("*/*/VC/Tools/MSVC/*/bin/Host*/*/dumpbin.exe"))
        exports = subprocess.check_output([dumpbin, "/exports", path], text=True)
        run(dumpbin, "/dependents", path)
    elif system == "mac":
        exports = subprocess.check_output(["nm", "-gU", path], text=True)
        run("otool", "-L", path)
        run("codesign", "--verify", "--strict", path)
    else:
        exports = subprocess.check_output(["nm", "-D", "--defined-only", path], text=True)
        run("readelf", "--dynamic", path)
    header = (ROOT / "native/include/glsl_support.h").read_text(encoding="utf-8")
    symbols = re.findall(r"\b(glsl_\w+)\(", header)
    symbols.extend("Java_com_glslsupport_bridge_NativeCompiler_" + fn for fn in ("abi", "invoke"))
    missing = [symbol for symbol in symbols if not re.search(r"\b_?" + symbol + r"\b", exports)]
    if missing:
        raise RuntimeError(f"Missing exports: {missing}")
    print(f"Verified {len(symbols)} C and JNI exports")


def check(package, target, build):
    run(sys.executable, "scripts/check-distribution.py", package)
    runner = ROOT / "build/downloads" / JUNIT
    if not runner.exists():
        runner.parent.mkdir(parents=True, exist_ok=True)
        urllib.request.urlretrieve("https://repo.maven.apache.org/maven2/org/junit/platform/"
                                   f"junit-platform-console-standalone/6.1.3/{JUNIT}", runner)
    if hashlib.sha256(runner.read_bytes()).hexdigest() != JUNIT_SHA:
        raise ValueError("JUnit archive checksum mismatch")
    with TemporaryDirectory(prefix="GLSL native ") as temp:
        with ZipFile(package) as archive:
            files = {entry.replace("\\", "/"): entry for entry in archive.namelist()}
            jar, library = (Path(temp) / entry for entry in (JAR, target.entry))
            for file, entry in ((jar, JAR), (library, target.entry)):
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(archive.read(files[entry]))
        if library.read_bytes() != (build / target.library).read_bytes():
            raise ValueError("Packaged library does not match the tested build")
        inspect_library(library, target.os)
        tests = sorted((ROOT / "native-bridge/src/test/java").rglob("*.java"))
        run("javac", "--release", "21", "-proc:none", "-encoding", "UTF-8", "-cp",
            f"{jar}{os.pathsep}{runner}", "-d", temp, "scripts/PackagedCheck.java", *tests)
        java = ("java", "--enable-native-access=ALL-UNNAMED")
        run(*java, "-cp", f"{temp}{os.pathsep}{jar}", "PackagedCheck")
        # The deliberately incompatible test library must never go into the installer.
        old = target.library.replace("glsl_support", "compiler_abi2_test")
        shutil.copyfile(build / old, library.parent / old)
        run(*java, f"-Dglsl.native={library}", "-jar", runner, "execute", "--class-path",
            f"{temp}{os.pathsep}{jar}", "--scan-class-path", "--include-package=com.glslsupport.bridge",
            "--fail-if-no-tests", "--details=summary", "--disable-ansi-colors")
    print(hashlib.sha256(package.read_bytes()).hexdigest(), package.name, sep="  ")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=TARGETS)
    parser.add_argument("build", type=Path, help="Directory containing the two native libraries")
    parser.add_argument("--base", type=Path, default=ROOT / "build/distributions" / BASE.filename)
    parser.add_argument("--out", type=Path, default=ROOT / "build/distributions")
    args = parser.parse_args()
    target = TARGETS[args.target]
    package = (args.base / BASE.filename if args.base.is_dir() else args.base).resolve()
    if target != BASE:
        package = package_native(package, target, args.build / target.library, args.out.resolve())
    check(package, target, args.build.resolve())
