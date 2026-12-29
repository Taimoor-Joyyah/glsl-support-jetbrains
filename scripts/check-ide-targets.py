"""Require an official IDE download for each native release target. No IDE is installed."""
import json
from pathlib import Path
import sys
from urllib.request import urlopen

from native_package import SOURCE, TARGETS

URL = "https://data.services.jetbrains.com/products/releases?code=IIU,CL,PCP&latest=true&type=release"
PRODUCTS = {"IIU": "IntelliJ IDEA", "CL": "CLion", "PCP": "PyCharm"}
BASELINE = int(SOURCE.find("idea-version").get("since-build").split(".")[0])


def available(catalog, target):
    key = target.os
    if target.cpu == "arm64":
        key += "M1" if key == "mac" else "ARM64"
    for code, name in PRODUCTS.items():
        for product in catalog.get(code, []):
            build = int(product["build"].split(".")[0])
            link = product["downloads"].get(key, {}).get("link", "")
            if build >= BASELINE and link.startswith("https://download.jetbrains.com/"):
                yield name + " " + product["version"]
                break


if __name__ == "__main__":
    if len(sys.argv) > 1:
        catalog = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8-sig"))
    else:
        with urlopen(URL, timeout=45) as response:
            catalog = json.load(response)
    missing = []
    for key, target in TARGETS.items():
        matches = list(available(catalog, target))
        print(key, ", ".join(matches) or "No compatible download")
        if not matches:
            missing.append(key)
    if missing:
        sys.exit("Exclude targets without JetBrains installers before publishing: " + ", ".join(missing))
