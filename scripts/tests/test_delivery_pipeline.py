import binascii
import hashlib
from functools import partial
import io
import json
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import tempfile
import textwrap
import unittest
from unittest.mock import Mock, patch
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import android_pipeline as pipeline
import artifact_manifest as artifacts
import build_metrics
import check_android_compile_memory as compile_memory
import prepare_release as release
import visual_regression as visual
import workflow_service_levels as service


def write_png(path, color, width=1, filter_mode=0):
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', binascii.crc32(kind + data) & 0xffffffff)
    path.write_bytes(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, 1, 8, 6, 0, 0, 0)) +
                     chunk(b'IDAT', zlib.compress(bytes([filter_mode]) + bytes(color) * width)) + chunk(b'IEND', b''))


class AndroidCompileMemoryTest(unittest.TestCase):
    def files(self, available_mib=12_000, swap_mib=0):
        mib = compile_memory.MIB
        return {
            '/proc/meminfo': f'MemTotal: {16_384 * 1024} kB\nMemFree: {16_000 * 1024} kB\nMemAvailable: {available_mib * 1024} kB\nSwapTotal: {swap_mib * 1024} kB\nSwapFree: {swap_mib * 1024} kB',
            '/proc/self/cgroup': '0::/actions/job',
            '/proc/self/mountinfo': '31 24 0:25 / /sys/fs/cgroup rw - cgroup2 cgroup rw',
            '/sys/fs/cgroup/cgroup.controllers': 'memory cpu',
            '/sys/fs/cgroup/memory.current': str(500 * mib),
            '/sys/fs/cgroup/actions/memory.max': 'max',
            '/sys/fs/cgroup/actions/memory.current': str(400 * mib),
            '/sys/fs/cgroup/actions/job/memory.max': 'max',
            '/sys/fs/cgroup/actions/job/memory.current': str(300 * mib),
        }

    def test_exact_fixed_budget_uses_available_ram_and_accepts_unlimited_root(self):
        self.assertEqual(8960 * 1024 * 1024, compile_memory.REQUIRED_BYTES)
        result = compile_memory.observe(self.files(available_mib=8960).get)
        self.assertEqual('SUFFICIENT', result['status'])
        self.assertEqual(8960 * 1024 * 1024, result['availableBytes'])
        self.assertEqual(['UNLIMITED', 'UNLIMITED', 'UNLIMITED_ROOT'], [row['state'] for row in result['cgroups']])

    def test_swap_and_memfree_cannot_rescue_insufficient_available_ram(self):
        result = compile_memory.observe(self.files(available_mib=8959, swap_mib=64_000).get)
        self.assertEqual('INSUFFICIENT', result['status'])
        self.assertEqual(8959 * 1024 * 1024, result['availableBytes'])
        self.assertEqual(64_000 * 1024 * 1024, result['ram']['SwapFree'])
        self.assertFalse(result['swapCountsAsHeadroom'])

    def test_finite_leaf_requires_budget_after_existing_usage(self):
        files = self.files()
        files['/sys/fs/cgroup/actions/job/memory.max'] = str(10_000 * compile_memory.MIB)
        for usage, expected in ((1040, 'SUFFICIENT'), (1041, 'INSUFFICIENT'), (10_001, 'INSUFFICIENT')):
            with self.subTest(usage_mib=usage):
                files['/sys/fs/cgroup/actions/job/memory.current'] = str(usage * compile_memory.MIB)
                result = compile_memory.observe(files.get)
                self.assertEqual(expected, result['status'])
                self.assertEqual(max(0, 10_000 - usage) * compile_memory.MIB, result['availableBytes'])

    def test_finite_parent_constrains_unlimited_and_unaccounted_children(self):
        files = self.files()
        files['/sys/fs/cgroup/actions/memory.max'] = str(9000 * compile_memory.MIB)
        files['/sys/fs/cgroup/actions/memory.current'] = str(100 * compile_memory.MIB)
        for inherited in (False, True):
            with self.subTest(inherited=inherited):
                if inherited:
                    files.pop('/sys/fs/cgroup/actions/job/memory.max')
                    files['/sys/fs/cgroup/actions/cgroup.subtree_control'] = 'cpu'
                result = compile_memory.observe(files.get)
                self.assertEqual('INSUFFICIENT', result['status'])
                self.assertEqual(8900 * compile_memory.MIB, result['availableBytes'])

    def test_unknown_memory_or_unreadable_cgroup_cannot_pass(self):
        for missing in ('/proc/meminfo', '/proc/self/cgroup', '/proc/self/mountinfo', '/sys/fs/cgroup/actions/job/memory.current'):
            with self.subTest(missing=missing):
                files = self.files()
                files.pop(missing)
                self.assertEqual('UNKNOWN', compile_memory.observe(files.get)['status'])
        files = self.files()
        def unreadable(path):
            if path.endswith('/memory.max'):
                raise PermissionError('private-runner-label-must-not-be-printed')
            return files.get(path)
        result = compile_memory.observe(unreadable)
        self.assertEqual('UNKNOWN', result['status'])
        self.assertNotIn('private-runner-label', json.dumps(result))

    def test_missing_enabled_limit_and_hidden_ancestry_remain_unknown(self):
        files = self.files()
        files.pop('/sys/fs/cgroup/actions/job/memory.max')
        files['/sys/fs/cgroup/actions/cgroup.subtree_control'] = 'cpu memory'
        self.assertEqual('UNKNOWN', compile_memory.observe(files.get)['status'])
        files = self.files()
        files['/proc/self/mountinfo'] = '31 24 0:25 /actions /sys/fs/cgroup rw - cgroup2 cgroup rw'
        self.assertEqual('UNKNOWN', compile_memory.observe(files.get)['status'])

    def test_malformed_limits_and_excessive_ancestry_are_bounded_unknowns(self):
        for limit in ('-1', 'unknown', '9' * 100):
            with self.subTest(limit=limit[:12]):
                files = self.files()
                files['/sys/fs/cgroup/actions/job/memory.max'] = limit
                self.assertEqual('UNKNOWN', compile_memory.observe(files.get)['status'])
        files = self.files()
        files['/proc/self/cgroup'] = '0::/' + '/'.join(['nested'] * 40)
        result = compile_memory.observe(files.get)
        self.assertEqual('UNKNOWN', result['status'])
        self.assertLess(len(json.dumps(result)), 1000)


class AndroidCompileAdmissionTest(unittest.TestCase):
    captured_available = 8_161_484_800

    def files(self, available):
        files = AndroidCompileMemoryTest().files(swap_mib=64_000)
        files['/proc/meminfo'] = re.sub(r'MemAvailable: \d+ kB', f'MemAvailable: {available // 1024} kB', files['/proc/meminfo'])
        return files

    def test_opt_in_handoff_reobserves_the_actual_shortfall_without_lowering_budget(self):
        clock, sleeps, receipts = [0], [], []
        def sleep(seconds):
            sleeps.append(seconds)
            clock[0] += seconds
        def observe():
            available = self.captured_available if clock[0] < 1 else compile_memory.REQUIRED_BYTES
            return compile_memory.observe(self.files(available).get)
        self.assertTrue(compile_memory.admit(30, observe, lambda: clock[0], sleep, receipts.append))
        self.assertEqual([1], sleeps)
        self.assertEqual(['INSUFFICIENT', 'SUFFICIENT'], [row['status'] for row in receipts])
        self.assertEqual(['WAITING', 'READY'], [row['admission']['state'] for row in receipts])
        self.assertEqual([self.captured_available, compile_memory.REQUIRED_BYTES], [row['availableBytes'] for row in receipts])
        for row in receipts:
            self.assertEqual(8960 * compile_memory.MIB, row['requiredBytes'])
            self.assertFalse(row['swapCountsAsHeadroom'])
            self.assertEqual(30_000, row['admission']['waitLimitMs'])

    def test_default_remains_one_observation_and_never_waits(self):
        receipt = compile_memory.observe(self.files(self.captured_available).get)
        emitted, sleep = [], Mock()
        self.assertFalse(compile_memory.admit(observer=lambda: receipt, sleep=sleep, emit=emitted.append))
        self.assertEqual([receipt], emitted)
        self.assertNotIn('admission', emitted[0])
        sleep.assert_not_called()

    def test_unknown_observation_fails_immediately_even_after_a_known_shortfall(self):
        for unknown_first in (False, True):
            with self.subTest(unknown_first=unknown_first):
                clock, receipts, sleeps = [0], [], []
                def sleep(seconds):
                    sleeps.append(seconds)
                    clock[0] += seconds
                def observe():
                    files = self.files(self.captured_available)
                    if unknown_first or clock[0] >= 1:
                        files.pop('/proc/meminfo')
                    return compile_memory.observe(files.get)
                self.assertFalse(compile_memory.admit(30, observe, lambda: clock[0], sleep, receipts.append))
                self.assertEqual([] if unknown_first else [1], sleeps)
                self.assertEqual('UNKNOWN', receipts[-1]['admission']['state'])
                self.assertEqual(1 if unknown_first else 2, len(receipts))

    def test_wait_and_observation_count_remain_bounded_when_memory_does_not_recover(self):
        for advances in (False, True):
            with self.subTest(clock_advances=advances):
                clock, receipts, sleeps = [0], [], []
                def sleep(seconds):
                    sleeps.append(seconds)
                    if advances:
                        clock[0] += seconds
                observe = lambda: compile_memory.observe(self.files(self.captured_available).get)
                self.assertFalse(compile_memory.admit(30, observe, lambda: clock[0], sleep, receipts.append))
                self.assertEqual(31, len(receipts))
                self.assertEqual(30, sum(sleeps))
                self.assertEqual('EXPIRED', receipts[-1]['admission']['state'])
                self.assertTrue(all(row['status'] == 'INSUFFICIENT' for row in receipts))

    def test_headroom_arriving_after_the_deadline_cannot_admit_compilation(self):
        clock, receipts = [0], []
        def sleep(_):
            clock[0] = 31
        def observe():
            return compile_memory.observe(self.files(self.captured_available if clock[0] == 0 else compile_memory.REQUIRED_BYTES).get)
        self.assertFalse(compile_memory.admit(30, observe, lambda: clock[0], sleep, receipts.append))
        self.assertEqual('SUFFICIENT', receipts[-1]['status'])
        self.assertEqual('EXPIRED', receipts[-1]['admission']['state'])

    def test_admission_wait_cannot_be_unbounded(self):
        for wait in (-1, 31, 1.5, True):
            with self.subTest(wait=wait), self.assertRaises(ValueError):
                compile_memory.admit(wait, observer=Mock(side_effect=AssertionError('No observation before valid admission bounds')))

    def test_large_production_requires_its_own_headroom_without_counting_swap(self):
        required = 11008 * compile_memory.MIB
        self.assertEqual(required, compile_memory.LARGE_REQUIRED_BYTES)
        receipt = compile_memory.observe(self.files(required - 1024).get, large_production=True)
        self.assertEqual('INSUFFICIENT', receipt['status'])
        self.assertEqual(8192, receipt['heapMiB'])
        self.assertFalse(receipt['swapCountsAsHeadroom'])
        self.assertEqual('SUFFICIENT', compile_memory.observe(self.files(required).get, large_production=True)['status'])
        self.assertEqual('SUFFICIENT', compile_memory.observe(self.files(15_371_534_336).get, large_production=True)['status'])

    def test_large_production_cli_requires_verified_headroom_for_the_larger_heap(self):
        required = 11008 * compile_memory.MIB
        for available, expected in ((required - 1024, 'INSUFFICIENT'), (required, 'SUFFICIENT')):
            with self.subTest(available=available):
                read = self.files(available).get
                # Supply observations only. The real CLI must select the right heap and refusal message.
                with patch.object(compile_memory, 'observe', partial(compile_memory.observe, read)), \
                        patch('sys.stdout', new_callable=io.StringIO) as output, \
                        patch('sys.stderr', new_callable=io.StringIO) as errors:
                    code = compile_memory.main(['--large-production'])
                receipt = json.loads(output.getvalue())
                self.assertEqual(8192, receipt['heapMiB'])
                self.assertEqual(required, receipt['requiredBytes'])
                self.assertFalse(receipt['swapCountsAsHeadroom'])
                self.assertEqual(expected, receipt['status'])
                self.assertEqual(0 if expected == 'SUFFICIENT' else 1, code)
                if code:
                    self.assertIn('11008 MiB', errors.getvalue())

    def test_benchmark_compiler_requires_its_own_admission_after_kapt(self):
        for available, accepted in ((11_007, False), (11_008, True)):
            with self.subTest(available=available), tempfile.TemporaryDirectory() as folder:
                output = Path(folder) / 'compile.json'
                files = self.files(available * compile_memory.MIB)
                run = Mock(return_value=subprocess.CompletedProcess([], 0))
                clock = [0]

                def advance(seconds):
                    clock[0] += seconds

                with patch.object(compile_memory, 'observe', partial(compile_memory.observe, files.get)), \
                        patch.object(pipeline.time, 'monotonic', side_effect=lambda: clock[0]), \
                        patch.object(pipeline.time, 'sleep', side_effect=advance):
                    result = pipeline.execute('legacy', 'benchmark', 'compile', output, run)
                self.assertEqual(0 if accepted else 1, result)
                self.assertEqual(3 if accepted else 2, run.call_count)
                self.assertEqual(0 if accepted else 30, clock[0])
                kapt = json.loads((output.parent / 'compile-kapt-memory.json').read_text())
                self.assertEqual(6144, kapt['heapMiB'])
                self.assertEqual('SUFFICIENT', kapt['status'])
                receipt = json.loads((output.parent / 'compile-memory.json').read_text())
                self.assertEqual(8192, receipt['heapMiB'])
                self.assertEqual(11_008 * compile_memory.MIB, receipt['requiredBytes'])
                self.assertEqual('READY' if accepted else 'EXPIRED', receipt['admission']['state'])
                self.assertFalse(receipt['swapCountsAsHeadroom'])

    def test_compiler_handoff_workflows_dispatch_once_only_after_the_guard_reports_ready(self):
        root = Path(__file__).resolve().parents[2]
        candidates = (
            ('native-memory-smoke.yml', 'Compile native test app sources in a fresh process', 'native-smoke-production-memory.log', self.captured_available),
            ('pr-validation.yml', 'Compile unit-test production sources', 'unit-production-memory.log', 8_760_926_208),
            ('ui-review-apk.yml', 'Compile review application', 'review-production-memory.log', 8_039_464_960),
            ('ui-review-apk.yml', 'Compile benchmark app', 'review-benchmark-production-memory.log', 8_039_464_960),
            # Exercise the same measured shortfall at each equivalent downstream
            # compiler boundary; it is not a per-workflow resource measurement.
            ('audit-workspace.yml', 'Compile production sources in a separate process', 'audit-production-memory.log', self.captured_available),
            ('build-apk.yml', 'Compile application sources', 'build-apk-production-memory.log', self.captured_available),
            ('codeql.yml', 'Compile production sources for CodeQL', 'codeql-production-memory.log', self.captured_available),
            ('geniex-preview.yml', 'Compile isolated preview production sources', 'build/geniex-validation/production-memory.log', self.captured_available),
            ('github-build-downloads.yml', 'Compile APK catalog application sources in a fresh process', 'github-build-downloads-production-memory.log', self.captured_available),
            ('github-build-downloads.yml', 'Compile APK catalog unit tests in a fresh process', 'github-build-downloads-test-memory.log', self.captured_available),
            ('marketplace-contracts.yml', 'Compile production sources in a separate process', 'marketplace-production-memory.log', self.captured_available),
            ('pr-validation.yml', 'Compile production sources before lint in a separate process', 'lint-production-memory.log', self.captured_available),
            ('release-0950-acceptance.yml', 'Compile device regression production sources in a fresh process', 'acceptance-production-memory.log', self.captured_available),
            ('release-build.yml', 'Compile release validation production sources in a separate process', 'release-validation-production-memory.log', self.captured_available),
            ('release-build.yml', 'Compile release sources in a separate process', 'release-production-memory.log', self.captured_available),
        )
        for filename, title, memory_log, captured_available in candidates:
            workflow = (root / '.github/workflows' / filename).read_text()
            steps = re.split(r'(?m)^ {4,6}- ', workflow)
            step, = [row for row in steps if re.search(r'(?m)^\s*name: ' + re.escape(title) + r'$', row)]
            command = textwrap.dedent(re.split(r'(?m)^\s+run: \|\n', step, maxsplit=1)[1])
            self.assertIn('check_android_compile_memory.py --wait-seconds 30', command)
            codeql = filename == 'codeql.yml'
            large = codeql or any(f':app:compile{variant}Kotlin ' in command for variant in ('Debug', 'Benchmark', 'NativeSmoke', 'Release'))
            required_bytes = compile_memory.LARGE_REQUIRED_BYTES if large else compile_memory.REQUIRED_BYTES
            self.assertEqual(large and not codeql, '--large-production' in command)
            self.assertEqual(['8192' if large else '6144'], re.findall(r'-Xmx(\d+)m', command))
            self.assertEqual(codeql, '--codeql-production' in command)
            for generation in (row for row in steps if re.search(r':app:kapt\w+Kotlin\b', row)):
                self.assertNotIn('check_android_compile_memory.py --wait-seconds', generation)
            for outcome, expected_count, compiler_exit in (('recovered', 2, 0), ('insufficient', 31, 0), ('finite_insufficient', 31, 0), ('unknown', 1, 0), ('recovered', 2, 7)):
                with self.subTest(workflow=filename, step=title, outcome=outcome, compiler_exit=compiler_exit), tempfile.TemporaryDirectory() as directory:
                    workspace = Path(directory)
                    guard = workspace / 'guard.py'
                    guard.write_text(textwrap.dedent(f'''\
                        import sys
                        sys.path.insert(0, {str(root / 'scripts')!r})
                        import check_android_compile_memory as memory
                        clock = [0]
                        insufficient = {self.files(captured_available)!r}
                        sufficient = {self.files(required_bytes)!r}
                        read_memory = memory.observe
                        def observe(**profile):
                            files = sufficient if {outcome!r} == 'recovered' and clock[0] >= 1 else dict(insufficient)
                            if {outcome!r} == 'finite_insufficient':
                                files = dict(sufficient)
                                files['/sys/fs/cgroup/actions/job/memory.max'] = str({captured_available})
                                files['/sys/fs/cgroup/actions/job/memory.current'] = '0'
                            if {outcome!r} == 'unknown':
                                files.pop('/proc/meminfo')
                            return read_memory(files.get, **profile)
                        memory.observe = observe
                        def sleep(seconds):
                            clock[0] += seconds
                        raise SystemExit(memory.main(sys.argv[1:], now=lambda: clock[0], sleep=sleep))
                    '''))
                    compiler = workspace / 'compiler.py'
                    compiler.write_text("from pathlib import Path\nwith Path('compiler-dispatch').open('a') as stream:\n    stream.write('once\\n')\n" + f'raise SystemExit({compiler_exit})\n')
                    run = command.replace('python3 scripts/check_android_compile_memory.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(guard))}')
                    run = run.replace('python3 scripts/gradle_retry.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(compiler))}')
                    run = run.replace('python3 scripts/build_metrics.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(root / "scripts/build_metrics.py"))}')
                    # Preserve the workflow's own pipefail rather than silently
                    # fixing broken pipeline handling in the test invocation.
                    result = subprocess.run(['bash', '-e', '-c', run], cwd=workspace, capture_output=True, text=True, timeout=10)
                    self.assertEqual(compiler_exit if outcome == 'recovered' else 1, result.returncode, result.stdout + result.stderr)
                    dispatch = workspace / 'compiler-dispatch'
                    self.assertEqual(outcome == 'recovered', dispatch.exists())
                    if dispatch.exists():
                        self.assertEqual(['once'], dispatch.read_text().splitlines())
                    receipts = [json.loads(row) for row in (workspace / memory_log).read_text().splitlines()]
                    self.assertEqual(expected_count, len(receipts))
                    self.assertEqual('READY' if outcome == 'recovered' else 'UNKNOWN' if outcome == 'unknown' else 'EXPIRED', receipts[-1]['admission']['state'])
                    for receipt in receipts:
                        self.assertEqual(required_bytes, receipt['requiredBytes'])
                        self.assertFalse(receipt['swapCountsAsHeadroom'])
                        self.assertEqual(30_000, receipt['admission']['waitLimitMs'])
                    if outcome == 'recovered':
                        self.assertEqual(['WAITING', 'READY'], [row['admission']['state'] for row in receipts])
                    elif outcome != 'unknown':
                        self.assertTrue(all(row['status'] == 'INSUFFICIENT' for row in receipts))

    def test_apk_download_unit_compilation_refusal_blocks_both_fresh_processes(self):
        root = Path(__file__).resolve().parents[2]
        workflow = (root / '.github/workflows/github-build-downloads.yml').read_text()
        steps = re.split(r'(?m)^      - ', workflow)
        compile_step = next(row for row in steps if row.startswith('name: Compile APK catalog unit tests in a fresh process\n'))
        test_step = next(row for row in steps if row.startswith('name: Run APK catalog and download tests\n'))
        for step in (compile_step, test_step):
            self.assertIn('        shell: bash\n', step)
        command = '\n'.join(textwrap.dedent(step.split('        run: |\n', 1)[1]) for step in (compile_step, test_step))
        for outcome, compiler_exit in (('sufficient', 0), ('insufficient', 0), ('unknown', 0), ('sufficient', 7)):
            with self.subTest(outcome=outcome, compiler_exit=compiler_exit), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)
                guard = workspace / 'guard.py'
                files = self.files(compile_memory.REQUIRED_BYTES if outcome == 'sufficient' else compile_memory.REQUIRED_BYTES - 1024)
                if outcome == 'unknown':
                    files.pop('/proc/self/cgroup')
                guard.write_text(textwrap.dedent(f'''\
                    import sys
                    sys.path.insert(0, {str(root / 'scripts')!r})
                    import check_android_compile_memory as memory
                    files = {files!r}
                    clock = [0]
                    def sleep(seconds):
                        clock[0] += seconds
                    raise SystemExit(memory.main(sys.argv[1:], observer=lambda: memory.observe(files.get), now=lambda: clock[0], sleep=sleep))
                '''))
                gradle = workspace / 'gradlew'
                gradle.write_text(f'#!{sys.executable}\n' + textwrap.dedent(f'''\
                    import json, os, sys
                    from pathlib import Path
                    with Path('gradle-calls.jsonl').open('a') as stream:
                        stream.write(json.dumps({{'pid': os.getpid(), 'arguments': sys.argv[1:]}}) + '\\n')
                    raise SystemExit({compiler_exit} if ':app:compileDebugUnitTestKotlin' in sys.argv else 0)
                '''))
                gradle.chmod(0o755)
                run = command.replace('python3 scripts/check_android_compile_memory.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(guard))}')
                run = run.replace('python3 scripts/gradle_retry.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(root / "scripts/gradle_retry.py"))}')
                # The workflow body must preserve pipeline failure itself; do not
                # add pipefail here and accidentally repair a broken command.
                result = subprocess.run(['bash', '-e', '-c', run], cwd=workspace,
                                        env=dict(os.environ, RUNNER_TEMP=directory), capture_output=True, text=True, timeout=10)
                expected_exit = compiler_exit if outcome == 'sufficient' else 1
                self.assertEqual(expected_exit, result.returncode, result.stdout + result.stderr)
                receipts = [json.loads(row) for row in (workspace / 'github-build-downloads-test-memory.log').read_text().splitlines()]
                self.assertEqual(31 if outcome == 'insufficient' else 1, len(receipts))
                receipt = receipts[-1]
                self.assertEqual(outcome.upper(), receipt['status'])
                self.assertEqual('READY' if outcome == 'sufficient' else 'UNKNOWN' if outcome == 'unknown' else 'EXPIRED', receipt['admission']['state'])
                self.assertEqual(8960 * compile_memory.MIB, receipt['requiredBytes'])
                self.assertFalse(receipt['swapCountsAsHeadroom'])
                journal = workspace / 'gradle-calls.jsonl'
                calls = [json.loads(line) for line in journal.read_text().splitlines()] if journal.exists() else []
                self.assertEqual(0 if outcome != 'sufficient' else 1 if compiler_exit else 2, len(calls))
                if calls:
                    self.assertEqual([':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'], calls[0]['arguments'][:2])
                if len(calls) == 2:
                    self.assertNotEqual(calls[0]['pid'], calls[1]['pid'])
                    self.assertEqual(':app:testDebugUnitTest', calls[1]['arguments'][0])
                    for call, heap in zip(calls, (6144, 4096)):
                        self.assertIn('--no-daemon', call['arguments'])
                        self.assertIn('--max-workers=1', call['arguments'])
                        jvm = next(argument for argument in call['arguments'] if argument.startswith('-Dorg.gradle.jvmargs='))
                        self.assertEqual([str(heap)], re.findall(r'-Xmx(\d+)m', jvm))


class PipelineTest(unittest.TestCase):
    def assert_android_compile_stages(self, filename, stages, job_timeout, device_abi=False, heap_by_stage=None):
        root = Path(__file__).resolve().parents[2]
        workflow = (root / '.github/workflows' / filename).read_text()
        steps = re.split(r'(?m)^      - ', workflow.split('    steps:\n', 1)[1])[1:]
        tasks = {task for stage in stages for task in stage}
        heap_by_stage = heap_by_stage or [4096] * len(stages)
        self.assertEqual(len(stages), len(heap_by_stage))
        matched = []
        for index, step in enumerate(steps):
            if '        run:' not in step:
                continue
            command = step.split('        run:', 1)[1]
            present = {task for task in tasks if re.search(r'(?<![\w:])(?::app:)?' + re.escape(task) + r'(?!\w)', command)}
            if not present:
                continue
            matched.append((index, present, step))
            for flag in ('--no-daemon', '--max-workers=1'):
                self.assertIn(flag, command)
            self.assertEqual([str(heap_by_stage[len(matched) - 1])], re.findall(r'-Xmx(\d+)m', command))
            self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', command))
            self.assertNotRegex(command, r'(?<!\S)-x(?:\s|=)')
            self.assertNotIn('--continue', command)
            self.assertNotIn('continue-on-error:', step)
            self.assertNotIn('|| true', command)
            if device_abi:
                self.assertIn('-Pandroid.injected.build.abi=x86_64', command)
        # Each task group must run in its own process, after its prerequisites;
        # a monolithic compile pulls generation heaps into the same invocation.
        self.assertEqual([set(stage) for stage in stages], [present for _, present, _ in matched])
        for _, _, step in matched[:-1]:
            timeout = re.search(r'(?m)^        timeout-minutes: (\d+)$', step)
            self.assertIsNotNone(timeout)
            self.assertGreater(int(timeout[1]), 0)
            self.assertLessEqual(int(timeout[1]), 25)
        self.assertIn(f'    timeout-minutes: {job_timeout}', workflow)
        properties = (root / 'gradle.properties').read_text()
        self.assertIn('kotlin.compiler.execution.strategy=in-process', properties)
        self.assertIn('ksp.run.in.process=true', properties)
        return workflow, steps, matched[-1][0]

    def test_acceptance_build_separates_both_variants_generation_and_compilation(self):
        workflow, steps, package_index = self.assert_android_compile_stages(
            'release-0950-acceptance.yml',
            [('kspDebugKotlin',), ('kaptDebugKotlin',),
             ('compileDebugKotlin', 'compileDebugJavaWithJavac'),
             ('kspDebugAndroidTestKotlin',),
             ('kaptGenerateStubsDebugAndroidTestKotlin', 'kaptDebugAndroidTestKotlin'),
             ('compileDebugAndroidTestKotlin', 'compileDebugAndroidTestJavaWithJavac'),
             ('assembleDebug', 'assembleDebugAndroidTest')],
            job_timeout=60, device_abi=True, heap_by_stage=[4096, 6144, 8192, 4096, 4096, 4096, 4096],
        )
        self.assertIn('timeout-minutes: 25', steps[package_index])
        kapt = next(step for step in steps if step.startswith('name: Generate device regression KAPT sources\n'))
        self.assertLess(kapt.index('scripts/check_android_compile_memory.py'), kapt.index('scripts/gradle_retry.py'))
        self.assertIn('tee acceptance-kapt-memory.log', kapt)
        self.assertIn('-Xlog:gc:file=${RUNNER_TEMP}/acceptance-kapt-gc.log:time,level,tags:filecount=2,filesize=8M', kapt)
        self.assertIn('acceptance-kapt-gc.log*', workflow)
        self.assertIn('acceptance-*.log', workflow)
        verification = next(i for i, step in enumerate(steps) if 'scripts/select_android_test_apk.py' in step)
        emulator = next(i for i, step in enumerate(steps) if 'uses: ./build/emulator-action-upstream' in step)
        self.assertLess(package_index, verification)
        self.assertLess(verification, emulator)
        self.assertIn('api: 34', workflow)
        self.assertIn('api: 36', workflow)
        self.assertIn('bash scripts/run_release0950_acceptance.sh', steps[emulator])

    def test_every_enlarged_unit_compiler_has_a_matching_fresh_memory_gate(self):
        root = Path(__file__).resolve().parents[2]
        for name in ('audit-workspace.yml', 'marketplace-contracts.yml', 'pr-validation.yml', 'release-build.yml', 'geniex-preview.yml'):
            with self.subTest(workflow=name):
                steps = re.split(r'(?m)^      - ', (root / '.github/workflows' / name).read_text())
                unit = next(step for step in steps if ':app:compileDebugUnitTestKotlin' in step)
                self.assertLess(unit.index('scripts/check_android_unit_compile_memory.py'), unit.index('scripts/gradle_retry.py'))
                self.assertIn('set -o pipefail', unit)
                self.assertEqual(['6144'], re.findall(r'-Xmx(\d+)m', unit))
                self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', unit))
                for bypass in ('continue-on-error:', '|| true', '--continue', ' -x '):
                    self.assertNotIn(bypass, unit)

    def test_proven_compile_oom_phases_keep_a_fixed_cap_and_observed_headroom(self):
        root = Path(__file__).resolve().parents[2]
        for filename, name, prefix in (
            ('release-0950-acceptance.yml', 'Compile device regression production sources in a fresh process', 'acceptance'),
            ('audit-workspace.yml', 'Compile production sources in a separate process', 'audit'),
        ):
            with self.subTest(workflow=filename):
                workflow = (root / '.github/workflows' / filename).read_text()
                steps = re.split(r'(?m)^      - ', workflow)
                step = next(step for step in steps if step.startswith('name: ' + name + '\n'))
                self.assertIn('timeout-minutes: 20', step)
                self.assertIn('set -o pipefail', step)
                self.assertLess(step.index('scripts/check_android_compile_memory.py'), step.index('scripts/gradle_retry.py'))
                self.assertEqual(['8192'], re.findall(r'-Xmx(\d+)m', step))
                self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', step))
                for flag in ('--timeout-seconds 1140', '--no-daemon', '--max-workers=1', ':app:compileDebugKotlin', ':app:compileDebugJavaWithJavac'):
                    self.assertIn(flag, step)
                for bypass in ('continue-on-error:', '|| true', '--continue', ' -x '):
                    self.assertNotIn(bypass, step)
                self.assertIn(f'tee {prefix}-production-memory.log', step)
                self.assertIn(f'-Xlog:gc:file=${{RUNNER_TEMP}}/{prefix}-production-gc.log:time,level,tags:filecount=2,filesize=8M', step)
                uploads = [candidate for candidate in steps if 'actions/upload-artifact@' in candidate and 'if: always()' in candidate]
                self.assertTrue(any(f'{prefix}-production-gc.log*' in candidate for candidate in uploads))
                self.assertTrue(any(f'{prefix}-production-memory.log' in candidate or f'{prefix}-*.log' in candidate for candidate in uploads))
        audit = (root / '.github/workflows/audit-workspace.yml').read_text()
        self.assertEqual(['6144', '8192', '6144', '4096', '6144'], re.findall(r'-Xmx(\d+)m', audit))
        for required in ('timeout-minutes: 265', ':app:compileDebugUnitTestKotlin', ':app:testDebugUnitTest', ':app:assembleDebug', ':app:lintDebug'):
            self.assertIn(required, audit)

    def test_distribution_apk_build_preserves_native_and_size_gates_after_staged_compilation(self):
        _, steps, package_index = self.assert_android_compile_stages(
            'build-apk.yml',
            [('kspDebugKotlin',), ('kaptDebugKotlin',),
             ('compileDebugKotlin', 'compileDebugJavaWithJavac'), ('assembleDebug',)],
            job_timeout=90, heap_by_stage=[4096, 6144, 8192, 4096],
        )
        provenance = next(i for i, step in enumerate(steps) if 'python3 scripts/check_qnn_provenance.py' in step)
        generation = next(i for i, step in enumerate(steps) if ':app:kspDebugKotlin' in step)
        native = next(i for i, step in enumerate(steps) if 'scripts/check_local_runtime_apk.py' in step)
        size = next(i for i, step in enumerate(steps) if 'scripts/check_apk_size.py' in step)
        self.assertLess(provenance, generation)
        self.assertLess(generation, package_index)
        self.assertLess(package_index, native)
        self.assertLess(native, size)

    def test_native_smoke_releases_generation_heaps_without_bypassing_device_gates(self):
        workflow, steps, shrink_index = self.assert_android_compile_stages(
            'native-memory-smoke.yml',
            [('kspNativeSmokeKotlin',), ('kaptNativeSmokeKotlin',),
             ('compileNativeSmokeKotlin', 'compileNativeSmokeJavaWithJavac'),
             ('minifyNativeSmokeWithR8',)],
            job_timeout=100, heap_by_stage=[4096, 6144, 8192, 4096],
        )
        self.assertIn("apk_artifact_id: ${{ steps.share_apks.outputs.artifact-id }}", workflow)
        self.assertIn("needs.smoke.result == 'success' || needs.smoke.outputs.apk_artifact_id != ''", workflow)
        self.assertIn("id: share_apks", next(step for step in steps if "name: minified-native-smoke-apks" in step and "actions/upload-artifact@" in step))
        for step in steps:
            if 'scripts/gradle_retry.py' in step:
                self.assertIn('-PnativeMemorySmoke=true', step)
                self.assertNotIn('continue-on-error:', step)
                self.assertNotIn('|| true', step)
                self.assertNotRegex(step, r'(?<!\S)-x(?:\s|=)')
        lint = next(i for i, step in enumerate(steps) if ':app:lintVitalNativeSmoke ' in step)
        self.assertIn('-Xmx6144m', steps[lint])
        package = next(i for i, step in enumerate(steps) if ':app:assembleNativeSmoke ' in step)
        test_package = next(i for i, step in enumerate(steps) if ':app:assembleNativeSmokeAndroidTest ' in step)
        native = next(i for i, step in enumerate(steps) if 'scripts/check_local_runtime_apk.py' in step)
        emulator = next(i for i, step in enumerate(steps) if 'ReactiveCircus/android-emulator-runner@' in step)
        evidence = next(i for i, step in enumerate(steps) if 'name: minified-native-memory-evidence' in step)
        self.assertEqual(
            sorted([shrink_index, lint, package, test_package, native, emulator, evidence]),
            [shrink_index, lint, package, test_package, native, emulator, evidence],
        )
        for index in (package, test_package):
            self.assertIn('ForkJoinPool.common.parallelism=1', steps[index])
        self.assertIn('scripts/check_no_telemetry.py', steps[native])
        self.assertIn('api-level: 36', steps[emulator])
        self.assertIn('arch: x86_64', steps[emulator])
        self.assertIn('bash scripts/run_native_memory_smoke.sh', steps[emulator])
        self.assertIn('if: always()', steps[evidence])
        self.assertIn('app/build/native-memory-smoke/', steps[evidence])

    def test_apk_download_contracts_release_generation_heaps_before_selected_tests(self):
        _, steps, test_index = self.assert_android_compile_stages(
            'github-build-downloads.yml',
            [('kspDebugKotlin',), ('kaptDebugKotlin',),
             ('compileDebugKotlin', 'compileDebugJavaWithJavac'),
             ('compileDebugUnitTestKotlin', 'compileDebugUnitTestJavaWithJavac'), ('testDebugUnitTest',)],
            job_timeout=40, heap_by_stage=[4096, 6144, 8192, 6144, 4096],
        )
        annotations = next(step for step in steps if ':app:kaptDebugKotlin' in step)
        self.assertIn('set -o pipefail', annotations)
        self.assertLess(annotations.index('scripts/check_android_compile_memory.py'),
                        annotations.index(':app:kaptDebugKotlin'))
        classes = [
            'dev.chungjungsoo.gptmobile.data.github.GitHubBuildCatalogTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubApkFilesTest',
        ]
        self.assertEqual(classes, re.findall(r"--tests '([^']+)'", steps[test_index]))
        self.assertIn('timeout-minutes: 30', steps[test_index])
        provisioning = next(i for i, step in enumerate(steps) if 'scripts/provision_memory_model.py' in step)
        generation = next(i for i, step in enumerate(steps) if ':app:kspDebugKotlin' in step)
        evidence = next(i for i, step in enumerate(steps) if 'name: github-build-downloads-test-report-' in step)
        self.assertLess(provisioning, generation)
        self.assertLess(test_index, evidence)
        self.assertIn('if: always()', steps[evidence])
        self.assertIn('retention-days: 14', steps[evidence])
        for name in classes:
            self.assertIn(f'app/build/test-results/testDebugUnitTest/TEST-{name}.xml', steps[evidence])
        self.assertIn('app/build/reports/tests/testDebugUnitTest/', steps[evidence])
        for retained in ('github-build-downloads-test-memory.log', 'github-build-downloads-unit-compile-gc.log*',
                         'github-build-downloads-tests-gc.log*'):
            self.assertIn(retained, steps[evidence])

    def test_preview_and_signed_release_kapt_keep_guarded_isolated_heap(self):
        root = Path(__file__).resolve().parents[2] / '.github/workflows'
        for filename, name, task, prefix, memory_log, seconds in (
            ('geniex-preview.yml', 'Process isolated preview annotations in a separate process',
             'kaptDebugKotlin', 'geniex-annotation', 'build/geniex-validation/annotation-memory.log', 540),
            ('native-memory-smoke.yml', 'Generate native test app annotations in a fresh process',
             'kaptNativeSmokeKotlin', 'native-smoke-kapt', 'native-smoke-kapt-memory.log', 1200),
            ('release-build.yml', 'Generate debug KAPT sources',
             'kaptDebugKotlin', 'release-validation-kapt', 'release-validation-kapt-memory.log', 1200),
            ('release-build.yml', 'Generate release KAPT sources',
             'kaptReleaseKotlin', 'release-kapt', 'release-kapt-memory.log', 1200),
        ):
            with self.subTest(workflow=filename, task=task):
                workflow = (root / filename).read_text()
                steps = re.split(r'(?m)^      - ', workflow)
                step = next(candidate for candidate in steps if candidate.startswith('name: ' + name + '\n'))
                self.assertIn('set -o pipefail', step)
                self.assertLess(step.index('scripts/check_android_compile_memory.py'),
                                step.index('scripts/gradle_retry.py'))
                self.assertEqual(['6144'], re.findall(r'-Xmx(\d+)m', step))
                self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', step))
                self.assertEqual([':app:' + task], re.findall(r':app:[A-Za-z]+', step))
                for flag in ('--no-daemon', '--max-workers=1', f'--timeout-seconds {seconds}'):
                    self.assertIn(flag, step)
                for bypass in ('continue-on-error:', '|| true', '--continue', ' -x '):
                    self.assertNotIn(bypass, step)
                self.assertIn(f'tee {memory_log}', step)
                self.assertIn(f'-Xlog:gc:file=${{RUNNER_TEMP}}/{prefix}-gc.log:time,level,tags:filecount=2,filesize=8M', step)
                uploads = [candidate for candidate in steps if 'actions/upload-artifact@' in candidate and 'if: always()' in candidate]
                self.assertTrue(any(f'{prefix}-gc.log*' in candidate for candidate in uploads))

    def test_codeql_traces_ksp_kapt_and_compilation_with_independent_heaps(self):
        workflow = (Path(__file__).resolve().parents[2] / '.github/workflows/codeql.yml').read_text()
        steps = workflow.split("    - if: matrix.build-mode == 'manual'")
        ksp = next(step for step in steps if ':app:clean :app:kspDebugKotlin' in step)
        kapt = next(step for step in steps if ':app:kaptDebugKotlin' in step)
        compiler = next(step for step in steps if ':app:compileDebugKotlin' in step)
        self.assertLess(workflow.index(ksp), workflow.index(kapt))
        self.assertLess(workflow.index(kapt), workflow.index(compiler))
        self.assertIn('-Xmx4096m', ksp)
        self.assertNotIn(':app:kapt', ksp)
        self.assertNotIn(':app:ksp', kapt)
        self.assertNotIn('--rerun-tasks', kapt)
        self.assertIn(':app:kaptDebugKotlin --rerun', kapt)
        self.assertIn('-Xmx6144m', kapt)
        self.assertIn('-Xmx8192m', compiler)
        self.assertNotIn('--codeql-production', kapt)
        self.assertIn('--codeql-production', compiler)
        for step in (kapt, compiler):
            self.assertLess(step.index('check_android_compile_memory.py'), step.index('gradle_retry.py'))
            self.assertIn('--no-build-cache', step)
            self.assertIn('--max-workers=1', step)
        self.assertIn('codeql-kapt-gc.log*', workflow)

    def test_complete_preview_and_release_unit_suites_have_time_to_report(self):
        workflows = Path(__file__).resolve().parents[2] / '.github/workflows'
        candidates = [('geniex-preview.yml', 'Run isolated preview unit tests'),
                      ('release-build.yml', 'Run release validation unit tests')]
        for name, title in candidates:
            with self.subTest(workflow=name):
                steps = re.split(r'(?m)^      - ', (workflows / name).read_text())
                step, = [s for s in steps if s.startswith('name: ' + title + '\n')]
                limit = int(re.search(r'timeout-minutes: (\d+)', step).group(1))
                guard = int(re.search(r'--timeout-seconds (\d+) --', step).group(1))
                self.assertEqual(55, limit)
                self.assertEqual(limit * 60 - 120, guard)
                self.assertIn(':app:testDebugUnitTest', step)
                self.assertNotIn('--tests', step)
                self.assertNotIn('continue-on-error', step)

    def test_geniex_packaging_has_bounded_parallelism_and_stall_evidence(self):
        workflow = (Path(__file__).resolve().parents[2] / '.github/workflows/geniex-preview.yml').read_text()
        debug = workflow.split('- name: Build isolated preview APK', 1)[1].split('- name: Validate release shrinker', 1)[0]
        self.assertIn(':app:validateSigningDebug', workflow.split('- name: Build isolated preview APK', 1)[0])
        self.assertIn('ForkJoinPool.common.parallelism=2', debug)
        self.assertLess(debug.index('-PgeniexSeparateSigning=true'), debug.index('scripts/sign_preview_apks.py'))
        self.assertIn('app/build/outputs/apk/debug --apksigner', debug)
        self.assertEqual(2, workflow.count('--keystore "$ANDROID_USER_HOME/debug.keystore"'))
        package = workflow.split('- name: Package the minified GenieX APK in a fresh process', 1)[1]
        package = package.split('- name: Audit minified GenieX native stack', 1)[0]
        self.assertIn('timeout-minutes: 90', package)
        self.assertIn('ForkJoinPool.common.parallelism=2', package)
        self.assertNotIn('ForkJoinPool.common.parallelism=1', package)
        self.assertIn('sleep 900', package)
        self.assertIn('jcmd "$pid" GC.heap_info', package)
        self.assertIn('jcmd "$pid" Thread.print -l', package)
        self.assertIn('-PgeniexSeparateSigning=true', package)
        self.assertIn('scripts/sign_preview_apks.py', package)
        self.assertLess(package.index('-PgeniexSeparateSigning=true'), package.index('scripts/sign_preview_apks.py'))

    def test_geniex_minified_stages_reuse_unsigned_r8_and_finish_lint_before_packaging(self):
        root = Path(__file__).resolve().parents[2]
        workflow = (root / '.github/workflows/geniex-preview.yml').read_text()
        steps = re.split(r'(?m)^      - ', workflow.split('    steps:\n', 1)[1])[1:]
        stages = [
            ('Validate release shrinker for the GenieX runtime', ':app:minifyNativeSmokeWithR8', 4096),
            ('Run GenieX release lint before packaging', ':app:lintVitalNativeSmoke', 4096),
            ('Package the minified GenieX APK in a fresh process', ':app:assembleNativeSmoke', 6144),
        ]
        positions = []
        for name, task, heap in stages:
            matches = [(i, step) for i, step in enumerate(steps) if step.startswith('name: ' + name + '\n')]
            self.assertEqual(1, len(matches))
            index, step = matches[0]
            positions.append(index)
            commands = [line for line in step.splitlines() if 'python3 scripts/build_metrics.py ' in line and 'scripts/gradle_retry.py ' in line]
            self.assertEqual(1, len(commands))
            command = commands[0]
            self.assertEqual([task], re.findall(r':app:[A-Za-z0-9]+', command))
            for flag in ('-PgeniexRuntime=true', '-PnativeMemorySmoke=true', '-PgeniexSeparateSigning=true', '--no-daemon', '--max-workers=1'):
                self.assertEqual(1, command.count(flag))
            self.assertEqual([str(heap)], re.findall(r'-Xmx(\d+)m', command))
            self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', command))
            self.assertIn('set -o pipefail', step)
            self.assertNotIn('continue-on-error:', step)
            for bypass in (' -x ', '--continue', '|| true'):
                self.assertNotIn(bypass, command)
        self.assertEqual(sorted(positions), positions)
        lint = steps[positions[1]]
        self.assertIn('timeout-minutes: 25', lint)
        self.assertIn('--timeout-seconds 1380', lint)
        self.assertIn('--output build/geniex-validation/native-lint-metrics.json', lint)
        self.assertIn('tee build/geniex-validation/native-lint.log', lint)
        package = steps[positions[2]]
        self.assertIn('timeout-minutes: 90', package)
        self.assertIn('--timeout-seconds 5160', package)
        self.assertIn('ForkJoinPool.common.parallelism=2', package)
        self.assertIn('    timeout-minutes: 210', workflow)
        compile_index = next(i for i, step in enumerate(steps) if step.startswith('name: Compile minified GenieX production sources\n'))
        self.assertLess(compile_index, positions[0])
        self.assertIn('--runtime geniex --variant nativeSmoke --phase compile', steps[compile_index])
        for phase in ('ksp', 'kapt', 'compile'):
            command = pipeline.command_for('geniex', 'nativeSmoke', phase)
            self.assertIn('-PgeniexRuntime=true', command)
            self.assertIn('-PnativeMemorySmoke=true', command)
            self.assertNotIn(':app:assembleNativeSmoke', command)
        sign_index = next(i for i, step in enumerate(steps) if step.startswith('name: Sign and verify minified GenieX preview APKs\n'))
        audit_index = next(i for i, step in enumerate(steps) if step.startswith('name: Audit minified GenieX native stack\n'))
        self.assertLess(positions[2], sign_index)
        self.assertLess(sign_index, audit_index)
        diagnostics = next(step for step in steps if step.startswith('name: Save GenieX validation diagnostics\n'))
        self.assertIn('if: always()', diagnostics)
        self.assertIn('build/geniex-validation/', diagnostics)

    def test_incomplete_build_artifacts_do_not_mask_the_original_command_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            apk = root / 'app/build/outputs/apk/debug/incomplete.apk'
            apk.parent.mkdir(parents=True)
            apk.write_bytes(b'partial output')
            output = root / 'metrics.json'
            result = subprocess.run([sys.executable, str(Path(build_metrics.__file__).resolve()), '--label', 'failure',
                                     '--output', str(output), '--', sys.executable, '-c', 'raise SystemExit(7)'], cwd=root,
                                    capture_output=True, text=True)
            self.assertEqual(7, result.returncode)
            self.assertEqual(7, json.loads(output.read_text())['exit_code'])
            self.assertEqual('UNREADABLE_OR_INCOMPLETE', json.loads(output.read_text())['apk_errors'][0]['status'])

    def test_variant_runtime_matrix_and_command_injection_are_bounded(self):
        for runtime in ('legacy', 'geniex'):
            for variant in ('release', 'nativeSmoke'):
                shrink = pipeline.command_for(runtime, variant, 'shrink')
                package = pipeline.command_for(runtime, variant, 'package')
                self.assertIn('--max-workers=1', shrink)
                self.assertTrue(any('ForkJoinPool.common.parallelism=2' in arg for arg in package))
                self.assertIn(f'-PgeniexRuntime={str(runtime == "geniex").lower()}', shrink)
                self.assertTrue(any('minify' in arg for arg in shrink))
        for args in [('legacy', 'debug', 'shrink'), ('legacy', 'debug', 'lint'), ('evil;touch file', 'debug', 'debug'), ('legacy', 'debug', 'bundle')]:
            with self.assertRaises(ValueError):
                pipeline.command_for(*args)

    def test_delivery_mode_reaches_every_phase_of_one_release_build(self):
        # A property missing from one phase makes Gradle recompile inside the next JVM.
        for delivery, final, expected in (('modular', 'package', ['-PmodularStaging=true', '-PenableAbiSplits=false']),
                                          ('play', 'bundle', ['-PplayFeatureDelivery=true'])):
            for phase in ('ksp', 'kapt', 'compile', 'shrink', final):
                command = pipeline.command_for('legacy', 'release', phase, delivery=delivery)
                self.assertEqual(expected, [arg for arg in command if arg in expected], phase)
            with tempfile.TemporaryDirectory() as directory:
                runs = []
                with patch.object(pipeline.compile_memory, 'admit', return_value=True):
                    code = pipeline.execute('legacy', 'release', 'compile', Path(directory) / 'compile.json',
                                            lambda command: runs.append(command) or Mock(returncode=0), delivery=delivery)
                self.assertEqual(0, code)
                self.assertEqual(3, len(runs))
                self.assertTrue(all(set(expected) <= set(command) for command in runs))
        self.assertFalse(any('modularStaging' in arg or 'playFeatureDelivery' in arg for arg in pipeline.command_for('legacy', 'release', 'compile')))
        for args, delivery in ((('legacy', 'debug', 'compile'), 'modular'), (('geniex', 'release', 'compile'), 'play'),
                               (('legacy', 'release', 'bundle'), 'modular'), (('legacy', 'release', 'package'), 'play'),
                               (('legacy', 'release', 'compile'), 'unknown')):
            with self.assertRaises(ValueError):
                pipeline.command_for(*args, delivery=delivery)

    def test_failure_and_interruption_checkpoint_do_not_claim_completion(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'state.json'
            run = Mock(return_value=subprocess.CompletedProcess([], 7))
            self.assertEqual(7, pipeline.execute('legacy', 'debug', 'debug', output, run))
            self.assertEqual('FAILED', json.loads(output.read_text())['status'])
            with self.assertRaises(KeyboardInterrupt):
                pipeline.execute('legacy', 'debug', 'debug', output, Mock(side_effect=KeyboardInterrupt))
            self.assertEqual('INTERRUPTED', json.loads(output.read_text())['status'])
            self.assertFalse(json.loads(output.read_text())['remote_state_changed'])

    def test_release_packaging_waits_for_separate_lint_process(self):
        for variant in ('release', 'nativeSmoke'):
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'package.json'
                run = Mock(return_value=subprocess.CompletedProcess([], 0))
                # Only lint needs the larger heap here. Packaging finds its result up to date.
                with patch.object(compile_memory, 'admit', return_value=True) as admit:
                    self.assertEqual(0, pipeline.execute('legacy', variant, 'package', output, run))
                self.assertEqual(1, admit.call_count)
                self.assertEqual(2, run.call_count)
                lint, package = [call.args[0] for call in run.call_args_list]
                suffix = variant[0].upper() + variant[1:]
                self.assertIn(f':app:lintVital{suffix}', lint)
                self.assertNotIn(f':app:assemble{suffix}', lint)
                self.assertIn(f':app:assemble{suffix}', package)
                for command in (lint, package):
                    self.assertIn('--no-daemon', command)
                    self.assertIn('--max-workers=1', command)
                    self.assertNotIn('-x', command)
                self.assertEqual('COMPLETED', json.loads(output.read_text())['status'])
                self.assertEqual('COMPLETED', json.loads(output.with_name('package-lint.json').read_text())['status'])

    def test_benchmark_packaging_uses_admitted_heap_after_isolated_lint(self):
        for variant in ('benchmark', 'benchmarkOptimized'):
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'package.json'
                order = []

                def run(command):
                    order.append('lint' if any('lintVital' in arg for arg in command) else 'package')
                    return subprocess.CompletedProcess([], 0)

                def admit(wait_seconds, **kwargs):
                    order.append('admission')
                    self.assertEqual(30, wait_seconds)
                    kwargs['emit']({'status': 'SUFFICIENT', 'heapMiB': 6144})
                    return True

                with patch.object(compile_memory, 'admit', side_effect=admit):
                    self.assertEqual(0, pipeline.execute('legacy', variant, 'package', output, run))
                self.assertEqual(['admission', 'lint', 'admission', 'package'], order)
                for phase in ('lint', 'package'):
                    plan = pipeline.command_for('legacy', variant, phase, output)
                    jvm = next(arg for arg in plan if arg.startswith('-Dorg.gradle.jvmargs='))
                    self.assertIn('-Xmx6144m', jvm)
                    self.assertIn('-Xlog:gc:file=', jvm)
                checkpoint = json.loads(output.read_text())
                self.assertEqual('COMPLETED', checkpoint['status'])
                self.assertEqual('SUFFICIENT', json.loads(Path(checkpoint['memory_preflight']).read_text())['status'])

    def test_benchmark_packaging_refuses_insufficient_or_unknown_headroom(self):
        for status in ('INSUFFICIENT', 'UNKNOWN'):
            with self.subTest(status=status), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'package.json'
                run = Mock(return_value=subprocess.CompletedProcess([], 0))

                def refuse(wait_seconds, **kwargs):
                    kwargs['emit']({'status': status, 'heapMiB': 6144})
                    return False

                # Without headroom, neither the lint analysis nor the packaging process starts.
                with patch.object(compile_memory, 'admit', side_effect=refuse):
                    self.assertEqual(1, pipeline.execute('legacy', 'benchmark', 'package', output, run))
                run.assert_not_called()
                checkpoint = json.loads(output.read_text())
                self.assertEqual('lint', checkpoint['failed_phase'])
                self.assertEqual('memory_preflight', json.loads(Path(checkpoint['lint_checkpoint']).read_text())['failed_phase'])

                lint_admitted = iter((True, False))

                def refuse_package(wait_seconds, **kwargs):
                    admitted = next(lint_admitted)
                    kwargs['emit']({'status': 'SUFFICIENT' if admitted else status, 'heapMiB': 6144})
                    return admitted

                with patch.object(compile_memory, 'admit', side_effect=refuse_package):
                    self.assertEqual(1, pipeline.execute('legacy', 'benchmark', 'package', output, run))
                self.assertEqual(1, run.call_count)
                self.assertIn(':app:lintVitalBenchmark', run.call_args.args[0])
                checkpoint = json.loads(output.read_text())
                self.assertEqual('FAILED', checkpoint['status'])
                self.assertEqual('memory_preflight', checkpoint['failed_phase'])
                self.assertEqual(status, json.loads(Path(checkpoint['memory_preflight']).read_text())['status'])

    def test_failed_release_lint_prevents_packaging(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'package.json'
            run = Mock(return_value=subprocess.CompletedProcess([], 23))
            with patch.object(compile_memory, 'admit', return_value=True):
                self.assertEqual(23, pipeline.execute('legacy', 'release', 'package', output, run))
            self.assertEqual(1, run.call_count)
            self.assertIn(':app:lintVitalRelease', run.call_args.args[0])
            checkpoint = json.loads(output.read_text())
            self.assertEqual('FAILED', checkpoint['status'])
            self.assertEqual('lint', checkpoint['failed_phase'])
            self.assertEqual(23, checkpoint['exit_code'])


class VisualRegressionTest(unittest.TestCase):
    def test_pixel_diff_dimensions_and_integrity(self):
        with tempfile.TemporaryDirectory() as directory:
            a, b = Path(directory) / 'a.png', Path(directory) / 'b.png'
            write_png(a, [2, 4, 8, 255])
            write_png(b, [2, 4, 9, 255])
            self.assertEqual(1, visual.compare(a, b)['changed_pixels'])
            self.assertEqual(0, visual.compare(a, b, 1)['changed_pixels'])
            write_png(b, [2, 4, 9, 255], width=2)
            self.assertEqual('DIMENSION_MISMATCH', visual.compare(a, b)['status'])
            b.write_bytes(b.read_bytes()[:-3])
            with self.assertRaises(ValueError):
                visual.png(b)

    def test_every_png_predictor_is_decoded(self):
        with tempfile.TemporaryDirectory() as directory:
            for mode in range(5):
                path = Path(directory) / f'{mode}.png'
                # At the first pixel, left/up/corner are zero for every filter.
                write_png(path, [2, 4, 8, 255], filter_mode=mode)
                self.assertEqual(bytearray([2, 4, 8, 255]), visual.png(path)[2])

    def test_missing_unreviewed_changed_or_extra_images_cannot_qualify(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            candidates = root / 'current'
            candidates.mkdir()
            manifest = root / 'manifest.json'
            self.assertEqual('NOT_QUALIFIED', visual.assess(candidates, manifest)['status'])
            write_png(root / 'ui.png', [1, 2, 3, 255])
            write_png(candidates / 'ui.png', [1, 2, 3, 255])
            data = {'schema_version': 1, 'commit_sha': 'a' * 40, 'reviewed_by': 'fixture reviewer', 'renderer': 'native-sdk34',
                    'images': {'ui.png': hashlib.sha256((root / 'ui.png').read_bytes()).hexdigest()}}
            manifest.write_text(json.dumps(data))
            self.assertEqual('PASS', visual.assess(candidates, manifest)['status'])
            write_png(candidates / 'new.png', [1, 2, 3, 255])
            self.assertEqual('FAIL', visual.assess(candidates, manifest)['status'])
            data['images']['ui.png'] = '0' * 64
            manifest.write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                visual.assess(candidates, manifest)


class ReleaseAndArtifactTest(unittest.TestCase):
    def test_version_bump_is_forward_and_does_not_reuse_android_code(self):
        source = 'versionCode = 122\nversionName = "0.9.64.0"\n'
        changed, code = release.bump(source, '0.9.65.0')
        self.assertEqual(123, code)
        self.assertIn('versionName = "0.9.65.0"', changed)
        with self.assertRaises(ValueError):
            release.bump(source, '0.9.64.0')
        with self.assertRaises(ValueError):
            release.bump(source, '1.0; command')
        reverted = 'versionCode = 100\nversionName = "0.9.40.0"\n'
        self.assertEqual(123, release.bump(reverted, '0.9.65.0', source)[1])

    def test_index_streams_actual_digests_and_semantic_search(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'candidate.apk').write_bytes(b'actual artifact bytes')
            (root / 'artifact-index.json').write_text('exclude self')
            result = artifacts.build(root, 'geniex', 'a' * 40, '0.9.65.0')
            self.assertEqual(1, len(result['artifacts']))
            self.assertEqual(hashlib.sha256(b'actual artifact bytes').hexdigest(), result['artifacts'][0]['sha256'])
            self.assertEqual(result['artifacts'], artifacts.search(result, 'GenieX'))
            self.assertEqual([], artifacts.search(result, 'missing'))

    def test_geniex_artifacts_are_verified_and_tampering_or_missing_variants_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'debug').mkdir()
            (root / 'nativeSmoke').mkdir()
            (root / 'debug/app.apk').write_bytes(b'debug')
            (root / 'nativeSmoke/app.apk').write_bytes(b'cold packaging')
            manifest = artifacts.build(root, 'geniex', 'a' * 40, '0.9.65.0')
            required = ['debug/*.apk', 'nativeSmoke/*.apk']
            self.assertEqual('VERIFIED', artifacts.verify(root, manifest, 'geniex', 'a' * 40, required)['status'])
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'legacy', 'a' * 40, required)
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'geniex', 'b' * 40, required)
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'geniex', 'a' * 40, required, '0.9.64.0')
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'geniex', 'a' * 40, ['release/*.apk'])
            (root / 'debug/app.apk').write_bytes(b'tampered')
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'geniex', 'a' * 40, required)

    def test_artifact_verification_rejects_paths_outside_the_root(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'app.apk').write_bytes(b'candidate')
            manifest = artifacts.build(root, 'geniex', 'a' * 40, '1')
            manifest['artifacts'][0]['path'] = '../app.apk'
            with self.assertRaises(ValueError):
                artifacts.verify(root, manifest, 'geniex', 'a' * 40)


class ServiceLevelsTest(unittest.TestCase):
    objectives = {'schema_version': 1, 'default': {'minimum_samples': 20, 'success_rate': .95, 'p95_seconds': 600}}

    def test_skips_cancellations_pending_and_small_samples_do_not_invent_success(self):
        runs = [{'id': 1, 'status': 'completed', 'conclusion': 'cancelled', 'name': 'build'},
                {'id': 2, 'status': 'in_progress', 'name': 'build'},
                {'id': 3, 'status': 'completed', 'conclusion': 'skipped', 'name': 'build'}]
        report = service.evaluate(runs, self.objectives, 1000)
        row = report['workflows'][0]
        self.assertIsNone(row['success_rate'])
        self.assertEqual('INSUFFICIENT_SAMPLES', row['availability'])
        self.assertEqual(1, report['capacity']['active'])

    def test_real_failure_trends_and_latency_quantile(self):
        rows = [{'id': n, 'name': 'build', 'workflow_id': 1, 'status': 'completed', 'run_attempt': 2 if n == 20 else 1,
                 'conclusion': 'success' if n <= 15 else 'failure', 'run_started_at': '2026-10-30T01:00:00Z',
                 'updated_at': '2026-10-30T01:01:00Z'} for n in range(1, 21)]
        result = service.evaluate(rows, self.objectives)['workflows'][0]
        self.assertEqual(.75, result['success_rate'])
        self.assertEqual('MISSED', result['availability'])
        self.assertEqual(60, result['p95_success_seconds'])
        self.assertEqual('INSUFFICIENT_SAMPLES', result['latency'])
        self.assertEqual('DEGRADING', result['trend'])
        self.assertEqual(1, result['retried_run_count'])


if __name__ == '__main__':
    unittest.main()
