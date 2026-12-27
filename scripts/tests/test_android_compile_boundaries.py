import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import android_pipeline as pipeline


class IsolatedProductionCompileTest(unittest.TestCase):
    def setUp(self):
        self.memory = patch.object(pipeline.compile_memory, 'observe', return_value={'status': 'SUFFICIENT'})
        self.observe = self.memory.start()
        self.addCleanup(self.memory.stop)
        self.elapsed = 0
        self.clock = patch.object(pipeline.time, 'monotonic', side_effect=lambda: self.elapsed)
        self.clock.start()
        self.addCleanup(self.clock.stop)
        self.wait = patch.object(pipeline.time, 'sleep', side_effect=self.advance_clock)
        self.sleep = self.wait.start()
        self.addCleanup(self.wait.stop)

    def advance_clock(self, seconds):
        self.elapsed += seconds

    def test_every_runtime_and_variant_releases_both_generator_processes_before_compilation(self):
        for runtime in ('legacy', 'geniex'):
            for variant in ('debug', 'release', 'nativeSmoke', 'benchmark', 'benchmarkOptimized'):
                with self.subTest(runtime=runtime, variant=variant), tempfile.TemporaryDirectory() as directory:
                    output = Path(directory) / 'compile.json'
                    run = Mock(return_value=subprocess.CompletedProcess([], 0))
                    self.assertEqual(0, pipeline.execute(runtime, variant, 'compile', output, run))
                    commands = [call.args[0] for call in run.call_args_list]
                    suffix = variant[0].upper() + variant[1:]
                    self.assertEqual(
                        [[f':app:ksp{suffix}Kotlin'], [f':app:kapt{suffix}Kotlin'],
                         [f':app:compile{suffix}Kotlin', f':app:compile{suffix}JavaWithJavac']],
                        [[arg for arg in command if arg.startswith(':app:')] for command in commands],
                    )
                    for command, heap in zip(commands, (4096, 6144, 8192)):
                        self.assertEqual(1, command.count('--no-daemon'))
                        self.assertEqual(1, command.count('--max-workers=1'))
                        self.assertIn('-Pkotlin.compiler.execution.strategy=in-process', command)
                        self.assertIn(f'-PgeniexRuntime={str(runtime == "geniex").lower()}', command)
                        self.assertEqual(variant == 'nativeSmoke', '-PnativeMemorySmoke=true' in command)
                        jvm = [arg for arg in command if arg.startswith('-Dorg.gradle.jvmargs=')]
                        self.assertEqual(1, len(jvm))
                        self.assertIn(f'-Xmx{heap}m ', jvm[0])
                        self.assertIn('-XX:MaxMetaspaceSize=768m ', jvm[0])
                        self.assertNotIn('-x', command)
                        self.assertNotIn('--continue', command)
                    for command, log_name in zip(commands[1:], ('compile-kapt-gc.log', 'compile-gc.log')):
                        self.assertTrue(any('-Xlog:gc:file=' in arg and log_name in arg and 'filecount=2,filesize=8M' in arg for arg in command))
                    self.assertFalse(any('-Xlog:' in arg for arg in commands[0]))
                    state = json.loads(output.read_text())
                    self.assertEqual('COMPLETED', state['status'])
                    self.assertFalse(state['remote_state_changed'])
                    self.assertEqual({'ksp', 'kapt'}, set(state['generation_checkpoints']))
                    for checkpoint in state['generation_checkpoints'].values():
                        self.assertEqual('COMPLETED', json.loads(Path(checkpoint).read_text())['status'])
                    self.assertEqual('SUFFICIENT', json.loads(Path(state['memory_preflight']).read_text())['status'])

    def test_failed_generation_stops_before_any_later_generator_or_compiler(self):
        for failed_index, failed_phase in enumerate(('ksp', 'kapt')):
            with self.subTest(phase=failed_phase), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'compile.json'
                outcomes = [subprocess.CompletedProcess([], 0)] * failed_index
                outcomes.append(subprocess.CompletedProcess([], 29))
                run = Mock(side_effect=outcomes)
                self.assertEqual(29, pipeline.execute('legacy', 'release', 'compile', output, run))
                self.assertEqual(failed_index + 1, run.call_count)
                state = json.loads(output.read_text())
                self.assertEqual('FAILED', state['status'])
                self.assertEqual(failed_phase, state['failed_phase'])
                self.assertEqual(29, state['exit_code'])
                self.assertFalse(state['remote_state_changed'])
                child = json.loads(Path(state['generation_checkpoints'][failed_phase]).read_text())
                self.assertEqual('FAILED', child['status'])
                self.assertEqual(29, child['exit_code'])

    def test_compiler_failure_retains_successful_generation_and_original_exit_code(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'compile.json'
            run = Mock(side_effect=[subprocess.CompletedProcess([], code) for code in (0, 0, 37)])
            self.assertEqual(37, pipeline.execute('geniex', 'nativeSmoke', 'compile', output, run))
            self.assertEqual(3, run.call_count)
            state = json.loads(output.read_text())
            self.assertEqual('FAILED', state['status'])
            self.assertEqual(37, state['exit_code'])
            for checkpoint in state['generation_checkpoints'].values():
                self.assertEqual('COMPLETED', json.loads(Path(checkpoint).read_text())['status'])

    def test_interruption_in_any_process_does_not_start_the_next_or_claim_completion(self):
        for interrupted_index in range(3):
            with self.subTest(index=interrupted_index), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'compile.json'
                outcomes = [subprocess.CompletedProcess([], 0)] * interrupted_index + [KeyboardInterrupt()]
                run = Mock(side_effect=outcomes)
                with self.assertRaises(KeyboardInterrupt):
                    pipeline.execute('legacy', 'debug', 'compile', output, run)
                self.assertEqual(interrupted_index + 1, run.call_count)
                state = json.loads(output.read_text())
                self.assertEqual('INTERRUPTED', state['status'])
                self.assertNotIn('exit_code', state)
                self.assertFalse(state['remote_state_changed'])
                if interrupted_index < 2:
                    phase = ('ksp', 'kapt')[interrupted_index]
                    child = json.loads(Path(state['generation_checkpoints'][phase]).read_text())
                    self.assertEqual('INTERRUPTED', child['status'])

    def test_production_allowance_does_not_change_other_phase_limits(self):
        cases = [('debug', 'debug'), ('debug', 'ui'), ('release', 'shrink'),
                 ('release', 'package'), ('release', 'bundle'),
                 ('nativeSmoke', 'shrink'), ('nativeSmoke', 'package')]
        for runtime in ('legacy', 'geniex'):
            for variant, phase in cases:
                with self.subTest(runtime=runtime, variant=variant, phase=phase):
                    command = pipeline.command_for(runtime, variant, phase)
                    jvm = next(arg for arg in command if arg.startswith('-Dorg.gradle.jvmargs='))
                    self.assertIn('-Xmx4096m ', jvm)
                    self.assertIn('-XX:MaxMetaspaceSize=768m ', jvm)
                    self.assertNotIn('-Xmx6144m', jvm)
                    parallelism = 2 if phase in ('package', 'bundle', 'debug') else 1
                    self.assertIn(f'ForkJoinPool.common.parallelism={parallelism} ', jvm)

    def test_lint_of_every_variant_uses_the_admitted_heap(self):
        # Release lint ran out of memory at 4 GiB in job 159397724278.
        for runtime in ('legacy', 'geniex'):
            for variant in ('release', 'nativeSmoke', 'benchmark', 'benchmarkOptimized'):
                with self.subTest(runtime=runtime, variant=variant):
                    self.assertTrue(pipeline.requires_memory_admission(variant, 'lint'))
                    command = pipeline.command_for(runtime, variant, 'lint')
                    jvm = next(arg for arg in command if arg.startswith('-Dorg.gradle.jvmargs='))
                    self.assertIn('-Xmx6144m ', jvm)
                    self.assertIn('ForkJoinPool.common.parallelism=1 ', jvm)

    def test_insufficient_or_unknown_headroom_stops_before_compilation_with_retained_receipt(self):
        for status in ('INSUFFICIENT', 'UNKNOWN'):
            with self.subTest(status=status), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'compile.json'
                insufficient = {'status': status, 'swapCountsAsHeadroom': False}
                expected_count = 31 if status == 'INSUFFICIENT' else 1
                self.observe.side_effect = [{'status': 'SUFFICIENT'}] + [insufficient] * expected_count
                run = Mock(return_value=subprocess.CompletedProcess([], 0))
                self.assertEqual(1, pipeline.execute('legacy', 'release', 'compile', output, run))
                self.assertEqual(2, run.call_count)
                state = json.loads(output.read_text())
                self.assertEqual('FAILED', state['status'])
                self.assertEqual('memory_preflight', state['failed_phase'])
                self.assertEqual(1, state['exit_code'])
                memory = json.loads(Path(state['memory_preflight']).read_text())
                self.assertEqual(insufficient, {key: value for key, value in memory.items() if key != 'admission'})
                self.assertEqual('EXPIRED' if status == 'INSUFFICIENT' else 'UNKNOWN', memory['admission']['state'])
                observations = json.loads(Path(state['memory_observations']).read_text())['observations']
                self.assertEqual(expected_count, len(observations))
                self.assertEqual(memory, observations[-1])
                self.assertFalse(state['remote_state_changed'])
                self.assertNotIn('gc_log', state)

    def test_completed_generator_handoff_reobserves_headroom_and_retains_every_measurement(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'compile.json'
            required = pipeline.compile_memory.LARGE_REQUIRED_BYTES
            # A runner ready for KAPT can still be too small for the benchmark compiler.
            insufficient = {'status': 'INSUFFICIENT', 'availableBytes': 9_063_571_456,
                            'requiredBytes': required, 'swapCountsAsHeadroom': False}
            sufficient = dict(insufficient, status='SUFFICIENT', availableBytes=required)
            kapt = dict(sufficient, requiredBytes=pipeline.compile_memory.REQUIRED_BYTES)
            self.observe.side_effect = [kapt, insufficient, sufficient]
            run = Mock(return_value=subprocess.CompletedProcess([], 0))
            self.assertEqual(0, pipeline.execute('legacy', 'benchmark', 'compile', output, run))
            self.assertEqual(3, run.call_count)
            self.sleep.assert_called_once_with(1)
            self.assertEqual([False, True, True], [call.kwargs.get('large_production', False) for call in self.observe.call_args_list])
            state = json.loads(output.read_text())
            self.assertEqual('COMPLETED', state['status'])
            self.assertFalse(state['remote_state_changed'])
            observations = json.loads(Path(state['memory_observations']).read_text())['observations']
            self.assertEqual(['INSUFFICIENT', 'SUFFICIENT'], [row['status'] for row in observations])
            self.assertEqual(['WAITING', 'READY'], [row['admission']['state'] for row in observations])
            self.assertEqual(observations[-1], json.loads(Path(state['memory_preflight']).read_text()))
            for row in observations:
                self.assertEqual(11_008 * 1024 * 1024, row['requiredBytes'])
                self.assertFalse(row['swapCountsAsHeadroom'])
                self.assertEqual(30_000, row['admission']['waitLimitMs'])
            commands = [[arg for arg in call.args[0] if arg.startswith(':app:')] for call in run.call_args_list]
            self.assertEqual([[':app:kspBenchmarkKotlin'], [':app:kaptBenchmarkKotlin'],
                              [':app:compileBenchmarkKotlin', ':app:compileBenchmarkJavaWithJavac']], commands)

    def test_old_envelope_cannot_admit_production_compiler(self):
        memory = pipeline.compile_memory
        for delivery in ('standard', 'modular', 'play'):
            with self.subTest(delivery=delivery), tempfile.TemporaryDirectory() as directory:
                self.observe.reset_mock()
                self.elapsed = 0
                observed = memory.REQUIRED_BYTES
                def read_memory(*, large_production):
                    required = memory.LARGE_REQUIRED_BYTES if large_production else memory.REQUIRED_BYTES
                    return {'status': 'SUFFICIENT' if observed >= required else 'INSUFFICIENT',
                            'availableBytes': observed, 'requiredBytes': required}
                self.observe.side_effect = read_memory
                output = Path(directory) / 'compile.json'
                run = Mock(return_value=subprocess.CompletedProcess([], 0))
                self.assertEqual(1, pipeline.execute('legacy', 'release', 'compile', output, run, delivery=delivery))
                self.assertEqual(2, run.call_count)
                state = json.loads(output.read_text())
                self.assertEqual('memory_preflight', state['failed_phase'])
                receipt = json.loads(Path(state['memory_preflight']).read_text())
                self.assertEqual(memory.LARGE_REQUIRED_BYTES, receipt['requiredBytes'])
                self.assertEqual(memory.REQUIRED_BYTES, receipt['availableBytes'])
                self.assertEqual(30, self.elapsed)

    def test_interrupted_handoff_retains_waiting_receipt_without_starting_compiler(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'compile.json'
            self.observe.side_effect = [{'status': 'SUFFICIENT'}, {'status': 'INSUFFICIENT'}]
            self.sleep.side_effect = KeyboardInterrupt
            run = Mock(return_value=subprocess.CompletedProcess([], 0))
            with self.assertRaises(KeyboardInterrupt):
                pipeline.execute('legacy', 'benchmark', 'compile', output, run)
            self.assertEqual(2, run.call_count)
            state = json.loads(output.read_text())
            self.assertEqual('INTERRUPTED', state['status'])
            self.assertNotIn('exit_code', state)
            self.assertNotIn('gc_log', state)
            observations = json.loads(Path(state['memory_observations']).read_text())['observations']
            self.assertEqual(1, len(observations))
            self.assertEqual('WAITING', observations[0]['admission']['state'])
            self.assertEqual(observations[0], json.loads(Path(state['memory_preflight']).read_text()))

    def test_kapt_refuses_a_large_heap_without_admission_and_preserves_its_own_receipt(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'compile.json'
            self.observe.return_value = {'status': 'INSUFFICIENT'}
            run = Mock(return_value=subprocess.CompletedProcess([], 0))
            self.assertEqual(1, pipeline.execute('legacy', 'release', 'compile', output, run))
            run.assert_called_once()
            self.assertIn(':app:kspReleaseKotlin', run.call_args.args[0])
            state = json.loads(output.read_text())
            self.assertEqual('kapt', state['failed_phase'])
            child = json.loads(Path(state['generation_checkpoints']['kapt']).read_text())
            self.assertEqual('memory_preflight', child['failed_phase'])
            self.assertEqual({'status': 'INSUFFICIENT'}, json.loads(Path(child['memory_preflight']).read_text()))
            self.assertNotIn('gc_log', child)

    def test_compile_plan_reports_ordered_prerequisites_without_executing_them(self):
        result = subprocess.run(
            [sys.executable, str(Path(pipeline.__file__).resolve()), '--runtime', 'geniex',
             '--variant', 'release', '--phase', 'compile', '--plan'],
            check=True, capture_output=True, text=True,
        )
        plan = json.loads(result.stdout)
        self.assertFalse(plan['remote_state_changed'])
        self.assertEqual(2, len(plan['prerequisite_gradle_arguments']))
        self.assertIn(':app:kspReleaseKotlin', plan['prerequisite_gradle_arguments'][0])
        self.assertIn(':app:kaptReleaseKotlin', plan['prerequisite_gradle_arguments'][1])
        self.assertIn(':app:compileReleaseKotlin', plan['gradle_arguments'])
        self.assertIn(':app:compileReleaseJavaWithJavac', plan['gradle_arguments'])


if __name__ == '__main__':
    unittest.main()
