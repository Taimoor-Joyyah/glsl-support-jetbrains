"""Round-trip a real installer through a disposable release branch and exercise rejection paths."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

from native_package import (BASE, DESCRIPTOR, ROOT, TARGETS, UNIVERSAL, VERSION, WINDOWS,
                            checksum, read_package, validate_native, write_package)


def rejected(files, targets):
    try:
        validate_native(files, targets)
    except ValueError:
        return
    raise AssertionError("Invalid native layout accepted")


def exercise(source, root):
    def run(*args, expected_error=None, ref="refs/heads/release/" + VERSION):
        result = subprocess.run([sys.executable, "scripts/stage-native.py", *args], cwd=root,
                                env=dict(os.environ, GITHUB_REF=ref), text=True, capture_output=True)
        if expected_error:
            if not result.returncode or expected_error not in result.stderr:
                raise AssertionError(f"Expected {expected_error!r}: {result.stderr}")
        elif result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    dist = root / "dist"
    build = root / "build/distributions"
    scripts = root / "scripts"
    descriptor = Path("intellij-plugin/src/main/resources") / DESCRIPTOR
    for folder in (dist, build, scripts, root / descriptor.parent):
        folder.mkdir(parents=True)
    for name in ("native_package.py", "stage-native.py", "check-distribution.py"):
        shutil.copyfile(ROOT / "scripts" / name, scripts / name)
    shutil.copyfile(ROOT / descriptor, root / descriptor)
    shutil.copyfile(ROOT / "LICENSE", root / "LICENSE")
    shutil.copytree(ROOT / "licenses", root / "licenses")
    previous = "0" * 64 + "  previous.zip\n"
    manifest = dist / "SHA256SUMS"
    manifest.write_text(previous, encoding="utf-8")

    files = read_package(source)
    seed = files.copy()
    beta = "-" in VERSION
    targets = [BASE] if beta else TARGETS.values()
    validate_native(files, targets)
    rejected({**files, "GLSLSupport/lib/native/extra/wrong.dll": b""}, targets)
    for key, target in TARGETS.items():
        if beta and target != BASE:
            continue
        copy = files.copy()
        del copy[target.entry]
        rejected(copy, targets)
        if not beta:
            other = "arm64" if target.cpu == "x86_64" else "x86_64"
            copy[target.entry] = files[TARGETS[f"{target.os}-{other}"].entry]
            rejected(copy, targets)
        if target != BASE:
            path = build / f"native-{key}" / target.library
            path.parent.mkdir()
            path.write_bytes(seed.pop(target.entry))
    if beta:
        run("--seed", expected_error="Only stable versions")
        run("--verify", expected_error="Only stable versions")
        print("Verified Windows-only beta isolation")
        return

    write_package(build / WINDOWS, seed, [BASE])
    run("--seed")
    tag = "refs/tags/v" + VERSION
    run("--verify", ref=tag, expected_error="Expected only")
    for binary in list(build.glob("native-*/*")):
        proof = binary.parent / "SHA256SUMS"
        proof.write_text(checksum(dist / WINDOWS) + "\n" + checksum(binary) + "\n", encoding="utf-8")
    valid = proof.read_text(encoding="utf-8")
    for line in (0, 1):
        rows = valid.splitlines()
        rows[line] = "wrong digest"
        proof.write_text("\n".join(rows), encoding="utf-8")
        run(expected_error="Wrong Windows input or native checksum")
        assert (dist / WINDOWS).exists() and not (dist / UNIVERSAL).exists()
    proof.write_text(valid, encoding="utf-8")
    run()
    assert read_package(dist / UNIVERSAL) == files
    assert not (dist / WINDOWS).exists()
    row = checksum(dist / UNIVERSAL) + "\n"
    assert manifest.read_text(encoding="utf-8") == previous + row
    run("--verify", ref=tag + ".1", expected_error="does not match")
    manifest.write_text(previous + row + row, encoding="utf-8")
    run("--verify", ref=tag, expected_error="duplicate")
    manifest.write_text(previous + row, encoding="utf-8")
    run("--verify", ref=tag)
    output = root / "build/release" / VERSION
    assert {p.name for p in output.iterdir()} == {UNIVERSAL, "SHA256SUMS"}
    assert (output / "SHA256SUMS").read_text(encoding="utf-8") == row
    assert (output / UNIVERSAL).read_bytes() == (dist / UNIVERSAL).read_bytes()
    print("Verified native layouts, staging, rejection of bad inputs, tag guard and single-ZIP publication")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Packaging tests require Python assertions")
    path = Path(sys.argv[1])
    if path.is_dir():
        path /= WINDOWS if "-" in VERSION else UNIVERSAL
    with TemporaryDirectory(prefix="GLSL packaging ") as temp:
        exercise(path, Path(temp))
