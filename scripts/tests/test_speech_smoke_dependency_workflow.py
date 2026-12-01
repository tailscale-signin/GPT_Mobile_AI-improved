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


def gpu_step():
    return next(step for step in re.split(r'(?m)^      - ', WORKFLOW.read_text())
                if step.startswith('name: Probe Kokoro GPU vocoder on the Linux host\n'))


@unittest.skipUnless(all(shutil.which(name) for name in ('bash', 'timeout', 'jq')), 'Linux shell tools required')
class SpeechSmokeDependencyWorkflowTest(unittest.TestCase):
    def execute(self, apt_exit):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            binary = root / 'bin'
            binary.mkdir()
            (root / 'artifacts').mkdir()
            commands = {
                'sudo': 'exec "$@"\n',
                'apt-get': 'printf "%s\\n" "$@" > "$APT_ARGS"\nexit "$APT_EXIT"\n',
                'clinfo': 'touch "$PROBE_MARKER"\nprintf "fixture OpenCL device\\n"\n',
                'python': 'touch "$SMOKE_MARKER"\nprintf \'{"gpu_dispatch":"fixture"}\\n\' > artifacts/mediapipe-kokoro-gpu.json\n',
            }
            for name, body in commands.items():
                path = binary / name
                path.write_text('#!/bin/bash\nset -eu\n' + body)
                path.chmod(0o755)
            env = dict(os.environ, PATH=str(binary) + os.pathsep + os.environ['PATH'],
                       RUNNER_TEMP=str(root), GITHUB_STEP_SUMMARY=str(root / 'summary'),
                       APT_ARGS=str(root / 'apt-args'), APT_EXIT=str(apt_exit),
                       PROBE_MARKER=str(root / 'probe'), SMOKE_MARKER=str(root / 'smoke'))
            step = gpu_step()
            block = re.search(r'(?m)^        run: \|\n((?:          .*\n|\n)*)', step)
            self.assertIsNotNone(block)
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', textwrap.dedent(block[1])],
                                    cwd=root, env=env, capture_output=True, text=True, timeout=10)
            arguments = (root / 'apt-args').read_text().splitlines()
            self.assertIn('Acquire::Retries=3', arguments)
            self.assertIn('Acquire::http::Timeout=20', arguments)
            self.assertIn('Acquire::https::Timeout=20', arguments)
            self.assertEqual(['libegl-mesa0', 'libgl1-mesa-dri', 'ocl-icd-libopencl1', 'pocl-opencl-icd', 'clinfo'],
                             arguments[arguments.index('-y') + 1:])
            self.assertEqual(apt_exit, result.returncode, result.stdout + result.stderr)
            self.assertEqual(apt_exit == 0, (root / 'probe').exists())
            self.assertEqual(apt_exit == 0, (root / 'smoke').exists())

    def test_successful_install_reaches_the_existing_probe(self):
        self.execute(0)

    def test_exhausted_package_acquisition_stops_before_the_probe(self):
        for exit_code in (100, 124):
            with self.subTest(exit_code=exit_code):
                self.execute(exit_code)

    def test_deadline_and_package_verification_remain_strict(self):
        step = gpu_step()
        self.assertIn('timeout-minutes: 8', step)
        self.assertIn('timeout --kill-after=10s 150s apt-get', step)
        self.assertIn('--timeout 300', step)
        for bypass in ('--allow-unauthenticated', 'AllowInsecureRepositories', 'continue-on-error:', '--fix-missing'):
            self.assertNotIn(bypass, step)
