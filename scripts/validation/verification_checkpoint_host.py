#!/usr/bin/env python3
"""Source-bound checkpoint/recovery/terminal regression scope, not full session qualification.

Compile whole changed policy owners with exact current dependency declarations.
Unused authorization and integration projections throw if reached. Session/Room,
provider admission, run-acceptance capture and Android integration stay in the
ordinary hosted unit/build gate. Negative controls must compile and fail tests.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, required=True)
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--gateway-recovery", action="store_true", help="Include saved Gateway failures and presentation")
parser.add_argument("--terminal-projection", action="store_true", help="Include original terminal tests that depend only on the exact failure DTO, not provider classification")
parser.add_argument("--mutation", choices=["remove-input-prerequisite", "drop-accepted-criteria", "drop-terminal-cause", "ignore-current-deadline-stop"])
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
sources = args.out / "sources"
sources.mkdir(exist_ok=True)
for old in sources.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
tests = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"
manifest = {"scope": __doc__, "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=args.repo, text=True).strip(), "mutation": args.mutation, "whole_files": [], "declaration_slices": [], "ports": []}


def sha(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return (args.repo / path).read_text()


def header(package):
    return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n"


def line(value, needle):
    return next(part for part in value.splitlines() if needle in part)


def between(value, begin, end):
    return value[value.index(begin):value.index(end, value.index(begin))]


def block(value, needle):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*', lambda match: ''.join('\n' if char == '\n' else ' ' for char in match[0]), value)
    begin = value.index(needle)
    index, parens, brackets = begin, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == '(') - (char == ')')
        brackets += (char == '[') - (char == ']')
        if char == '{' and parens == 0 and brackets == 0:
            break
        index += 1
    end, depth = index + 1, 1
    while depth:
        depth += (masked[end] == '{') - (masked[end] == '}')
        end += 1
    return value[begin:end]


def write(path, code, kind, scope):
    original = read(path)
    mutated = code
    if args.mutation == "remove-input-prerequisite" and path.endswith("GitHubEffectiveRecovery.kt"):
        needle = "                GitHubVerificationCheckpoint.canVerify(report) &&\n"
        assert needle in code
        mutated = code.replace(needle, "", 1)
    if args.mutation == "ignore-current-deadline-stop" and path.endswith("GitHubEffectiveRecovery.kt"):
        needle = 'original.text("stop_reason") == "ACCEPTED_TASK_DEADLINE_REACHED" ||\n                stop.text("code") == "ACCEPTED_TASK_DEADLINE_REACHED"'
        assert code.count(needle) == 1
        mutated = code.replace(needle, 'original.text("stop_reason") == "ACCEPTED_TASK_DEADLINE_REACHED"', 1)
    if args.mutation == "drop-accepted-criteria" and path.endswith("GitHubVerificationCheckpoint.kt"):
        needle = "criteria != null && (malformed || missing.isNotEmpty())"
        assert needle in code
        mutated = code.replace(needle, "criteria != null && false", 1)
    if args.mutation == "drop-terminal-cause" and path.endswith("AgentRunTerminalDiagnostics.kt"):
        needle = "val causalFailure = acceptance?.causalFailure"
        assert needle in code
        mutated = code.replace(needle, needle + "?.takeIf { false }", 1)
    (sources / Path(path).name).write_text(mutated)
    manifest[kind].append({"path": path, "source_sha256": sha(original.encode()), "compiled_sha256": sha(mutated.encode()), "scope": scope})


def whole(path):
    write(path, read(path), "whole_files", "Entire current source file")


def part(path, transform, scope):
    write(path, transform(read(path)), "declaration_slices", scope)


for owner in ["github/GitHubVerificationCheckpoint", "github/GitHubCausalFailure", "github/GitHubEffectiveRecovery", "github/GitHubAcceptanceExplanation", "github/GitHubAcceptancePublicationEvidence", "agent/AgentRunTerminalDiagnostics", "agent/LocalMemoryWaitDiagnostics", "agent/ReplayUtf8"]:
    whole(base + owner + ".kt")
whole(tests + "github/GitHubVerificationCheckpointTest.kt")
whole(tests + "github/GitHubDeadlineRecoveryTest.kt")
part(base + "github/GitHubEvidenceBook.kt", lambda value: header("github") + "import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n" + line(value, "fun digest(value: String)") + "\n}\n", "Exact SHA helper; durable store excluded")
part(base + "github/GitHubRequestCompletion.kt", lambda value: header("github") + "internal object GitHubRequestCompletion {\n" + line(value, "fun id(requirement:") + "\n}\n", "Exact stable criterion identity")
part(base + "github/GitHubVerificationFault.kt", lambda value: header("github") + "internal object GitHubVerificationFault {\n" + line(value, "const val CODE =") + "\n}\n", "Exact fault code; renderer tested by hosted session tests")
part(base + "github/GitHubExecutionLedger.kt", lambda value: header("github") + "internal object GitHubExecutionLedger {\n" + block(value, "fun hasPrimaryFailure(") + "\n" + line(value, "private fun JsonObject.text(") + "\n}\n", "Exact primary-cause precedence predicate")
part(base + "github/GitHubReviewComparison.kt", lambda value: header("github") + "internal object GitHubReviewComparison {\n" + line(value, "private val sha =") + "\n" + block(value, "fun resumableInventoryCheckpoint(") + "\n" + line(value, "private fun JsonObject.text(") + "\n}\n", "Exact bounded inventory recovery predicate")
part(base + "github/GitHubOperationFamily.kt", lambda value: header("github") + block(value, "internal fun String.githubOperationFamily()"), "Exact native read facade family classifier")
part(base + "github/GitHubTransportRecovery.kt", lambda value: header("github") + "internal object GitHubTransportRecovery {\n" + between(value, "    val codes =", "    fun waitBlocker(") + "}\n", "Exact typed transport vocabulary")
part(base + "agent/ProviderRecoveryFailure.kt", lambda value: header("agent") + "internal object ProviderRecoveryFailure {\n" + line(value, "val CODES =") + "\n}\n", "Exact typed saved-provider recovery vocabulary")
part(base + "agent/ProviderWaitSchedulingResult.kt", lambda value: header("agent") + "internal object ProviderWaitSchedulingResult {\n" + block(value, "enum class NoWaitReason {") + "\n" + line(value, "val noWaitReasons =") + "\n" + line(value, "val schedulerStates =") + "\n}\n", "Exact closed local-wait reason and scheduler vocabularies; persistence remains hosted qualification")
part(base + "github/GitHubRunAcceptance.kt", lambda value: header("github") + "internal object GitHubRunAcceptance {\n" + between(value, "    data class Assessment(", "    data class CommitEvidence(") + "}\n", "Exact assessment DTO; capture/assessment persistence remains hosted qualification")
part(base + "agent/ProfileFailureRecord.kt", lambda value: header("agent") + "import kotlinx.serialization.Serializable\n" + between(value, "@Serializable\ndata class ProfileFailureRecord(", ") {\n    val isUserInputRequired") + ")\n" + line(value, "enum class RemoteRequestAcceptance"), "Exact complete failure DTO and remote-acceptance enum; classification excluded")
part(base + "agent/AdaptiveProgressPolicy.kt", lambda value: header("agent") + line(value, "enum class ObservedProgressStage"), "Exact observed-stage enum")
part(base + "database/entity/AgentRun.kt", lambda value: header("database.entity") + block(value, "object AgentRunStatus {"), "Exact run status vocabulary")
part(base + "github/GatewayEngineeringPrerequisiteRejected.kt", lambda value: header("github") + "internal object GatewayEngineeringPrerequisites {\n" + between(value, "    private val actions =", "    fun stage(") + "}\n", "Exact typed prerequisite action map")
port = header("permissions") + 'internal object GitHubAuthorizationBoundary { fun isReplayableRead(tool: String, arguments: JsonObject): Boolean = error("Unexercised publicationText authorization renderer") }\n'
(sources / "UnusedPublicationPort.kt").write_text(port)
manifest["ports"].append({"name": "UnusedPublicationPort.kt", "source": port, "scope": "Throwing unused dependency of publicationText; no authorization qualification"})

# Use the same decision predicates as the session, including deadline precedence.
part(base + "agent/GitHubNextActionPolicy.kt", lambda value: header("agent") +
     "internal object GitHubNextActionPolicy {\n" + block(value, "fun admissionStop(") + "\n" +
     line(value, "private fun JsonObject?.text(") + "\n}\n", "Exact saved admission stop")
part(base + "github/GitHubIntegrationReport.kt", lambda value: header("github") +
     "internal object GitHubIntegrationReport {\n" + block(value, "fun resumableReads(") + "\n" +
     line(value, "private fun JsonObject.text(") + "\n}\n", "Exact integration read reserve predicate")
part(base + "github/GitHubTurnOutcome.kt", lambda value: header("github") +
     "internal object GitHubTurnOutcome {\n" + line(value, "const val ACCEPTANCE_STATE =") + "\n}\n",
     "Current terminal acceptance name")
part(base + "agent/ToolOperationEffect.kt", lambda value: header("agent") +
     line(value, "enum class ToolOperationEffect "), "Complete tool effect enum")
part(base + "agent/ObservedExecutionOutcome.kt", lambda value:
     value[:value.index("        fun isReadTransportCode(")] + "    }\n}\n", "Complete outcome DTO and JSON decoder")
part(base + "diagnostics/OutputFingerprint.kt", lambda value: header("diagnostics") +
     line(value, "enum class OutputOrigin "), "Complete output origin enum")
part(base + "agent/AnswerDeliveryReceipt.kt", lambda value: header("agent") +
     "import kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin\n" +
     between(value, "@Serializable", "    internal fun matchesPersisted(") + "}\n",
     "Delivery fields and ordinary gaps without persistence or timeline rendering")
# These tests cover ordinary requests. Fail closed if a future fixture needs
# the integration checklist rather than inventing a default task or verdict.
integration = header("github") + """
internal object GitHubTestChecklist { fun integration(task: String): Boolean = error("Checklist outside host scope") }
internal object GitHubIntegrationTestMode { fun effectiveTask(task: String, contract: JsonObject?): String = error("Mode outside host scope") }
internal object GitHubRepresentativeScope { fun effectiveTask(task: String, contract: JsonObject?): String = error("Scope outside host suite") }
"""
(sources / "UnusedChecklist.kt").write_text(integration)
manifest["ports"].append({"name": "UnusedChecklist.kt", "source": integration, "scope": "Throwing checklist-only projections"})

extra_tests = []
if args.terminal_projection:
    test_path = tests + "agent/AgentRunTerminalDiagnosticsTest.kt"
    original = read(test_path)
    methods = [(match.group(1), block(original, match.group(0))) for match in re.finditer(r'@Test fun (\w+)\(', original)]
    selected = [(name, code) for name, code in methods if 'ProfileFailureRecord.classify(' not in code and 'ProfileFailureRecord.fromProvider(' not in code]
    excluded = [name for name, code in methods if (name, code) not in selected]
    compiled_test = original[:original.index('class AgentRunTerminalDiagnosticsTest {')] + 'class AgentRunTerminalDiagnosticsTest {\n' + '\n\n'.join(code for _, code in selected) + '\n' + original[original.index('    private fun intelligenceDelivery('):]
    write(test_path, compiled_test, "declaration_slices", "Exact original terminal test methods using the complete current failure DTO; provider-classifier-coupled methods excluded")
    manifest['terminal_test_methods'] = [name for name, _ in selected]
    manifest['terminal_test_methods_outside_scope'] = excluded
    extra_tests.append('dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnosticsTest')
if args.gateway_recovery:
    whole(base + 'network/gateway/GatewayReadRouteHandoff.kt')
    whole(base + 'agent/ProviderWaitReview.kt')
    for owner in ('GitHubApiOrigins', 'GatewayGitHubHostPolicy', 'ExecutionRecoveryGuidance', 'GitHubFailurePresentation', 'GatewayEngineeringControlPolicy',
                  'GatewayEngineeringControlObservations', 'GatewayEngineeringDecisions'):
        whole(base + 'github/' + owner + '.kt')
    whole(tests + 'github/GitHubGatewayFailureRecoveryTest.kt')
    extra_tests.append('dev.chungjungsoo.gptmobile.data.github.GitHubGatewayFailureRecoveryTest')
    ui = 'kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayRecoveryPresentation'
    whole('app/src/main/' + ui + '.kt')
    whole('app/src/test/' + ui + 'Test.kt')
    extra_tests.append('dev.chungjungsoo.gptmobile.presentation.ui.chat.GatewayRecoveryPresentationTest')

    def model_declarations(value):
        return (value[:value.index('@Serializable')] +
                between(value, '@Serializable\ndata class GatewayEngineeringAcceptance(',
                        '/** Exact observed PR identity') +
                between(value, '@Serializable\ndata class GatewayEngineeringUpdate(',
                        '/** The implement workflow commits changes'))

    part(base + 'github/GatewayEngineeringModels.kt', model_declarations,
         'Acceptance, evidence, request, update, job and binding declarations. No serialization plugin.')
    def summary_declarations(value):
        return (value[:value.index('@Serializable')] +
                between(value, '@Serializable\ndata class GatewayJobSummary(', '/** Local wall-clock changes'))

    part(base + 'github/GatewayJobModels.kt', summary_declarations,
         'Exact catalog summary, group and presentation selectors used by the history search.')
    history = 'kotlin/dev/chungjungsoo/gptmobile/presentation/common/GatewayHistoryQuery'
    whole('app/src/main/' + history + '.kt')
    whole('app/src/test/' + history + 'Test.kt')
    extra_tests.append('dev.chungjungsoo.gptmobile.presentation.common.GatewayHistoryQueryTest')
    optional = ('GatewayEngineeringBudget GitHubDraftRepair GitHubSamplingSettings GitHubContextVariant '
                'GitHubNextActionMode GatewayPullRequestAdoption GatewayExecutionBudgetReceipt '
                'GatewayIntegrationBatchProgress GatewayJobRetry GatewayContinuousProgress GatewayExecutionSelection '
                'GatewayExecutionAdmission GitHubConversationContext GatewayEngineeringBudgetSelection '
                'GatewayWorkspacePendingCommand GatewayQueueObservation')
    fields = (header('github') + ''.join('class ' + name + ' private constructor()\n' for name in optional.split()) +
              'enum class GitHubEngineeringMemoryMode { HYBRID }\n')
    network = header('network') + 'internal object LocalServiceHealth { val networkEpoch: Long get() = error("No network") }\n'
    for name, content in [('UnusedGatewayFields.kt', fields), ('UnusedNetwork.kt', network)]:
        (sources / name).write_text(content)
        manifest['ports'].append({'name': name, 'source': content,
                                  'scope': 'Unexercised optional field types and unavailable Android network state'})
    manifest['gateway_recovery'] = True
    manifest['runner_sha256'] = sha(Path(__file__).read_bytes())

jar_names = ["kotlin-compiler-embeddable-2.4.20.jar", "kotlin-stdlib-2.4.20.jar", "kotlin-reflect-1.6.10.jar", "kotlin-script-runtime-2.4.20.jar", "kotlinx-coroutines-core-jvm-1.11.0.jar", "kotlinx-serialization-core-jvm-1.11.0.jar", "kotlinx-serialization-json-jvm-1.11.0.jar", "annotations-23.0.0.jar", "junit-4.13.2.jar", "hamcrest-core-1.3.jar"]
jars = [args.tools / name for name in jar_names]
manifest["dependencies"] = [{"artifact": path.name, "sha256": sha(path.read_bytes())} for path in jars]
classpath = ":".join(str(path.resolve()) for path in jars)
compile_command = ["java", "-Xmx768m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(args.out / "tests.jar")] + list(map(str, sorted(sources.glob("*.kt"))))
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(args.out / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_command"], manifest["compile_exit"] = compile_command, compiled.returncode
if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    tested = None
else:
    test_command = ["java", "-Xmx256m", "-cp", str(args.out / "tests.jar") + ":" + classpath, "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.github.GitHubVerificationCheckpointTest", "dev.chungjungsoo.gptmobile.data.github.GitHubDeadlineRecoveryTest"] + extra_tests
    tested = subprocess.run(test_command, capture_output=True, text=True)
    manifest["test_command"] = test_command
    print(tested.stdout + tested.stderr)
manifest["test_exit"] = tested.returncode if tested else None
manifest["negative_control_detected"] = bool(args.mutation and tested and tested.returncode != 0)
(args.out / "junit.log").write_text(tested.stdout + tested.stderr if tested else "NOT RUN: compilation failed\n")
(args.out / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(compiled.returncode or (0 if args.mutation and manifest["negative_control_detected"] else 1 if args.mutation else tested.returncode))
