import copy
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_architecture_registry import impact, LEDGER, registry, report


def fixture():
    rows = [dict(id=key, criterion=key, component=key, depends_on=deps, status='PARTIAL', evidence=[])
            for key, deps in [('A01', []), ('A02', ['A01']), ('A03', ['A02']), ('A04', [])]]
    components = {r['id']: dict(source=r['id'] + '.py', test_suite='test_' + r['id'] + '.py') for r in rows}
    return {'areas': {'A': {'requirements': rows}}, 'components': components, 'host_evidence': {}}


class GatewayArchitectureRegistryTest(unittest.TestCase):
    def test_transitive_dependents_survive_a_changed_edge_and_retired_source(self):
        old = fixture()
        new = copy.deepcopy(old)
        rows = new['areas']['A']['requirements']
        rows.pop(0)
        rows[0]['depends_on'] = []
        result = impact(registry(old), registry(new), ['A01.py', 'outside.py'])
        self.assertEqual(['A01', 'A02'], result['direct_requirements'])
        self.assertEqual(['A03'], result['dependent_requirements'])
        self.assertEqual(['A01'], result['retired_requirements'])
        self.assertEqual(['test_A02.py', 'test_A03.py'], result['candidate_test_paths'])
        self.assertEqual(['outside.py'], result['unmapped_paths'])

    def test_staged_tree_selects_receipt_sources_and_ignores_unstaged_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(['git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                                *args], cwd=root, text=True).strip()
            git('init', '-q')
            doc = fixture()
            doc['host_evidence']['e'] = dict(test='extra_test.py', sha256={'observed.py': 'hash', 'extra_test.py': 'hash'})
            doc['areas']['A']['requirements'][0]['evidence'].append('e')
            path = root / LEDGER
            path.parent.mkdir(parents=True)
            path.write_text(json.dumps(doc))
            (root / 'observed.py').write_text('old')
            git('add', '.')
            git('commit', '-qm', 'Initial registry')
            base = git('rev-parse', 'HEAD')
            (root / 'observed.py').write_text('new')
            git('add', 'observed.py')
            path.write_text('{}')
            value = report(root, base, staged=True)
            self.assertEqual(git('write-tree'), value['candidate_tree'])
            self.assertIsNone(value['candidate_commit'])
            self.assertEqual(['A01'], value['impact']['direct_requirements'])
            self.assertEqual(['A02', 'A03'], value['impact']['dependent_requirements'])
            self.assertIn('extra_test.py', value['impact']['candidate_test_paths'])
            self.assertEqual([], report(root, base)['impact']['direct_requirements'])

    def test_unknown_dependency_cannot_disappear_from_the_registry(self):
        doc = fixture()
        doc['areas']['A']['requirements'][0]['depends_on'] = ['unknown']
        with self.assertRaisesRegex(ValueError, 'unknown requirements'):
            registry(doc)

    def test_dependency_cycle_cannot_be_exported_as_valid_impact_data(self):
        doc = fixture()
        doc['areas']['A']['requirements'][0]['depends_on'] = ['A03']
        with self.assertRaisesRegex(ValueError, 'Cyclic requirement'):
            registry(doc)
