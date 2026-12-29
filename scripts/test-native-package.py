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

from native_package import (BASE, BUILD, DIST, JAR, ROOT, TARGETS, UNIVERSAL, VERSION, WINDOWS,
                            checksum, verify_checksum)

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


def check(package, target, build, staging=False):
    windows_only = package.name == WINDOWS
    run(sys.executable, "scripts/check-distribution.py", package, *(["--windows-only"] if windows_only else []))
    if staging or package.parent == DIST:
        verify_checksum(package)
    if staging and (not windows_only or target == BASE):
        raise ValueError("Native staging requires the Windows input and an experimental target")
    with TemporaryDirectory(prefix="GLSL native ") as temp:
        with ZipFile(package) as archive:
            archive.extractall(temp)
        jar, library = (Path(temp) / entry for entry in (JAR, target.entry))
        if staging:
            # Exercise exactly the shared JAR and the library which will go into the universal ZIP.
            target.check_binary((build / target.library).read_bytes())
            library.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(build / target.library, library)
        if build and library.read_bytes() != (build / target.library).read_bytes():
            raise ValueError("Packaged library does not match the tested build")
        inspect_library(library, target.os)
        java = ("java", "--enable-native-access=ALL-UNNAMED")
        run("javac", "--release", "21", "-proc:none", "-encoding", "UTF-8", "-cp", jar,
            "-d", temp, "scripts/PackagedCheck.java")
        run(*java, "-cp", f"{temp}{os.pathsep}{jar}", "com.glslsupport.bridge.PackagedCheck", library)
        if build is None:
            print(checksum(package))
            return
        runner = ROOT / "build/downloads" / JUNIT
        if not runner.exists():
            runner.parent.mkdir(parents=True, exist_ok=True)
            urllib.request.urlretrieve("https://repo.maven.apache.org/maven2/org/junit/platform/"
                                       f"junit-platform-console-standalone/6.1.3/{JUNIT}", runner)
        if hashlib.sha256(runner.read_bytes()).hexdigest() != JUNIT_SHA:
            raise ValueError("JUnit archive checksum mismatch")
        tests = sorted((ROOT / "native-bridge/src/test/java").rglob("*.java"))
        run("javac", "--release", "21", "-proc:none", "-encoding", "UTF-8", "-cp",
            f"{jar}{os.pathsep}{runner}", "-d", temp, *tests)
        # The deliberately incompatible test library must never go into the installer.
        old = target.library.replace("glsl_support", "compiler_abi2_test")
        shutil.copyfile(build / old, library.parent / old)
        run(*java, f"-Dglsl.native={library}", "-jar", runner, "execute", "--class-path",
            f"{temp}{os.pathsep}{jar}", "--scan-class-path", "--include-package=com.glslsupport.bridge",
            "--fail-if-no-tests", "--details=summary", "--disable-ansi-colors")
        if staging:
            destination = BUILD / f"{target.os}-{target.cpu}"
            destination.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(library, destination / target.library)
            (destination / "SHA256SUMS").write_text(checksum(package) + "\n" + checksum(library) + "\n", encoding="utf-8")
            print(checksum(library))
    print(checksum(package))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=TARGETS)
    parser.add_argument("build", nargs="?", type=Path, help="Native build with the compiler and ABI test fixture")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--stage", action="store_true", help="Test a new native build with the staged Windows input")
    mode.add_argument("--smoke", action="store_true", help="Load and exercise the final dist ZIP on this host")
    mode.add_argument("--windows-only", action="store_true", help="Check the Windows input before staging it")
    args = parser.parse_args()
    if args.smoke != (args.build is None):
        parser.error("Provide a native build directory unless using --smoke")
    if args.stage:
        package = DIST / WINDOWS
    elif args.smoke:
        package = DIST / UNIVERSAL
    else:
        package = BUILD / (WINDOWS if args.windows_only or "-" in VERSION else UNIVERSAL)
    check(package, TARGETS[args.target], args.build.resolve() if args.build else None, args.stage)
