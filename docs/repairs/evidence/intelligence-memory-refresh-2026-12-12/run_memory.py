#!/usr/bin/env python3
"""Repeat the December 6 whole-owner portable memory scope on current sources.

Only javax.inject annotations are stubbed. This does not run Android persistence,
FactVaultRepository dispatch, a live embedding backend, or a full Android build.
The existing 8960 MiB full-Android admission requirement remains unchanged.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[4])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--evidence', type=Path, default=Path(__file__).resolve().parent)
    args = parser.parse_args()
    root, work, evidence = args.repo.resolve(), args.work.resolve(), args.evidence.resolve()
    # Fresh compiler output prevents stale classes from establishing a pass.
    work.mkdir(parents=True, exist_ok=False)
    evidence.mkdir(parents=True, exist_ok=True)
    source = work / 'source'
    source.mkdir()
    old_path = 'docs/repairs/evidence/intelligence-completion-2026-12-06/memory/receipt.json'
    old_runner = 'docs/repairs/evidence/intelligence-completion-2026-12-06/run_memory.py'
    old = json.loads((root / old_path).read_text())
    paths = list(old['source_sha256'])
    expected_owners = [
        'MemoryInstructionPrecedence', 'MemorySimilarityFallback', 'MemoryModels',
        'KnowledgeGraphEngine', 'MemoryRecallPolicy', 'MemoryGraphRecall',
        'RecurringTopicLearning', 'MemoryLearning', 'MemoryMeaningPolicy',
        'MemoryCapturePolicy', 'MemoryEligibility', 'MemoryGoldenEvaluation'
    ]
    test_names = ['MemoryRecallSafetyTest', 'MemoryMeaningBehaviorTest', 'MemorySelectionTest']
    expected_paths = [
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/' + name + '.kt'
        for name in expected_owners
    ] + ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/TextTokenEstimate.kt'] + [
        'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/' + name + '.kt'
        for name in test_names
    ]
    if paths != expected_paths:
        raise SystemExit('Historical receipt does not describe the expected whole-owner memory scope')
    pins_path = args.dependencies / 'pinned-sha256.json'
    pins = json.loads(pins_path.read_text())
    jars = [args.dependencies / name for name in sorted(pins) if name != 'ktor-http-jvm-3.6.0.jar']
    for jar in jars:
        if sha256(jar) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    cp = os.pathsep.join(str(jar.resolve()) for jar in jars)
    original_hashes = {path: sha256(root / path) for path in paths}
    cases = {}
    for path in paths:
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        if path.endswith('Test.kt'):
            body = raw.decode()
            if '@Ignore' in body or 'Assume' in body or 'assumeTrue' in body or 'assumeFalse' in body:
                raise SystemExit('Skipped or assumption-based tests need explicit result accounting')
            cases[Path(path).stem] = re.findall(r'@Test\s+fun\s+([A-Za-z0-9_]+)\s*\(', body)
    if sum(map(len, cases.values())) != 26:
        raise SystemExit('The original memory scope must contain exactly 26 test cases')
    injection = source / 'Injection.kt'
    injection.write_text('package javax.inject\nannotation class Inject\nannotation class Singleton\n')
    receipt = {
        'schema': 'portable-memory-source-refresh.v1',
        'recorded_at_utc': datetime.now(timezone.utc).isoformat(),
        'scope': old['scope'],
        'limitations': __doc__,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_sha256': original_hashes,
        'compiled_files': {path: sha256(source / Path(path).name) for path in paths},
        'historical_receipt': {'path': old_path, 'sha256': sha256(root / old_path)},
        'historical_runner': {'path': old_runner, 'sha256': sha256(root / old_runner)},
        'runner_sha256': sha256(Path(__file__).resolve()),
        'ports': {'Injection.kt': {'sha256': sha256(injection), 'contents': injection.read_text()}},
        'dependencies': {jar.name: pins[jar.name] for jar in jars},
        'dependency_pins_sha256': sha256(pins_path),
        'toolchain_note': 'Uses the current pinned cache with Kotlin 2.4.20 and JUnit 4.13.2. JetBrains annotations are 23.0.0; the historical invocation listed 13.0 and unused daemon/build-tools jars. Production and test compilation scope is unchanged.',
        'test_cases': cases,
        'commands': [],
        'android': 'NOT_RUN', 'device': 'NOT_RUN', 'live_embedding_backend': 'NOT_RUN',
        'full_android_admission_required_mib': 8960,
        'java_version': subprocess.run(['java', '-version'], capture_output=True, text=True, check=True).stderr.strip()
    }
    compiler = [
        'java', '-Xmx600m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17',
        '-Xplugin=' + str((args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()),
        '-classpath', cp, '-d', str(work / 'classes'), str(injection),
        *[str(source / Path(path).name) for path in paths]
    ]
    receipt['commands'].append(compiler)
    compiled = subprocess.run(compiler, capture_output=True, text=True, timeout=180)
    (evidence / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode == 0:
        test = [
            'java', '-ea', '-Xmx256m', '-cp', str(work / 'classes') + os.pathsep + cp,
            'org.junit.runner.JUnitCore',
            *['dev.chungjungsoo.gptmobile.data.rag.' + name for name in test_names]
        ]
        receipt['commands'].append(test)
        tested = subprocess.run(test, capture_output=True, text=True, timeout=90)
        (evidence / 'test.log').write_text(tested.stdout + tested.stderr)
        receipt.update(test_exit=tested.returncode, test_output=tested.stdout + tested.stderr)
        receipt['test_count'] = 26 if re.search(r'^OK \(26 tests\)$', tested.stdout, re.MULTILINE) else None
    receipt['changed_sources_during_run'] = [path for path, digest in original_hashes.items() if sha256(root / path) != digest]
    receipt['result'] = 'PASS' if (receipt['compile_exit'] == 0 and receipt.get('test_exit') == 0
                                 and receipt.get('test_count') == 26 and not receipt['changed_sources_during_run']) else 'FAIL'
    receipt['logs_sha256'] = {name: sha256(evidence / name) for name in ('compile.log', 'test.log') if (evidence / name).is_file()}
    (evidence / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({key: receipt.get(key) for key in ('result', 'compile_exit', 'test_exit', 'test_count', 'changed_sources_during_run')}), flush=True)
    return 0 if receipt['result'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
