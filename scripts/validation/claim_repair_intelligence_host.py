#!/usr/bin/env python3
"""Execute production claim extraction, repair, schema and candidate owners.

AgentContracts compiles whole with shape-only ports for unused provider/Android
DTOs. Provider responses, clock and persistence are controlled callbacks in the
unchanged repair tests. Transport classification runs on production code.
The only thrown network fixture is a bare closed channel without provider
response metadata. Other provider exceptions fail this controlled fixture. The
renderer and live-pointer integration tests are explicitly excluded because
the full EvidencePolicy/Book/Android integration belongs to canonical CI.
Freshness and authorization keys are taken directly from production declarations.
"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--dependencies', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
a.out.mkdir(parents=True, exist_ok=True)
src = a.out / 'source'
src.mkdir()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': __doc__, 'whole': {}, 'slices': {}, 'ports': {}, 'excluded_tests': []}


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def whole(path):
    raw = (root / path).read_bytes()
    (src / Path(path).name).write_bytes(raw)
    receipt['whole'][path] = sha(raw)


def sliced(path, result, name=None):
    (src / (name or Path(path).name)).write_text(result)
    receipt['slices'][path] = {'source_sha256': sha((root / path).read_bytes()), 'compiled_sha256': sha(result.encode())}


def port(name, text, scope):
    (src / name).write_text(text)
    receipt['ports'][name] = {'sha256': sha(text.encode()), 'scope': scope}


port('Photos.kt', 'package dev.chungjungsoo.gptmobile.data.photos\nclass PhotoGroup\n',
     'Display-only field of AgentToolResult. No photos are created or inspected by the claim verifier.')
for name in ['agent/ToolContractFingerprint', 'github/GitHubAcceptanceRows', 'github/GitHubClaimBatches', 'github/GitHubClaimRepair', 'github/GitHubClaimExtraction', 'github/GitHubCandidateBlocks', 'github/GitHubVerificationCatalog', 'agent/AgentContracts', 'agent/IntelligenceEffort', 'agent/ResponseDetail', 'github/GitHubRequestMaterial', 'context/ProfileReasoningPreference', 'context/TextTokenEstimate', 'network/ProviderRetryPolicy', 'agent/ReplayUtf8', 'agent/ReplayJsonBytes', 'github/GitHubProposalRefusal']:
    whole(base + name + '.kt')
for name in ['GitHubClaimRepairTest', 'GitHubExecutionIntelligenceEvidenceTest', 'GitHubProposalRefusalBoundsTest']:
    whole(test + 'github/' + name + '.kt')
whole(base + 'network/NetworkFailureKind.kt')
path = base + 'network/ProviderTransportFailure.kt'
code = (root / path).read_text()
start = code.index('internal fun sanitizedCauseTypes(')
sliced(path, 'package dev.chungjungsoo.gptmobile.data.network\nimport java.util.Collections\nimport java.util.IdentityHashMap\n' + code[start:code.index('\n\n', start)] + '\n')
for name, integration_test in [
    ('GitHubClaimBatchesTest', 'missingOptionalPointerIsOmittedOnlyWithCompleteExplicitCoverage'),
    ('GitHubVerificationCatalogTest', 'extractingTheFreshPointerDoesNotMakeThePreviousObservationCurrent'),
]:
    path = test + 'github/' + name + '.kt'
    code = (root / path).read_text()
    start = code.index('    @Test fun ' + integration_test + '(')
    end = code.index('    @Test fun ', start + 10)
    sliced(path, code[:start] + code[end:])
    receipt['excluded_tests'].append(f'{name}.{integration_test} (requires full EvidencePolicy integration)')

# Reuse the established unused DTO boundary by exact source expression, rather
# than inventing a second AgentContracts shape that can silently drift.
boundary_path = 'scripts/validation/intelligence_execution_host.py'
tree = ast.parse((root / boundary_path).read_text())
main = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'main')
definition = next(node.value for node in main.body if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'ports' for t in node.targets))
ports = eval(compile(ast.Expression(definition), boundary_path, 'eval'), {'header': lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\n'})
receipt['boundary_source_sha256'] = sha((root / boundary_path).read_bytes())
for name, code in ports.items():
    if name.startswith('Unused'):
        if name == 'UnusedAgentDtos.kt':
            code += 'class ProgressDeadlineOutcome private constructor()\n'
        if name == 'UnusedNetworkDtos.kt':
            code = code.replace('class ProviderLimitDecision\n', '') + 'class ProviderReportedCharge\n'
        port(name, code, 'Unused shape-only DTO; no fixture invokes its behavior')

lineage_path = base + 'diagnostics/OutputFingerprint.kt'
lineage = (root / lineage_path).read_text()
lineage = lineage[lineage.index('@Serializable\nenum class OutputOrigin'):lineage.index('\nprivate val modelIdentifier')]
sliced(lineage_path, 'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\n' + lineage, 'OutputLineage.kt')
path = base + 'context/ReasoningPolicy.kt'
code = (root / path).read_text()
sliced(path, 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n' + code[code.index('@Serializable\nenum class ReasoningMode'):code.index('\n\n@Serializable\nenum class ReasoningTemplateControl')], 'ReasoningMode.kt')
path = base + 'network/ProviderLimitDecision.kt'
code = (root / path).read_text()
sliced(path, 'package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\n' + code[code.index('@Serializable\ndata class ProviderLimitDecision'):code.index('\ninternal suspend fun ProviderLimitDecision.bindAuthority')])
path = base + 'agent/GitHubOutputContinuationSession.kt'
code = (root / path).read_text()
start = code.index('internal fun String?.isGitHubOutputLimit()')
sliced(path, 'package dev.chungjungsoo.gptmobile.data.agent\n' + code[start:code.index('\n\n', start)] + '\n')
path = base + 'github/GitHubOperationFamily.kt'
code = (root / path).read_text()
family = code[code.index('internal fun String.githubOperationFamily()'):code.index('\n\ninternal fun String.isGatewayRepositoryTool()')]
sliced(path, 'package dev.chungjungsoo.gptmobile.data.github\n' + family)
id_path = base + 'github/GitHubRequestCompletion.kt'
identity = next(line.strip() for line in (root / id_path).read_text().splitlines() if 'fun id(requirement:' in line)
sliced(id_path, 'package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubRequestCompletion {\n' + identity + '\n}\n')
for owner, key in [('GitHubEvidencePolicy', 'MAX_AGE_MS'), ('GitHubPolicyReadRecovery', 'AUTHORITY'), ('GitHubIntegrationRunContext', 'AUTHORIZATION_IDENTITY')]:
    path = base + 'github/' + owner + '.kt'
    declaration = next(row.strip() for row in (root / path).read_text().splitlines() if row.strip().startswith(f'const val {key} = '))
    sliced(path, f'package dev.chungjungsoo.gptmobile.data.github\ninternal object {owner} {{\n{declaration}\n}}\n')
port('GitHubPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
internal object GitHubEvidenceBook { fun digest(value: String) = ReplayUtf8.observe(value).sha256 }
internal object GitHubTaskCoverage { fun matches(task: String): Boolean { check(!task.contains("self-test", true)); return false } }
internal object GitHubAuthorizedCatalog { const val TOOL = "discover_available_tools" }
''', 'SHA-256 boundary matches production; fixture excludes self-test classification and catalog discovery')
port('SchemaBoundary.kt', '''package dev.chungjungsoo.gptmobile.data.agent
object ToolArgumentValidator { fun errors(value: kotlinx.serialization.json.JsonObject, schema: kotlinx.serialization.json.JsonObject): List<String> = error("Tool dispatch schema is outside claim-only fixture") }
class SavedEvidenceAccessDenied: RuntimeException()
class ProviderRecoveryFailure: RuntimeException()
''', 'No tools are dispatched in claim formatting tests')
port('NetworkBoundary.kt', '''package dev.chungjungsoo.gptmobile.data.network
import kotlinx.serialization.json.JsonObject
class GitHubProviderCheckpoint
class GitHubTransportCheckpoint(val key: String)
class ErrorDetail(val code: String, val message: String, val providerLimit: ProviderLimitDecision?, val failureDetails: JsonObject?)
fun providerExceptionDetails(error: Exception, partialOutput: Boolean): ErrorDetail? {
    check(error.javaClass == java.nio.channels.ClosedChannelException::class.java && error.cause == null && partialOutput) {
        "Provider-specific exception metadata outside controlled fixture"
    }
    return null
}
''', 'No provider-specific metadata for the bare closed-channel fixture. The real transport classifier and cause sanitizer run.')
port('ContextBoundary.kt', '''package dev.chungjungsoo.gptmobile.data.context
class CapturedProviderAuthority
class DispatchPolicyChangedException: RuntimeException()
class ProviderWaitAuthorityChanged: RuntimeException()
''', 'Unused authorization exception/DTO shapes; accepted provider callbacks are controlled by tests')
port('GatewayBoundary.kt', 'package dev.chungjungsoo.gptmobile.data.network.gateway\nclass GatewayCapabilityWaitCheckpoint(val scope: String)\n', 'Unused Gateway checkpoint shape')

manifest = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
for node in manifest.iter():
    node.tag = node.tag.split('}')[-1]
pins = {}
for artifact in manifest.findall('.//artifact'):
    pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
jars = [a.dependencies / name for name in names]
for jar in jars:
    if sha(jar.read_bytes()) not in pins.get(jar.name, set()):
        raise SystemExit('Dependency mismatch: ' + jar.name)
receipt['dependencies'] = {jar.name: sha(jar.read_bytes()) for jar in jars}
receipt['source_revision'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
cp = ':'.join(map(str, jars))
compiled = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(a.out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))], capture_output=True, text=True)
(a.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if not compiled.returncode:
    tested = subprocess.run(['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.github.' + name for name in ['GitHubClaimRepairTest', 'GitHubClaimBatchesTest', 'GitHubVerificationCatalogTest', 'GitHubExecutionIntelligenceEvidenceTest', 'GitHubProposalRefusalBoundsTest']]], capture_output=True, text=True)
    (a.out / 'junit.log').write_text(tested.stdout + tested.stderr)
    receipt['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
(a.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(compiled.returncode or receipt.get('test_exit', 1))
