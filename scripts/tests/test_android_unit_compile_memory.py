from contextlib import redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import textwrap
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_android_compile_memory as production_memory
import check_android_unit_compile_memory as unit_memory


class AndroidUnitCompileMemoryTest(unittest.TestCase):
    def files(self, available_mib=12_000, swap_mib=0):
        mib = 1024 * 1024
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

    def command(self, reader):
        stdout, stderr = io.StringIO(), io.StringIO()
        observe = unit_memory.observe
        # Substitute only host resource reads; the CLI, adapter and production
        # observation/parser all execute against the supplied proc/cgroup data.
        with patch.object(unit_memory, 'observe', side_effect=lambda: observe(reader)) as observed:
            with redirect_stdout(stdout), redirect_stderr(stderr):
                code = unit_memory.main([])
        self.assertEqual(1, observed.call_count)
        self.assertEqual(1, len(stdout.getvalue().splitlines()))
        return code, json.loads(stdout.getvalue()), stderr.getvalue()

    def test_exact_unit_budget_passes_without_changing_production_policy_or_observations(self):
        files = self.files(available_mib=8960)
        before = production_memory.observe(files.get)
        result = unit_memory.observe(files.get)
        self.assertEqual('SUFFICIENT', before['status'])
        self.assertEqual('SUFFICIENT', result['status'])
        self.assertEqual((6144, 768, 2048), (result['heapMiB'], result['metaspaceMiB'], result['reserveMiB']))
        self.assertEqual(9_395_240_960, result['requiredBytes'])
        self.assertEqual(result['requiredBytes'], result['availableBytes'])
        for key in ('ram', 'cgroups', 'availableBytes', 'swapCountsAsHeadroom'):
            self.assertEqual(before[key], result[key])
        self.assertEqual(before, production_memory.observe(files.get))
        self.assertEqual((6144, 768, 2048), (before['heapMiB'], before['metaspaceMiB'], before['reserveMiB']))
        self.assertEqual(8960 * 1024 * 1024, production_memory.REQUIRED_BYTES)

    def test_one_byte_short_of_finite_headroom_fails_even_with_swap(self):
        files = self.files(swap_mib=64_000)
        files['/sys/fs/cgroup/actions/job/memory.max'] = str(9_395_240_960 - 1)
        files['/sys/fs/cgroup/actions/job/memory.current'] = '0'
        result = unit_memory.observe(files.get)
        self.assertEqual('INSUFFICIENT', result['status'])
        self.assertEqual(9_395_240_960 - 1, result['availableBytes'])
        self.assertFalse(result['swapCountsAsHeadroom'])

    def test_previous_unit_headroom_does_not_admit_the_measured_compiler_budget(self):
        files = self.files(available_mib=7168)
        self.assertEqual('INSUFFICIENT', production_memory.observe(files.get)['status'])
        self.assertEqual('INSUFFICIENT', unit_memory.observe(files.get)['status'])

    def test_finite_ancestor_limits_unlimited_and_inheriting_children(self):
        files = self.files()
        files['/sys/fs/cgroup/actions/memory.max'] = str(10_240 * 1024 * 1024)
        files['/sys/fs/cgroup/actions/memory.current'] = str(1280 * 1024 * 1024 + 1)
        for inherited in (False, True):
            with self.subTest(inherited=inherited):
                if inherited:
                    files.pop('/sys/fs/cgroup/actions/job/memory.max')
                    files['/sys/fs/cgroup/actions/cgroup.subtree_control'] = 'cpu'
                result = unit_memory.observe(files.get)
                self.assertEqual('INSUFFICIENT', result['status'])
                self.assertEqual(9_395_240_960 - 1, result['availableBytes'])

    def test_available_ram_cannot_be_replaced_by_free_ram_or_swap(self):
        result = unit_memory.observe(self.files(available_mib=8959, swap_mib=64_000).get)
        self.assertEqual('INSUFFICIENT', result['status'])
        self.assertEqual(8959 * 1024 * 1024, result['availableBytes'])
        self.assertEqual(64_000 * 1024 * 1024, result['ram']['SwapFree'])
        self.assertFalse(result['swapCountsAsHeadroom'])

    def test_missing_observations_cannot_be_promoted_to_sufficient(self):
        for missing in ('/proc/meminfo', '/proc/self/cgroup', '/proc/self/mountinfo',
                        '/sys/fs/cgroup/actions/job/memory.current'):
            with self.subTest(missing=missing):
                files = self.files()
                files.pop(missing)
                result = unit_memory.observe(files.get)
                self.assertEqual('UNKNOWN', result['status'])
                self.assertIsNone(result['availableBytes'])
                self.assertEqual(9_395_240_960, result['requiredBytes'])

    def test_hidden_or_unreadable_ancestry_fails_without_exposing_host_details(self):
        files = self.files()
        files['/proc/self/mountinfo'] = '31 24 0:25 /actions /sys/fs/cgroup rw - cgroup2 cgroup rw'
        self.assertEqual('UNKNOWN', unit_memory.observe(files.get)['status'])
        files = self.files()

        def unreadable(path):
            if path.endswith('/memory.max'):
                raise PermissionError('private-runner-canary')
            return files.get(path)

        code, receipt, error = self.command(unreadable)
        self.assertEqual(1, code)
        self.assertEqual('UNKNOWN', receipt['status'])
        self.assertNotIn('private-runner-canary', json.dumps(receipt) + error)
        self.assertNotIn('/actions', json.dumps(receipt) + error)

    def test_command_emits_one_fixed_receipt_and_only_admits_sufficient_headroom(self):
        for available, expected_status, expected_code in ((8960, 'SUFFICIENT', 0), (8959, 'INSUFFICIENT', 1), (7168, 'INSUFFICIENT', 1)):
            with self.subTest(available_mib=available):
                code, receipt, error = self.command(self.files(available_mib=available).get)
                self.assertEqual(expected_code, code)
                self.assertEqual(expected_status, receipt['status'])
                self.assertEqual((6144, 768, 2048), (receipt['heapMiB'], receipt['metaspaceMiB'], receipt['reserveMiB']))
                self.assertNotIn('admission', receipt)
                if expected_code:
                    self.assertIn('8960 MiB', error)
                    self.assertIn('No compilation or retry was started.', error)
                else:
                    self.assertEqual('', error)

    def test_bounded_admission_reobserves_the_measured_shortfall_but_stops_when_resources_become_unknown(self):
        for final_status, expected_code in (('SUFFICIENT', 0), ('UNKNOWN', 1)):
            with self.subTest(final_status=final_status):
                initial = self.files(available_mib=8959, swap_mib=64_000)
                # Canonical CI observed this RAM headroom immediately after the
                # successful production compiler exited; the budget stays fixed.
                initial['/proc/meminfo'] = initial['/proc/meminfo'].replace(
                    f'MemAvailable: {8959 * 1024} kB', f'MemAvailable: {8_804_282_368 // 1024} kB')
                final = self.files(available_mib=8960)
                if final_status == 'UNKNOWN':
                    final.pop('/proc/self/cgroup')
                snapshots = [initial, final]
                clock, observations = [0], []

                def observe():
                    self.assertLess(len(observations), len(snapshots))
                    files = snapshots[len(observations)]
                    observations.append(clock[0])
                    return unit_memory.observe(files.get)

                def sleep(seconds):
                    self.assertEqual(1, seconds)
                    clock[0] += seconds

                stdout, stderr = io.StringIO(), io.StringIO()
                with redirect_stdout(stdout), redirect_stderr(stderr):
                    code = unit_memory.main(['--wait-seconds', '30'], observer=observe, now=lambda: clock[0], sleep=sleep)
                self.assertEqual(expected_code, code)
                self.assertEqual([0, 1], observations)
                receipts = [json.loads(line) for line in stdout.getvalue().splitlines()]
                self.assertEqual(8_804_282_368, receipts[0]['availableBytes'])
                self.assertEqual(['INSUFFICIENT', final_status], [receipt['status'] for receipt in receipts])
                self.assertEqual(['WAITING', 'READY' if expected_code == 0 else 'UNKNOWN'],
                                 [receipt['admission']['state'] for receipt in receipts])
                for receipt in receipts:
                    self.assertEqual(9_395_240_960, receipt['requiredBytes'])
                    self.assertEqual(30_000, receipt['admission']['waitLimitMs'])
                    self.assertFalse(receipt['swapCountsAsHeadroom'])
                if expected_code:
                    self.assertIn('Isolated Debug unit compilation requires 8960 MiB', stderr.getvalue())
                    self.assertIn('No compilation or retry was started.', stderr.getvalue())
                else:
                    self.assertEqual('', stderr.getvalue())

    def test_cli_rejects_invalid_wait_bounds_before_observing_resources(self):
        for value in ('-1', '31', '1.5'):
            with self.subTest(wait_seconds=value), patch.object(unit_memory, 'observe') as observed:
                stdout, stderr = io.StringIO(), io.StringIO()
                with redirect_stdout(stdout), redirect_stderr(stderr), self.assertRaises(SystemExit) as failure:
                    unit_memory.main(['--wait-seconds', value])
                self.assertEqual(2, failure.exception.code)
                observed.assert_not_called()
                self.assertEqual('', stdout.getvalue())
                self.assertIn('--wait-seconds', stderr.getvalue())

    def test_isolated_unit_workflows_refuse_unverified_memory_before_dispatch_and_preserve_compiler_failure(self):
        root = Path(__file__).resolve().parents[2]
        candidates = (
            ('audit-workspace.yml', 'Compile unit tests in a separate process', 'audit-unit-memory.log'),
            ('marketplace-contracts.yml', 'Compile unit tests in a separate process', 'marketplace-unit-memory.log'),
            ('pr-validation.yml', 'Compile unit tests in a separate process', 'unit-test-memory.log'),
            ('release-build.yml', 'Compile release validation tests in a separate process', 'release-validation-unit-memory.log'),
            ('geniex-preview.yml', 'Compile isolated preview unit tests', 'build/geniex-validation/unit-memory.log'),
        )
        for filename, title, memory_log in candidates:
            workflow = (root / '.github/workflows' / filename).read_text()
            steps = re.split(r'(?m)^      - ', workflow)
            step, = [value for value in steps if value.startswith('name: ' + title + '\n')]
            self.assertIn('        shell: bash\n', step)
            command = textwrap.dedent(step.split('        run: |\n', 1)[1])
            self.assertIn('python3 scripts/check_android_unit_compile_memory.py --wait-seconds 30 | tee ', command)
            cases = (
                ('sufficient', 0, 1, 'SUFFICIENT', 'READY'),
                ('recovered', 0, 2, 'SUFFICIENT', 'READY'),
                ('insufficient', 0, 31, 'INSUFFICIENT', 'EXPIRED'),
                ('finite', 0, 31, 'INSUFFICIENT', 'EXPIRED'),
                ('unknown', 0, 1, 'UNKNOWN', 'UNKNOWN'),
                ('recovered', 7, 2, 'SUFFICIENT', 'READY'),
            )
            for outcome, compiler_exit, observation_count, final_status, final_state in cases:
                with self.subTest(workflow=filename, outcome=outcome, compiler_exit=compiler_exit), tempfile.TemporaryDirectory() as directory:
                    workspace = Path(directory)
                    files = self.files(available_mib=8960 if outcome == 'sufficient' else 8959, swap_mib=64_000)
                    if outcome == 'unknown':
                        files.pop('/proc/self/cgroup')
                    elif outcome == 'finite':
                        files = self.files(available_mib=12_000, swap_mib=64_000)
                        files['/sys/fs/cgroup/actions/job/memory.max'] = str(9_395_240_960 - 1)
                        files['/sys/fs/cgroup/actions/job/memory.current'] = '0'
                    guard = workspace / 'guard.py'
                    guard.write_text(textwrap.dedent(f'''\
                        import sys
                        sys.path.insert(0, {str(root / 'scripts')!r})
                        import check_android_unit_compile_memory as memory
                        files = {files!r}
                        recovered = {self.files(available_mib=8960)!r}
                        clock = [0]
                        def observe():
                            snapshot = recovered if {outcome!r} == 'recovered' and clock[0] >= 1 else files
                            return memory.observe(snapshot.get)
                        def sleep(seconds):
                            clock[0] += seconds
                        raise SystemExit(memory.main(sys.argv[1:], observer=observe, now=lambda: clock[0], sleep=sleep))
                    '''))
                    gradle = workspace / 'gradlew'
                    gradle.write_text(f'#!{sys.executable}\n' + textwrap.dedent(f'''\
                        import json, sys
                        from pathlib import Path
                        with Path('gradle-calls.jsonl').open('a') as stream:
                            stream.write(json.dumps(sys.argv[1:]) + '\\n')
                        raise SystemExit({compiler_exit})
                    '''))
                    gradle.chmod(0o755)
                    run = command.replace('python3 scripts/check_android_unit_compile_memory.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(guard))}')
                    for script in ('gradle_retry', 'build_metrics'):
                        run = run.replace(f'python3 scripts/{script}.py', f'{shlex.quote(sys.executable)} {shlex.quote(str(root / "scripts" / (script + ".py")))}')
                    # Use the workflow's own pipefail, the real observer/CLI,
                    # retry policy and metrics wrapper. Only host reads and the
                    # compiler executable and admission clock are substituted;
                    # no build is started and no real-time wait is needed.
                    result = subprocess.run(['bash', '-e', '-c', run], cwd=workspace,
                                            env=dict(os.environ, RUNNER_TEMP=directory), capture_output=True, text=True, timeout=10)
                    admitted = final_status == 'SUFFICIENT'
                    self.assertEqual(compiler_exit if admitted else 1, result.returncode, result.stdout + result.stderr)
                    self.assertTrue((workspace / memory_log).is_file(), 'The compiler step must retain its own admission receipt')
                    receipts = [json.loads(line) for line in (workspace / memory_log).read_text().splitlines()]
                    self.assertEqual(observation_count, len(receipts))
                    self.assertEqual(final_status, receipts[-1]['status'])
                    self.assertEqual(final_state, receipts[-1]['admission']['state'])
                    self.assertEqual((observation_count - 1) * 1000, receipts[-1]['admission']['elapsedMs'])
                    for index, receipt in enumerate(receipts, 1):
                        self.assertEqual((6144, 768, 2048), (receipt['heapMiB'], receipt['metaspaceMiB'], receipt['reserveMiB']))
                        self.assertEqual(9_395_240_960, receipt['requiredBytes'])
                        self.assertFalse(receipt['swapCountsAsHeadroom'])
                        self.assertEqual(30_000, receipt['admission']['waitLimitMs'])
                        self.assertEqual(index, receipt['admission']['observation'])
                    if final_state == 'EXPIRED':
                        self.assertEqual(['WAITING'] * 30, [receipt['admission']['state'] for receipt in receipts[:-1]])
                    if not admitted:
                        self.assertIn('Isolated Debug unit compilation requires 8960 MiB', result.stderr)
                        self.assertIn('No compilation or retry was started.', result.stderr)
                    journal = workspace / 'gradle-calls.jsonl'
                    calls = [json.loads(line) for line in journal.read_text().splitlines()] if journal.exists() else []
                    self.assertEqual(1 if admitted else 0, len(calls))
                    if calls:
                        arguments = calls[0]
                        for task in (':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'):
                            self.assertEqual(1, arguments.count(task))
                        self.assertIn('--no-daemon', arguments)
                        jvm, = [value for value in arguments if value.startswith('-Dorg.gradle.jvmargs=')]
                        self.assertEqual(['6144'], re.findall(r'-Xmx(\d+)m', jvm))
                        self.assertEqual(['768'], re.findall(r'-XX:MaxMetaspaceSize=(\d+)m', jvm))


if __name__ == '__main__':
    unittest.main()
