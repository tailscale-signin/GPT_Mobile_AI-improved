#!/usr/bin/env python3
"""Qualify whole verification execution, review observation, target and reservation owners.

The reservation scenarios execute the exact current InvocationDao interface and
reserve body with an in-memory query implementation. This is not Room transaction,
full ChatRepository/VerifiedSession, provider transport, or Android qualification.
The latest-PR intent boundary accepts only the two declared test requests; source
selection is outside this receipt. Agent envelope types and unused financial DTOs
are declared ports. Negative controls must compile and fail behavior assertions.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

from gateway_remaining_jvm import PINS

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--dependencies', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
p.add_argument('--mutation', choices=['spend-finalization-reserve', 'ignore-durable-stall', 'ignore-review-observations', 'accept-foreign-target', 'all'])
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
a.out.mkdir(parents=True, exist_ok=True)
src = a.out / 'source'
src.mkdir(exist_ok=True)
for old in src.glob('*.kt'):
    old.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': __doc__, 'revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'mutation': a.mutation, 'whole_files': {}, 'declaration_slices': {}, 'ports': {}}


def sha(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return (root / path).read_text()


def line(value, marker):
    return next(row for row in value.splitlines() if marker in row)


def between(value, first, last):
    start = value.index(first)
    return value[start:value.index(last, start)]


def write(path, content, group):
    original = read(path)
    if a.mutation in ('spend-finalization-reserve', 'all') and path.endswith('GitHubVerificationExecution.kt'):
        needle = 'return (total.toLong().coerceAtLeast(0) - reserve.toLong().coerceAtLeast(0)).coerceAtLeast(0).toInt()'
        assert content.count(needle) == 1
        content = content.replace(needle, 'return total', 1)
    if a.mutation in ('ignore-durable-stall', 'all') and path.endswith('GitHubVerificationExecution.kt'):
        needle = 'unchanged >= UNCHANGED_ROUNDS -> "OPTIONAL_WORK_NO_PROGRESS"'
        assert content.count(needle) == 1
        content = content.replace(needle, 'false -> "OPTIONAL_WORK_NO_PROGRESS"', 1)
    if a.mutation in ('ignore-review-observations', 'all') and path.endswith('GitHubVerificationExecution.kt'):
        needle = 'val material = observation?.let(::JsonPrimitive) ?: material(result) ?: return null'
        assert content.count(needle) == 1
        content = content.replace(needle, 'val material = material(result) ?: return null', 1)
    if a.mutation in ('accept-foreign-target', 'all') and path.endswith('GitHubTaskTarget.kt'):
        needle = 'observed["binding"] != accepted["binding"]'
        assert content.count(needle) == 1
        content = content.replace(needle, 'false', 1)
    (src / Path(path).name).write_text(content)
    receipt[group][path] = {'source_sha256': sha(original.encode()), 'compiled_sha256': sha(content.encode())}


def whole(path):
    write(path, read(path), 'whole_files')


def port(name, content, scope):
    (src / name).write_text(content)
    receipt['ports'][name] = {'sha256': sha(content.encode()), 'scope': scope}


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'


for owner in ['github/GitHubVerificationExecution', 'github/GitHubTaskTarget', 'github/GitHubFinalizationReservationSession',
              'github/GitHubReviewObservation', 'github/GitHubInventoryQuery', 'github/GitHubPullRequestQuery',
              'agent/IntelligenceEffort', 'agent/ReplayUtf8', 'context/TextTokenEstimate', 'accounting/InvocationReplayBudget']:
    whole(base + owner + '.kt')
tests = ['GitHubVerificationExecutionTest', 'GitHubTaskTargetTest', 'GitHubFinalizationReservationSessionTest']
for name in tests:
    whole(test + 'github/' + name + '.kt')
whole(test + 'agent/IntelligencePreparationWorkersTest.kt')

whole(base + 'github/GitHubCriterionBlocker.kt')
work_path = base + 'github/GitHubAcceptanceWork.kt'
work = read(work_path)
write(work_path, header('github') + 'internal object GitHubAcceptanceWork {\n' +
      line(work, 'data class Step(') + '\n' +
      between(work, '    private fun gated(', '    /** A zero tool count describes') +
      between(work, '    fun step(', '    fun projection(') +
      line(work, 'private fun JsonObject.text(') + '\n}\n' +
      'internal object GitHubOperationAcceptance { fun supports(value: String): Boolean = error("Operation parsing outside progress tests") }\n', 'declaration_slices')
book_path = base + 'github/GitHubEvidenceBook.kt'
write(book_path, header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' + line(read(book_path), 'fun digest(value: String)') + '\n}\n', 'declaration_slices')
operation_path = base + 'github/GitHubOperationFamily.kt'
write(operation_path, header('github') + between(read(operation_path), 'internal fun String.githubOperationFamily()', '\n\ninternal fun String.isGatewayRepositoryTool()') + '\n', 'declaration_slices')
summary_path = base + 'github/GitHubSemanticSummary.kt'
write(summary_path, header('github') + 'internal object GitHubSemanticSummary {\n' + between(read(summary_path), '    internal fun data(', '    private fun JsonObject.text') + '}\n', 'declaration_slices')
journal_path = base + 'github/GitHubExecutionJournal.kt'
write(journal_path, header('github') + 'internal object GitHubExecutionJournal {\n' + between(read(journal_path), '        internal fun canonical(', '        private fun JsonObject.text') + '}\n', 'declaration_slices')
continuity_path = base + 'github/GitHubTaskContinuity.kt'
continuity = read(continuity_path)
write(continuity_path, header('github') + 'internal object GitHubTaskContinuity {\n' + line(continuity, 'private val workspaceHeader =') + '\n' + line(continuity, 'fun request(text: String)') + '\n}\n', 'declaration_slices')
ledger_path = base + 'accounting/InvocationLedger.kt'
ledger = read(ledger_path)
write(ledger_path, header('accounting') + 'import androidx.room.*\nimport kotlinx.coroutines.flow.Flow\n' + between(ledger, '@Entity(tableName =', '\n@Singleton\nclass InvocationLedger'), 'declaration_slices')
port('RoomAnnotations.kt', '''package androidx.room
annotation class Dao
annotation class Entity(val tableName: String, val indices: Array<Index>)
annotation class Index(val value: String)
annotation class PrimaryKey
annotation class Query(val value: String)
annotation class Transaction
annotation class Upsert
annotation class ColumnInfo(val defaultValue: String)
''', 'Annotations only; no Room persistence or transaction concurrency claim')

contracts = read(base + 'agent/AgentContracts.kt')
failed = line(contracts, 'data class Failed(')
call = between(contracts, '    data class ToolCall(', '    data class ToolResult(')
port('AgentEnvelopes.kt', header('agent') + '''import kotlinx.coroutines.flow.Flow
enum class ResponseDetail { CONCISE, NORMAL, DETAILED }
class ProgressDeadlineOutcome private constructor()
class ProviderToolInvocation private constructor()
class ProviderWireEvidence private constructor()
class AgentToolDefinition private constructor()
data class AgentToolResult(val content: JsonObject)
data class AgentToolExchange(val calls: List<ProviderEvent.ToolCall>, val results: List<AgentToolResult>)
interface AgentProviderSession {
 fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent>
}
sealed interface ProviderEvent {
''' + failed + '\n' + call + '\n data object Completed : ProviderEvent\n}\n',
     'Exact ToolCall/Failed declarations with unused envelope type ports; round flow only, not runner behavior')
port('UnusedProfilePreference.kt', header('context') + 'class ProfileReasoningPreference private constructor()\n', 'Unused captured preference type; no reasoning-control substitute')
port('UnusedProviderLimit.kt', header('network') + 'class ProviderLimitDecision private constructor()\n', 'Unused failure metadata type')
port('UnusedFinancialBudget.kt', header('accounting') + '''data class SpendBudgetSettings(val currency: String = "USD", val perTurnMicros: Long = 0, val perDayMicros: Long = 0) {
 val enforced: Boolean get() = perTurnMicros > 0 || perDayMicros > 0
}
class SpendAllowanceReached(message: String) : IllegalStateException(message)
''', 'Default disabled financial budget only; exact token-reservation body is source-bound and exercised')
port('DeclaredTaskSelector.kt', header('github') + '''internal object GitHubReviewComparison {
 fun latestPullRequested(task: String): Boolean {
  val request = GitHubTaskContinuity.request(task)
  check(request in setOf("Review the latest PR", "Inspect the current branch")) { "Task classification is outside this target-shape fixture" }
  return request == "Review the latest PR"
 }
}
''', 'Closed fixture intent boundary; no latest-PR classifier qualification')

names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
         'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
         'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
         'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
pins = PINS
jars = [a.dependencies / name for name in names]
for jar in jars:
    if sha(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit('Dependency mismatch: ' + jar.name)
receipt['dependencies'] = {jar.name: pins[jar.name] for jar in jars}
cp = ':'.join(map(str, jars))
command = ['java', '-Xmx384m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(a.out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))]
compiled = subprocess.run(command, capture_output=True, text=True)
(a.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
receipt['compile_command'] = command
print(compiled.stdout + compiled.stderr)
tested = None
if not compiled.returncode:
    command = ['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.github.' + name for name in tests], 'dev.chungjungsoo.gptmobile.data.agent.IntelligencePreparationWorkersTest']
    tested = subprocess.run(command, capture_output=True, text=True)
    receipt['test_command'] = command
    print(tested.stdout + tested.stderr)
(a.out / 'junit.log').write_text(tested.stdout + tested.stderr if tested else 'NOT RUN: compilation failed\n')
receipt['test_exit'] = tested.returncode if tested else None
receipt['negative_control_detected'] = bool(a.mutation and tested and tested.returncode != 0)
receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
(a.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(compiled.returncode or (0 if receipt['negative_control_detected'] else 1 if a.mutation else tested.returncode))
