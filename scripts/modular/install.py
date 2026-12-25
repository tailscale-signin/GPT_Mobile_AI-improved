"""Install a signed base and a complete selection of matching Android splits."""
import argparse
import json
from pathlib import Path
import re
import subprocess
from build import MODULES, PLUGINS


def selection(installed, add, remove):
    unknown = set(installed) - set(MODULES)
    if unknown:
        raise ValueError(f"Unrecognized installed splits {unknown}. Refusing to replace them.")
    wanted = ((set(installed) & PLUGINS.keys()) | set(add)) - set(remove)
    required = {"base", *wanted}
    for plugin in wanted:
        required.update(PLUGINS[plugin])
    return [name for name in MODULES if name in required]


def output(*args):
    return subprocess.check_output(args, text=True)


def installed(package):
    packages = output("adb", "shell", "pm", "list", "packages", package).splitlines()
    if "package:" + package not in packages:
        return []
    details = output("adb", "shell", "dumpsys", "package", package)
    matches = re.findall(r"^\s*splits=\[([^\]]+)\]", details, re.M)
    if len(set(matches)) != 1:
        raise ValueError("Cannot verify installed splits")
    return [name.strip() for name in matches[0].split(",")]


def verify(apks, package, version):
    identities = set()
    for path in apks:
        badging = output("aapt2", "dump", "badging", path).splitlines()[0]
        split = re.search(r" split='([^']+)'", badging)
        if (not badging.startswith(f"package: name='{package}' versionCode='{version}'") or
                (split[1] if split else "base") != path.stem):
            raise ValueError(f"Mismatch in {path}")
        report = output("apksigner", "verify", "--print-certs", path)
        identities.add(tuple(re.findall(r"Signer #\d+ certificate SHA-256 digest: (\w+)", report)))
    if len(identities) != 1 or () in identities:
        raise ValueError("Missing or inconsistent APK signing certificates")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--add", action="append", choices=PLUGINS, default=[])
    parser.add_argument("--remove", action="append", choices=PLUGINS, default=[])
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    catalog = json.loads((args.directory / "catalog.json").read_text())
    package = catalog["package"]
    if package not in ("dev.melo.gptmobile.improved", "dev.melo.gptmobile.improved.geniex"):
        parser.error("Unsupported package")
    current = installed(package)
    modules = selection(current, args.add, args.remove)
    paths = [args.directory / (m + ".apk") for m in modules]
    verify(paths, package, catalog["version"])
    print("Selected", modules, "APK bytes", sum(p.stat().st_size for p in paths))
    if not args.dry_run:
        verb = "install-multiple" if len(paths) > 1 else "install"
        subprocess.run(["adb", verb, "-r", *paths], check=True)
        if set(installed(package)) != set(modules):
            raise RuntimeError("Device split inventory differs from requested installation")
