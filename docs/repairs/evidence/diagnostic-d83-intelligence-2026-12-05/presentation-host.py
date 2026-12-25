#!/usr/bin/env python3
"""Qualify whole platform-independent D14/D18 production files; no Android/device claim."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[4])
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
source = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/"
tests = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/"
sources = [source + item + ".kt" for item in (
    "data/context/ExecutionRequestDetails", "data/github/GatewayRouteDecision",
    "data/github/GatewayExecutionPolicy", "data/github/GitHubReleaseCandidate",
    "data/github/GitHubBuildModels", "data/github/GitHubCheckSummary",
    "presentation/ui/setting/ReleaseReadinessStep",
)]
classes = ["data.context.ExecutionRequestDetailsTest", "data.github.GatewayRouteDecisionTest", "presentation.ui.setting.ReleaseReadinessPresentationTest"]
sources += [tests + name.replace(".", "/") + ".kt" for name in classes]
hashes = {name: hashlib.sha256((args.repo / name).read_bytes()).hexdigest() for name in sources}
jars = sorted(path for path in args.tools.glob("*.jar") if path.name not in ("ktlint.jar", "kotlin-build-tools-api-2.4.20.jar", "kotlin-daemon-embeddable-2.4.20.jar"))
classpath = ":".join(str(path.resolve()) for path in jars)
command = ["java", "-Xmx500m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
           "-Xplugin=" + str(args.tools / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"), "-d", str(args.out / "tests.jar")] + [str(args.repo / name) for name in sources]
compiled = subprocess.run(command, capture_output=True, text=True)
(args.out / "compile.log").write_text(compiled.stdout + compiled.stderr)
test_command = ["java", "-Xmx256m", "-ea", "-cp", str(args.out / "tests.jar") + ":" + classpath, "org.junit.runner.JUnitCore"] + ["dev.chungjungsoo.gptmobile." + name for name in classes]
tested = subprocess.run(test_command, capture_output=True, text=True) if compiled.returncode == 0 else None
output = tested.stdout + tested.stderr if tested else compiled.stdout + compiled.stderr
(args.out / "tests.log").write_text(output)
receipt = {
    "scope": "Whole production files and complete test classes; no substitute implementations. Android/Compose rendering, complete provider pipeline, device and release qualification remain separate.",
    "source_sha256": hashes, "toolchain_sha256": {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in jars},
    "compiler_command": command, "test_command": test_command, "compile_exit": compiled.returncode, "test_exit": tested.returncode if tested else None,
    "worktree_parent": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=args.repo, text=True).strip(),
    "source_changed_after_snapshot": [name for name, digest in hashes.items() if hashlib.sha256((args.repo / name).read_bytes()).hexdigest() != digest],
    "output": output,
}
(args.out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
print(output, end="")
raise SystemExit(compiled.returncode or (tested.returncode if tested else 1))
