"""Attempt identity, chronology and source evidence in the CI repair loop."""
import unittest
from unittest.mock import Mock

import test_gateway_v14_engineering_backend as fixture
from v14.engineering_backend import blob_sha
from v14.engineering_ci_failure import diagnose_attempt, read_log, verified_repair_focus


class ActionableCiTests(unittest.TestCase):
    setUp = fixture.EngineeringBackendTests.setUp
    api = fixture.EngineeringBackendTests.api

    def test_first_actionable_observation_honors_offsets_and_excludes_cancelled_steps(self):
        head = self.job['data']['head_sha']
        selection = dict(repository='owner/repo', head_sha=head, run_id=27, attempt=3)
        reader = Mock()
        run = dict(id=27, run_attempt=3, head_sha=head, status='completed', conclusion='failure',
                   repository={'full_name': 'owner/repo'})
        def entry(number, instant, conclusion='failure'):
            return dict(id=number, name='test', run_id=27, run_attempt=3, head_sha=head,
                        conclusion=conclusion, steps=[dict(number=2, conclusion='cancelled'),
                            dict(number=4, name='test', conclusion=conclusion, completed_at=instant)])
        reader.paged.return_value = [
            entry(2, '2026-12-12T02:00:00Z'), entry(3, '2026-12-12T05:00:00+04:00'),
            entry(4, '2026-12-12T00:01:00Z'), entry(5, '2026-12-12T00:00:00Z', 'cancelled')]
        logs = {2: 'x.kt:5: error: Bad', 3: 'AppTest > testPath[private data] FAILED',
                4: 'process returned 1', 5: 'E: Unable to locate package old'}
        reader.api.side_effect = lambda path, text=False: logs[int(path.split('/')[-2])] if text else run
        report = diagnose_attempt(reader, selection)
        focus = report['first_actionable_failure']
        self.assertEqual((3, 4, 3, 'REPRODUCE_FAILING_TEST'),
                         (focus['job_id'], focus['step_number'], focus['attempt'], focus['action']))
        self.assertTrue(report['log_inventory_complete'])
        self.assertNotIn('private data', str(report))
        self.assertFalse(focus['authorizes_mutation'])
        reader.paged.return_value.extend(entry(n, None) for n in range(6, 9))
        logs.update({6: 'failed', 7: 'failed', 8: 'failed'})
        partial = diagnose_attempt(reader, selection)
        self.assertFalse(partial['log_inventory_complete'])
        self.assertEqual(2, partial['omitted_failed_jobs'])
        self.assertEqual(3, partial['first_actionable_failure']['job_id'])

    def test_compiler_repair_requires_the_same_job_revision_attempt_and_verified_read(self):
        data = self.job['data']
        head = data['head_sha']
        self.pages = [[dict(self.check, conclusion='FAILURE', detailsUrl='https://github.com/owner/repo/actions/runs/17/job/42')]]
        run = dict(id=17, head_sha=head, head_branch='feature/job', run_attempt=3, status='completed', conclusion='failure')
        self.backend.paged = Mock(side_effect=lambda path, *args, **kwargs: [] if '/rules/' in path else [dict(id=42, name='compile', run_id=17, head_sha=head,
                                        run_attempt=3, conclusion='failure', steps=[])])
        def api(path, *args, **kwargs):
            if path.endswith('/runs/17'):
                return run
            if path.endswith('/42/logs'):
                return read_log([b'\x1b[31me: src/Example.', b'kt:2:12 Unresolved reference example\x1b[0m\n',
                                 b'ordinary line\n' * 5000, b'src/A.kt:1: error: later'])
            return self.api(path, *args, **kwargs)
        self.backend.api = api
        data['ci'] = ci = self.backend.inspect(self.job)
        self.assertEqual('src/Example.kt', ci['first_actionable_failure']['path'])
        data['ci_repair_observation'] = dict(job_id=self.job['id'], pr=7, failed_head=head,
                                             failure_fingerprint=ci['failure_fingerprint'])
        file = dict(content='line 1\nline 2', sha=blob_sha('line 1\nline 2'), read_head_sha=head)
        files = {'src/Example.kt': file}
        focus = verified_repair_focus(self.job, files)
        self.assertEqual((file['sha'], 2, 17, 3, 42),
                         (focus['blob_sha'], focus['line'], focus['run_id'], focus['attempt'], focus['job_id']))
        self.assertTrue(focus['requires_ci_recheck'])
        self.assertIsNone(verified_repair_focus(self.job, {}))
        for target, key, value in [(data, 'head_sha', 'b' * 40), (file, 'sha', 'c' * 40),
                                    (data['ci_repair_observation'], 'job_id', 'different'),
                                    (ci, 'pr', 8), (ci['failure_logs'][0], 'attempt', 0),
                                    (ci['failure_logs'][0], 'excerpt', 'other.kt:1: error: wrong')]:
            saved = target[key]
            target[key] = value
            self.assertIsNone(verified_repair_focus(self.job, files), key)
            target[key] = saved
        file.update(content='one\n', sha=blob_sha('one\n'))
        self.assertIsNone(verified_repair_focus(self.job, files))
