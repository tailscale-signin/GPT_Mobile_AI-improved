import copy
import unittest

from benchmarks import qualification_capture as capture


class QualificationCaptureTest(unittest.TestCase):
    def row(self, name, sha='a' * 40):
        job = {'id': name, 'request': {'repository': 'owner/repo', 'source_sha': sha},
               'data': {'head_sha': sha, 'initial_base_sha': 'c' * 40}, 'revision': 1}
        scope = capture.observation(job, name, {key: {'complete': True} for key in ('operations', 'attempts')})
        return {'job_id': name, 'scenario': name, 'repository': 'owner/repo',
                'source_sha': sha, 'head_sha': sha, 'capture': scope}

    def report(self):
        rows = [self.row('first'), self.row('second', 'b' * 40)]
        return {'test_repository': 'owner/repo', 'cases': rows, 'capture': capture.report_scope(rows, 'owner/repo')}

    def test_separate_heads_and_capture_ids_are_preserved(self):
        report = self.report()
        self.assertTrue(capture.consistent(report))
        label = capture.label(report)
        self.assertNotEqual(label['revisions_by_scenario']['first'], label['revisions_by_scenario']['second'])
        self.assertEqual(2, len(set(row['capture']['id'] for row in report['cases'])))

    def test_swapped_modified_partial_and_legacy_rows_cannot_qualify_a_new_capture(self):
        pristine = self.report()
        for change in (lambda row: row.update(head_sha='d' * 40),
                       lambda row: row.update(status='PASSED'),
                       lambda row: row['capture'].update(completeness='INCOMPLETE_OR_UNKNOWN'),
                       lambda row: row.update(capture=self.row('first')['capture']),
                       lambda row: row.pop('capture')):
            report = copy.deepcopy(pristine)
            change(report['cases'][0])
            self.assertFalse(capture.consistent(report))
        self.assertEqual('LEGACY_JOB_BINDINGS', capture.label({'cases': []})['scope'])
