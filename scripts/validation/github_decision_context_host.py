#!/usr/bin/env python3
"""Execute the complete typed resolver, GitHubDecisionTool and GitHubChatDecisions.

The live context and permission observer are explicit caller ports. Workspace,
in-memory persistence and transport DTO ports are declared fixtures. Two exact
production tool test methods execute; all portable resolver tests execute.
This does not execute Android settings/Room, ToolTrustStore, ToolApprovalManager,
AgentToolResolver composition, AgentRunner, notifications or repository operations.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / 'receipt.json').exists():
        parser.error('Use a new output directory to preserve prior evidence')
    paths = [root / name for name in (
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionResolution.kt',
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChatDecisions.kt',
        'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubDecisionTool.kt',
        'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionResolutionTest.kt')]
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    plugin = (args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()
    digest = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
    classpath = os.pathsep.join(map(str, jars))
    before = {str(path.relative_to(root)): digest(path) for path in paths}
    fixtures = sorted((root / 'scripts/validation/fixtures/github_decision_context').glob('*.kt'))
    context_path = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolRunContext.kt'
    context_slice = context_path.read_text().split('fun AgentTool.withRunContext(', 1)[0]
    context_port = out / 'ToolRunContext.kt'
    context_port.write_text(context_slice)
    test_path = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubDecisionToolTest.kt'
    test_body = test_path.read_text()
    tests = test_body[test_body.index('    @Test fun currentTaskFactContinuesWithoutOfferingAQuestionOrInventingAUserAnswer'):
                      test_body.index('    @Test fun choiceParksRunnerAndRestoresTheOriginalInvocationWithoutAnotherPaidDiscoveryRound')]
    wrapper = out / 'GitHubRoutineDecisionPortTests.kt'
    wrapper.write_text('''package dev.chungjungsoo.gptmobile.data.agent.tool
import dev.chungjungsoo.gptmobile.data.github.*
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class GitHubRoutineDecisionPortTests {
    private val workspace = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
''' + tests + '\n}\n')
    receipt = {'schema': 'github.decision-context-host.v1', 'scope': __doc__,
               'source_binding': 'EXACT_WORKING_TREE_HASHES',
               'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'whole_files': before, 'runner_sha256': digest(Path(__file__)),
               'dependencies': {jar.name: digest(jar) for jar in [*jars, plugin]},
               'boundary_ports': {str(path.relative_to(root)): digest(path) for path in fixtures},
               'declaration_slices': [{'path': str(context_path.relative_to(root)), 'source_sha256': digest(context_path),
                                       'declaration_sha256': digest(context_port)}],
               'test_slices': [{'path': str(test_path.relative_to(root)), 'source_sha256': digest(test_path),
                                'slice_sha256': hashlib.sha256(tests.encode()).hexdigest()}],
               'generated_wrapper_sha256': digest(wrapper),
               'test_cases': re.findall(r'@Test\s+fun (\w+)\(', paths[-1].read_text() + tests),
               'commands': [], 'not_run': ['Full Android compilation', 'Room and SharedPreferences permission observer',
                                         'Live tool catalog composition', 'Actual repository tool dispatch']}

    def run(label, command):
        result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, timeout=120)
        log = out / (label + '.log')
        log.write_text(result.stdout)
        receipt['commands'].append({'label': label, 'exit_code': result.returncode, 'log_sha256': digest(log)})
        return result.returncode == 0

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                              '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                              '-Xplugin=' + str(plugin), '-d', str(out / 'classes'), *map(str, paths),
                              *map(str, fixtures), str(wrapper), str(context_port)])
    passed = compiled and run('junit', ['java', '-Xmx256m', '-cp', str(out / 'classes') + os.pathsep + classpath,
                                       'org.junit.runner.JUnitCore',
                                       'dev.chungjungsoo.gptmobile.data.github.GitHubDecisionResolutionTest',
                                       'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubRoutineDecisionPortTests'])
    receipt['inputs_unchanged'] = (before == {str(path.relative_to(root)): digest(path) for path in paths}
        and receipt['boundary_ports'] == {str(path.relative_to(root)): digest(path) for path in fixtures}
        and receipt['test_slices'][0]['source_sha256'] == digest(test_path)
        and receipt['declaration_slices'][0]['source_sha256'] == digest(context_path)
        and receipt['declaration_slices'][0]['declaration_sha256'] == digest(context_port)
        and receipt['generated_wrapper_sha256'] == digest(wrapper))
    receipt['status'] = 'PASSED' if passed and receipt['inputs_unchanged'] else 'FAILED'
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'commands': receipt['commands'], 'test_count': len(receipt['test_cases'])}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
