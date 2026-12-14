#!/usr/bin/env python3
"""Execute real EvidenceBook reserve/finish/recover/revalidate method declarations.

In-memory protected-store publication ports qualify method wiring and saved report
identity, not Room/keystore fences or whole EvidenceBook compilation. Non-fixture
chunk hydration, accepted-contract loading, search policy and inventory migration
ports fail if called. Whole checkpoint validators, verification projection, budget,
receipt ledger and UTF-8 hashing compile and execute without replacements.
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
manifest = {'scope': __doc__, 'production': {}, 'tests': {}, 'slices': {}, 'ports': {}}

def digest(raw):
    return hashlib.sha256(raw).hexdigest()

def whole(path, group):
    raw = (root / path).read_bytes()
    (src / Path(path).name).write_bytes(raw)
    manifest[group][path] = digest(raw)

def port(name, content, reason):
    (src / name).write_text(content)
    manifest['ports'][name] = {'sha256': digest(content.encode()), 'reason': reason}

book_path = base + 'github/GitHubEvidenceBook.kt'
book = (root / book_path).read_text()

def declaration(start, end):
    begin = book.index(start)
    value = book[begin:book.index(end, begin)]
    manifest['slices'][start] = {'path': book_path, 'source_sha256': digest(book.encode()), 'slice_sha256': digest(value.encode())}
    return value

for path in ['github/GitHubFinalExplanationCheckpoint.kt', 'github/GitHubExplanationBudget.kt', 'github/GitHubRetainedProofRecovery.kt', 'github/GitHubVerificationCheckpoint.kt', 'github/GitHubReceiptLedger.kt', 'agent/ReplayUtf8.kt']:
    whole(base + path, 'production')
whole(test + 'github/GitHubEvidenceCheckpointIntegrationTest.kt', 'tests')
prefix = '''package dev.chungjungsoo.gptmobile.data.github
import java.security.MessageDigest
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
internal class GitHubEvidenceBook(
 private val binding: String, private val repository: String, private val branch: String,
 private val trustedTools: Set<String>, private val load: suspend (String) -> JsonObject? = { null },
 private val save: suspend (String, JsonObject) -> Unit = { _, _ -> },
 private val retainedIds: suspend () -> List<String> = { emptyList() },
 private val latestVerdict: suspend () -> JsonObject? = { null },
 private val sourceRunId: String? = null
) {
 private val mutex = Mutex()
 private var epoch = 0L
 private var observedHead: String? = null
 private val records = GitHubReceiptLedger()
 private var bytes = 0L
 private var taskContract: JsonObject? = null
 private val taskJournal = ContractReadPort()
 private val authorizationDigest: String? = null
 private val inferenceProfile: ProfilePort? = null
 private val currentToolContracts = emptyMap<String, JsonObject>()
 private val readSources = emptySet<String>()
 private val attemptedRetainedProof = mutableSetOf<String>()
 private val retentionLimitRecords = 4096
 private val retentionLimitBytes = 16 * 1024 * 1024
 private suspend fun saveCurrent(kind: String, value: JsonObject) { check(kind == "final_explanation"); save(kind + "_current_" + digest(binding).take(24), value) }
 private data class OriginalManifest(val chunks: List<String>, val characters: Long, val hash: String)
 private suspend fun originalManifest(id: String, value: JsonObject): OriginalManifest? = error("Chunk manifests are outside whole-receipt integration fixtures")
 private suspend fun originalChunk(id: String, value: OriginalManifest, index: Int): JsonObject? = error("Chunk IO is outside whole-receipt integration fixtures")
'''
prefix += ' companion object { const val ORIGINAL_RECEIPT_MAX_BYTES = 8 * 1024 * 1024; fun digest(value: String) = ReplayUtf8.observe(value).sha256\n'
prefix += declaration('        fun currentSnapshot(', '        /** Preparing a verdict') + '\n }\n'
methods = declaration('    suspend fun reserveFinalExplanation(', '    /** One bounded delivery snapshot')
methods += declaration('    suspend fun recoverMissingProof(', '    suspend fun retainProgress(')
methods += declaration('    private fun revalidate(', '    suspend fun observe(')
methods += declaration('    private suspend fun restoredOriginal(', '    suspend fun snapshot(')
port('GitHubEvidenceBook.kt', prefix + methods + '\n}\n', 'Exact owner methods with declared in-memory persistence/state boundary. No whole-owner compilation or protected-store fence claim.')
port('GitHubCheckpointPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
internal class ContractReadPort { suspend fun read(): JsonObject? = error("Accepted contract must be seeded in these fixtures") }
internal data class ProfilePort(val uid: String, val compatibleType: String, val apiUrl: String, val model: String)
internal object GitHubFinalExplanation { const val MAXIMUM_OUTPUT_BYTES = 6144 }
internal object GitHubPolicyReadRecovery { const val REVALIDATED = "revalidated_read_authorization_sha256"; fun revalidated(value: JsonObject, digest: String?): String? { check(digest == null); return null } }
internal object GitHubEvidencePolicy { fun immutable(value: JsonObject, receipts: Map<String,JsonObject>): Boolean = error("Search proof not in fixtures") }
internal object GitHubInventoryObservation { fun of(value: JsonObject): JsonObject? = error("Fixtures carry original inventory metadata") }
internal fun String.githubOperationFamily(): String = substringBefore("__")
internal object GitHubRequestCompletion { fun id(requirement: String): String = error("Acceptance criteria reconstruction is outside report identity fixtures") }
''', 'Fixture-only fail-fast inventory/search/contract ports; current authorization is exercised by the real revalidate method and trusted catalog. Existing output-byte constant is asserted below.')
port('ArgumentContractPort.kt', '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.JsonObject
internal object ToolArgumentValidator { fun errors(arguments: JsonObject, schema: JsonObject): List<String> = error("Argument schemas are absent in these fixtures") }
''', 'Schema execution is outside these owner-contract fixtures and cannot silently pass')
final = (root / (base + 'github/GitHubFinalExplanation.kt')).read_text()
assert 'const val MAXIMUM_OUTPUT_BYTES = 6144' in final
manifest['ports']['GitHubCheckpointPorts.kt']['maximum_output_source_sha256'] = digest(final.encode())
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
run = subprocess.run(['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceCheckpointIntegrationTest'], capture_output=True, text=True, timeout=60)
(a.out / 'junit.log').write_text(run.stdout + run.stderr)
manifest['test_exit'] = run.returncode
(a.out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(run.stdout + run.stderr)
sys.exit(run.returncode)
