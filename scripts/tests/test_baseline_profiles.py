import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import baseline_profiles as profiles
import android_pipeline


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

    def test_optimized_and_generator_builds_retain_compile_admission_and_distinct_r8_policy(self):
        for variant in ('benchmark', 'benchmarkOptimized'):
            command = android_pipeline.command_for('legacy', variant, 'compile')
            self.assertIn(f':app:compile{variant[0].upper() + variant[1:]}Kotlin', command)
            self.assertIn('-Xmx6144m', command[-1])
        with self.assertRaises(ValueError):
            android_pipeline.command_for('legacy', 'benchmark', 'shrink')
        self.assertIn(':app:minifyBenchmarkOptimizedWithR8', android_pipeline.command_for('legacy', 'benchmarkOptimized', 'shrink'))

    def test_optimized_measurement_requires_every_arm_finite_metrics_and_matching_device(self):
        device = {'device': 'fixture', 'model': 'model', 'fingerprint': 'exact-build', 'version': {'sdk': 36}}
        document = {'context': {'build': device}, 'benchmarks': []}
        for method in profiles.OPTIMIZED_TESTS:
            metric = 'timeToInitialDisplayMs' if method.startswith('coldStart') else 'frameDurationCpuMs'
            document['benchmarks'].append({'name': method, 'className': profiles.OPTIMIZED, 'metrics': {metric: {'median': 10.0}}})
        report = self.root / 'benchmarkData.json'
        profiles.write_json(report, document)
        self.assertEqual(set(profiles.OPTIMIZED_TESTS), set(profiles.optimized_observations([report], device)))
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], dict(device, fingerprint='other-build'))
        document['benchmarks'].pop()
        profiles.write_json(report, document)
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], device)
        document['benchmarks'][0]['metrics']['timeToInitialDisplayMs']['median'] = float('nan')
        profiles.write_json(report, document)
        with self.assertRaises(ValueError):
            profiles.optimized_observations([report], device)


if __name__ == '__main__':
    unittest.main()
