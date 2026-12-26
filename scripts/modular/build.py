"""Create aligned unsigned Android split APKs from a single audited staging APK."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile

PLUGINS = {"local": ["compute"], "voice": ["compute", "speech"], "memory": ["speech"],
           "images": [], "documents": [], "maps": []}
MODULES = ["base", "compute", "speech", *PLUGINS]


def owner(path):
    if path.startswith("assets/voice/") or path.startswith("assets/pocket-compiled"):
        return "voice"
    if path.startswith("assets/image-studio/"):
        return "images"
    if path.startswith("assets/memory/"):
        return "memory"
    if path.startswith(("assets/com/tom_roush/", "assets/org/apache/poi/")):
        return "documents"
    if path.startswith("lib/"):
        name = Path(path).name.lower()
        for module, prefixes in {
            "images": ("libgptmobile_diffusion",),
            "maps": ("libmaplibre", "libmapbox"),
            "speech": ("libmediapipe_tasks_jni",),
            "voice": ("libtimed_kokoro", "libkokoro", "libmoonshine", "libmediapipe_tasks_audio", "libonnxruntime"),
            "local": ("libgptmobile_gguf", "libggml", "libllama", "libmtmd", "libgeniex", "liblitertlm"),
            "compute": ("libqnn", "libnpu_jni", "libomp", "liblitert", "libynnpack", "libhta_", "libcalculator", "libplatformvalidator", "libsnpe")
        }.items():
            if name.startswith(prefixes):
                return module
    return "base"


def skip(path):
    return (re.fullmatch(r"classes\d*\.dex", path) or
            re.fullmatch(r"META-INF/(MANIFEST.MF|[^/]+\.(SF|RSA|DSA|EC))", path, re.I) or
            path in ("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"))


def platform_jar(sdk):
    """SDK managers install API 37 as android-37 or, with a minor version, android-37.0."""
    for name in ("android-37", "android-37.0"):
        jar = sdk / "platforms" / name / "android.jar"
        if jar.is_file():
            return jar
    raise ValueError("Android platform 37 is not installed")


def run(*args):
    subprocess.run(args, check=True)


def restore_profile(apk, raw, work, profgen):
    """Recompile the staging profile against the rewritten base DEX offsets."""
    with ZipFile(apk) as source:
        profile = work / "staging.prof"
        profile.write_bytes(source.read("assets/dexopt/baseline.prof"))
    rules = work / "baseline-obfuscated.txt"
    binary = work / "baseline.prof"
    metadata = work / "baseline.profm"
    run(profgen, "dumpProfile", "--profile", profile, "--apk", apk, "--output", rules)
    if not rules.stat().st_size:
        raise ValueError("Staging profile has no rules")
    run(profgen, "bin", rules, "--apk", raw, "--profile-format", "v0_1_0_p",
        "--output", binary, "--output-meta", metadata)
    for path, magic in ((binary, b"pro\x00"), (metadata, b"prm\x00")):
        if not path.is_file() or path.stat().st_size < 17 or not path.read_bytes().startswith(magic):
            raise ValueError("Invalid regenerated profile: " + path.name)
    # Verify the new profile against the exact DEX files it describes.
    run(profgen, "dumpProfile", "--profile", binary, "--apk", raw,
        "--output", work / "verified-profile.txt")
    with ZipFile(raw, "a") as target:
        target.write(binary, "assets/dexopt/baseline.prof")
        target.write(metadata, "assets/dexopt/baseline.profm")


def build(apk, out, sdk, tools, work, profgen):
    info = subprocess.check_output([tools / "aapt2", "dump", "badging", apk], text=True)
    package, version = re.search(r"package: name='([\w.]+)' versionCode='(\d+)'", info).groups()
    if not package.startswith("dev.melo.gptmobile.improved"):
        raise ValueError("Unexpected staging package")
    with ZipFile(apk) as source:
        names = source.namelist()
        if len(set(names)) != len(names) or "assets/modular-core" in names:
            raise ValueError("Expected a complete, non-modular APK without duplicate entries")
        dex = [source.extract(n, work) for n in names if re.fullmatch(r"classes\d*\.dex", n)]
        run("java", "-Xmx6g", "-cp", os.environ["DEXLIB_CLASSPATH"],
            Path(__file__).with_name("Partition.java"), work, *dex)
        sizes = {}
        for module in MODULES:
            raw = work / (module + ".apk")
            code = sorted((work / module).glob("*.dex"))
            if module in ("base", "documents", "maps", "images") and not code:
                raise ValueError("Missing DEX for " + module)
            if module != "base":
                xml = work / "AndroidManifest.xml"
                xml.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 package="{package}" split="{module}" android:versionCode="{version}" android:isFeatureSplit="true">
 <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="37"/>
 <application android:hasCode="{str(bool(code)).lower()}"/></manifest>''')
                run(tools / "aapt2", "link", "-I", platform_jar(sdk),
                    "--manifest", xml, "-o", raw)
            with ZipFile(raw, "a") as target:
                if module == "base":
                    target.writestr("assets/modular-core", "1")
                payload = len(code)
                for file in code:
                    target.write(file, file.name, source.getinfo("classes.dex").compress_type)
                for path in names:
                    if skip(path) or owner(path) != module:
                        continue
                    target.writestr(path, source.read(path), source.getinfo(path).compress_type)
                    payload += 1
                if not payload:
                    raise ValueError("No payload for " + module)
            if module == "base":
                restore_profile(apk, raw, work, profgen)
            dest = out / raw.name
            run(tools / "zipalign", "-P", "16", "4", raw, dest)
            sizes[module] = dest.stat().st_size
    report = dict(package=package, version=int(version), plugins=PLUGINS, bytes=sizes,
                  stagingBytes=apk.stat().st_size, savedBytes=apk.stat().st_size - sizes["base"])
    (out / "catalog.json").write_text(json.dumps(report, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--tools", default="37.0.0")
    parser.add_argument("--profgen", type=Path, help="Android SDK profgen executable")
    args = parser.parse_args()
    sdk = Path(os.environ["ANDROID_HOME"])
    args.output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory() as tmp:
        profgen = args.profgen or sdk / "cmdline-tools/latest/bin/profgen"
        if not profgen.is_file():
            parser.error("Install Android SDK command-line tools or supply --profgen")
        build(args.apk, args.output, sdk, sdk / "build-tools" / args.tools, Path(tmp), profgen)
