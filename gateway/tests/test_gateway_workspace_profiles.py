import json
import hashlib
import runpy
from pathlib import Path
import os
import shutil
import subprocess
import tarfile
import tempfile
from unittest import TestCase
from unittest.mock import patch

from desktop import development_profiles as profiles
from desktop import repository_validation as setup
from v14.engineering_validation import validate_policy_entry


class PreparedProfileTests(TestCase):
    def test_native_merge_precedes_required_apk_and_timeouts_retain_the_last_task(self):
        smoke = runpy.run_path(str(Path(__file__).with_name('prepared_environment_smoke.py')))
        _, commands = smoke['inputs'](profiles.ANDROID, None)
        self.assertEqual(['gateway-gradle', ':app:testDebugUnitTest', '--tests',
                          'dev.chungjungsoo.gptmobile.data.github.GatewayGraphTest'], commands[0])
        self.assertEqual([['gateway-gradle', ':app:mergeDebugNativeLibs'],
                          ['gateway-gradle', ':app:assembleDebug']], commands[1:])
        receipt = {'commands': []}
        output = b'> Task :app:mergeDebugNativeLibs'

        def expire(argv, *, stdout, stderr, timeout):
            self.assertEqual(2400, timeout)
            stdout.write(output)
            raise subprocess.TimeoutExpired(argv, timeout)

        with patch('subprocess.run', side_effect=expire), patch('builtins.print') as printed:
            with self.assertRaises(subprocess.TimeoutExpired):
                smoke['run_logged'](['docker', 'run'], commands[1], 'pinned_checkout', receipt)
        printed.assert_called_once_with(output.decode(), flush=True)
        row, = receipt['commands']
        self.assertTrue(row['timed_out'])
        self.assertIsNone(row['exit_code'])
        self.assertEqual(commands[1], row['argv'])
        self.assertEqual(hashlib.sha256(output).hexdigest(), row['output_sha256'])

    def test_android_profile_seeds_every_kokoro_archive_for_offline_native_builds(self):
        expected = {
            'sherpa-onnx-38016c6e0622e90bf417c35e8b47e0eb805af417.tar.gz':
                '39416f4bcb4e0535908bda03991c0a5580214617135057f653124b45eb783086',
            'flite-e9e2e37c329dbe98bfeb27a1828ef9a71fa84f88.tar.gz':
                '1eebf476797cea10b4706cfbb9db9ba34f7b8ccb1fe7e0069b0b7528e0b0be46',
            'utf8proc-v2.12.0.tar.gz':
                'f564011d38b2888d583d510b08e69ffa15aa117155db1b9b49ef1dfe1fa25111',
            'onnxruntime-android-arm64-v8a-static_lib-1.31.0.zip':
                '25f8a9649e775af85d4216e624ef1a820b1e1f26d82d5fc5145657fa9789c685',
            'onnxruntime-android-x86_64-static_lib-1.31.0.zip':
                '1d092333f363bd80c5d31a601f556e751679a2ddf063267a40406e54c7f0e05a',
        }
        self.assertIn('GPTMOBILE_KOKORO_DEPENDENCY_CACHE=/opt/gateway-kokoro-deps', profiles.ANDROID_TOOLS)
        for name, digest in expected.items():
            with self.subTest(name=name):
                self.assertIn('/opt/gateway-kokoro-deps/' + name, profiles.ANDROID_TOOLS)
                self.assertIn(digest, profiles.ANDROID_TOOLS)

    def test_image_preparation_allows_android_export_and_returns_the_received_image_id(self):
        head = 'a' * 40
        def checkout(job, mirror, changes, root, cancel):
            (root/'source.tar.gz').touch()
            (root/'gradlew').touch()
            return root
        with patch('v14.engineering_validation.materialize_checkout', side_effect=checkout):
            for profile, minutes in ((profiles.ANDROID, 90), (profiles.PYTHON, 60), (profiles.NODE, 60)):
                with self.subTest(profile=profile):
                    digest = 'sha256:' + 'b' * 64
                    def build(args, *, cancel, timeout, label):
                        self.assertEqual(minutes * 60, timeout)
                        Path(args[args.index('--iidfile') + 1]).write_text(digest)
                    image = profiles.prepare_image(profile, 'fixture@sha256:' + 'c' * 64, None, head, None, run_build=build)
                    self.assertEqual((digest, head), (image['image_id'], image['source_sha']))

    def test_image_preparation_stages_all_verified_compressed_source_for_each_profile(self):
        files = {
            'src/answer.py': b'print(42)\n', 'empty.txt': b'',
            'gradlew': b'#!/bin/sh\nexit 0\n',
            'Dockerfile': b'FROM untrusted-repository-recipe\n',
            '.dockerignore': b'*\n',
        }
        environment = {key: value for key, value in os.environ.items() if not key.upper().startswith('GIT_')}
        environment.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull)
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory) / 'repository'
            repository.mkdir()
            for name, content in files.items():
                path = repository / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
            def git(*args):
                return subprocess.check_output(['git', '-C', str(repository), *args],
                                               env=environment, stderr=subprocess.PIPE)
            git('init', '-q')
            git('add', '.')
            git('-c', 'user.name=Profile Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Approved profile source')
            head = git('rev-parse', 'HEAD').decode().strip()
            # The Windows Git client may normalize fixture line endings while staging.
            # Compare the archived build context with the committed Git blobs, which are
            # the authoritative byte-for-byte approved source for this profile.
            approved_files = {name: git(f'show', f'HEAD:{name}') for name in files}
            # Host/mirror EOL defaults cannot change the admitted source in any profile.
            git('config', 'core.autocrlf', 'true')
            git('config', 'core.eol', 'crlf')
            # Mutable working-tree files cannot replace or enlarge the approved source.
            (repository / 'src/answer.py').write_bytes(b'uncommitted replacement')
            (repository / 'untracked.txt').write_bytes(b'not approved')
            base = 'fixture@sha256:' + 'c' * 64
            for profile in (profiles.ANDROID, profiles.PYTHON, profiles.NODE):
                with self.subTest(profile=profile):
                    builds = []
                    def build(args, *, cancel, timeout, label):
                        context = Path(args[-1])
                        recipe = (context / 'Dockerfile').read_text()
                        self.assertTrue(recipe.startswith('FROM ' + base + '\n'))
                        self.assertIn('ADD source.tar.gz /seed/\n', recipe)
                        self.assertNotIn('untrusted-repository-recipe', recipe)
                        self.assertFalse((context / '.dockerignore').exists())
                        with tarfile.open(context / 'source.tar.gz', mode='r:gz') as archive:
                            observed = {member.name: archive.extractfile(member).read()
                                        for member in archive.getmembers() if member.isfile()}
                        self.assertEqual(set(approved_files), set(observed))
                        for name, content in approved_files.items():
                            self.assertTrue(content == observed[name],
                                            f'{name}: pinned bytes differ (expected {len(content)}, observed {len(observed[name])})')
                        builds.append(context)
                        Path(args[args.index('--iidfile') + 1]).write_text('sha256:' + 'b' * 64)
                    image = profiles.prepare_image(profile, base, repository / '.git', head, None,
                                                   run_build=build)
                    self.assertEqual(1, len(builds))
                    self.assertEqual(head, image['source_sha'])

    def test_warmed_android_runtime_files_share_storage_and_preseeded_maven_remains_readable(self):
        if not shutil.which('sh'):
            self.skipTest('requires a POSIX shell')
        prepare, finish = [line[4:] for line in profiles.ANDROID_WARM.splitlines()
                           if line.startswith('RUN ') and '/opt/robolectric' in line]
        for preseeded in (False, True):
            with self.subTest(preseeded=preseeded), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                maven = root/'maven'/'repository'
                public = root/'public'
                if preseeded:
                    maven.mkdir(parents=True, mode=0o700)
                    (maven/'existing').write_text('base')
                def execute(command):
                    command = command.replace('/opt/robolectric', '"$PUBLIC"').replace('/root/.m2', '"$MAVEN_HOME"')
                    subprocess.run(['sh', '-eu', '-c', command], check=True,
                                   env=dict(os.environ, PUBLIC=str(public), MAVEN_HOME=str(maven.parent)))
                execute(prepare)
                coordinate = Path('org/robolectric/android-all-instrumented/test')
                runtime = maven/coordinate/'android-all-instrumented-test.jar'
                runtime.parent.mkdir(parents=True)
                runtime.write_bytes(b'verified')
                runtime.chmod(0o600)
                (maven/'org').chmod(0o700)
                (maven/'org/robolectric').chmod(0o700)
                secret = runtime.parent/'unrelated'
                secret.write_bytes(b'private base artifact')
                secret.chmod(0o600)
                self.assertIn('python3 scripts/provision_robolectric_sdks.py && ' + profiles.ANDROID_RUNTIME_ACCESS,
                              profiles.ANDROID_WARM)
                execute(profiles.ANDROID_RUNTIME_ACCESS)
                execute(finish)
                exported = public/coordinate/runtime.name
                self.assertEqual(b'verified', exported.read_bytes())
                unrelated = exported.parent/'unrelated'
                self.assertEqual(b'private base artifact', unrelated.read_bytes())
                # Windows stat exposes the read-only attribute, not Unix group and other permission bits.
                if os.name == 'posix':
                    self.assertTrue(exported.stat().st_mode & 0o004)
                    self.assertFalse(exported.stat().st_mode & 0o002)
                    for parent in (public, public/'org', public/'org/robolectric', exported.parent.parent, exported.parent):
                        self.assertTrue(parent.stat().st_mode & 0o001)
                    self.assertEqual(0, unrelated.stat().st_mode & 0o077)
                if preseeded:
                    self.assertEqual('base', (maven/'existing').read_text())
                    self.assertEqual('base', (public/'existing').read_text())
                elif os.name == 'posix' or maven.samefile(public):
                    # MSYS can emulate ln -s by copying when native symlinks are disabled.
                    self.assertTrue(exported.samefile(runtime))

    def test_each_profile_has_readable_commands_and_frozen_execution_image(self):
        with tempfile.TemporaryDirectory() as directory:
            for name, image in profiles.IMAGES.items():
                with self.subTest(profile=name):
                    pin = image.split(':')[0] + '@sha256:' + 'a' * 64
                    meta = dict(profile=name, base_image=pin, source_sha='b' * 40, image_id='sha256:' + 'c' * 64)
                    options = dict(setup.defaults(directory), profile=name, image_source=image, image=pin, prepared_environment=meta)
                    checked = setup.validate_options(options)
                    self.assertEqual(profiles.COMMANDS[name], checked['commands'])
                    entry = setup.entry_from_options(checked, {})
                    self.assertEqual(meta['image_id'], validate_policy_entry(entry)[2])
                    self.assertEqual(name, setup.options_for(directory, setup.DEFAULT_REPOSITORY, {setup.DEFAULT_REPOSITORY: entry})['profile'])
                    with self.assertRaises(ValueError):
                        validate_policy_entry(dict(entry, image=pin.replace('a' * 64, 'd' * 64)))
                    revised = setup.validate_options(dict(options, image='', image_source='other:1'))
                    self.assertNotIn('prepared_environment', revised)

    def test_existing_custom_policy_and_default_catalog_keep_original_authority(self):
        with tempfile.TemporaryDirectory() as directory:
            options = setup.defaults(directory)
            self.assertFalse(options['workspace_terminal'])
            options.update(profile=setup.CUSTOM_PROFILE, commands=[['python3', '-V']], workspace_terminal=True)
            result = setup.entry_from_options(setup.validate_options(options), {})
            self.assertTrue(result['workspace_terminal'])
            self.assertEqual([['python3', '-V']], result['commands'])

    def test_custom_setup_pin_tracks_commands_and_public_environment(self):
        from v14.workspace_environment import read, recipe_id
        with tempfile.TemporaryDirectory() as directory:
            pin = 'python@sha256:' + 'e' * 64
            recipe = {'setup_commands': [['python3', '-V']], 'environment': {'MODE': 'dev'}, 'cpus': 3}
            options = dict(setup.defaults(directory), profile=setup.CUSTOM_PROFILE, commands=[['python3', '-V']],
                           image_source='python:latest', image=pin, workspace_environment=recipe)
            commands, values, limits = read(options)
            self.assertEqual(3, limits['cpus'])
            with self.assertRaises(ValueError):
                validate_policy_entry(setup.entry_from_options(options))
            meta = dict(profile=setup.CUSTOM_PROFILE, base_image=pin, source_sha='b'*40, image_id='sha256:'+'c'*64,
                        recipe_sha256=recipe_id(commands, values))
            entry = setup.entry_from_options(dict(options, prepared_environment=meta))
            self.assertEqual(meta['image_id'], validate_policy_entry(entry)[2])
            entry['workspace_environment']['setup_commands'] = [['python3','-m','site']]
            with self.assertRaises(ValueError):
                validate_policy_entry(entry)


    # KAPT, production and unit compilation each run a fresh admission check.
    expected_probes = ['-I - --wait-seconds 30', '-I - --wait-seconds 30 --large-production', '-I - --wait-seconds 30']

    def launch(self, *, mode='offline', repository=True, memory_exit=0, memory_fail_at=1, fail_phase='', original=None):
        if not shutil.which('sh'):
            self.skipTest('requires a POSIX shell')
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            if repository:
                (root/'scripts').mkdir()
                # This file must never be executed or imported by the wrapper.
                (root/'scripts/android_pipeline.py').write_text('raise AssertionError("untrusted checkout helper ran")\n')
                (root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile').mkdir(parents=True)
            (root/'gradlew').write_text(
                'printf "%s\\0" "$@" >> invocations\nprintf "\\n" >> invocations\n' +
                ('case " $* " in *' + fail_phase + '*) exit 7 ;; esac\n' if fail_phase else ''), newline='\n')
            binary = root/'bin'
            binary.mkdir()
            probe = binary/'python3'
            probe.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >> probe-arguments\n'
                             'cat > observed-memory-check.py\n'
                             'if [ "$(wc -l < probe-arguments)" -eq ' + str(memory_fail_at) + ' ]; then exit ' +
                             str(memory_exit) + '; fi\nexit 0\n', newline='\n')
            probe.chmod(0o755)
            (root/'launcher').write_text(profiles.GRADLE_BUILD, newline='\n')
            if original is None:
                original = [':app:testDebugUnitTest', '--tests', 'example.Test.case', '-Pmessage=value with spaces']
            result = subprocess.run([shutil.which('sh'), 'launcher', mode, *original], cwd=root, check=False,
                                    env=dict(os.environ, PATH=str(binary) + os.pathsep + os.environ.get('PATH', '')),
                                    capture_output=True, text=True, timeout=30)
            calls = [[part.decode() for part in row.split(b'\0') if part]
                     for row in (root/'invocations').read_bytes().splitlines()]
            observed = root/'observed-memory-check.py'
            return result, calls, original, observed.read_bytes() if observed.exists() else None, \
                (root/'probe-arguments').read_text().strip() if observed.exists() else None

    def test_android_gradle_releases_each_compiler_before_the_next_offline_phase(self):
        result, calls, original, observed, probe_arguments = self.launch()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(5, len(calls))
        self.assertTrue(all('--offline' in row and '--max-workers=1' in row and '--no-daemon' in row for row in calls))
        self.assertIn(':app:kspDebugKotlin', calls[0])
        self.assertIn(':app:kaptDebugKotlin', calls[1])
        self.assertIn(':app:compileDebugKotlin', calls[2])
        self.assertEqual([':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'], calls[3][3:-1])
        self.assertEqual(original, calls[4][3:-1])
        self.assertFalse(any('org.gradle.jvmargs' in arg for arg in calls[0]))
        self.assertTrue(any('-Xmx6144m' in arg and 'MaxMetaspaceSize=768m' in arg for arg in calls[1]))
        self.assertTrue(any('-Xmx8192m' in arg and 'MaxMetaspaceSize=768m' in arg for arg in calls[2]))
        self.assertEqual(calls[1][-1], calls[3][-1],
                         'The isolated unit compiler needs the admitted 6144/768 MiB compiler budget')
        self.assertTrue(any('-Xmx4096m' in arg and 'MaxMetaspaceSize=768m' in arg for arg in calls[4]))
        self.assertEqual(profiles.PRODUCTION_MEMORY_CHECK.encode(), observed)
        self.assertEqual(self.expected_probes, probe_arguments.splitlines())

    def test_preparation_retains_its_mode_and_generic_repositories_do_not_run_the_probe(self):
        seed_arguments = [':app:assembleDebug', ':app:gatewayPrepareAndroidDependencies', ':app:testDebugUnitTest',
                          '--init-script', '/opt/gateway-prepare-android.gradle', '--no-configuration-cache']
        self.assertIn('gateway-gradle-build prepare ' + ' '.join(seed_arguments), profiles.ANDROID_WARM)
        prepared, calls, original, observed, probe_arguments = self.launch(mode='prepare', original=seed_arguments)
        self.assertEqual(0, prepared.returncode, prepared.stderr)
        self.assertEqual(5, len(calls))
        self.assertTrue(all('--offline' not in row for row in calls))
        self.assertEqual([':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'], calls[3][2:-1])
        self.assertEqual(original, calls[-1][2:-1])
        self.assertTrue(all(':app:assembleDebug' not in row and ':app:gatewayPrepareAndroidDependencies' not in row and
                            ':app:testDebugUnitTest' not in row for row in calls[:-1]))
        self.assertIsNotNone(observed)
        self.assertIn('-Xmx8192m ', calls[2][-1])
        self.assertEqual(calls[1][-1], calls[3][-1])
        self.assertEqual(self.expected_probes, probe_arguments.splitlines())
        generic, calls, original, observed, _ = self.launch(repository=False)
        self.assertEqual(0, generic.returncode, generic.stderr)
        self.assertEqual([['--no-daemon', '--max-workers=1', '--offline', *original]], calls)
        self.assertIsNone(observed)

    def test_direct_unit_compiler_requests_use_the_same_isolated_phase(self):
        for task in (':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'):
            with self.subTest(task=task):
                result, calls, original, _, probe_arguments = self.launch(original=[task, '--no-configuration-cache'])
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(5, len(calls))
                self.assertEqual([':app:compileDebugUnitTestKotlin', ':app:compileDebugUnitTestJavaWithJavac'], calls[3][3:-1])
                self.assertEqual(original, calls[-1][3:-1])
                self.assertTrue(all(':app:testDebugUnitTest' not in row for row in calls))
                self.assertEqual(self.expected_probes, probe_arguments.splitlines())

    def test_assemble_and_lint_do_not_compile_unrequested_unit_tests(self):
        for task in (':app:assembleDebug', ':app:lintDebug'):
            with self.subTest(task=task):
                result, calls, original, _, probe_arguments = self.launch(original=[task, '-Pmessage=value with spaces'])
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(4, len(calls))
                self.assertEqual(original, calls[-1][3:-1])
                self.assertFalse(any('UnitTest' in arg for row in calls for arg in row))
                self.assertEqual(self.expected_probes[:2], probe_arguments.splitlines())

    def test_resource_or_prior_stage_failure_never_starts_production_or_final_phase(self):
        cases = [({'memory_exit': 1}, 1, 1),
                 ({'memory_exit': 1, 'memory_fail_at': 2}, 2, 2),
                 ({'fail_phase': ':app:kaptDebugKotlin'}, 2, 1)]
        for options, expected_calls, expected_probes in cases:
            with self.subTest(options=options):
                result, calls, _, observed, probe_arguments = self.launch(**options)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(expected_calls, len(calls))
                self.assertTrue(all(':app:compileDebugKotlin' not in row and ':app:testDebugUnitTest' not in row for row in calls))
                self.assertEqual(profiles.PRODUCTION_MEMORY_CHECK.encode(), observed)
                self.assertEqual(self.expected_probes[:expected_probes], probe_arguments.splitlines())

    def test_unit_compiler_admission_or_failure_never_starts_packaging_or_tests(self):
        cases = [({'memory_exit': 1, 'memory_fail_at': 3}, 3),
                 ({'fail_phase': ':app:compileDebugUnitTestKotlin'}, 4)]
        original = [':app:assembleDebug', ':app:gatewayPrepareAndroidDependencies', ':app:testDebugUnitTest']
        for options, expected_calls in cases:
            with self.subTest(options=options):
                result, calls, _, observed, probe_arguments = self.launch(mode='prepare', original=original, **options)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(expected_calls, len(calls))
                self.assertIn(':app:compileDebugKotlin', calls[2])
                self.assertTrue(all(not set(original).intersection(row) for row in calls))
                self.assertEqual(profiles.PRODUCTION_MEMORY_CHECK.encode(), observed)
                self.assertEqual(self.expected_probes, probe_arguments.splitlines())

    def test_embedded_memory_probe_matches_reviewed_source_and_keeps_resource_policy(self):
        source = Path(__file__).resolve().parents[2]/'scripts/check_android_compile_memory.py'
        self.assertEqual(source.read_text(encoding='utf-8'), profiles.PRODUCTION_MEMORY_CHECK)
        from v14.workspace_environment import read
        self.assertEqual(8, read({'prepared_environment': {'image_id': 'sha256:' + 'a' * 64}})[2]['memory_gib'])
        self.assertEqual(6, read({})[2]['memory_gib'])
        self.assertEqual(4, read({'prepared_environment': {}, 'workspace_environment': {'memory_gib': 4}})[2]['memory_gib'])

    def test_visible_memory_probe_rejects_eight_gib_unknown_and_swap_only_capacity(self):
        namespace = {'__name__': 'gateway_trusted_memory_contract'}
        exec(compile(profiles.PRODUCTION_MEMORY_CHECK, '<trusted installed memory probe>', 'exec'), namespace)
        mib = 1024 * 1024
        required = 8960 * mib
        values = {
            '/proc/meminfo': 'MemTotal: 16777216 kB\nMemAvailable: 12582912 kB\nSwapTotal: 33554432 kB\nSwapFree: 33554432 kB',
            '/proc/self/cgroup': '0::/worker',
            '/proc/self/mountinfo': '29 23 0:26 / /sys/fs/cgroup rw - cgroup2 cgroup rw',
            '/sys/fs/cgroup/cgroup.controllers': 'memory cpu',
            '/sys/fs/cgroup/worker/memory.max': str(10 * 1024 * mib),
            '/sys/fs/cgroup/worker/memory.current': str(512 * mib),
        }
        for maximum, used, expected in [(10 * 1024 * mib, 512 * mib, 'SUFFICIENT'),
                                         (8 * 1024 * mib, 0, 'INSUFFICIENT'),
                                         (required, 0, 'SUFFICIENT'),
                                         (required, 1, 'INSUFFICIENT')]:
            with self.subTest(maximum=maximum, used=used):
                observations = dict(values, **{'/sys/fs/cgroup/worker/memory.max': str(maximum),
                                              '/sys/fs/cgroup/worker/memory.current': str(used)})
                receipt = namespace['observe'](observations.get)
                self.assertEqual(expected, receipt['status'])
                self.assertEqual(required, receipt['requiredBytes'])
                self.assertFalse(receipt['swapCountsAsHeadroom'])
                self.assertNotIn('/worker', json.dumps(receipt))
        # A container with enough room for the smaller JVM still cannot
        # start production compilation. Swap must never satisfy admission.
        self.assertEqual('INSUFFICIENT', namespace['observe'](values.get, large_production=True)['status'])
        for available, expected in ((11008 * mib - 1, 'INSUFFICIENT'), (11008 * mib, 'SUFFICIENT')):
            observations = dict(values, **{'/sys/fs/cgroup/worker/memory.max': str(available),
                                          '/sys/fs/cgroup/worker/memory.current': '0'})
            receipt = namespace['observe'](observations.get, large_production=True)
            self.assertEqual((8192, 11008 * mib, expected),
                             (receipt['heapMiB'], receipt['requiredBytes'], receipt['status']))
        missing = dict(values)
        del missing['/sys/fs/cgroup/worker/memory.current']
        self.assertEqual('UNKNOWN', namespace['observe'](missing.get)['status'])
