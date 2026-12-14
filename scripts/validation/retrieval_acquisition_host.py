#!/usr/bin/env python3
"""Execute whole bounded crawler/cache/search owners on the host JVM.

Real storage, durable resume, permission/cache checks, pools and effort counters run
with callback readers. Android resolver/settings wiring, native HTTP, shared root
ToolExecutionBudget binding and private provider transport are outside this fixture.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pins = json.loads((root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json').read_text())['dependencies']
    pins['kotlinx-coroutines-test-jvm-1.11.0.jar'] = 'd4f7ee71da708af4719dceb6d3200c8f9dc5146ea1a812cb628ed53c64196f96'
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    receipt = dict(scope=__doc__, whole_files={}, declaration_slices={}, ports={}, dependencies=pins,
                   source_revision=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
                   source_state='Working-tree hashes identify executed owners.', runner_sha256=digest(Path(__file__).read_bytes()))
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, first, last=None):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = text[start:text.index(last, start)] if last else text[start:]
        receipt['declaration_slices'][path + '#' + first] = dict(source_sha256=digest(raw), compiled_sha256=digest(body.encode()), start=first, end=last)
        return body

    for path in ['agent/ToolOperationEffect.kt', 'agent/IntelligenceEffort.kt', 'context/ProfileReasoningPreference.kt',
                 'diagnostics/SearchEffortReceipt.kt', 'diagnostics/SearchEvidenceReceipt.kt',
                 'agent/tool/AdaptiveWebSearch.kt', 'agent/tool/SearchCrawlStage.kt', 'agent/tool/SearchUrlIdentity.kt',
                 'agent/tool/SearchEvidenceOutcome.kt', 'agent/tool/WebSearchResults.kt', 'agent/tool/WebToolClassification.kt',
                 'research/ResearchStorageGate.kt', 'retrieval/RetrievalPageAdmission.kt', 'crawl/CrawlStore.kt', 'crawl/CrawlPolicy.kt', 'crawl/CrawlerCompanionEvidence.kt',
                 'crawl/CrawlerReaders.kt', 'crawl/CachedPageReader.kt', 'crawl/MultiCrawlerTool.kt']:
        whole(base + path)
    for path in ['agent/tool/AdaptiveWebSearchTest.kt', 'agent/tool/SearchCrawlStageTest.kt', 'crawl/CrawlerAcquisitionTest.kt']:
        whole(testbase + path)
    declarations = {
        'AgentContracts.kt': header('agent') + selected('agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange('),
        'ContractVersion.kt': header('agent') + selected('agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal '),
        'ReasoningMode.kt': header('context') + 'import kotlinx.serialization.Serializable\n' + selected('context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n'),
        'ResearchText.kt': header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent\n' +
            selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun looksLikeConsentOrScriptShell(', '\nprivate data class PageReadAttempt') +
            selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun ToolResultContent.researchText()'),
        'SpecialUseAddress.kt': header('agent.tool') + 'import java.net.*\n' +
            selected('agent/tool/ReadUrlTool.kt', 'internal object SpecialUseAddress', '\nprivate enum class RedirectRefusal'),
    }
    for name, body in declarations.items():
        (source / name).write_text(body)
    ports = {
        'AgentPorts.kt': header('agent') + '''
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
''',
        'PersonalDataPort.kt': header('permissions') + 'class PersonalDataProvenance\n',
        'ToolPorts.kt': header('agent.tool') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
data class ResolvedAgentTool(val tool: AgentTool, val connectionUid: String?, val connectionName: String?, val realToolName: String, val modelToolName: String,
    val canReuseResult: (suspend () -> Boolean)? = null, val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN)
class ReadUrlTool: AgentTool {
    override val definition = AgentToolDefinition("read_url", "Native HTTP boundary", JsonObject(emptyMap()))
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Native HTTP is outside this callback-reader fixture")
}
''',
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
               '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    classes = ['dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearchTest',
               'dev.chungjungsoo.gptmobile.data.agent.tool.SearchCrawlStageTest',
               'dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionTest']
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *classes]
    receipt['test_command'] = command
    tested = subprocess.run(command, capture_output=True, text=True, timeout=60)
    log = tested.stdout + tested.stderr
    (out / 'junit.log').write_text(log)
    passed = re.search(r'OK \((\d+) tests\)', log)
    receipt.update(test_exit=tested.returncode, tests_run=int(passed[1]) if passed else None)
    for path, source_hash in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != source_hash:
            raise SystemExit('Source changed during host run: ' + path)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(log)
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())
