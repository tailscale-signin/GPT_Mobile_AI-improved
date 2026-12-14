#!/usr/bin/env python3
"""Execute production graph effects, acceptance kind, evidence phases, scoped body codec,
CI projections, semantic continuation resolution and JVM causal evidence on the host JVM.
Room/Android keystore publication, AudioRecord/device behavior, UI and network are not qualified.
Only explicitly named declaration slices and constant/fail-fast ports replace unrelated owners.
"""
from pathlib import Path
import argparse
import hashlib
import json
import subprocess
import sys

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--dependencies', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
if a.out.exists() and any(a.out.iterdir()):
    p.error('--out must be new or empty')
src = a.out / 'source'
src.mkdir(parents=True)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
manifest = {'scope': __doc__, 'production': {}, 'tests': {}, 'slices': {}, 'ports': {}, 'qualification_limits': ['No Room transaction or process-death execution', 'No Android keystore or physical AudioRecord execution', 'No network or server qualification', 'Full EvidenceBook orchestration is qualified by canonical Android CI, not this host scope']}
def digest(raw):
    return hashlib.sha256(raw).hexdigest()
def whole(path, group):
    raw = (root / path).read_bytes()
    (src / Path(path).name).write_bytes(raw)
    manifest[group][path] = digest(raw)
def port(name, content, reason):
    (src / name).write_text(content)
    manifest['ports'][name] = {'sha256': digest(content.encode()), 'reason': reason}
def declaration(path, start, end, prefix, filename, suffix=""):
    raw = (root / path).read_text()
    first = raw.index(start)
    text = prefix + raw[first:raw.index(end, first)] + suffix
    (src / filename).write_text(text)
    manifest['slices'][path + ':' + start] = {'source_sha256': digest(raw.encode()), 'slice_sha256': digest(text.encode())}
for file in ['github/RepositoryGraphOperationCatalog.kt', 'github/GitHubAcceptanceKind.kt', 'github/GitHubEvidencePhase.kt', 'github/GitHubEvidenceProjection.kt', 'workspace/ProtectedCheckpointBodies.kt', 'workspace/ProtectedCheckpointBodyStore.kt', 'workspace/ProtectedCheckpointReader.kt', 'workspace/WorkspaceDiagnosticSemanticPage.kt', 'workspace/WorkspaceDiagnosticReferences.kt', 'diagnostics/DiagnosticRecordChunks.kt', 'diagnostics/JvmCrashCausalEvidence.kt']:
    whole(base + file, 'production')
classes = [
    'permissions.RepositoryGraphReplayClassificationTest', 'github.RepositoryGraphOperationCatalogTest', 'github.GitHubAcceptanceKindTest', 'github.GitHubEvidencePhaseTest', 'github.GitHubCiEvidenceProjectionTest',
    'workspace.ProtectedCheckpointBodiesTest', 'workspace.ProtectedCheckpointBodyStoreTest', 'workspace.WorkspaceDiagnosticSemanticPageTest', 'diagnostics.JvmCrashCausalEvidenceTest'
]
for item in classes:
    whole(test + item.replace('.', '/') + '.kt', 'tests')
declaration(base + 'agent/ToolRoundAdmission.kt', 'internal fun boundedJsonBytes(', '/** A provider protocol', 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n', 'BoundedJson.kt')
declaration(base + 'github/GitHubOperationFamily.kt', 'internal fun String.githubOperationFamily()', 'internal fun String.isGatewayRepositoryTool()', 'package dev.chungjungsoo.gptmobile.data.github\n', 'GitHubOperationFamily.kt')
declaration(base + 'permissions/GitHubAuthorizationBoundary.kt', '    fun isReplayableRead(', '    /** Selecting a mutable branch', 'package dev.chungjungsoo.gptmobile.data.permissions\nimport kotlinx.serialization.json.*\ninternal object GitHubAuthorizationBoundary {\n', 'GitHubAuthorizationBoundary.kt', '\n}\n')
port('GraphBoundaryNativePort.kt', 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlinx.serialization.json.JsonObject\ninternal object GitHubOperationTool { fun nativeArguments(tool: String, arguments: JsonObject): JsonObject? = error("Non-graph native calls are outside graph replay fixtures") }\n', 'Graph-only replay tests must return before any unrelated native operation mapping')
port('GitHubPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
internal object GitHubAuthorizedCatalog { const val TOOL = "discover_available_tools" }
internal object GitHubWorkspaceClient { val readActions: Set<String> get() = error("Non-graph read classification outside fixtures") }
internal object GitHubBoundedCheckWait { const val MAX_SECONDS = 600 }
internal object GitHubRepositoryStateStore { fun digest(value: String) = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks.sha256(value) }
internal object GitHubEvidenceBook { fun digest(value: String) = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks.sha256(value) }
internal object GitHubEvidenceExcerpts { fun collect(value: JsonObject): Map<String, JsonObject> = error("Receipt source excerpt collection is outside CI page projection fixtures") }
''', 'Catalog constant and shared SHA256 identity; untested receipt excerpt path fails if invoked')
port('WorkspaceCriteriaPort.kt', '''package dev.chungjungsoo.gptmobile.data.workspace
internal object WorkspaceDiagnosticCriteria { const val MAXIMUM_PAGES = 16 }
''', 'Only the unchanged 16-page criterion count bound; full criterion ledger projection is outside this scope')
pins = json.loads((a.dependencies / 'pinned-sha256.json').read_text())
names = ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-reflect-1.6.10', 'kotlin-script-runtime-2.4.20', 'kotlinx-coroutines-core-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'kotlinx-serialization-json-jvm-1.11.0', 'annotations-23.0.0', 'junit-4.13.2', 'hamcrest-core-1.3']
jars = [a.dependencies / (name + '.jar') for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit('Dependency hash mismatch: ' + jar.name)
cp = ':'.join(map(str, jars))
manifest['dependencies'] = {jar.name: pins[jar.name] for jar in jars}
manifest['revision'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
manifest['runner_sha256'] = digest(Path(__file__).read_bytes())
compiled = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(a.out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))], capture_output=True, text=True, timeout=120)
(a.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest['compile_exit'] = compiled.returncode
if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    (a.out / 'receipt.json').write_text(json.dumps(manifest, indent=2))
    sys.exit(compiled.returncode)
run = subprocess.run(['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.' + item for item in classes]], capture_output=True, text=True, timeout=60)
(a.out / 'junit.log').write_text(run.stdout + run.stderr)
manifest['test_exit'] = run.returncode
(a.out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(run.stdout + run.stderr)
sys.exit(run.returncode)
