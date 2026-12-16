"""Run the GPU smoke workflow step with controlled package and probe commands."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / '.github/workflows/speech-engine-smoke.yml'
HELPER = Path('scripts/ci/install_ubuntu_audio_packages.sh')


def gpu_step():
    return next(step for step in re.split(r'(?m)^      - ', WORKFLOW.read_text())
                if step.startswith('name: Probe Kokoro GPU vocoder on the Linux host\n'))


@unittest.skipUnless(all(shutil.which(name) for name in ('bash', 'timeout', 'jq')), 'Linux shell tools required')
class SpeechSmokeDependencyWorkflowTest(unittest.TestCase):
    def execute(self, apt_exit, *, failing_stage='install', transient=False):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            binary = root / 'bin'
            binary.mkdir()
            (root / 'artifacts').mkdir()
            os_release = root / 'os-release'
            os_release.write_text('ID=ubuntu\nVERSION_CODENAME=noble\n')
            keyring = root / 'ubuntu-archive-keyring.gpg'
            keyring.touch()
            # The host need not be Ubuntu. Keep the production helper's platform
            # assertions and source generation while pointing at fixture metadata.
            helper = root / HELPER
            helper.parent.mkdir(parents=True)
            helper.write_text((ROOT / HELPER).read_text().replace('/etc/os-release', str(os_release))
                              .replace('/usr/share/keyrings/ubuntu-archive-keyring.gpg', str(keyring)))
            commands = {
                'sleep': 'exit 0\n',
                'sudo': 'exec "$@"\n',
                'dpkg': 'test "$1" = --print-architecture\nprintf "amd64\\n"\n',
                'apt-get': ('stage=install\n'
                            'for arg in "$@"; do\n'
                            '  [[ "$arg" != update ]] || stage=update\n'
                            '  case "$arg" in Dir::Etc::sourcelist=*) cp "${arg#*=}" "$APT_ARGS/sources";; esac\n'
                            'done\n'
                            'printf "%s\\n" "$@" > "$APT_ARGS/$stage"\n'
                            'if [[ "$stage" == update ]]; then\n'
                            '  echo update >> "$APT_ARGS/attempts"\n'
                            '  if [[ "$TRANSIENT" == yes && $(wc -l < "$APT_ARGS/attempts") == 1 ]]; then exit 100; fi\n'
                            'fi\n'
                            '[[ "$stage" != "$FAILING_STAGE" ]] || exit "$APT_EXIT"\n'),
                'clinfo': 'touch "$PROBE_MARKER"\nprintf "fixture OpenCL device\\n"\n',
                'python': 'touch "$SMOKE_MARKER"\nprintf \'{"gpu_dispatch":"fixture"}\\n\' > artifacts/mediapipe-kokoro-gpu.json\n',
            }
            for name, body in commands.items():
                path = binary / name
                path.write_text('#!/bin/bash\nset -eu\n' + body)
                path.chmod(0o755)
            apt_args = root / 'apt-args'
            apt_args.mkdir()
            env = dict(os.environ, TRANSIENT='yes' if transient else 'no', PATH=str(binary) + os.pathsep + os.environ['PATH'],
                       RUNNER_TEMP=str(root), GITHUB_STEP_SUMMARY=str(root / 'summary'),
                       APT_ARGS=str(apt_args), APT_EXIT=str(apt_exit), FAILING_STAGE=failing_stage,
                       PROBE_MARKER=str(root / 'probe'), SMOKE_MARKER=str(root / 'smoke'))
            step = gpu_step()
            block = re.search(r'(?m)^        run: \|\n((?:          .*\n|\n)*)', step)
            self.assertIsNotNone(block)
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', textwrap.dedent(block[1])],
                                    cwd=root, env=env, capture_output=True, text=True, timeout=10)
            expected_attempts = 2 if transient else 3 if failing_stage == 'update' and apt_exit == 100 else 1
            self.assertEqual(['update'] * expected_attempts, (apt_args / 'attempts').read_text().splitlines())
            update = (apt_args / 'update').read_text().splitlines()
            self.assertIn('Acquire::Retries=3', update)
            self.assertIn('APT::Update::Error-Mode=any', update)
            self.assertIn('Dir::Etc::sourceparts=-', update)
            sources = (apt_args / 'sources').read_text().splitlines()
            self.assertEqual(3, len(sources))
            self.assertTrue(all(line.startswith(f'deb [arch=amd64 signed-by={keyring}] https://') for line in sources))
            if failing_stage == 'update' and apt_exit:
                self.assertFalse((apt_args / 'install').exists())
            else:
                arguments = (apt_args / 'install').read_text().splitlines()
                self.assertIn('Acquire::Retries=3', arguments)
                self.assertEqual(['install', 'libegl-mesa0', 'libgl1-mesa-dri', 'ocl-icd-libopencl1', 'pocl-opencl-icd', 'clinfo'],
                                 arguments[arguments.index('-y') + 1:])
            self.assertEqual(apt_exit, result.returncode, result.stdout + result.stderr)
            self.assertEqual(apt_exit == 0, (root / 'probe').exists())
            self.assertEqual(apt_exit == 0, (root / 'smoke').exists())

    def test_transient_index_failure_retries_before_install(self):
        self.execute(0, transient=True)

    def test_successful_install_reaches_the_existing_probe(self):
        self.execute(0)

    def test_exhausted_package_acquisition_stops_before_the_probe(self):
        for exit_code in (100, 124):
            with self.subTest(exit_code=exit_code):
                self.execute(exit_code)

    def test_failed_archive_update_stops_before_install_and_probe(self):
        self.execute(100, failing_stage='update')

    def test_deadline_and_package_verification_remain_strict(self):
        step = gpu_step()
        self.assertIn('timeout-minutes: 8', step)
        self.assertIn(f'timeout --kill-after=10s 150s bash {HELPER}', step)
        self.assertIn('--timeout 300', step)
        for bypass in ('--allow-unauthenticated', 'AllowInsecureRepositories', 'continue-on-error:', '--fix-missing'):
            self.assertNotIn(bypass, step + (ROOT / HELPER).read_text())
