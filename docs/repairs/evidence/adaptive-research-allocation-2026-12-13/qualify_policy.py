#!/usr/bin/env python3
"""Compile actual Research allocation/ledger policy without an Android build.

UI/default-selection ports are stubbed. This does not execute AndroidResearchWorkflow
or establish device, provider, quality, battery, or production qualification.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def write_log(path, text):
    path.write_text(text.rstrip('\n') + ('\n' if text else ''))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[4])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--negative-control', action='store_true')
    args = parser.parse_args()
    root = args.repo.resolve()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix='compile-', dir=out))
    source = work / 'source'
    source.mkdir()
    production = [
        'data/agent/IntelligenceEffort.kt',
        'data/agent/ResearchEffortAllocation.kt',
        'data/agent/ResearchRunLedger.kt',
        'data/model/ResearchUserLimits.kt',
        'data/model/DeepResearchSettings.kt',
        'data/model/ResearchReportDetail.kt',
        'data/model/EffectiveResearchPlan.kt',
        'data/research/CompletionPool.kt',
    ]
    tests = ['data/agent/ResearchEffortAllocationTest.kt', 'data/agent/ResearchRunLedgerTest.kt']
    bindings = {}
    for directory, names in [('main', production), ('test', tests)]:
        for name in names:
            path = root / f'app/src/{directory}/kotlin/dev/chungjungsoo/gptmobile/{name}'
            bindings[str(path.relative_to(root))] = hashlib.sha256(path.read_bytes()).hexdigest()
            shutil.copyfile(path, source / path.name)
    # Only these UI/default-selector ports are outside the tested policy scope.
    (source / 'SelectionPorts.kt').write_text('''package dev.chungjungsoo.gptmobile.data.model
enum class ResearchContentScope { WEB_AND_PAPERS, PAPERS_ONLY, WEB_ONLY }
class AppFeatureSettings
class ModelDelegationSettings(val deepResearch: DeepResearchSettings = DeepResearchSettings())
class MultiSearchResearchSelection {
    fun applyTo(defaults: ModelDelegationSettings) = defaults
}
fun AppFeatureSettings.delegationFor(profileUid: String) = ModelDelegationSettings()
''')
    evidence_path = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt'
    hash_function = next(line for line in evidence_path.read_text().splitlines() if line.startswith('fun researchHash('))
    (source / 'ResearchHash.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n' + hash_function + '\n')
    bindings[str(evidence_path.relative_to(root)) + '#researchHash'] = hashlib.sha256(hash_function.encode()).hexdigest()

    if args.negative_control:
        policy = source / 'ResearchEffortAllocation.kt'
        original = policy.read_text()
        needle = 'return ResearchEffortAllocation(readers, gapCalls)'
        if original.count(needle) != 1:
            raise ValueError('Negative-control source boundary changed')
        policy.write_text(original.replace(needle, 'return ResearchEffortAllocation(configuredConcurrency, null)'))

    dependencies = sorted(args.dependencies.resolve().glob('*.jar'))
    if not dependencies:
        raise ValueError('The verified Kotlin, coroutines, serialization and JUnit jars are required')
    classpath = os.pathsep.join(map(str, dependencies))
    classes = work / 'classes'
    classes.mkdir()
    compiled = subprocess.run([
        'java', '-Xmx768m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
        '-d', str(classes), *map(str, sorted(source.glob('*.kt'))),
    ], text=True, capture_output=True)
    write_log(out / 'compile.log', compiled.stdout + compiled.stderr)
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    tested = subprocess.run([
        'java', '-Xmx512m', '-cp', str(classes) + os.pathsep + classpath, 'org.junit.runner.JUnitCore',
        'dev.chungjungsoo.gptmobile.data.agent.ResearchEffortAllocationTest',
        'dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedgerTest',
    ], text=True, capture_output=True)
    write_log(out / 'junit.log', tested.stdout + tested.stderr)
    print(tested.stdout + tested.stderr)
    expected = tested.returncode != 0 and all(name in tested.stdout for name in (
        'everyEffortDrainsRequiredReadersWithoutExceedingItsAdmittedParallelism',
        'optionalPlanningAdmissionSurvivesRestartWithoutChangingRequiredAllowances',
    )) if args.negative_control else tested.returncode == 0
    receipt = {
        'base_sha': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_sha256': bindings,
        'dependency_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in dependencies},
        'compile_exit': compiled.returncode,
        'junit_exit': tested.returncode,
        'negative_control': args.negative_control,
        'expected_outcome_observed': expected,
        'scope': 'Actual production allocation, ledger, settings and reader completion pool. UI/default selector ports stubbed. Android workflow integration not executed.',
        'control': 'Configured reader concurrency and uncapped optional planning, matching pre-adaptive policy behavior; other compiled sources unchanged.' if args.negative_control else None,
    }
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return 0 if expected else 1


if __name__ == '__main__':
    raise SystemExit(main())
