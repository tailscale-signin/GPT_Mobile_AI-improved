"""Check on-demand module contents and reject optional payloads in the Play base."""
import argparse
import fnmatch
import json
from pathlib import Path
import sys
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from check_ocr_payload import LIBRARIES as OCR_LIBRARIES, MACHINES, check_ocr_payload
MODULES = {"images", "local", "compute", "voice", "speech", "memory", "documents", "maps"}
REQUIRED = {
    "images": ("libgptmobile_diffusion.so",),
    "local": ("libgptmobile_gguf.so",),
    "compute": ("liblitert*", "libLiteRt*"),
    "voice": ("libtimed_kokoro.so",),
    "speech": ("libmediapipe_tasks_jni.so",),
    "maps": ("libmaplibre*", "libmapbox*"),
}


def check(path):
    rules = json.loads((ROOT / "gradle/play-native-ownership.json").read_text())
    with ZipFile(path) as bundle:
        names = bundle.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate bundle entries")
        for module in MODULES:
            if f"{module}/manifest/AndroidManifest.xml" not in names:
                raise ValueError(f"Missing {module} feature manifest")
        for module, patterns in REQUIRED.items():
            arm64 = [Path(name).name for name in names if name.startswith(f"{module}/lib/arm64-v8a/")]
            if not any(fnmatch.fnmatchcase(name, pattern) for name in arm64 for pattern in patterns):
                raise ValueError(f"Missing arm64 native payload in {module}")
        check_ocr_payload(bundle, MACHINES, "base/")
        for name in names:
            if "/assets/ocr/" in name and not name.startswith("base/"):
                raise ValueError(f"Misplaced OCR asset: {name}")
            if "/lib/" not in name or not name.endswith(".so"):
                continue
            module = name.split("/", 1)[0]
            library = Path(name).name
            owners = [owner for owner, patterns in rules.items()
                      if any(fnmatch.fnmatchcase(library, pattern) for pattern in patterns)]
            if library in OCR_LIBRARIES:
                owners = ["base"]
            if library == "libgptmobile_diffusion.so":
                owners = ["images"]
            if owners and owners != [module]:
                raise ValueError(f"Misplaced native library: {name}")
        for asset in ("memory/universal_sentence_encoder.tflite", "voice/language_detector.tflite"):
            module = asset.split("/", 1)[0]
            if f"{module}/assets/{asset}" not in names or f"base/assets/{asset}" in names:
                raise ValueError(f"Missing or duplicated feature asset: {asset}")
        if not any(name.startswith("documents/dex/classes") and name.endswith(".dex") for name in names):
            raise ValueError("Missing document parser code")
        return len(MODULES)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle")
    print("Verified feature modules:", check(parser.parse_args().bundle))
