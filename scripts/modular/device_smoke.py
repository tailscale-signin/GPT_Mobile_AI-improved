"""Exercise a signed split set on a dedicated, initially clean physical device."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

from benchmark import measure
from build import PLUGINS
from install import installed
from payload_identity import identity


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True).strip()


def main(directory, receipt, commit):
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("Expected an exact commit")
    catalog = json.loads((directory / "catalog.json").read_text())
    package = catalog["package"]
    if package != "dev.melo.gptmobile.improved":
        raise ValueError("Unsupported test package")
    if adb("get-state") != "device":
        raise ValueError("Device unavailable")
    if adb("shell", "getprop", "ro.kernel.qemu") == "1" or adb("shell", "getprop", "ro.boot.qemu") == "1":
        raise ValueError("A physical device is required")
    if installed(package):
        raise ValueError("Refusing to modify a device with this app already installed")
    fingerprint = adb("shell", "getprop", "ro.build.fingerprint")
    if not fingerprint or "generic" in fingerprint.lower():
        raise ValueError("Physical device identity unavailable")
    created = False
    try:
        subprocess.run([sys.executable, "scripts/modular/install.py", str(directory)], check=True)
        created = True
        base_measurement = measure(package, 3)
        for arguments in (["--add", plugin] for plugin in PLUGINS):
            subprocess.run([sys.executable, "scripts/modular/install.py", str(directory), *arguments], check=True)
        component = adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a",
                        "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", package).splitlines()[-1]
        if not component.startswith(package + "/"):
            raise ValueError("Launcher unavailable")
        launch = adb("shell", "am", "start", "-S", "-W", "-n", component)
        if "Status: ok" not in launch:
            raise ValueError("Launch failed")
        full_measurement = measure(package, 3)
        for plugin in PLUGINS:
            subprocess.run([sys.executable, "scripts/modular/install.py", str(directory), "--remove", plugin], check=True)
        receipt.write_text(json.dumps({
            "schema": 1, "commit": commit, "package": package, "versionCode": catalog["version"],
            "deviceFingerprintSha256": hashlib.sha256(fingerprint.encode()).hexdigest(),
            "payloadIdentity": identity(directory), "physicalDevice": True, "checks": ["base-install", "all-plugin-installs", "cold-launch", "all-plugin-removals"],
            "measurements": {"base": base_measurement, "allPlugins": full_measurement},
            "inferenceQualified": False, "migrationQualified": False
        }, indent=2) + "\n")
    finally:
        if created:
            # Only remove the test installation created on this initially clean device.
            subprocess.run(["adb", "uninstall", package], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--dedicated-device", action="store_true", required=True)
    args = parser.parse_args()
    main(args.directory, args.receipt, args.commit)
