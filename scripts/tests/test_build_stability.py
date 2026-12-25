import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest

from scripts.tests.test_chat_method_size import COMMIT, executable_fixture


ROOT = Path(__file__).resolve().parents[2]


def workflow_steps(name):
    return re.split(r'(?m)^      - ', (ROOT / '.github/workflows' / name).read_text())[1:]


def command(step):
    body = textwrap.dedent(re.split(r'(?m)^        run: [>|][-+]?\n', step, maxsplit=1)[1])
    return ' '.join(body.splitlines()) if '        run: >' in step else body


class BuildStabilityTest(unittest.TestCase):
    def test_real_early_dex_gate_stops_native_and_package_dispatch(self):
        classes = {
            'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner;': {'processToolCalls': 16_446},
            'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunCoordinator;': {'execute': 10},
            'Ldev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl;': {'executePreparedRequest': 10},
        }
        for workflow in ('build-apk.yml', 'ui-review-apk.yml', 'pr-validation.yml'):
            steps = workflow_steps(workflow)
            dex = next(step for step in steps if ':app:mergeProjectDexDebug ' in step)
            gate = next(step for step in steps if 'python3 scripts/check_project_dex.py ' in step)
            native = next(step for step in steps if ':local-gguf-runtime:externalNativeBuildDebug ' in step)
            package = next(step for step in steps if re.search(r':app:assembleDebug\s', step))
            self.assertEqual(sorted(map(steps.index, (dex, gate, native, package))), list(map(steps.index, (dex, gate, native, package))))
            for units, expected_code, expected_calls in ((16_446, 1, 1), (10, 0, 3)):
                with self.subTest(workflow=workflow, units=units), tempfile.TemporaryDirectory() as directory:
                    workspace = Path(directory)
                    (workspace / 'scripts').symlink_to(ROOT / 'scripts', target_is_directory=True)
                    dex_dir = workspace / 'app/build/intermediates/dex/debug/mergeProjectDexDebug/0'
                    dex_dir.mkdir(parents=True)
                    classes['Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner;']['processToolCalls'] = units
                    (dex_dir / 'classes.dex').write_bytes(executable_fixture(classes))
                    (workspace / 'gradlew').write_text(f'#!{sys.executable}\n' + textwrap.dedent('''\
                        import json, sys
                        from pathlib import Path
                        with Path('gradle-calls.jsonl').open('a') as output:
                            output.write(json.dumps(sys.argv[1:]) + '\\n')
                    '''))
                    (workspace / 'gradlew').chmod(0o755)
                    # The test uses the production retry/metrics processes and DEX
                    # parser. Only Gradle itself is a recording fixture. Later
                    # APK audits are outside this dispatch-boundary test.
                    package_command = command(package).splitlines()[0] if 'run: >' in package else next(
                        line for line in command(package).splitlines() if 'python3 scripts/build_metrics.py' in line
                    )
                    body = '\n'.join((command(dex), command(gate), command(native), package_command))
                    result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', body], cwd=workspace,
                                            env=dict(os.environ, GITHUB_SHA=COMMIT,
                                                     GITHUB_STEP_SUMMARY=str(workspace / 'summary.md')),
                                            capture_output=True, text=True, timeout=20)
                    self.assertEqual(expected_code, result.returncode, result.stdout + result.stderr)
                    calls = [json.loads(row) for row in (workspace / 'gradle-calls.jsonl').read_text().splitlines()]
                    self.assertEqual(expected_calls, len(calls))
                    self.assertIn(':app:mergeProjectDexDebug', calls[0])
                    if units == 10:
                        self.assertIn(':local-gguf-runtime:externalNativeBuildDebug', calls[1])
                        self.assertIn(':app:assembleDebug', calls[2])
                    reports = list((workspace / 'build/reports/project-dex').glob('*.json'))
                    self.assertEqual(1, len(reports))
                    self.assertEqual('FAIL' if expected_code else 'PASS', json.loads(reports[0].read_text())['status'])
                    self.assertIn('Project DEX method headroom', (workspace / 'summary.md').read_text())

    def test_failed_candidates_have_separate_artifacts_and_no_qualification_bypass(self):
        for workflow in ('build-apk.yml', 'ui-review-apk.yml', 'pr-validation.yml', 'unsigned-release-build.yml'):
            with self.subTest(workflow=workflow):
                steps = workflow_steps(workflow)
                upload = next(step for step in steps if 'name: unqualified-' in step)
                self.assertIn('if: failure()', upload)
                self.assertIn('${{ github.sha }}-${{ github.run_attempt }}', upload)
                self.assertIn('if-no-files-found: ignore', upload)
                self.assertTrue(any('scripts/check_apk_size.py ' in step for step in steps) or workflow == 'ui-review-apk.yml')
                for step in steps:
                    if 'scripts/check_project_dex.py ' in step:
                        self.assertNotIn('continue-on-error:', step)
                        self.assertNotIn('|| true', step)

    def test_distribution_builds_finish_and_only_same_repository_prs_write_pr_caches(self):
        distribution = (ROOT / '.github/workflows/build-apk.yml').read_text()
        self.assertIn('cancel-in-progress: false', distribution)
        for name in ('build-apk.yml', 'ui-review-apk.yml'):
            text = (ROOT / '.github/workflows' / name).read_text()
            cache = next(line for line in text.splitlines() if 'cache-read-only:' in line)
            self.assertIn("github.event_name", cache)
            self.assertIn("'pull_request'", cache)
            self.assertIn('github.event.pull_request.head.repo.full_name', cache)
            self.assertIn('github.repository', cache)
            self.assertIn('validate-wrappers: true', text)


if __name__ == '__main__':
    unittest.main()
