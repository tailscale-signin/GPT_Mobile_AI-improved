"""Check the native and model payload of a standalone runtime APK before publication."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
from zipfile import BadZipFile, ZipFile, ZIP_STORED

ROOT = Path(__file__).resolve().parents[2]
AUDIT = ROOT / "docs/audits/local-runtime-native-libraries.json"
MODEL = ROOT / "gradle/model-artifacts.json"
ABIS = ("arm64-v8a", "x86_64")

# Unchanged JNI binaries from the Gradle-verified LiteRT 2.4.1 and Moonshine 0.1.6 AARs.
LITERT = {
    "libLiteRt.so": "5ec8af1570c2e9e150e0489f3bcdd15e1398ffa73999c3daa2eb5959dd5e5e88",
    "libLiteRtClGlAccelerator.so": "89e582f47e3d36c5bf5a644c063897d877c0ac2cafab45b1092ff1c8041aa859",
    "liblitert_jni.so": "d653d65f4e614123ad226cc3d4abbf8ede936374866f99c3e857ebed9a6422bc",
}
MOONSHINE = {
    "arm64-v8a": {
        "libmoonshine-jni.so": "e59e783b2a98f427c545260817572300ade45be7e162a8feb90f0692269ac0f1",
        "libmoonshine.so": "d396193dd2c34a62f603589f645b587397202945cf45988fb99b706bc1a64482",
        "libonnxruntime.so": "86e85022fc539963177e478c8e9a8a8219bc3b0d7515bf5297a62986dbc45e7a",
    },
    "x86_64": {
        "libmoonshine-jni.so": "e4636d927f7e72888f6e0c10369db85cf639307ee6525ee1735a9275fae6bada",
        "libmoonshine.so": "38205c38e5208a567da1d28da5c3ceffd50323833732d8883e004c4a6126c27b",
        "libonnxruntime.so": "887bcdac57e4020ebe95c62200677b0f63a977be628a7a0231c7a6a8d8ab9c5c",
    },
}
# MediaPipe tasks-core 1.2.3 as shipped and after NDK llvm-strip --strip-unneeded.
EMBEDDING = {
    "arm64-v8a": ("85f5d87056a62230db461f66327a71d0bc1c671d3003ebd639486176d8f0ba65",
                  "b077579b4aaf50627a5ff1a95644cbd66cdd951ab2c272a9df0d1b879e80a367"),
    "x86_64": ("d2f8a1daa3805ddd5a002e16ed0373c29e5b810b4382e5d0d8b9ff0be8120108",
               "ee4f4499a3ffa27bd920d7c546200245d5ab269155664c99eaade2b05abf9657"),
}


def requirements(kind):
    """Map required APK paths to SHA-256 pins. Source-built engines use an ELF/ABI check."""
    required = {}
    if kind == "local":
        arm = "lib/arm64-v8a/"
        required[arm + "libgptmobile_gguf.so"] = ()
        required.update({arm + name: (digest,) for name, digest in LITERT.items()})
        # Compare to the checkout, never trust a digest supplied by the inspected APK.
        audit = AUDIT.read_bytes()
        required["assets/" + AUDIT.name] = (hashlib.sha256(audit).hexdigest(),)
        pins = json.loads(audit)["libraries"]
        names = ["liblitertlm_jni.so", "libLiteRtDispatch_Qualcomm.so", "libQnnHtp.so",
                 "libQnnHtpPrepare.so", "libQnnSystem.so"]
        names += [f"libQnnHtpV{htp}{part}.so" for htp in (73, 75, 79, 81) for part in ("Stub", "Skel")]
        for name in names:
            required[arm + name] = (pins[arm + name]["sha256"],)
    elif kind == "voice":
        for abi in ABIS:
            required[f"lib/{abi}/libtimed_kokoro.so"] = ()
            for name, digest in MOONSHINE[abi].items():
                required[f"lib/{abi}/{name}"] = (digest,)
    elif kind == "memory":
        model = json.loads(MODEL.read_bytes())["memory"]
        required["assets/memory/" + model["filename"]] = (model["sha256"],)
        for abi in ABIS:
            required[f"lib/{abi}/libmediapipe_tasks_jni.so"] = EMBEDDING[abi]
    else:
        raise ValueError(f"Unknown runtime companion: {kind}")
    return required


def verify_entry(apk, path, pins):
    info = apk.getinfo(path)
    if path.startswith("assets/memory/"):
        size = json.loads(MODEL.read_bytes())["memory"]["bytes"]
        if info.file_size != size or info.compress_type != ZIP_STORED:
            raise ValueError(f"Expected {size} uncompressed bytes for {path}")
    with apk.open(info) as stream:
        if pins:
            digest = hashlib.sha256()
            for block in iter(lambda: stream.read(256 * 1024), b""):
                digest.update(block)
            if digest.hexdigest() not in pins:
                raise ValueError(f"SHA-256 mismatch for {path}")
        else:
            # Only the two locally compiled JNI engines vary with the toolchain.
            header = stream.read(64)
            machine = {"arm64-v8a": 183, "x86_64": 62}[path.split("/")[1]]
            if (len(header) != 64 or header[:7] != b"\x7fELF\x02\x01\x01" or
                    struct.unpack_from("<HH", header, 16) != (3, machine)):
                raise ValueError(f"Invalid shared library or wrong ABI for {path}")
            # Consume the whole entry to check the ZIP CRC even for locally built engines.
            while stream.read(256 * 1024):
                pass


def validate(kind, path):
    required = requirements(kind)
    with ZipFile(path) as apk:
        files = apk.namelist()
        if len(files) != len(set(files)):
            raise ValueError("Duplicate APK entries")
        missing = (set(required) | {"AndroidManifest.xml", "classes.dex"}) - set(files)
        if missing:
            raise ValueError("Missing required payload: " + ", ".join(sorted(missing)))
        if kind == "memory" and any(name.endswith("/libmediapipe_tasks_textgenai_jni.so") for name in files):
            raise ValueError("Offline Memory includes an unused text generation runtime")
        for name, pins in required.items():
            verify_entry(apk, name, pins)
    return {"companion": kind, "checked": sorted(required)}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("companion", choices=("local", "voice", "memory"))
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(validate(args.companion, args.apk)))
    except (BadZipFile, OSError, ValueError) as error:
        parser.exit(1, f"Invalid {args.companion} companion: {error}\n")
