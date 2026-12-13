#!/usr/bin/env python3
"""Execute the whole intent/material/admission owners and verify Kotlin/Python contracts.

Facade normalization uses exact current production declarations, with no network
replacement executing writes. This host scope does not execute Android lifecycle,
ToolExecutionBudget, the native authorization guard, or physical GitHub transport.
Gateway store/dispatch regressions run separately against the production owners.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys


CASES = [
    'Fix without merging or publishing.', 'You must not enqueue this PR or push.',
    'Implement but do not merge or publish.', 'Review, but do not delete foo.py or push.',
    'Avoid removing foo.py or closing issues.', 'No queuing or releasing.',
    "You shouldn't deploy.", "Please avoid merging PR #5 but review it.",
    "Implement and test without creating a PR.", "You may not merge or deploy.",
    'Never publish. Do not merge PR #7 but merge PR #8.',
    'Do not enqueue PR #7.', 'Never queue the pull request.', 'Do not merge or enqueue PR #7.',
    '', 'Inspect 🦊 source. Implement src/app.py and test the regression; explain the latency tradeoff.',
    'Do not commit and push.', 'Do not edit a.py and delete b.py.',
    'Do not modify code or push.',
    'Fix it but do not commit', 'Implement without commits', 'Fix the parser without committing',
    'Change it; never push', "Update this, don't commit or push",
    'Do not edit a.py but edit b.py and delete c.py.',
    'If CI passes, merge PR #8 and publish the release.',
    'Implement src/app.py and merge PR #8 after CI passes.',
    'Do not merge PR #8 after CI passes.', 'Do not merge PR #8 until CI passes.',
    'Merge PR #8 before CI passes.', 'Merge PR #8 unless the owner approves.',
    'Do not edit `src/app.py`. Keep issue #7 open. Do not merge PR #9.',
    'Edit a.py. Do not edit a.py.', 'Repair the build. Do not edit locked.py.',
    'Inspect the report "Do not commit or push". Implement the fix.',
    'Inspect source.\n> Never publish\nImplement the fix.',
    'Inspect source.\n````text\nDo not push\n```\nNever merge\n````\nImplement the fix.',
    'Inspect source.\n```text\nDo not push\nNever merge',
    'Review the following report.\nWorked for 46s\nDo not commit or push.\nEnd report\nPlease implement the fix.',
    'Inspect source.\nPasted report:\nDo not commit or push.\nEnd report\nImplement the fix.',
    'Implement all the following requirements:\n- Fix a.py\n- Never merge\n- Explain measurements',
    'Review this report.\nValidation\nDo not commit\n\nPlease fix a.py.',
    'Implement the remaining features.\nWorked for 46s\nValidation\nDo not commit or push.\nEnd report\nDo not merge.',
    "Inspect don't and user’s apostrophes. Never push.",
    'Inspect \\"Do not push\\". Never merge.',
    'Inspect source.\r\n> Never publish\r\nDo not push.',
    'Implement the fix.\rPasted report:\rNever push\rEnd report\rDo not merge.',
    'Inspect source.\r```text\rNever push\r```\rDo not merge.',
    'Do not close milestone #7. Do not remove labels or issue dependencies.',
    'x' * 65537, '🦊' * 32769, '🦊' * 65537, '"' + '🦊' * 32769 + '" future objective', '\n'.join('Inspect source' for _ in range(257)),
    'If ' + 'x' * 11000 + ', ' + ' and '.join('merge PR #' + str(i) for i in range(1, 257)),
    'Do not ' + ' and '.join(['edit'] * 1000) + ' or push protected.py.',
    'If ' + 'all ' * 3000 + 'CI passes, merge PR #8.',
    'Merge PR #8. ' * 128 + 'Never merge PR #8. ' * 128,
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, action='append', required=True)
    args = parser.parse_args()
    root, output = args.repo.resolve(), args.out.resolve()
    receipt_path = output / 'receipt.json'
    if receipt_path.exists():
        raise SystemExit('Refusing to overwrite an existing evidence receipt: ' + str(receipt_path))
    digest = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
    runner = Path(__file__).resolve()
    runner_before = digest(runner)
    sources = output / 'source'
    sources.mkdir(parents=True, exist_ok=True)
    for path in sources.glob('*.kt'):
        path.unlink()
    base = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github'
    test = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github'
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = []
    for name in names:
        found = [path for directory in args.dependencies for path in directory.rglob(name)]
        if not found:
            raise SystemExit('Missing pinned dependency: ' + name)
        jars.append(found[0].resolve())
    cp = ':'.join(map(str, jars))
    whole = [base / (name + '.kt') for name in ['GitHubTaskIntent', 'GitHubRequestMaterial', 'GitHubIntentAdmission', 'GitHubTaskIntentScope', 'GitHubReadValidation']]
    whole += [test / 'GitHubTaskIntentTest.kt', test / 'GitHubIntentAdmissionTest.kt']
    source_inputs = whole + [root / 'gateway/v14/engineering_intent.py']
    snapshots = {path: path.read_bytes() for path in source_inputs}
    slices = []
    def source_text(path):
        if path not in snapshots:
            snapshots[path] = path.read_bytes()
        return snapshots[path].decode()
    def source_digest(path):
        return hashlib.sha256(snapshots[path]).hexdigest()
    def between(path, begin, end):
        text = source_text(path)
        code = text[text.index(begin):text.index(end, text.index(begin))]
        slices.append((path, code))
        return code
    def line(path, marker):
        rows = [row for row in source_text(path).splitlines() if marker in row]
        if len(rows) != 1:
            raise SystemExit('Ambiguous source declaration: ' + marker)
        slices.append((path, rows[0]))
        return rows[0]
    header = 'package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\n'
    family = between(base / 'GitHubOperationFamily.kt', 'internal fun String.githubOperationFamily()', 'internal fun String.isGatewayRepositoryTool()')
    canonical = between(base / 'GitHubActionIdentity.kt', '    val prListDefaults =', '    fun bind(')
    collaboration = '\n'.join(line(base / 'GitHubCollaboration.kt', marker) for marker in ['val prActions =', 'val issueActions ='])
    issues = between(base / 'GitHubIssueManagement.kt', '    val nativeActions =', '    val writes =')
    qualifier = line(base / 'GitHubInspection.kt', 'val issueSearchQualifier =')
    (sources / 'NativeDeclarations.kt').write_text(header + family + '\ninternal object GitHubActionIdentity {\n' + canonical + '\n}\ninternal object GitHubCollaboration {\n' + collaboration + '\n}\ninternal object GitHubIssueManagement {\n' + issues + '\n}\ninternal object GitHubInspection {\n' + qualifier + '\n}\n')
    facade = base.parent / 'agent/tool/GitHubOperationTool.kt'
    declarations = between(facade, '        val names =', '        fun immutableRead(') + between(facade, '        fun nativeArguments(', '        fun taskTools(')
    (sources / 'GitHubOperationTool.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' + declarations + '\n}\n')
    (sources / 'IntentBridge.kt').write_text(header + '''fun main() {
    generateSequence(::readlnOrNull).forEach { println(GitHubTaskIntent.compile(Json.parseToJsonElement(it).jsonPrimitive.content)) }
}
''')
    (sources / 'IntentHostTests.kt').write_text(header + '''internal object IntentHostTests {
    @JvmStatic fun main(args: Array<String>) {
        val outcomes = linkedMapOf<org.junit.runner.Description, String>()
        val core = org.junit.runner.JUnitCore()
        core.addListener(object : org.junit.runner.notification.RunListener() {
            override fun testStarted(description: org.junit.runner.Description) { outcomes[description] = "STARTED" }
            override fun testFailure(failure: org.junit.runner.notification.Failure) {
                outcomes[failure.description] = "FAILED"
                System.err.println(failure.trace)
            }
            override fun testAssumptionFailure(failure: org.junit.runner.notification.Failure) { outcomes[failure.description] = "SKIPPED" }
            override fun testIgnored(description: org.junit.runner.Description) {
                outcomes[description] = "SKIPPED"
                println("INTENT_TEST\\t${description.className}\\t${description.methodName}\\tSKIPPED")
            }
            override fun testFinished(description: org.junit.runner.Description) {
                val status = if (outcomes[description] == "STARTED") "PASSED" else outcomes[description]
                outcomes[description] = requireNotNull(status)
                println("INTENT_TEST\\t${description.className}\\t${description.methodName}\\t$status")
            }
        })
        val result = core.run(GitHubTaskIntentTest::class.java, GitHubIntentAdmissionTest::class.java)
        println("Tests run: ${result.runCount}, Failures: ${result.failureCount}, Ignored: ${result.ignoreCount}")
        kotlin.system.exitProcess(if (result.wasSuccessful() && outcomes.isNotEmpty() && outcomes.values.all { it == "PASSED" }) 0 else 1)
    }
}
''')
    receipt = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'The owner and declaration hashes identify the tested working tree; source_revision is its base.',
               'runner_sha256': runner_before,
               'whole_files': {str(path.relative_to(root)): source_digest(path) for path in source_inputs},
               'declaration_slices': [{'path': str(path.relative_to(root)), 'source_sha256': source_digest(path), 'declaration_sha256': hashlib.sha256(code.encode()).hexdigest()} for path, code in slices],
               'source_inputs_before': {str(path.relative_to(root)): source_digest(path) for path in snapshots},
               'generated_sources': {path.name: digest(path) for path in sources.glob('*.kt')},
               'dependencies': {path.name: digest(path) for path in jars}}
    compiled = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(output / 'tests.jar'), *map(str, whole), *map(str, sorted(sources.glob('*.kt')))], capture_output=True, text=True)
    (output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    tested = None
    parity = []
    receipt['bridge_exit'] = None
    if compiled.returncode == 0:
        runtime = ['java', '-Xmx256m', '-cp', str(output / 'tests.jar') + ':' + cp]
        tested = subprocess.run(runtime + ['dev.chungjungsoo.gptmobile.data.github.IntentHostTests'], capture_output=True, text=True)
        try:
            bridged = subprocess.run(runtime + ['dev.chungjungsoo.gptmobile.data.github.IntentBridgeKt'], input=''.join(json.dumps(case) + '\n' for case in CASES), capture_output=True, text=True, timeout=60)
        except subprocess.TimeoutExpired:
            bridged = subprocess.CompletedProcess(runtime, 124, '', 'Intent bridge exceeded its 60-second bound.\n')
        receipt['bridge_exit'] = bridged.returncode
        sys.path.insert(0, str(root / 'gateway'))
        from v14.engineering_intent import compile_intent
        rows = bridged.stdout.splitlines()
        receipt['bridge_output_lines'] = len(rows)
        receipt['bridge_stdout_sha256'] = hashlib.sha256(bridged.stdout.encode()).hexdigest()
        for index, case in enumerate(CASES):
            try:
                actual = json.loads(rows[index]) if index < len(rows) else None
            except json.JSONDecodeError:
                actual = None
            expected = compile_intent(case)
            parity.append({'case': index + 1, 'request_sha256': hashlib.sha256(case.encode()).hexdigest(), 'passed': actual == expected})
            if actual != expected:
                (output / f'parity-failure-{index + 1}.json').write_text(json.dumps({'request': case, 'kotlin': actual, 'python': expected}, indent=2, ensure_ascii=False))
        (output / 'parity.log').write_text(json.dumps(parity, indent=2) + '\n' + bridged.stderr)
    else:
        (output / 'parity.log').write_text('NOT_RUN: Kotlin compilation failed.\n')
    receipt['cross_language_cases'] = parity
    receipt['junit_exit'] = tested.returncode if tested else None
    logs = tested.stdout + tested.stderr if tested else compiled.stdout + compiled.stderr
    (output / 'junit.log').write_text(logs)
    receipt['executed_tests'] = [dict(zip(('class', 'method', 'status'), row.split('\t')[1:])) for row in logs.splitlines() if row.startswith('INTENT_TEST\t')]
    receipt['runner_sha256_after'] = digest(runner)
    receipt['source_revision_after'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    receipt['source_inputs_after'] = {str(path.relative_to(root)): digest(path) for path in snapshots}
    receipt['generated_sources_after'] = {path.name: digest(path) for path in sources.glob('*.kt')}
    receipt['dependencies_after'] = {path.name: digest(path) for path in jars}
    receipt['inputs_unchanged'] = (receipt['runner_sha256'] == receipt['runner_sha256_after'] and
                                   receipt['source_revision'] == receipt['source_revision_after'] and
                                   receipt['source_inputs_before'] == receipt['source_inputs_after'] and
                                   receipt['generated_sources'] == receipt['generated_sources_after'] and
                                   receipt['dependencies'] == receipt['dependencies_after'])
    passed = (compiled.returncode == 0 and tested is not None and tested.returncode == 0 and
              receipt['bridge_exit'] == 0 and receipt.get('bridge_output_lines') == len(CASES) and
              len(parity) == len(CASES) and all(row['passed'] for row in parity) and
              bool(receipt['executed_tests']) and all(row['status'] == 'PASSED' for row in receipt['executed_tests']) and
              receipt['inputs_unchanged'])
    receipt['status'] = 'PASSED' if passed else 'FAILED'
    receipt['logs'] = {name: digest(output / name) for name in ['compile.log', 'junit.log', 'parity.log']}
    with receipt_path.open('x') as destination:
        destination.write(json.dumps(receipt, indent=2) + '\n')
    print(logs)
    print(f'Cross-language equality: {sum(row["passed"] for row in parity)}/{len(parity)}')
    print('Receipt: ' + receipt['status'])
    return 0 if passed else 1


if __name__ == '__main__':
    raise SystemExit(main())
