#!/usr/bin/env python3
"""Build the upstream Pillow security fix until its stable wheel is released."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import sys
import tempfile
import urllib.request

VERSION = "13.1.0.dev0"
COMMIT = "ed992c74936124245d4c4f9ec916ef47a334ce8b"
SHA256 = "080d37dcc6833922df196070ff083c574839e6d359f88b5602c607dbcf45cace"
URL = f"https://codeload.github.com/python-pillow/Pillow/tar.gz/{COMMIT}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wheel-dir", type=Path, required=True)
    parser.add_argument("--install", action="store_true")
    args = parser.parse_args()
    args.wheel_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / "pillow-source.tar.gz"
        digest = hashlib.sha256()
        with urllib.request.urlopen(URL, timeout=120) as response, archive.open("wb") as output:
            while chunk := response.read(1024 * 1024):
                digest.update(chunk)
                output.write(chunk)
        if digest.hexdigest() != SHA256:
            raise SystemExit("Pillow source archive digest mismatch")
        subprocess.run([sys.executable, "-m", "pip", "wheel", "--no-deps", "--no-build-isolation",
                        "--no-cache-dir", str(archive), "-w", str(args.wheel_dir)], check=True)
    wheels = list(args.wheel_dir.glob(f"pillow-{VERSION}-*.whl"))
    if len(wheels) != 1:
        raise SystemExit("Expected exactly one source-pinned Pillow wheel")
    if args.install:
        subprocess.run([sys.executable, "-m", "pip", "install", "--no-deps", "--force-reinstall", str(wheels[0])], check=True)
        subprocess.run([sys.executable, "-c", f"""
from PIL import Image, ImageMath, __version__
assert __version__ == {VERSION!r}
a = Image.new("I", (1, 1), -2147483648)
b = Image.new("I", (1, 1), -1)
assert ImageMath.lambda_eval(lambda x: x["a"] / x["b"], a=a, b=b).getpixel((0, 0)) == -2147483648
assert ImageMath.lambda_eval(lambda x: x["a"] % x["b"], a=a, b=b).getpixel((0, 0)) == 0
"""], check=True)


if __name__ == "__main__":
    main()
