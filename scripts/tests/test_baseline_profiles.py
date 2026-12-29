import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import baseline_profiles as profiles
import android_pipeline


class ModuleOutputTest(unittest.TestCase):
    def test_every_gradle_module_ignores_its_build_folder(self):
        # The Play bundle job stopped at its own profile check, because eight plugin modules
        # left untracked output beside the source (job 159410419594).
        root = Path(__file__).resolve().parents[2]
        settings = (root / 'settings.gradle.kts').read_text()
        modules = {name.strip(':').replace(':', '/') for line in settings.splitlines() if line.strip().startswith('include(')
                   for name in re.findall(r'"(:[a-z0-9:-]+)"', line)}
        self.assertTrue({'app', 'images', 'maps-plugin'} <= modules)
        for module in sorted(modules):
            with self.subTest(module=module):
                output = module + '/build/outputs/library.jar'
                ignored = subprocess.run(['git', '-C', str(root), 'check-ignore', '-q', output], check=False)
                self.assertEqual(0, ignored.returncode, output)


class BaselineProfilesTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.delivery = self.root / 'delivery'
        self.delivery.mkdir()
        self.source = {'commit': 'a' * 40, 'tree': 'b' * 40}
        self.rules = {
            'baseline-prof.txt': b'HSPLdev/chungjungsoo/gptmobile/MainActivity;->onCreate()V\nLandroid/view/View;\n',
            'startup-prof.txt': b'SLdev/chungjungsoo/gptmobile/MainActivity;->onCreate()V\n'
        }
        self.manifest = {
            'format': profiles.FORMAT, 'source': self.source, 'runtime': 'legacy',
            'targetPackage': profiles.package_for('legacy'), 'generatorVariant': 'benchmark',
            'instrumentationTests': list(profiles.GENERATOR_TESTS),
            'targetApkSha256': 'c' * 64, 'runnerApkSha256': 'd' * 64,
            'qualification': 'GENERATED_NOT_PERFORMANCE_QUALIFIED',
            'profiles': {name: {'sha256': profiles.digest(data), 'bytes': len(data), 'rules': len(profiles.profile_rules(data))} for name, data in self.rules.items()}
        }
        for name, data in self.rules.items():
            (self.delivery / name).write_bytes(data)
        profiles.write_json(self.delivery / profiles.MANIFEST, self.manifest)

    def package(self, *, bundle=False, omit=None, changed_manifest=False, profile=b'pro\0' + b'010\0' + b'\1' * 30):
        path = self.root / ('candidate.aab' if bundle else 'candidate.apk')
        prefix = 'base/' if bundle else ''
        profile_prefix = 'BUNDLE-METADATA/com.android.tools.build.profiles/' if bundle else 'assets/dexopt/'
        files = {
            profile_prefix + 'baseline.prof': profile,
            profile_prefix + 'baseline.profm': b'prm\0' + b'002\0' + b'\1' * 30,
            prefix + 'assets/' + profiles.MANIFEST: json.dumps({} if changed_manifest else self.manifest),
            ('base/dex/' if bundle else '') + 'classes.dex': b'fixture-dex'
        }
        with zipfile.ZipFile(path, 'w') as archive:
            for name, data in files.items():
                if name != omit:
                    archive.writestr(name, data)
        return path

    def test_exact_source_stages_both_agp_inputs_and_matching_packaged_manifest(self):
        for variant in profiles.VARIANTS:
            profiles.stage(self.root, self.delivery, variant, 'legacy', self.source)
            self.assertEqual(self.manifest, profiles.verify_staged(self.root, variant, 'legacy', self.source))
            target, assets = profiles.directories(self.root, variant)
            self.assertEqual(self.rules['startup-prof.txt'], (target / 'startup-prof.txt').read_bytes())
            self.assertEqual(self.manifest, json.loads((assets / profiles.MANIFEST).read_text()))
            self.assertEqual(set(profiles.PROFILES), set(p.name for p in target.iterdir()))

    def test_stale_source_wrong_runtime_changed_profile_and_missing_startup_fail(self):
        for identity, runtime in ((dict(self.source, commit='e' * 40), 'legacy'), (dict(self.source, tree='f' * 40), 'legacy'), (self.source, 'geniex')):
            with self.assertRaises(ValueError):
                profiles.validate_delivery(self.delivery, identity, runtime)
        (self.delivery / 'baseline-prof.txt').write_bytes(self.rules['baseline-prof.txt'] + b'Landroid/view/Changed;\n')
        with self.assertRaises(ValueError):
            profiles.validate_delivery(self.delivery, self.source, 'legacy')
        (self.delivery / 'baseline-prof.txt').write_bytes(self.rules['baseline-prof.txt'])
        (self.delivery / 'startup-prof.txt').unlink()
        with self.assertRaises(ValueError):
            profiles.validate_delivery(self.delivery, self.source, 'legacy')

    def test_fabricated_library_only_wildcard_and_empty_profiles_cannot_ship(self):
        for data in (b'', b'# empty\n', b'Landroid/view/View;\n', b'HLdev/chungjungsoo/gptmobile/**;\n', b'Ldev/chungjungsoo/gptmobile/presentation/ui/benchmark/ChatBenchmarkActivity;\n'):
            with self.subTest(data=data), self.assertRaises(ValueError):
                profiles.profile_rules(data)

    def test_oversized_compose_rule_identifies_method_without_logging_parameters(self):
        prefix = 'SPLdev/chungjungsoo/gptmobile/ChatScreenKt;->ChatScreenContent$lambda$261('
        descriptor = 'Landroidx/compose/runtime/State;' * 140
        data = ('# generated\n' + prefix + descriptor + ')V\n').encode()
        with self.assertRaisesRegex(ValueError, r'line 2 .*limit 4096.*ChatScreenContent') as raised:
            profiles.profile_rules(data)
        self.assertNotIn('androidx', str(raised.exception))

    def test_generated_jvm_array_signatures_kotlin_names_and_constructors_are_retained(self):
        content = b'HSPLdev/chungjungsoo/gptmobile/Foo$Companion;-><init>([Ljava/lang/String;[[I)V\nHLdev/chungjungsoo/gptmobile/FooKt;->draw-abc$default([Ljava/lang/Object;I)[I\nLdev/chungjungsoo/gptmobile/Foo$1;\n'
        self.assertEqual(3, len(profiles.profile_rules(content)))
        # Raw ART array-class rows are filtered by AndroidX before delivery,
        # not interpreted as a wildcard/rule matching every application class.
        with self.assertRaises(ValueError):
            profiles.profile_rules(content + b'[Ldev/chungjungsoo/gptmobile/Foo;\n')

    def test_geniex_requires_observed_arm64_and_rootless_profile_capture_sdk(self):
        def device(abi, sdk):
            return lambda *args: {'ro.product.cpu.abi': abi, 'ro.build.version.sdk': str(sdk)}[args[-1]]
        self.assertEqual('x86_64', profiles.require_capture_device('legacy', device('x86_64', 36)))
        self.assertEqual('arm64-v8a', profiles.require_capture_device('geniex', device('arm64-v8a', 36)))
        with self.assertRaises(ValueError):
            profiles.require_capture_device('geniex', device('x86_64', 36))
        with self.assertRaises(ValueError):
            profiles.require_capture_device('geniex', device('arm64-v8a', 32))

    def test_fresh_merge_excludes_test_fixture_and_keeps_startup_out_of_later_journeys(self):
        raw = self.root / 'raw'
        raw.mkdir()
        (raw / 'BaselineProfileGenerator_startup-startup-prof.txt').write_bytes(self.rules['startup-prof.txt'])
        (raw / 'BaselineProfileGenerator_startup-baseline-prof.txt').write_bytes(self.rules['baseline-prof.txt'])
        (raw / 'BaselineProfileGenerator_criticalJourneys-baseline-prof.txt').write_bytes(self.rules['baseline-prof.txt'] + b'HLdev/chungjungsoo/gptmobile/presentation/ui/benchmark/ChatBenchmarkActivity;\nHLdev/chungjungsoo/gptmobile/ChatView;->draw()V\n')
        merged = profiles.merge_generated(raw)
        self.assertNotIn(b'ChatBenchmarkActivity', merged['baseline-prof.txt'])
        self.assertIn(b'ChatView', merged['baseline-prof.txt'])
        self.assertNotIn(b'ChatView', merged['startup-prof.txt'])
        (raw / 'BaselineProfileGenerator_criticalJourneys-startup-prof.txt').write_bytes(self.rules['startup-prof.txt'])
        with self.assertRaises(ValueError):
            profiles.merge_generated(raw)

    def test_linked_or_extra_profile_inputs_invalidate_staging(self):
        profiles.stage(self.root, self.delivery, 'release', 'legacy', self.source)
        target, _ = profiles.directories(self.root, 'release')
        (target / 'extra-prof.txt').write_bytes(self.rules['baseline-prof.txt'])
        with self.assertRaises(ValueError):
            profiles.verify_staged(self.root, 'release', 'legacy', self.source)
        (self.delivery / 'baseline-prof.txt').unlink()
        (self.delivery / 'baseline-prof.txt').symlink_to(target / 'baseline-prof.txt')
        with self.assertRaises(ValueError):
            profiles.validate_delivery(self.delivery, self.source, 'legacy')

    def test_packaged_apk_and_bundle_require_real_profile_assets_and_source_manifest(self):
        for bundle in (False, True):
            result = profiles.verify_package(self.package(bundle=bundle), self.manifest)
            self.assertEqual('PACKAGED', result['status'])
            self.assertEqual(self.source, result['source'])
            self.assertIsNone(result['performanceClaim'])
            self.assertEqual({'baseline.prof', 'baseline.profm'}, set(result['profiles']))
        with self.assertRaises(KeyError):
            profiles.verify_package(self.package(omit='assets/dexopt/baseline.prof'), self.manifest)
        with self.assertRaises(ValueError):
            profiles.verify_package(self.package(changed_manifest=True), self.manifest)
        for content in (b'', b'pro\0' + b'010\0' + b'\0' * 30, b'not-a-profile' * 4):
            with self.assertRaises(ValueError):
                profiles.verify_package(self.package(profile=content), self.manifest)

    def test_clean_git_identity_rejects_changed_and_untracked_source_and_wrong_workflow_sha(self):
        repo = self.root / 'repo'
        repo.mkdir()
        def git(*args):
            return subprocess.run(['git', '-C', str(repo), *args], check=True, capture_output=True, text=True).stdout.strip()
        git('init')
        git('config', 'user.name', 'Fixture')
        git('config', 'user.email', 'fixture@example.invalid')
        (repo / 'source.kt').write_text('class RealSource\n')
        git('add', 'source.kt')
        git('commit', '-m', 'Fixture')
        with patch.dict('os.environ', {'GITHUB_SHA': ''}):
            identity = profiles.source_identity(repo)
            self.assertEqual(git('rev-parse', 'HEAD'), identity['commit'])
            (repo / 'untracked.kt').write_text('class ExtraSource\n')
            with self.assertRaises(ValueError):
                profiles.source_identity(repo)
            (repo / 'untracked.kt').unlink()
            (repo / 'source.kt').write_text('class ChangedSource\n')
            with self.assertRaises(ValueError):
                profiles.source_identity(repo)
            git('checkout', '--', 'source.kt')
        with patch.dict('os.environ', {'GITHUB_SHA': 'e' * 40}), self.assertRaises(ValueError):
            profiles.source_identity(repo)

    def test_caption_core_generated_output_does_not_dirty_profile_source(self):
        repo = self.root / 'caption-repo'
        repo.mkdir()
        def git(*args):
            return subprocess.run(['git', '-C', str(repo), *args], check=True, capture_output=True, text=True).stdout.strip()
        git('init')
        git('config', 'user.name', 'Fixture')
        git('config', 'user.email', 'fixture@example.invalid')
        (repo / '.gitignore').write_bytes((Path(__file__).resolve().parents[2] / '.gitignore').read_bytes())
        source = repo / 'caption-core/src/jvmMain/kotlin/Real.kt'
        source.parent.mkdir(parents=True)
        source.write_text('class Real\n')
        git('add', '.gitignore', str(source.relative_to(repo)))
        git('commit', '-m', 'Fixture')
        with patch.dict('os.environ', {'GITHUB_SHA': git('rev-parse', 'HEAD')}):
            identity = profiles.source_identity(repo)
            generated = repo / 'caption-core/build/libs/caption-core-jvm.jar'
            generated.parent.mkdir(parents=True)
            generated.write_bytes(b'fixture generated output')
            self.assertEqual(identity, profiles.source_identity(repo))
            source.write_text('class Changed\n')
            with self.assertRaisesRegex(ValueError, 'clean source checkout'):
                profiles.source_identity(repo)
            git('checkout', '--', str(source.relative_to(repo)))
            extra = source.with_name('Extra.kt')
            extra.write_text('class Extra\n')
            with self.assertRaisesRegex(ValueError, 'clean source checkout'):
                profiles.source_identity(repo)
            extra.unlink()
            unrelated = repo / 'other/build/untracked.txt'
            unrelated.parent.mkdir(parents=True)
            unrelated.write_text('not an approved output directory')
            with self.assertRaisesRegex(ValueError, 'clean source checkout'):
                profiles.source_identity(repo)

    def test_optimized_and_generator_builds_retain_compile_admission_and_distinct_r8_policy(self):
        for variant in ('benchmark', 'benchmarkOptimized'):
            command = android_pipeline.command_for('legacy', variant, 'compile')
            self.assertIn(f':app:compile{variant[0].upper() + variant[1:]}Kotlin', command)
            self.assertIn('-Xmx8192m', command[-1])
        with self.assertRaises(ValueError):
            android_pipeline.command_for('legacy', 'benchmark', 'shrink')
        self.assertIn(':app:minifyBenchmarkOptimizedWithR8', android_pipeline.command_for('legacy', 'benchmarkOptimized', 'shrink'))

    def test_optimized_measurement_requires_every_arm_finite_metrics_and_matching_device(self):
        device = {'device': 'fixture', 'model': 'model', 'fingerprint': 'exact-build', 'version': {'sdk': 36}}
        document = {'context': {'build': device}, 'benchmarks': []}
        runner = Path(__file__).resolve().parents[2] / 'macrobenchmark/src/main/kotlin/dev/chungjungsoo/gptmobile/benchmark/OptimizedPerformanceBenchmark.kt'
        self.assertCountEqual(profiles.OPTIMIZED_TESTS, re.findall(r'@Test\s+fun\s+(\w+)\(', runner.read_text()))
        for method in profiles.OPTIMIZED_TESTS:
            metrics = {'frameDurationCpuMs': {'median': 10.0}}
            if method.startswith(('coldStart', 'warmStart')):
                metrics = {'timeToInitialDisplayMs': {'median': 100, 'runs': [100] * 10},
                           'timeToFullDisplayMs': {'median': 120, 'runs': [120] * 10},
                           'NexusIntroReadyCount': {'runs': [0] * 10}, 'NexusChatReadyCount': {'runs': [1] * 10}}
            document['benchmarks'].append({'name': method, 'className': profiles.OPTIMIZED, 'metrics': metrics})
        report = self.root / 'benchmarkData.json'
        profiles.write_json(report, document)
        observations = profiles.optimized_observations([report], device)
        self.assertEqual(set(profiles.OPTIMIZED_TESTS), set(observations))
        for start in ('coldStart', 'warmStart'):
            for profile in ('WithProfile', 'WithoutProfile'):
                self.assertEqual(120, observations[start + profile]['timeToFullDisplayMs'])
                self.assertEqual('chat', observations[start + profile]['destination'])
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], dict(device, fingerprint='other-build'))
        arm = document['benchmarks'].pop(2)
        profiles.write_json(report, document)
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], device)
        document['benchmarks'].append(arm)
        arm['metrics']['NexusIntroReadyCount']['runs'] = [1] * 10
        arm['metrics']['NexusChatReadyCount']['runs'] = [0] * 10
        profiles.write_json(report, document)
        with self.assertRaisesRegex(ValueError, 'different screens'):
            profiles.optimized_observations([report], device)
        arm['metrics']['NexusIntroReadyCount']['runs'] = [0] * 10
        arm['metrics']['NexusChatReadyCount']['runs'] = [1] * 10
        document['benchmarks'][0]['metrics']['timeToInitialDisplayMs']['median'] = float('nan')
        profiles.write_json(report, document)
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], device)

    def instrumentation(self, critical_status=0):
        packets = []
        for method, status in (('startup', 0), ('criticalJourneys', critical_status)):
            identity = f'INSTRUMENTATION_STATUS: class={profiles.GENERATOR}\nINSTRUMENTATION_STATUS: test={method}\n'
            packets.append(identity + 'INSTRUMENTATION_STATUS_CODE: 1\n')
            if status is not None:
                packets.append(identity + f'INSTRUMENTATION_STATUS_CODE: {status}\n')
        return ''.join(packets) + 'INSTRUMENTATION_CODE: -1\n'

    def test_collection_failure_retains_diagnostics_but_failed_skipped_and_missing_journeys_still_raise(self):
        command = ['adb', 'shell', 'am', 'instrument', '-w', 'fixture/runner']
        for status in (-2, -3, -4, None):
            with self.subTest(status=status):
                def instrument(arguments, **options):
                    self.assertEqual(command, arguments)
                    options['stdout'].write(self.instrumentation(status))
                    return subprocess.CompletedProcess(arguments, 0)
                with patch.object(profiles.subprocess, 'run', side_effect=instrument), \
                        patch.object(profiles, 'retain_collection_failure') as diagnostic:
                    with self.assertRaises(ValueError):
                        profiles.run_instrumentation(self.root, profiles.GENERATOR, profiles.GENERATOR_TESTS, command)
                    diagnostic.assert_called_once_with(self.root)

    def test_successful_collection_has_no_failure_probe_and_requires_both_named_tests(self):
        def instrument(arguments, **options):
            options['stdout'].write(self.instrumentation())
            return subprocess.CompletedProcess(arguments, 0)
        with patch.object(profiles.subprocess, 'run', side_effect=instrument), \
                patch.object(profiles, 'retain_collection_failure') as diagnostic:
            profiles.run_instrumentation(self.root, profiles.GENERATOR, profiles.GENERATOR_TESTS, ['adb', 'instrument'])
            diagnostic.assert_not_called()

    def test_successful_test_packets_cannot_mask_a_failed_instrumentation_command(self):
        def instrument(arguments, **options):
            options['stdout'].write(self.instrumentation())
            return subprocess.CompletedProcess(arguments, 7)
        with patch.object(profiles.subprocess, 'run', side_effect=instrument), \
                patch.object(profiles, 'retain_collection_failure') as diagnostic:
            with self.assertRaisesRegex(ValueError, 'Instrumentation command failed'):
                profiles.run_instrumentation(self.root, profiles.GENERATOR, profiles.GENERATOR_TESTS, ['adb', 'instrument'])
            diagnostic.assert_called_once_with(self.root)

    def test_diagnostic_failure_cannot_replace_an_instrumentation_timeout_or_test_failure(self):
        timeout = subprocess.TimeoutExpired(['adb', 'instrument'], 2400)
        with patch.object(profiles.subprocess, 'run', side_effect=timeout), \
                patch.object(profiles, 'retain_collection_failure', side_effect=OSError('unavailable')):
            with self.assertRaises(subprocess.TimeoutExpired) as raised:
                profiles.run_instrumentation(self.root, profiles.GENERATOR, profiles.GENERATOR_TESTS, ['adb', 'instrument'])
            self.assertIs(timeout, raised.exception)
        def instrument(arguments, **options):
            options['stdout'].write(self.instrumentation(-2))
            return subprocess.CompletedProcess(arguments, 0)
        with patch.object(profiles.subprocess, 'run', side_effect=instrument), \
                patch.object(profiles, 'retain_collection_failure', side_effect=OSError('unavailable')):
            with self.assertRaisesRegex(ValueError, 'Native smoke failed'):
                profiles.run_instrumentation(self.root, profiles.GENERATOR, profiles.GENERATOR_TESTS, ['adb', 'instrument'])

    def test_failure_probes_bound_retained_bytes_and_time_and_record_unavailable_capture(self):
        calls = []
        def probe(command, **options):
            calls.append(command)
            self.assertEqual(10, options['timeout'])
            if 'uiautomator' in command:
                options['stdout'].write(b'x' * (profiles.MAX_FAILURE_DIAGNOSTIC_BYTES + 1))
                return subprocess.CompletedProcess(command, 1)
            options['stdout'].write(b'partial crash evidence')
            raise subprocess.TimeoutExpired(command, options['timeout'])
        with patch.object(profiles.subprocess, 'run', side_effect=probe):
            profiles.retain_collection_failure(self.root)
        self.assertEqual(2, len(calls))
        self.assertEqual(['adb', 'logcat', '-d', '-b', 'crash', '-t', '100'], calls[1])
        recorded = json.loads((self.root / 'failure-diagnostics.json').read_text())
        hierarchy = recorded['window-hierarchy.txt']
        self.assertEqual('FAILED', hierarchy['status'])
        self.assertTrue(hierarchy['truncated'])
        self.assertEqual(profiles.MAX_FAILURE_DIAGNOSTIC_BYTES, (self.root / 'window-hierarchy.txt').stat().st_size)
        self.assertEqual('UNAVAILABLE', recorded['android-crashes.txt']['status'])
        self.assertEqual('TimeoutExpired', recorded['android-crashes.txt']['errorType'])
        self.assertEqual(b'partial crash evidence', (self.root / 'android-crashes.txt').read_bytes())


if __name__ == '__main__':
    unittest.main()
