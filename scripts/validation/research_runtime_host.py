#!/usr/bin/env python3
"""Execute the real Research root ledger, scheduler and physical admission boundary.

The policy host prepares actual policy/envelope dependencies. Runtime tests execute
whole ResearchRootRuntime/ResearchDispatchScope/ResearchWorkScheduler/RetrievalBudget
owners and PhysicalAttemptBoundary. Explicit absent Android TaskStore, Combined and
provider lifecycle ports fail if invoked. This is no claim of Android/Hilt/network
qualification. Receipt hashes bind every production source and pinned dependency.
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
    command = ['python3', str(root / 'scripts/validation/research_policy_host.py'), '--repo', str(root), '--dependencies', str(args.dependencies.resolve()), '--out', str(prepared)]
    result = subprocess.run(command, capture_output=True, text=True)
    (out / 'policy.log').write_text(result.stdout + result.stderr)
    if result.returncode:
        print(result.stdout + result.stderr)
        return result.returncode
    receipt = json.loads((prepared / 'receipt.json').read_text())
    receipt['scope'] = __doc__
    sha = lambda raw: hashlib.sha256(raw).hexdigest()
    source = out / 'sources'
    if source.exists():
        shutil.rmtree(source)
    shutil.copytree(prepared / 'sources', source)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = base.replace('/main/', '/test/')
    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)
    def selected(path, first, last, header, filename=None):
        raw = (root / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = header + text[start:text.index(last, start) if last else len(text)]
        (source / (filename or Path(path).name)).write_text(body)
        receipt['declaration_slices'][path] = {'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode()), 'selection': 'Exact declarations from ' + first + ' to ' + str(last)}
    def port(name, package, body, boundary):
        text = 'package dev.chungjungsoo.gptmobile.data.' + package + '\n' + body
        (source / name).write_text(text)
        receipt['ports'][name] = {'sha256': sha(text.encode()), 'boundary': boundary}
    for name in ['research/ResearchRootRuntime', 'research/ResearchLiveActivity', 'research/ResearchDispatchScope', 'research/ResearchWorkScheduler', 'research/ResearchCompletionFeasibility', 'retrieval/RetrievalBudget', 'retrieval/RetrievalDispatchScope', 'context/PhysicalAttemptBoundary', 'context/PreparationReplayFence', 'accounting/SpendBudget']:
        whole(base + name + '.kt')
    whole('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/UsageMath.kt')
    classes = receipt['test_command'][receipt['test_command'].index('org.junit.runner.JUnitCore') + 1:]
    for name in ['ResearchLiveActivityTest', 'ResearchRootRuntimeTest', 'ResearchWorkSchedulerTest', 'ResearchCompletionFeasibilityTest']:
        whole(tests + 'research/' + name + '.kt')
        classes.append('dev.chungjungsoo.gptmobile.data.research.' + name)
    whole(tests + 'retrieval/RetrievalBudgetTest.kt')
    classes.append('dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetTest')
    whole(tests + 'context/PreparationReplayFenceTest.kt')
    classes.append('dev.chungjungsoo.gptmobile.data.context.PreparationReplayFenceTest')
    # Replay decisions depend on the ordered fields and whether delivery was blocked.
    selected(base + 'context/ConfiguredDispatchAuthority.kt', 'internal class DispatchPolicyChangedException(', None,
             'package dev.chungjungsoo.gptmobile.data.context\n', 'DispatchPolicyChangedException.kt')
    (source / 'CapacityProvenance.kt').unlink()
    selected(base + 'context/RequestAdmission.kt', '@Serializable\nenum class CapacityProvenance', '/** Holds the actual admitted bytes.', 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n')
    selected(base + 'context/RequestAuthorizationGuard.kt', 'internal class RequestAuthorizationGuard(', '\ninternal fun AgentProviderSession', 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n')
    port('AdmissionMetadataPorts.kt', 'context', '''
import kotlinx.serialization.Serializable
@Serializable class ProviderTokenCalibrationEvidence
@Serializable class ReasoningDecision
@Serializable class PromptBudgetReceipt
@Serializable class RequestDeadlineReceipt
@Serializable class PreparedTurnReceipt
@Serializable class ServingTokenMeasurement
class CapturedProviderAuthority
''', 'Unused typed receipt metadata. Actual admission receipt fields and guard declaration execute.')
    port('CombinedBoundaryPort.kt', 'agent', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class CombinedWriterDispatchGuard: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<CombinedWriterDispatchGuard>
    fun validateDispatch(receipt: RequestAdmissionReceipt): Unit = error("Combined writer outside runtime host")
}
''', 'No Combined scope installed; full Combined budget/store suite is qualified separately.')
    port('CombinedAccountingPort.kt', 'accounting', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class CombinedInvocationAccounting: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<CombinedInvocationAccounting>
    suspend fun reserve(id: String, receipt: RequestAdmissionReceipt?): Unit = error("Combined accounting outside runtime host")
    suspend fun notDispatched(id: String): Unit = error("Combined accounting outside runtime host")
}
''', 'No Combined scope installed; actual root budget and physical admission tested.')
    port('ResearchLifecyclePort.kt', 'research', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class ResearchDispatchLifecycle: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<ResearchDispatchLifecycle>
    suspend fun validate(): Unit = error("Android attempt lifecycle outside host")
    suspend fun dispatch(id: String, receipt: RequestAdmissionReceipt?): Unit = error("Android attempt lifecycle outside host")
}
''', 'Android ResearchTaskStore/fences excluded; roots and their durable write callbacks execute whole production owners.')
    command = receipt['compile_command']
    source_start = next(i for i, item in enumerate(command) if item.endswith('.kt'))
    command = command[:source_start]
    command[command.index('-d') + 1] = str(out / 'tests.jar')
    command += list(map(str, sorted(source.glob('*.kt'))))
    receipt['compile_command'] = command
    result = subprocess.run(command, capture_output=True, text=True, timeout=180)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt['compile_exit'] = code = result.returncode
    if code == 0:
        command = receipt['test_command']
        class_start = command.index('org.junit.runner.JUnitCore') + 1
        command = command[:class_start]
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
