#!/usr/bin/env python3
"""Run complete GitHub progress parsers/history tests with publisher-pinned JVM jars.

An optional second pass compiles the complete dashboard against real Compose APIs.
Neither pass bypasses the production Android memory gate. Full Android/Hilt,
encrypted storage, Compose runtime rendering, device lifecycle, live GitHub and
release qualification remain separate checks.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import xml.etree.ElementTree as ET
import zipfile


KOTLIN_JARS = [
    "kotlin-compiler-embeddable-2.4.20.jar", "kotlin-stdlib-2.4.20.jar",
    "kotlin-reflect-1.6.10.jar", "kotlin-script-runtime-2.4.20.jar",
    "kotlinx-coroutines-core-jvm-1.11.0.jar", "kotlinx-coroutines-test-jvm-1.11.0.jar",
    "kotlinx-serialization-core-jvm-1.11.0.jar",
    "kotlinx-serialization-json-jvm-1.11.0.jar", "annotations-23.0.0.jar",
    "junit-4.13.2.jar", "hamcrest-core-1.3.jar",
]
PREFIX = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/"


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verification(root: Path):
    tree = ET.parse(root / "gradle/verification-metadata.xml").getroot()
    for node in tree.iter():
        node.tag = node.tag.split("}")[-1]
    pins = {}
    for artifact in tree.findall(".//artifact"):
        pins.setdefault(artifact.get("name"), set()).update(pin.get("value") for pin in artifact.findall("sha256"))
    return tree, pins


def compose_dependencies(root: Path, cache: Path, output: Path, manifest, pins):
    """Read verified cached AARs; never trust a loose extracted classes.jar."""
    target = output / "compose-dependencies"
    target.mkdir()
    jars = []
    for component in manifest.findall(".//component"):
        group, name, version = (component.get(key) for key in ("group", "name", "version"))
        selected = (group.startswith("androidx.compose") and name.endswith("-android") and
                    not any(part in name for part in ("test", "tooling"))) or (
            group == "org.jetbrains.kotlin" and name == "kotlin-compose-compiler-plugin-embeddable"
        ) or (group == "androidx.annotation" and name == "annotation-jvm" and version == "1.10.0")
        if not selected:
            continue
        for artifact in component.findall("artifact"):
            filename = artifact.get("name")
            allowed = {row.get("value") for row in artifact.findall("sha256")}
            if filename.endswith(".aar"):
                module_name = f"{name}-{version}.module"
                module_path = cache / "archives" / module_name
                if sha(module_path) not in pins[module_name]:
                    raise ValueError("Unverified Compose module: " + module_name)
                module = json.loads(module_path.read_text())
                variants = [file for variant in module["variants"] for file in variant.get("files", [])]
                archive_name = next(file["url"] for file in variants if file["name"] == filename)
                if "/" in archive_name or "\\" in archive_name:
                    raise ValueError("Invalid Compose archive name")
                archive = cache / "archives" / archive_name
                if sha(archive) not in allowed:
                    raise ValueError("Unverified Compose archive: " + archive_name)
                destination = target / (name + ".jar")
                with zipfile.ZipFile(archive) as source:
                    destination.write_bytes(source.read("classes.jar"))
                jars.append(destination)
            elif filename.endswith(".jar"):
                source = cache / (name + ".jar")
                if sha(source) not in allowed:
                    raise ValueError("Unverified Compose jar: " + filename)
                destination = target / (name + ".jar")
                destination.write_bytes(source.read_bytes())
                jars.append(destination)
    sdk = runpy.run_path(str(root / "scripts/provision_robolectric_sdks.py"))
    android = cache / "android.jar"
    if not sdk["verified"](android, sdk["SDKS"]["14-robolectric-10818077-i7"]["jar"]):
        raise ValueError("Unverified API 34 compile jar")
    return jars + [android]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--compose-cache", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / "receipt.json").exists():
        parser.error("Preserve the prior receipt by selecting a new output directory")
    manifest, pins = verification(root)
    jars = [(args.dependencies / name).resolve() for name in KOTLIN_JARS]
    plugin = (args.dependencies / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar").resolve()
    for jar in jars + [plugin]:
        if sha(jar) not in pins.get(jar.name, set()):
            raise ValueError("Dependency differs from repository pins: " + jar.name)
    owners = [PREFIX + "data/github/GitHubProgress" + name + ".kt" for name in ("Models", "Parser", "History", "Loader", "Links")]
    owners.append(PREFIX + "data/github/GitHubApiOrigins.kt")
    tests = [root / ("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgress" + name + "Test.kt")
             for name in ("Parser", "History", "Loader")]
    if not all(path.is_file() for path in tests):
        parser.error("The parser, history and loader behavior tests must all be present")
    paths = owners + [str(path.relative_to(root)) for path in tests]
    snapshot = out / "source"
    snapshot.mkdir()
    for path in paths:
        source = root / path
        (snapshot / source.name).write_bytes(source.read_bytes())
    before = {path: sha(root / path) for path in paths}
    # Compile the existing chat snapshot declaration alongside the status model.
    # Both live in one production package; compiling them in separate portable
    # suites previously hid a duplicate JVM/Kotlin class until the Android build.
    narrator = PREFIX + "data/github/GitHubProgressNarrator.kt"
    narrator_text = (root / narrator).read_text()
    start = narrator_text.index("internal data class GitHubProgressSnapshot(")
    end = narrator_text.index("/** Receipt-derived progress", start)
    declaration = narrator_text[start:end]
    before[narrator] = sha(root / narrator)
    (snapshot / "GitHubChatSnapshot.kt").write_text(
        "package dev.chungjungsoo.gptmobile.data.github\n\n" + declaration)
    receipt = {
        "schema": "github.progress-host.v1", "scope": __doc__,
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_binding": "EXACT_WORKING_TREE_BYTES", "whole_files": dict(before),
        "declaration_slices": {narrator: {
            "source_sha256": before[narrator],
            "declaration_sha256": hashlib.sha256(declaration.encode()).hexdigest(),
            "start_marker": "internal data class GitHubProgressSnapshot(",
            "end_marker": "/** Receipt-derived progress",
            "scope": "Existing chat snapshot type only; narration and provider execution are not compiled or exercised by this runner.",
        }},
        "runner_sha256": sha(Path(__file__)),
        "verification_manifest_sha256": sha(root / "gradle/verification-metadata.xml"),
        "dependency_sha256": {jar.name: sha(jar) for jar in jars + [plugin]},
        "tests": {str(path.relative_to(root)): re.findall(r"@Test\s+fun (\w+)\(", path.read_text()) for path in tests},
        "commands": [],
        "not_run": ["Full Android compilation/Hilt integration", "Encrypted Android history storage",
                    "Compose runtime and device rendering", "Device lifecycle and live GitHub", "Release qualification"],
    }
    receipt["whole_files"].pop(narrator)
    cp = os.pathsep.join(map(str, jars))

    def run(label: str, command: list[str]) -> bool:
        result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        log = out / (label + ".log")
        log.write_text(result.stdout)
        receipt["commands"].append({"label": label, "exit_code": result.returncode, "log_sha256": sha(log)})
        print(result.stdout, end="")
        return result.returncode == 0

    classes = out / "tests.jar"
    compiled = run("compile", ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                              "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-classpath", cp,
                              "-Xplugin=" + str(plugin), "-d", str(classes), *map(str, sorted(snapshot.glob("*.kt")))])
    passed = compiled and run("junit", ["java", "-Xmx256m", "-cp", str(classes) + os.pathsep + cp,
                                        "org.junit.runner.JUnitCore", *["dev.chungjungsoo.gptmobile.data.github." + path.stem for path in tests]])
    ui_passed = True
    if args.compose_cache and compiled:
        compose = compose_dependencies(root, args.compose_cache.resolve(), out, manifest, pins)
        compose_plugin = next(path for path in compose if path.name == "kotlin-compose-compiler-plugin-embeddable.jar")
        ui_paths = [PREFIX + "presentation/ui/setting/" + name + ".kt" for name in (
            "GitHubProgressDashboard", "GitHubProgressWidgets", "GitHubStatusTiles")]
        ui_paths.append(PREFIX + "data/github/GitHubElapsedTime.kt")
        ui_snapshot = out / "ui-source"
        ui_snapshot.mkdir()
        for path in ui_paths:
            source = root / path
            (ui_snapshot / source.name).write_bytes(source.read_bytes())
            before[path] = sha(source)
            receipt["whole_files"][path] = before[path]
        ui_cp = os.pathsep.join([str(classes), cp] + [str(path) for path in compose if path != compose_plugin])
        ui_passed = run("compose-compile", ["java", "-Xmx768m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                                           "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-classpath", ui_cp,
                                           "-Xfriend-paths=" + str(classes), "-Xplugin=" + str(compose_plugin),
                                           "-d", str(out / "ui.jar"), *map(str, sorted(ui_snapshot.glob("*.kt")))])
        receipt["compose_dependencies"] = {path.name: sha(path) for path in compose}
        receipt["compose_scope"] = "Complete dashboard, widgets and existing status tiles; real pinned Compose APIs and compiler, no application stubs or runtime render execution."
    unchanged = all(sha(root / path) == value for path, value in before.items()) and sha(Path(__file__)) == receipt["runner_sha256"]
    receipt["inputs_unchanged"] = unchanged
    receipt["status"] = "PASSED" if passed and ui_passed and unchanged else "FAILED"
    if (out / "junit.log").exists():
        matched = re.search(r"OK \((\d+) tests\)", (out / "junit.log").read_text())
        receipt["test_count"] = int(matched[1]) if matched else None
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(json.dumps({"status": receipt["status"], "tests": receipt.get("test_count"), "inputs_unchanged": unchanged}))
    return 0 if receipt["status"] == "PASSED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
