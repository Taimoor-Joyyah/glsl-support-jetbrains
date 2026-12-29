"""Stage the Windows build input, combine tested libraries, or verify one stable installer."""
import argparse
import os
import re
import shutil
import subprocess
import sys

from native_package import (BASE, BUILD, DIST, NAME, ROOT, TARGETS, UNIVERSAL, VERSION, WINDOWS,
                            checksum, read_package, verify_checksum, write_package)


def check(path, windows_only=False):
    subprocess.run([sys.executable, ROOT / "scripts/check-distribution.py", path,
                    *(["--windows-only"] if windows_only else [])], check=True)


def version_files():
    return {p.name for p in DIST.glob(f"{NAME}-{VERSION}*.zip")
            if p.name == UNIVERSAL or p.name.startswith(f"{NAME}-{VERSION}-")}


def stage(package):
    manifest = DIST / "SHA256SUMS"
    rows = manifest.read_text(encoding="utf-8").splitlines()
    rows = [r for r in rows if r.split()[-1:] not in ([WINDOWS], [UNIVERSAL])]
    shutil.copyfile(package, DIST / package.name)
    if package.name == UNIVERSAL:
        (DIST / WINDOWS).unlink()
    manifest.write_text("\n".join(rows + [checksum(package)]) + "\n", encoding="utf-8", newline="\n")
    verify_checksum(DIST / package.name)


def assemble(seed, inputs, output):
    verify_checksum(seed)
    check(seed, windows_only=True)
    files = read_package(seed)
    seed_hash = checksum(seed)
    for key, target in TARGETS.items():
        if target == BASE:
            continue
        binary = inputs / f"native-{key}" / target.library
        proof = (binary.parent / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
        if proof != [seed_hash, checksum(binary)]:
            raise ValueError(f"Wrong Windows input or native checksum for {key}")
        files[target.entry] = binary.read_bytes()
    write_package(output, files, TARGETS.values())
    check(output)
    if read_package(output) != files:
        raise ValueError("Universal installer differs from the tested inputs")
    print(checksum(output))


def verify():
    package = DIST / UNIVERSAL
    if version_files() != {UNIVERSAL}:
        raise ValueError(f"Expected only {UNIVERSAL} for this release")
    verify_checksum(package)
    rows = (DIST / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
    if any(f"  {NAME}-{VERSION}-" in row for row in rows):
        raise ValueError("Unexpected platform-specific checksum")
    check(package)
    output = ROOT / "build/release" / VERSION
    output.mkdir(parents=True, exist_ok=True)
    if set(output.iterdir()) - {output / UNIVERSAL, output / "SHA256SUMS"}:
        raise ValueError("Unexpected asset in the release directory")
    shutil.copyfile(package, output / UNIVERSAL)
    (output / "SHA256SUMS").write_text(checksum(package) + "\n", encoding="utf-8", newline="\n")
    verify_checksum(output / UNIVERSAL)
    print(checksum(package))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--seed", action="store_true", help="Stage the tested Windows input on a release branch")
    mode.add_argument("--verify", action="store_true", help="Prepare the stable ZIP and checksum for publication")
    args = parser.parse_args()
    if not re.fullmatch(r"\d+\.\d+\.\d+", VERSION):
        raise ValueError("Only stable versions can be staged or published")
    ref = os.environ.get("GITHUB_REF")
    if ref and ref not in ({"refs/heads/main", f"refs/tags/v{VERSION}"} if args.verify
                           else {f"refs/heads/release/{VERSION}"}):
        raise ValueError("Release branch or tag does not match the descriptor version")
    if args.verify:
        verify()
    elif args.seed:
        if version_files() - {WINDOWS}:
            raise ValueError("An installer already exists for this version")
        check(BUILD / WINDOWS, windows_only=True)
        stage(BUILD / WINDOWS)
    else:
        if version_files() != {WINDOWS}:
            raise ValueError("Expected only the Windows build input on the release branch")
        assemble(DIST / WINDOWS, BUILD, BUILD / UNIVERSAL)
        stage(BUILD / UNIVERSAL)


if __name__ == "__main__":
    main()
