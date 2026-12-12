#!/usr/bin/env python3
"""Compile whole organization-discovery and pagination owners with focused tests.

Whole portable owners execute with exact current SHA-256 and operation-family
declaration slices from Android-dependent files. This qualifies local traversal
and checkpoint behavior only; Android transport, credential-store integration,
model facade, durable storage and device execution remain separate app gates.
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
parser.add_argument('--mutation', choices=['bypass-overlap', 'bypass-binding'])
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
    found = [path for directory in args.dependencies for path in sorted(directory.rglob(name))]
    if not found:
        raise SystemExit('Missing pinned dependency: ' + name)
    jars.append(found[0].resolve())


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


manifest = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Whole-file and exact declaration hashes identify compiled working-tree bytes; source_revision identifies the starting commit.',
    'runner_sha256': sha(Path(__file__).read_bytes()),
    'mutation': args.mutation,
    'whole_files': [],
    'declaration_slices': [],
    'dependencies': {path.name: sha(path.read_bytes()) for path in jars}
}
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
paths = [base + name + '.kt' for name in (
    'GitHubOrganizationDiscovery', 'GitHubRestPagination', 'WeakIdentityObservations',
    'GitHubComparisonPage', 'GitHubInventoryQuery', 'GitHubPullRequestQuery', 'GitHubPullFileInventory'
)]
paths += [
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundary.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOrganizationPaginationBoundaryTest.kt'
]
for name in paths:
    raw = (root / name).read_bytes()
    body = raw.decode()
    if args.mutation == 'bypass-overlap' and name.endswith('/GitHubPaginationBoundary.kt'):
        needle = 'branchList || tagList || releaseList || commitList || organizationRepositories || commitChecks'
        assert body.count(needle) == 1, 'Organization overlap guard no longer matches the negative control.'
        body = body.replace(needle, 'branchList || tagList || releaseList || commitList || commitChecks', 1)
    if args.mutation == 'bypass-binding' and name.endswith('/GitHubOrganizationDiscovery.kt'):
        needle = '        (result?.get("account_binding") ?: arguments["expected_account_binding"])?.let { put("expected_account_binding", it) }\n'
        assert body.count(needle) == 1, 'Organization account binding no longer matches the negative control.'
        body = body.replace(needle, '', 1)
    (source / Path(name).name).write_text(body)
    manifest['whole_files'].append({'path': name, 'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode())})
    if name.endswith('Test.kt'):
        manifest['test_cases'] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', body)


def declaration(name, selector, header, footer=''):
    path = root / base / (name + '.kt')
    raw = path.read_bytes()
    selected = selector(raw.decode())
    body = header + selected + footer
    (source / path.name).write_text(body)
    manifest['declaration_slices'].append({
        'path': str(path.relative_to(root)),
        'source_sha256': sha(raw),
        'declaration_sha256': sha(selected.encode()),
        'compiled_sha256': sha(body.encode()),
        'declarations': selected.strip()
    })


def digest_declaration(text):
    matches = [line for line in text.splitlines() if line.lstrip().startswith('fun digest(value: String): String =')]
    assert len(matches) == 1, 'Expected the current production digest declaration.'
    return matches[0] + '\n'


def family_declaration(text):
    start = text.index('internal fun String.githubOperationFamily(): String =')
    end = text.index('\ninternal fun String.isGatewayRepositoryTool()', start)
    return text[start:end]


declaration(
    'GitHubRepositoryStateStore', digest_declaration,
    'package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\ninternal class GitHubRepositoryStateStore {\n    companion object {\n',
    '    }\n}\n'
)
declaration(
    'GitHubOperationFamily', family_declaration,
    'package dev.chungjungsoo.gptmobile.data.github\n'
)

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
                'org.junit.runner.JUnitCore',
                'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOrganizationPaginationBoundaryTest']
tested = subprocess.run(test_command, capture_output=True, text=True)
output = tested.stdout + tested.stderr
(out / 'junit.log').write_text(output)
expected = {
    'bypass-overlap': ['partialOverlapAcrossOrganizationPagesInvalidatesCompleteCoverage'],
    'bypass-binding': [
        'changedBindingAccountOrganizationOrPageSizeCannotBorrowEarlierCoverage',
        'restoredCoverageRequiresTheSameAccountBindingAndOrganizationIdentity'
    ]
}.get(args.mutation, [])
detected = bool(args.mutation and tested.returncode and all(name + '(' in output for name in expected))
manifest.update(test_command=test_command, test_exit=tested.returncode,
                negative_control_expected_tests=expected, negative_control_detected=detected)
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(output)
raise SystemExit((0 if detected else 1) if args.mutation else tested.returncode)
