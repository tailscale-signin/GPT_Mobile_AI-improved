#!/usr/bin/env python3
"""Execute whole production Research model factory/coordinator/cache owners on the JVM.

The policy fixture supplies real settings, route and context contracts. The actual
factory, coordinator, schema validator, semantic cache, connectivity gate and
request checkpoint sequence execute. Provider generation and durable checkpoint
callbacks are controlled behavioral test doubles; Android/native, provider quota,
live Gateway discovery, Room, Compose and transport qualification are not implied.
Unexercised physical/native/provider ports fail closed. Sources and dependencies
are pinned by hashes in the receipt, including every exact declaration slice.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    prepared = out / 'policy'
    result = subprocess.run(['python3', str(root / 'scripts/validation/research_policy_host.py'), '--repo', str(root), '--dependencies', str(args.dependencies.resolve()), '--out', str(prepared)], capture_output=True, text=True)
    (out / 'policy.log').write_text(result.stdout + result.stderr)
    if result.returncode:
        print(result.stdout + result.stderr)
        return result.returncode
    receipt = json.loads((prepared / 'receipt.json').read_text())
    receipt['scope'] = __doc__
    sha = lambda raw: hashlib.sha256(raw).hexdigest()
    sources = out / 'sources'
    if sources.exists():
        shutil.rmtree(sources)
    shutil.copytree(prepared / 'sources', sources)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
    tests = base.replace('/main/', '/test/')

    def whole(path):
        raw = (root / path).read_bytes()
        (sources / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)
        receipt['declaration_slices'].pop(path, None)

    def selected(path, filename, transform, description):
        raw = (root / path).read_bytes()
        body = transform(raw.decode())
        (sources / filename).write_text(body)
        receipt['declaration_slices'][path] = {'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode()), 'selection': description}

    def port(filename, package, body, boundary):
        text = 'package dev.chungjungsoo.gptmobile.' + package + '\n' + body
        (sources / filename).write_text(text)
        receipt['ports'][filename] = {'sha256': sha(text.encode()), 'boundary': boundary}

    (sources / 'ResearchStageContracts.kt').unlink()
    for path in [
        'data/research/DirectResearchModelFactory.kt', 'data/research/ResearchModelCoordinator.kt',
        'data/research/ResearchSemanticStageCache.kt', 'data/research/ResearchStageTrace.kt', 'data/research/ResearchCompletionFeasibility.kt',
        'data/research/ResearchTimeouts.kt', 'data/research/academic/ResearchConnectivityGate.kt',
        'data/github/GatewayChatProfilePolicy.kt',
        'data/agent/tool/DelegateOutcome.kt', 'data/assist/LocalAssistPolicy.kt',
        'data/assist/EffectiveAssistPolicy.kt', 'data/assist/AssistReadinessResolver.kt',
        'data/assist/AssistTaskState.kt', 'data/assist/LocalAssistQueue.kt', 'data/assist/AssistTurnBudget.kt',
        'data/orchestration/ExecutionPolicy.kt', 'data/accounting/SpendBudget.kt',
        'data/research/work/ExaminationConfigurationRevision.kt', 'data/research/work/ExaminationOutboxDecision.kt'
    ]:
        whole(base + path)
    whole('app/src/main/java/dev/chungjungsoo/gptmobile/research/reliability/ResearchReliability.kt')
    whole('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/UsageMath.kt')

    def app(value):
        names = ['edgeFades', 'questionFrequency', 'gatewayExclusiveConnections', 'researchFeature', 'conversationResearch', 'delegation', 'profileBehavior', 'pluginExecution', 'toolPluginStates', 'localAssist', 'localAssistPolicy', 'executionPolicy', 'tokenBudget', 'remoteMcpConnections', 'spendBudget', 'debugShowRuntime']
        fields = [next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val ' + name + ':')) for name in names]
        methods = value[value.index('    fun isToolPluginEnabled('):value.index('    fun withDebugMetric(')]
        ids = value[value.index('object ToolPluginId {'):]
        return 'package dev.chungjungsoo.gptmobile.data.model\nimport kotlinx.serialization.Serializable\n@Serializable\ndata class AppFeatureSettings(\n' + ',\n'.join(fields) + '\n) {\n' + methods + '\n}\n' + ids
    selected(base + 'data/model/AppFeatureSettings.kt', 'AppFeatureSettings.kt', app, 'Exact factory-consumed enclosing field declarations, permissions and plugin identities; unrelated settings remain preserved by actual FeatureSettingsJson.')

    selected(base + 'data/network/gateway/GatewayAvailability.kt', 'GatewayAvailabilityModel.kt',
             lambda value: value.split('\n', 1)[0] + '\n' + next(line for line in value.splitlines() if line.startswith('internal fun validGatewayAvailabilityModel(')) + '\n',
             'Exact Gateway profile model validation. No availability probing.')
    selected(base + 'data/network/gateway/GatewayExclusivePolicy.kt', 'GatewayExclusiveConnectionKey.kt',
             lambda value: value.split('\n', 1)[0] + '\nimport dev.chungjungsoo.gptmobile.data.research.researchHash\n' +
             value[value.index('internal fun gatewayExclusiveConnectionKey('):value.index('internal fun IntelligenceEffort?.gatewayExclusiveLevel(')],
             'Exact Gateway connection identity used by reserved reviewer selection.')

    def delegation(value):
        names = ['strategy', 'maxSearchQueries', 'searchResultsPerEngine', 'maxPages', 'crawlDepth', 'maxPageCharacters', 'evidenceSufficiencyPercent', 'enabled', 'cloudPermission', 'deepResearch', 'preparationTimeoutSeconds', 'allowRemoteWorkers', 'localPlatformsOnly', 'reviewerEnabled', 'reviewerProfileUid', 'targetProfileUid', 'reviewMode', 'taskPlan']
        fields = [next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val ' + name + ':')) for name in names]
        fields.append(value[value.index('    @kotlinx.serialization.Transient\n    internal val reservedGatewayConnections:'):value.index('\n) {')].strip())
        consent = value[value.index('    fun remoteWorkersAllowed()'):value.index('    /** Research depth changes')]
        strategy = value[value.index('    fun withStrategy('):value.index('    /** Higher amounts favor')]
        reservation = value[value.index('    internal fun reservedForGateway('):value.index('    fun normalized(): ModelDelegationSettings')]
        locality = value[value.index('fun dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2.isPrivateDestination()'):value.index('/** UI workload presets')]
        return 'package dev.chungjungsoo.gptmobile.data.model\n@kotlinx.serialization.Serializable\ndata class ModelDelegationSettings(\n' + ',\n'.join(fields) + '\n) {\n' + consent + strategy + reservation + '}\n' + locality
    selected(base + 'data/model/ModelDelegationSettings.kt', 'ModelDelegationSettings.kt', delegation, 'Exact consumed persisted fields, exclusive Gateway reservation, cloud permission and locality. The production strategy transformation executes.')
    selected(base + 'data/delegation/DelegationAdmissionResolver.kt', 'DelegationReviewMode.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.delegation\n@kotlinx.serialization.Serializable\n' + next(line for line in value.splitlines() if line.startswith('enum class DelegationReviewMode')) + '\n', 'Exact review requirement enum.')
    selected(base + 'data/assist/AssistContextDecision.kt', 'AssistContextMode.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.assist\n@kotlinx.serialization.Serializable\n' + next(line for line in value.splitlines() if line.startswith('enum class AssistContextMode')) + '\n', 'Exact persisted context mode enum.')
    selected(base + 'data/agent/tool/ReviewerPolicy.kt', 'ReviewerPolicy.kt', lambda value: value[:value.index('\ninternal fun sameDelegationModel')], 'Exact reservedReviewer and reviewerEligible; legacy automatic ranking is an explicit unexercised port.')
    selected(base + 'data/agent/tool/DelegationEvidence.kt', 'DelegationParser.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlinx.serialization.json.Json\nimport kotlinx.serialization.json.JsonObject\n' + value[value.index('internal fun parseDelegationObject'):value.index('\ninternal fun publicResearchUrl')], 'Actual parser used by stage schema validation; acquisition parsing is outside this scope.')
    selected(base + 'data/agent/tool/DelegationFailureClassification.kt', 'DelegationFailureClassification.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.agent.tool\n' + value[value.index('internal fun isProviderOutputLimitFailure'):value.index('/** These pre-dispatch')], 'Actual provider output-limit classifier.')
    selected(base + 'data/research/ResearchProviderDeferred.kt', 'ResearchProviderDeferred.kt', lambda value: value[:value.index('/** One paused model operation')], 'Exact provider deferral model and exception; resumed capture storage excluded.')
    selected(base + 'data/research/ResearchEvidence.kt', 'ResearchHash.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\nimport kotlinx.serialization.json.*\n' + '\n'.join(line for line in value.splitlines() if line.startswith('fun researchHash(') or line.startswith('fun JsonObject.text(') or line.startswith('fun JsonObject.rows(')) + '\n', 'Exact hashing and JSON access helpers; evidence grounding is independently qualified.')
    selected(base + 'data/context/PhysicalAttemptBoundary.kt', 'PhysicalAttemptRejected.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.context\n' + next(line for line in value.splitlines() if line.startswith('internal class PhysicalAttemptRejected')) + '\n', 'Exact typed physical rejection exception. Root physical boundary is tested by research_runtime_host.py.')
    selected(base + 'data/agent/CombinedTurnBudget.kt', 'CombinedBudgetExceeded.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.agent\n' + next(line for line in value.splitlines() if line.startswith('class CombinedBudgetExceeded')) + '\n', 'Exact shared-budget rejection type; full Combined owner is not replaced or claimed.')
    selected(base + 'data/network/ProviderLimitDecision.kt', 'ProviderLimitDecision.kt', lambda value: value[:value.index('\ninternal suspend fun ProviderLimitDecision.bindAuthority')], 'Whole typed decision, invariants and serializer. Live quota handling is a separate boundary.')

    def preflight(value):
        category = value[value.index('enum class FreeFailureCategory'):value.index('\ninternal class FreeAttachmentsRejected')]
        overload = value[value.index('    fun check(profile: PlatformV2'):value.index('\n    internal fun require(')]
        return 'package dev.chungjungsoo.gptmobile.data.network\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.model.ClientType\nimport dev.chungjungsoo.gptmobile.data.model.FreeAiProvider\n' + category + '\ndata class FreePreflightOutcome(val category: FreeFailureCategory, val message: String)\nobject FreeProviderPreflight {\n' + overload + '\nprivate fun check(provider: FreeAiProvider, model: String, token: String?, stored: Boolean): FreePreflightOutcome? = error("Live Free quota outside frozen non-Free routes fixture")\n}\n'
    selected(base + 'data/network/FreeProviderPreflight.kt', 'FreeProviderPreflight.kt', preflight, 'Exact non-Free profile branch and failure enum; this suite uses cloud/local Gateway routes only. Free quota path fails if called.')
    port('NativeDeadlinePort.kt', 'data.assist', '''
internal suspend fun <T : Any> withAssistAttemptDeadline(generationMillis: Long, preparationMillis: Long, authorize: suspend (String) -> Unit, block: suspend () -> T): T? = error("Native LiteRT execution is outside this host fixture")
''', 'No native profile in this suite; native deadline integration fails if invoked.')
    port('LegacyRankingPort.kt', 'data.delegation', '''
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
@kotlinx.serialization.Serializable data class DelegationTaskPlan(val ultra: Boolean = false)
object DelegationPolicyResolver { fun ranked(profiles: List<PlatformV2>, config: ModelDelegationSettings, source: PlatformV2): List<PlatformV2> = error("Legacy automatic reviewer ranking outside frozen routes fixture") }
''', 'Explicit frozen routes must never call automatic ranking. Actual reserved-reviewer short circuit executes. The unused plan port supplies the ULTRA mode flag only.')
    port('ProviderMetadataPorts.kt', 'data.network', '''
import kotlinx.serialization.Serializable
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
@Serializable class GitHubProviderCheckpoint
@Serializable class GitHubTransportCheckpoint(val key: String = "")
internal fun providerLimitDecision(profile: PlatformV2, outcome: FreePreflightOutcome): ProviderLimitDecision? = error("Live provider quota outside fixture")
''', 'Unused attached GitHub checkpoint metadata and live Free provider quota fail boundary.')
    port('GatewayMetadataPort.kt', 'data.network.gateway', '@kotlinx.serialization.Serializable class GatewayCapabilityWaitCheckpoint(val scope: String = "")\n', 'Only null checkpoint in host fixture; Gateway verification is injected and behaviorally exercised.')
    port('AuthorityMetadataPort.kt', 'data.context', '@kotlinx.serialization.Serializable class CapturedProviderAuthority\n', 'No transport authority receipt is manufactured; factory exact profile revision/live checks execute.')
    port('LogSinkPort.kt', 'data.diagnostics', 'object AppLogRecorder { fun record(tag: String, message: String) = Unit }\n', 'Application diagnostic sink excluded. Actual coordinator event objects are asserted by tests.')

    classes = receipt['test_command'][receipt['test_command'].index('org.junit.runner.JUnitCore') + 1:]
    for path in ['data/research/ResearchFrozenRouteFactoryTest.kt', 'data/research/ResearchSemanticStageCacheTest.kt', 'data/research/ResearchCompletionFeasibilityTest.kt', 'data/research/work/ExaminationOutboxPolicyTest.kt']:
        whole(tests + path)
        classes.append('dev.chungjungsoo.gptmobile.' + path.removesuffix('.kt').replace('/', '.'))
    command = receipt['compile_command']
    source_start = next(i for i, item in enumerate(command) if item.endswith('.kt'))
    command = command[:source_start]
    command[command.index('-d') + 1] = str(out / 'tests.jar')
    command += list(map(str, sorted(sources.glob('*.kt'))))
    receipt['compile_command'] = command
    result = subprocess.run(command, capture_output=True, text=True, timeout=180)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt['compile_exit'] = code = result.returncode
    if code == 0:
        command = receipt['test_command']
        command = command[:command.index('org.junit.runner.JUnitCore') + 1]
        command[command.index('-cp') + 1] = command[command.index('-cp') + 1].replace(str(prepared / 'tests.jar'), str(out / 'tests.jar'))
        command += classes
        receipt['test_command'] = command
        result = subprocess.run(command, capture_output=True, text=True, timeout=90)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        receipt['test_exit'] = code = result.returncode
        matched = re.search(r'OK \((\d+) tests\)', result.stdout)
        receipt['tests_executed'] = int(matched[1]) if matched else None
    print(result.stdout + result.stderr)
    for path, expected in receipt['whole_files'].items():
        if sha((root / path).read_bytes()) != expected:
            raise SystemExit('Source changed during qualification: ' + path)
    for path, entry in receipt['declaration_slices'].items():
        if sha((root / path).read_bytes()) != entry['source_sha256']:
            raise SystemExit('Declaration changed during qualification: ' + path)
    receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())
