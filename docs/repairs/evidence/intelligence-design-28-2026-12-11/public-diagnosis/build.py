#!/usr/bin/env python3
"""Reproduce the seven public-diagnosis regressions in a new evidence directory.

Compiles whole production GitHubDiagnosisLedger, ReplayUtf8 and their existing
diagnosis tests, plus the exact current GitHubEvidenceBook.digest declaration.
EvidenceBook/Room/UI persistence and full Android execution remain outside scope.
Existing evidence files cannot be overwritten by this runner.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[5])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    repo, output, dependencies = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    output.mkdir(parents=True, exist_ok=True)
    for name in ('compile.log', 'junit.log', 'receipt.json'):
        if (output / name).exists():
            raise SystemExit('Choose a fresh output directory; retained evidence is immutable: ' + name)
    pins = json.loads((dependencies / 'pinned-sha256.json').read_text())
    jars = [dependencies / name for name in sorted(pins)]
    for jar in jars:
        if sha(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    cp = ':'.join(map(str, jars))
    paths = [
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedger.kt',
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ReplayUtf8.kt',
        'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt'
    ]
    hashes = {path: sha((repo / path).read_bytes()) for path in paths}
    owner = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt'
    book = (repo / owner).read_bytes()
    hashes[owner] = sha(book)
    declarations = [line for line in book.decode().splitlines() if re.match(r'\s*fun digest\((?:text|value): String\)', line)]
    if len(declarations) != 1:
        raise SystemExit('The exact production digest declaration is missing or ambiguous.')
    digest = (
        'package dev.chungjungsoo.gptmobile.data.github\n'
        'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\n'
        'internal object GitHubEvidenceBook {\n' + declarations[0] + '\n}\n'
    )
    scope = ('Production diagnosis ledger, its regressions, ReplayUtf8 and the exact evidence digest declaration. '
             'Existing EvidenceBook/Room/UI persistence and full Android execution are not compiled or qualified '
             'in this subset. No alternate persistence implementation.')
    receipt = {
        'scope': scope,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
        'source_state': 'Whole-file SHA-256 values bind the exact current source; EvidenceBook is declaration-only in this scope.',
        'source_sha256': hashes,
        'whole_sources': paths,
        'digest_declaration_sha256': sha(digest.encode()),
        'digest_source_line_sha256': sha(declarations[0].encode()),
        'digest_compilation_unit': digest,
        'dependencies_sha256': pins,
        'runner_sha256': sha(Path(__file__).read_bytes()),
        'live_requests': False
    }
    with tempfile.TemporaryDirectory(prefix='public-diagnosis-') as temporary:
        sources = Path(temporary)
        for path in paths:
            (sources / Path(path).name).write_bytes((repo / path).read_bytes())
        (sources / 'GitHubEvidenceBook.kt').write_text(digest)
        compile_command = [
            'java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
            '-d', str(sources / 'tests.jar'), *map(str, sorted(sources.glob('*.kt')))
        ]
        compiled = subprocess.run(compile_command, capture_output=True, text=True)
        (output / 'compile.log').write_text(f'Compiler exit {compiled.returncode}\n' + compiled.stdout + compiled.stderr)
        test_command = [
            'java', '-ea', '-Xmx256m', '-cp', str(sources / 'tests.jar') + ':' + cp,
            'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubDiagnosisLedgerTest'
        ]
        tested = subprocess.run(test_command, capture_output=True, text=True) if compiled.returncode == 0 else None
        log = tested.stdout + tested.stderr if tested else compiled.stdout + compiled.stderr
        (output / 'junit.log').write_text(log.rstrip() + '\n')
        observed = re.search(r'OK \((\d+) tests\)', log)
        receipt.update(
            compile_command=[part.replace(str(dependencies), '$KOTLIN_TEST_JARS').replace(str(sources), '$TEMP') for part in compile_command],
            test_command=[part.replace(str(dependencies), '$KOTLIN_TEST_JARS').replace(str(sources), '$TEMP') for part in test_command],
            compile_exit=compiled.returncode,
            test_exit=tested.returncode if tested else None,
            tests_run=int(observed[1]) if observed else None,
            junit=log
        )
    for path, expected in hashes.items():
        if sha((repo / path).read_bytes()) != expected:
            raise SystemExit('Source changed during qualification: ' + path)
    (output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(log)
    if compiled.returncode or tested is None or tested.returncode or receipt['tests_run'] != 7:
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
