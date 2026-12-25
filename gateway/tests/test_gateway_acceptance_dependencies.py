import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import validate_request


class AcceptanceDependencyTests(unittest.TestCase):
    def request(self):
        return {'repository': 'owner/repo', 'branch': 'feature/work', 'base': 'main',
                'objective': 'Implement the accepted requirements', 'model': 'selected', 'request_id': 'stable',
                'acceptance': [{'id': 'next', 'paths': ['file'], 'checks': ['tests'], 'depends_on': ['first']},
                               {'id': 'first', 'paths': ['file'], 'checks': ['tests']}]}

    def test_forward_prerequisites_are_preserved_without_changing_legacy_contracts(self):
        request = self.request()
        original = copy.deepcopy(request)
        self.assertEqual(original['acceptance'], validate_request(request)['acceptance'])
        self.assertEqual(original, request)
        self.assertNotIn('depends_on', validate_request(request)['acceptance'][1])

    def test_unknown_self_duplicate_and_cyclic_prerequisites_are_rejected(self):
        for dependencies in (['missing'], ['next'], ['first', 'first'], 'first', [True], [None]):
            with self.subTest(dependencies=dependencies):
                request = self.request()
                request['acceptance'][0]['depends_on'] = dependencies
                with self.assertRaises(ValueError):
                    validate_request(request)
        request = self.request()
        request['acceptance'][1]['depends_on'] = ['next']
        with self.assertRaisesRegex(ValueError, 'acyclic'):
            validate_request(request)

    def test_pre_merge_work_cannot_wait_on_post_merge_proof(self):
        request = self.request()
        first = request['acceptance'][1]
        first.update(type='RELEASE_PUBLICATION', phase='POST_MERGE', paths=[],
                     evidence=[{'kind': 'artifact', 'name': 'release.zip'}])
        with self.assertRaisesRegex(ValueError, 'Pre-merge'):
            validate_request(request)
        # The inverse is a valid prerequisite and remains part of the contract.
        request['acceptance'][0].pop('depends_on')
        first['depends_on'] = ['next']
        self.assertEqual(['next'], validate_request(request)['acceptance'][1]['depends_on'])


if __name__ == '__main__':
    unittest.main()
