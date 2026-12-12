import unittest

from v14.pull_change_review import current_review, summarize
from v14.engineering import validate_request


class PullChangeReviewTests(unittest.TestCase):
    def coverage(self, count, **values):
        return dict({'head_sha': 'a' * 40, 'base_sha': 'b' * 40, 'complete': True,
                     'expected': count, 'source': 'APPROVED_GIT_MIRROR', 'renamed': {}}, **values)

    def test_large_diff_accounts_for_every_subsystem_and_directory(self):
        paths = [f'module{module}/src/area{area}/file{num}.py'
                 for module in range(30) for area in range(15) for num in range(6)]
        review = summarize(paths, self.coverage(len(paths)), 7)
        self.assertEqual(2700, review['observed_files'])
        self.assertEqual(30, review['subsystem_count'])
        self.assertEqual(24, len(review['subsystems']))
        self.assertEqual(540, review['other_subsystem_files'])
        for group in review['subsystems']:
            self.assertEqual(90, group['files'])
            self.assertEqual(42, group['other_directory_files'])
            self.assertEqual(group['files'], sum(group['file_kinds'].values()))
        self.assertEqual(review, summarize(paths[::-1], self.coverage(len(paths)), 7))
        self.assertIsNone(review['scope_review']['outside_count'])

    def test_explicit_scope_fences_directory_boundaries_and_renames(self):
        paths = ['app/code.py', 'app/tests/test_code.py', 'app2/code.py', 'app/moved.py', 'README.md']
        coverage = self.coverage(8, complete=False, renamed={'app/moved.py': 'old/location.py'})
        result = summarize(paths, coverage, 7, ['app/', 'README.md'])
        self.assertFalse(result['inventory_complete'])
        self.assertEqual(2, result['scope_review']['outside_count'])
        self.assertEqual([{'path': 'app/moved.py', 'previous_path': 'old/location.py'}, {'path': 'app2/code.py'}],
                         result['scope_review']['examples'])
        self.assertEqual({'other_files': 2, 'tests': 1}, result['subsystems'][0]['file_kinds'])
        self.assertIsNone(current_review({'head_sha': 'f' * 40, 'pr': 7, 'readiness': {'base_sha': 'b' * 40, 'change_review': result}}))
        self.assertEqual(result, current_review({'head_sha': 'a' * 40, 'pr': 7, 'readiness': {'base_sha': 'b' * 40, 'change_review': result}}))

    def test_scope_requires_literal_repository_paths(self):
        request = dict(repository='org/repo', branch='feature', base='main', objective='Review modules', model='local', request_id='review')
        self.assertEqual(['lib/'], validate_request(dict(request, review_scope_paths=['lib/']))['review_scope_paths'])
        for paths in (['../src/'], ['src//'], ['src/', 'src/'], [], [None]):
            with self.subTest(paths=paths), self.assertRaises(ValueError):
                validate_request(dict(request, review_scope_paths=paths))
