#!/usr/bin/env python3
"""Run the whole acquisition-preview projection and its pure regression class on the JVM.

Whole ResearchAssignmentPreview, PreviewTaskModels, PreviewOperation, PreviewPrivacy and
GatewayEfficiency sources and their pure regression classes execute. PreviewTaskInput and
AgentRunStatus declarations are source-bound slices. ActiveAgentRun/GatewayProgress carriers
use their exact referenced property declarations. Room's timeline/tool carriers and the
public text sanitizer are explicit ports. This checks the real private-values gate, not
credential sanitization, Room persistence, ApiState flow wiring, Compose rendering or
device animation. Those boundaries remain covered by the registered Android tests.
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
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    receipt = {
        'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'dependencies': pins,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_state': 'Working-tree hashes identify executed owners.',
        'runner_sha256': digest(Path(__file__).read_bytes()),
    }
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, first, last):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = text[start:text.index(last, start)]
        receipt['declaration_slices'][path] = {'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'start': first, 'end': last}
        return body

    for owner in ('ResearchAssignmentPreview', 'PreviewTaskModels', 'PreviewOperation', 'PreviewPrivacy'):
        whole(base + 'preview/' + owner + '.kt')
    whole(base + 'agent/GatewayEfficiency.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/preview/ResearchAssignmentPreviewTest.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayEfficiencyTest.kt')
    task_input = selected('preview/PreviewTaskProjector.kt', 'data class PreviewTaskInput(', '\n/**\n * Projects saved execution')
    (source / 'PreviewTaskInput.kt').write_text('package dev.chungjungsoo.gptmobile.data.preview\nimport dev.chungjungsoo.gptmobile.data.database.entity.*\n' + task_input)
    run_status = selected('database/entity/AgentRun.kt', 'object AgentRunStatus {', '\nobject AgentRunTerminalError')
    (source / 'AgentRunStatus.kt').write_text('package dev.chungjungsoo.gptmobile.data.database.entity\n' + run_status)

    def carrier(path, name, package, keep):
        raw = (root / base / path).read_bytes()
        text = raw.decode().split('data class ' + name + '(', 1)[1].split('\n)', 1)[0]
        fields = [line.strip().rstrip(',') for line in text.splitlines()
                  if (match := re.match(r'\s*val (\w+):', line)) and keep(match.group(1))]
        body = 'package dev.chungjungsoo.gptmobile.data.' + package + '\ndata class ' + name + '(\n' + ',\n'.join(fields) + '\n)\n'
        (source / (name + '.kt')).write_text(body)
        receipt['declaration_slices'][path + '#' + name] = {
            'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'fields': fields,
            'scope': 'Exact referenced public fields; unrelated owner state and serialization are excluded.'
        }

    carrier('agent/AgentRunCoordinator.kt', 'ActiveAgentRun', 'agent', lambda name: name in {'runId', 'chatId', 'profileUid'} or name.startswith('gateway'))
    gateway_owner = (root / base / 'agent/GatewayEfficiency.kt').read_text()
    progress_fields = set(re.findall(r'progress\.(\w+)', gateway_owner))
    carrier('dto/openai/response/ChatCompletionChunk.kt', 'GatewayProgress', 'dto.openai.response', lambda name: name in progress_fields)
    ports = {
        'TimelinePort.kt': '''package dev.chungjungsoo.gptmobile.data.database.entity
enum class AssistantTimelineItemType { THINKING, TEXT, TOOL, NOTICE, LEGACY_ORDER }
data class AssistantTimelineItem(
    val type: AssistantTimelineItemType, val content: String = "", val progressCheckpoint: Boolean = false,
    val modelAuthored: Boolean = false, val statusSummary: Boolean = false, val progressId: String? = null,
    val delegationInvocationId: String? = null, val delegationProfile: String? = null,
    val delegationRemote: Boolean = false, val delegatedTool: Boolean = false,
    val runError: String? = null, val profileFailure: Any? = null, val taskVerificationFailure: Any? = null,
    val toolSequence: Int? = null, val toolMetrics: Any? = null,
    val recalledFacts: List<Any> = emptyList(), val personalData: List<Any> = emptyList()
)
class ToolEvent
''',
        'PublicTextPort.kt': '''package dev.chungjungsoo.gptmobile.data.github
internal object GitHubProgressPresentation {
    fun preview(value: String, privateChat: Boolean): String = value
}
''',
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx128m', '-XX:+UseSerialGC', '-XX:MaxMetaspaceSize=96m', '-XX:ReservedCodeCacheSize=24m', '-XX:ActiveProcessorCount=1',
               '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    try:
        compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    except subprocess.TimeoutExpired:
        receipt['compile_exit'] = 124
        (out / 'compile.log').write_text('Compiler exceeded its bounded 120-second window.\n')
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        return 124
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode == 0:
        test_command = ['java', '-Xmx96m', '-XX:+UseSerialGC', '-XX:ActiveProcessorCount=1', '-cp', str(out / 'tests.jar') + ':' + cp,
                        'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.preview.ResearchAssignmentPreviewTest',
                        'dev.chungjungsoo.gptmobile.data.agent.GatewayEfficiencyTest']
        receipt['test_command'] = test_command
        try:
            tested = subprocess.run(test_command, capture_output=True, text=True, timeout=60)
            (out / 'tests.log').write_text(tested.stdout + tested.stderr)
            receipt['test_exit'] = tested.returncode
            print(tested.stdout + tested.stderr)
        except subprocess.TimeoutExpired:
            receipt['test_exit'] = 124
            (out / 'tests.log').write_text('Tests exceeded their bounded 60-second window.\n')
    else:
        print(compiled.stdout + compiled.stderr)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return receipt.get('test_exit', compiled.returncode)


if __name__ == '__main__':
    raise SystemExit(main())
