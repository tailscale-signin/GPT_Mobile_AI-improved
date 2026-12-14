#!/usr/bin/env python3
"""Run production Research profile aggregation against actual retained trace/ledger models.

Reuses verified accounting and evidence host graphs. Article-job decoding, Android UI,
provider/network execution and latency benchmarking are outside this focused proof.
All fixtures have zero article jobs; the unused checkpoint boundary throws if accessed.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--accounting', type=Path, required=True)
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    sha = lambda raw: hashlib.sha256(raw).hexdigest()
    ledger = json.loads((args.accounting / 'receipt.json').read_text())
    assert ledger['junit_exit'] == 0
    allowed = {}
    for node in ET.parse(root / 'gradle/verification-metadata.xml').iter():
        if node.tag.rsplit('}', 1)[-1] == 'artifact':
            allowed.setdefault(node.attrib['name'], set()).update(item.attrib['value'] for item in node.iter() if item.tag.rsplit('}', 1)[-1] == 'sha256')
    dependencies = {}
    for item in ledger['dependencies']:
        name = item['name']
        digest = sha((args.dependencies / name).read_bytes())
        assert digest == item['sha256'] and digest in allowed[name]
        dependencies[name] = digest
    accounting = out / 'accounting.jar'
    shutil.copyfile(args.accounting / 'tests.jar', accounting)
    evidence = out / 'evidence'
    if evidence.exists():
        shutil.rmtree(evidence)
    shutil.copytree(args.evidence / 'classes', evidence)
    evidence_receipt = json.loads((args.evidence / 'receipt.json').read_text())
    assert evidence_receipt['test_exit'] == 0
    slices = {}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    def selected(name, path, start, end, header):
        raw = (root / path).read_bytes()
        source = raw.decode()
        body = header + source[source.index(start):source.index(end)]
        (out / name).write_text(body)
        slices[path] = {'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode()), 'start': start, 'end': end}
    selected('ResearchEvent.kt', base + 'research/ResearchModelCoordinator.kt', '@Serializable\ninternal enum class ResearchModelStage', 'internal enum class ResearchAdmission', 'package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome\n')
    selected('ProviderUsage.kt', base + 'agent/ProviderUsageAccounting.kt', '/** A partial usage frame', 'internal fun usageSourceAtPhase', 'package dev.chungjungsoo.gptmobile.data.agent\n')
    phase_path = base + 'agent/AgentContracts.kt'
    phase = next(line for line in (root / phase_path).read_text().splitlines() if line.startswith('enum class ProviderUsagePhase '))
    (out / 'UsagePhase.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\n' + phase + '\n')
    slices[phase_path] = {'source_sha256': sha((root / phase_path).read_bytes()), 'declaration_sha256': sha(phase.encode())}
    port = out / 'UnusedArticleJobBoundary.kt'
    port.write_text('''package dev.chungjungsoo.gptmobile.data.research.feature
@kotlinx.serialization.Serializable
class ExaminationCheckpoint {
    val rootWorkId: String? get() = error("Article job decoding is outside this profile host proof")
    val invocationIds: List<String> get() = error("Article job decoding is outside this profile host proof")
}
''')
    files = [base + 'research/ResearchProfileStatistics.kt', base + 'research/ResearchStageTrace.kt', 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchProfileStatisticsTest.kt']
    source_hashes = {name: sha((root / name).read_bytes()) for name in files}
    dep_cp = ':'.join(str(args.dependencies / name) for name in dependencies)
    cp = str(accounting) + ':' + str(evidence) + ':' + dep_cp
    jar = out / 'tests.jar'
    command = ['java', '-Xmx450m', '-cp', dep_cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xfriend-paths=' + str(accounting) + ',' + str(evidence), '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(jar)] + [str(root / name) for name in files] + [str(path) for path in sorted(out.glob('*.kt'))]
    result = subprocess.run(command, capture_output=True, text=True)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt = {'scope': __doc__, 'dependencies': dependencies, 'source_sha256': source_hashes, 'slices': slices, 'unexercised_article_boundary_sha256': sha(port.read_bytes()), 'upstream_accounting_receipt_sha256': sha((args.accounting / 'receipt.json').read_bytes()), 'upstream_evidence_receipt_sha256': sha((args.evidence / 'receipt.json').read_bytes()), 'compile_command': command, 'compile_exit': result.returncode}
    code = result.returncode
    if code == 0:
        command = ['java', '-ea', '-Xmx256m', '-cp', str(jar) + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatisticsTest']
        result = subprocess.run(command, capture_output=True, text=True)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        code = result.returncode
        receipt.update(test_command=command, test_exit=code)
    print(result.stdout + result.stderr)
    for path, expected in source_hashes.items():
        if sha((root / path).read_bytes()) != expected:
            raise SystemExit('Source changed during qualification: ' + path)
    receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())
