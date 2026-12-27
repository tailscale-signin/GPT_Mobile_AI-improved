"""Offline photo and chart OCR must work before any optional feature is installed."""
import hashlib
import struct

MACHINES = {"arm64-v8a": 183, "x86_64": 62}
LIBRARIES = ("libnexus_photo_ocr.so",)
# Pin the released models independently of the manifest in the inspected archive.
MODELS = {
    "assets/ocr/PP-OCRv6_det_tiny.onnx": (1829618, "f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5"),
    "assets/ocr/PP-OCRv6_rec_tiny.onnx": (1269595, "38cd559cb4b24c5056592d981b13e086f9472db9b3c8968296f0d0c2b4a65531"),
}


def check_ocr_payload(archive, abis, prefix=""):
    """Require one app-owned OCR bridge per packaged ABI."""
    names = set(archive.namelist())
    for abi in abis:
        for library in LIBRARIES:
            path = f"{prefix}lib/{abi}/{library}"
            if path not in names:
                raise ValueError(f"Missing base OCR library: {path}")
            with archive.open(path) as entry:
                header = entry.read(64)
            if (len(header) != 64 or header[:6] != b"\x7fELF\x02\x01" or
                    struct.unpack_from("<H", header, 18)[0] != MACHINES[abi]):
                raise ValueError(f"Invalid OCR library or wrong ABI: {path}")
    for asset, (size, digest) in MODELS.items():
        path = prefix + asset
        if path not in names or archive.getinfo(path).file_size != size or hashlib.sha256(archive.read(path)).hexdigest() != digest:
            raise ValueError(f"Missing or changed base OCR model: {path}")
