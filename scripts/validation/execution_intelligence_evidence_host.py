#!/usr/bin/env python3
"""Run complete production catalog, semantic-block and claim-batch owners on the JVM.

The task-classifier boundary is fixed to non-self-test diagnostic requests; this
does not qualify self-test routing. Criterion identity, operation family, freshness and authorization declarations are exact source slices; the
SHA-256 boundary is a port matching the production digest contract. Full Android session, protected storage and
provider/runner tests remain in the normal unit-test suite, not this host receipt.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def digest(value):
    return hashlib.sha256(value).hexdigest()


p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--dependencies', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
a.out.mkdir(parents=True, exist_ok=True)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
paths = [base + 'github/' + name + '.kt' for name in ('GitHubVerificationCatalog', 'GitHubCandidateBlocks', 'GitHubClaimBatches')]
paths.append('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionIntelligenceEvidenceTest.kt')
manifest = {'scope': __doc__, 'revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'owners': {name: digest((root / name).read_bytes()) for name in paths}, 'slices': {}}


def line(name, marker):
    text = (root / (base + 'github/' + name + '.kt')).read_text()
    result = next(row.strip() for row in text.splitlines() if marker in row)
    manifest['slices'][name] = {'source_sha256': digest(text.encode()), 'declaration_sha256': digest(result.encode())}
    return result


family_path = root / (base + 'github/GitHubOperationFamily.kt')
family = family_path.read_text().split('internal fun String.githubOperationFamily()')[1].split('\n\n')[0]
family = 'internal fun String.githubOperationFamily()' + family
manifest['slices']['GitHubOperationFamily'] = {'source_sha256': digest(family_path.read_bytes()), 'declaration_sha256': digest(family.encode())}
port = '''package dev.chungjungsoo.gptmobile.data.github
import java.security.MessageDigest
internal object GitHubTaskCoverage {
 fun matches(task: String): Boolean {
  check(!Regex("(?i)\\b(?:test|stress)\\b").containsMatchIn(task)) { "Self-test routing is outside this host fixture" }
  return false
 }
}
internal object GitHubEvidenceBook { fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) } }
internal object GitHubRequestCompletion {
''' + line('GitHubRequestCompletion', 'fun id(requirement:') + '\n}\n' + family + '\n'
for owner, key in [('GitHubEvidencePolicy', 'MAX_AGE_MS'), ('GitHubPolicyReadRecovery', 'AUTHORITY'), ('GitHubIntegrationRunContext', 'AUTHORIZATION_IDENTITY')]:
    declaration = line(owner, f'const val {key} = ')
    port += f'internal object {owner} {{\n{declaration}\n}}\n'
(a.out / 'ScopedBoundaries.kt').write_text(port)
manifest['boundary'] = {'source_sha256': digest(port.encode()), 'scope': 'Non-self-test diagnostic selection; SHA-256 and exact operation/criterion identity; no dispatch or evidence verification substitutes'}
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
pins = json.loads((a.dependencies / 'pinned-sha256.json').read_text())
jars = [a.dependencies / name for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit('Dependency mismatch: ' + jar.name)
manifest['dependencies'] = {jar.name: pins[jar.name] for jar in jars}
cp = ':'.join(map(str, jars))
compile_command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(a.out / 'tests.jar'), *[str(root / name) for name in paths], str(a.out / 'ScopedBoundaries.kt')]
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(a.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if not compiled.returncode:
    tested = subprocess.run(['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionIntelligenceEvidenceTest'], capture_output=True, text=True)
    (a.out / 'junit.log').write_text(tested.stdout + tested.stderr)
    manifest['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
(a.out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
raise SystemExit(compiled.returncode or manifest.get('test_exit', 1))
