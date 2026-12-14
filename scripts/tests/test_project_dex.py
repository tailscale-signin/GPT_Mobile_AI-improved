import contextlib
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_project_dex as project
from scripts.tests.test_chat_method_size import COMMIT, executable_fixture


class ProjectDexTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.directory = self.root / 'mergeProjectDexDebug'
        self.directory.mkdir()

    def write(self, units=10, extra=None, name='classes.dex'):
        definitions = {owner: {'executePreparedRequest': units} for owner in project.REQUIRED_CLASSES}
        definitions.update(extra or {})
        data = executable_fixture(definitions)
        path = self.directory / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return data

    def test_actual_code_units_use_the_unchanged_art_boundary(self):
        for units, status in ((14_000, 'PASS'), (16_382, 'PASS'), (16_383, 'FAIL'), (16_446, 'FAIL')):
            with self.subTest(units=units):
                data = self.write(units)
                report = project.inspect_project_dex(self.directory, COMMIT)
                self.assertEqual(status, report['status'], report)
                self.assertEqual(16_383, report['exclusive_max_code_units'])
                self.assertEqual(hashlib.sha256(data).hexdigest(), report['dex_files'][0]['sha256'])
                self.assertEqual(3 if status == 'PASS' else 0, len(report['near_limit_methods']))
                self.assertEqual(units, report['largest_methods'][0]['code_units'])

    def test_renamed_extracted_coroutines_are_measured(self):
        owner = 'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunnerToolStage$invoke$1;'
        self.write(extra={owner: {'invokeSuspend': 20_000}})
        report = project.inspect_project_dex(self.directory, COMMIT)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual(owner, report['oversized_methods'][0]['class'])

    def test_generated_initializer_retains_final_optimized_audit_scope(self):
        self.write(extra={'Lexample/generated/GeneratedSerializer;': {'<clinit>': 20_000}})
        report = project.inspect_project_dex(self.directory, COMMIT)
        self.assertEqual('PASS', report['status'])
        self.assertEqual(4, report['inventory_method_count'])
        self.assertEqual(3, report['method_count'])

    def test_missing_required_class_cannot_be_replaced_by_a_reference(self):
        owner = project.REQUIRED_CLASSES[0]
        definitions = {item: {'execute': 10} for item in project.REQUIRED_CLASSES[1:]}
        (self.directory / 'classes.dex').write_bytes(executable_fixture(definitions, ((owner, 'execute'),)))
        report = project.inspect_project_dex(self.directory, COMMIT)
        self.assertEqual('ERROR', report['status'])
        self.assertIn('Missing application classes', report['errors'][0])

    def test_duplicates_truncation_and_incomplete_inventory_fail(self):
        for defect in ('duplicate', 'truncated', 'gap', 'noncanonical'):
            with self.subTest(defect=defect):
                for path in self.directory.iterdir():
                    path.unlink()
                self.write()
                if defect == 'duplicate':
                    self.write(name='classes2.dex')
                elif defect == 'truncated':
                    path = self.directory / 'classes.dex'
                    path.write_bytes(path.read_bytes()[:-1])
                else:
                    (self.directory / 'classes.dex').rename(self.directory / ('classes3.dex' if defect == 'gap' else 'classes1.dex'))
                self.assertEqual('ERROR', project.inspect_project_dex(self.directory, COMMIT)['status'])

    def test_empty_unknown_revision_and_symlink_inputs_fail(self):
        self.assertEqual('ERROR', project.inspect_project_dex(self.directory, COMMIT)['status'])
        self.write()
        for revision in (None, '', 'main', COMMIT[:-1]):
            self.assertEqual('ERROR', project.inspect_project_dex(self.directory, revision)['status'])
        (self.directory / 'escape').symlink_to(self.root, target_is_directory=True)
        self.assertEqual('ERROR', project.inspect_project_dex(self.directory, COMMIT)['status'])

    def test_nested_agp_output_and_cli_failure_report(self):
        self.write(16_446, name='0/classes.dex')
        output = self.root / 'reports/project-dex.json'
        with contextlib.redirect_stdout(io.StringIO()):
            code = project.main([str(self.directory), '--source-commit', COMMIT, '--report', str(output)])
        self.assertEqual(1, code)
        report = json.loads(output.read_text())
        self.assertEqual('FAIL', report['status'])
        self.assertEqual('0/classes.dex', report['dex_files'][0]['path'])
        self.assertFalse(output.with_suffix('.json.tmp').exists())


if __name__ == '__main__':
    unittest.main()
