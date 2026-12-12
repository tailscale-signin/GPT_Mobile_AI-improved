#!/usr/bin/env python3
"""Compile whole organization-discovery and REST-cursor owners with their tests.

This exercises production read orchestration through controlled source callbacks.
Android transport, model facade, credential store and device integration remain
in the ordinary app test/build gate. No substitute implementations are compiled.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, action='append', required=True)
parser.add_argument('--mutation', choices=['bypass-owner', 'bypass-saved-binding'])
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
source = out / 'source'
source.mkdir(parents=True, exist_ok=True)
for stale in source.glob('*.kt'):
    stale.unlink()
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
         'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
         'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
         'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
jars = []
for name in names:
    found = [path for directory in args.dependencies for path in directory.rglob(name)]
    if not found:
        raise SystemExit('Missing pinned dependency: ' + name)
    jars.append(found[0].resolve())

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

manifest = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
            'source_state': 'Compiled whole-file hashes identify this working tree; revision identifies its starting commit.',
            'runner_sha256': sha(Path(__file__).read_bytes()), 'mutation': args.mutation, 'whole_files': [],
            'dependencies': {path.name: sha(path.read_bytes()) for path in jars}}
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
paths = [base + name + '.kt' for name in ('GitHubOrganizationDiscovery', 'GitHubRestPagination', 'WeakIdentityObservations')]
paths += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOrganizationDiscoveryTest.kt']
for name in paths:
    raw = (root / name).read_bytes()
    body = raw.decode()
    if args.mutation == 'bypass-owner' and name.endswith('/GitHubOrganizationDiscovery.kt'):
        needle = '            require(owner.identity("id", true) == organizationId && owner.text("login").equals(organization, true)) { "Repository owner identity changed." }\n'
        assert needle in body
        body = body.replace(needle, '', 1)
    if args.mutation == 'bypass-saved-binding' and name.endswith('/GitHubOrganizationDiscovery.kt'):
        needle = 'require(observed.matches(Regex("[a-f0-9]{64}")) && observed == currentBinding)'
        assert body.count(needle) == 1
        body = body.replace(needle, 'require(true)', 1)
    (source / Path(name).name).write_text(body)
    manifest['whole_files'].append({'path': name, 'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode())})
    if name.endswith('Test.kt'):
        manifest['test_cases'] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', body)
classpath = ':'.join(map(str, jars))
compile_command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                   '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                   '-d', str(out / 'tests.jar')] + list(map(str, sorted(source.glob('*.kt'))))
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest.update(compile_command=compile_command, compile_exit=compiled.returncode)
print(compiled.stdout + compiled.stderr)
if compiled.returncode:
    (out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
    raise SystemExit(compiled.returncode)
test_command = ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath,
                'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscoveryTest']
tested = subprocess.run(test_command, capture_output=True, text=True)
output = tested.stdout + tested.stderr
(out / 'junit.log').write_text(output)
expected = {
    'bypass-owner': ['crossOrganizationRecordsDuplicateIdsAndMalformedPermissionsAreRejected'],
    'bypass-saved-binding': ['savedOrganizationBindingRejectsChangedOrMissingAuthorityWithoutAdoptingIt']
}.get(args.mutation, [])
detected = bool(args.mutation and tested.returncode and all(name + '(' in output for name in expected))
manifest.update(test_command=test_command, test_exit=tested.returncode,
                negative_control_expected_tests=expected, negative_control_detected=detected)
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(output)
raise SystemExit((0 if manifest['negative_control_detected'] else 1) if args.mutation else tested.returncode)
