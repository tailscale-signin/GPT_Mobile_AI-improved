"""Audit split ownership and report actual unsigned APK sizes."""
import argparse
import json
from pathlib import Path
import sys
from zipfile import ZipFile
from build import MODULES, owner

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_ocr_payload import MACHINES, check_ocr_payload


def audit(directory):
    catalog = json.loads((directory / "catalog.json").read_text())
    seen = set()
    sizes = {}
    for module in MODULES:
        path = directory / (module + ".apk")
        with ZipFile(path) as apk:
            names = apk.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"Duplicate entries in {module}")
            if "AndroidManifest.xml" not in names:
                raise ValueError(f"Missing manifest in {module}")
            for name in names:
                if name.startswith(("lib/", "assets/ocr/", "assets/voice/", "assets/memory/", "assets/image-studio/")):
                    if name in seen or owner(name) != module:
                        raise ValueError(f"Unexpected ownership: {module}/{name}")
                    seen.add(name)
            if module == "base":
                check_ocr_payload(apk, MACHINES)
                if "assets/modular-core" not in names:
                    raise ValueError("Missing modular marker")
                for name, magic in (("assets/dexopt/baseline.prof", b"pro\x00"),
                                    ("assets/dexopt/baseline.profm", b"prm\x00")):
                    if name not in names or not apk.read(name).startswith(magic):
                        raise ValueError("Missing regenerated baseline profile")
            if module in ("base", "documents", "maps", "images") and "classes.dex" not in names:
                raise ValueError(f"Missing code in {module}")
        sizes[module] = path.stat().st_size
    if not any(n.endswith("libgptmobile_diffusion.so") for n in seen):
        raise ValueError("Missing Image Studio native engine")
    if not any(n.endswith("libgptmobile_gguf.so") for n in seen):
        raise ValueError("Missing GGUF payload")
    if not any(n.endswith("universal_sentence_encoder.tflite") for n in seen):
        raise ValueError("Missing memory model")
    return {"bytes": sizes, "stagingBytes": catalog["stagingBytes"],
            "savedBytes": catalog["stagingBytes"] - sizes["base"]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    print(json.dumps(audit(parser.parse_args().directory), indent=2))
