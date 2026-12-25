import contextlib
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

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

    def baseline(self, report):
        path = self.root / 'baseline.json'
        path.write_text(json.dumps(report))
        return {'baseline': path, 'baseline_commit': COMMIT,
                'baseline_sha256': hashlib.sha256(path.read_bytes()).hexdigest()}

    def test_tiers_warning_and_rejection_headroom_are_independent(self):
        for units, tier in ((11999, 'healthy'), (12000, 'refactor'), (13999, 'refactor'),
                            (14000, 'critical'), (16382, 'critical'), (16383, 'oversized')):
            with self.subTest(units=units):
                self.write(units)
                report = project.inspect_project_dex(self.directory, COMMIT)
                row = report['largest_methods'][0]
                self.assertEqual(tier, row['headroom_tier'])
                self.assertEqual(12000 - units, row['code_units_before_target'])
                self.assertEqual(14000 - units, row['code_units_before_warning'])
                self.assertEqual(16383 - units, row['code_units_before_rejection'])
                self.assertEqual(3, report['headroom_counts'][tier])
                self.assertEqual('FAIL' if units == 16383 else 'PASS', report['status'])

    def test_without_a_baseline_growth_is_unknown_and_all_methods_are_retained(self):
        self.write(extra={project.REQUIRED_CLASSES[0]: {f'execute{i}': 50 for i in range(40)}})
        report = project.inspect_project_dex(self.directory, COMMIT)
        self.assertEqual('PASS', report['status'])
        self.assertEqual('NOT_SUPPLIED', report['comparison']['status'])
        self.assertEqual(42, len(report['method_sizes']))
        self.assertEqual(25, len(report['largest_methods']))
        self.assertNotIn('delta_code_units', report['largest_methods'][0])
        self.assertIn('Baseline: **unknown**', project.summary_text(report))

    def test_pinned_baseline_compares_actual_overloads_without_inventing_rename_growth(self):
        owner = 'Ldev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver;'
        self.write(11900, extra={owner: {('resolve', '()V'): 500, ('resolve', '(I)V'): 12000, 'removed': 10}})
        selected = self.baseline(project.inspect_project_dex(self.directory, COMMIT))
        self.write(14000, extra={owner: {('resolve', '()V'): 1500, ('resolve', '(I)V'): 11000, 'new': 15000}})
        report = project.inspect_project_dex(self.directory, 'f' * 40, **selected)
        self.assertEqual('PASS', report['status'], report)
        comparison = report['comparison']
        self.assertEqual('COMPARED', comparison['status'])
        self.assertEqual(COMMIT, comparison['baseline_source_commit'])
        self.assertEqual(5, comparison['matched_methods'])
        self.assertEqual(4, comparison['increased_methods'])
        self.assertEqual(1, comparison['decreased_methods'])
        self.assertEqual(1, comparison['new_method_identities'])
        self.assertEqual(1, comparison['removed_method_identities'])
        actual = {row['signature']: row for row in report['largest_methods'] if row['method'] == 'resolve'}
        self.assertEqual(1000, actual['()V']['delta_code_units'])
        self.assertEqual(-1000, actual['(I)V']['delta_code_units'])
        new = next(row for row in report['largest_methods'] if row['method'] == 'new')
        self.assertIsNone(new['baseline_code_units'])
        self.assertIsNone(new['delta_code_units'])
        self.assertEqual('NEW_IDENTITY', new['baseline_match'])

    def test_missing_stale_or_tampered_baseline_pins_fail_closed(self):
        self.write()
        selected = self.baseline(project.inspect_project_dex(self.directory, COMMIT))
        cases = (
            dict(selected, baseline_commit=None), dict(selected, baseline_sha256=None),
            dict(selected, baseline_commit='main'), dict(selected, baseline_commit='f' * 40),
            dict(selected, baseline_sha256='0' * 64), dict(selected, baseline=None),
        )
        for candidate in cases:
            with self.subTest(candidate=candidate):
                report = project.inspect_project_dex(self.directory, 'f' * 40, **candidate)
                self.assertEqual('ERROR', report['status'])
                self.assertEqual('PASS', report['dex_measurement_status'])
                self.assertEqual(3, report['method_count'])
                self.assertTrue(report['errors'])

    def test_malformed_or_incompatible_baselines_cannot_be_selected(self):
        self.write()
        original = project.inspect_project_dex(self.directory, COMMIT)
        cases = [dict(original, schema_version=1), dict(original, schema_version=2.0), dict(original, status='FAIL'),
                 dict(original, errors=['failed']), dict(original, oversized_methods=[{}]),
                 dict(original, scope_fingerprint='0' * 64), dict(original, build_variant='release'),
                 dict(original, exclusive_max_code_units=20000), dict(original, method_count=2),
                 dict(original, method_sizes=original['method_sizes'][:1]),
                 dict(original, method_sizes=original['method_sizes'] * 2, method_count=6),
                 dict(original, dex_files=[]), dict(original, inventory_method_count=2)]
        for key, value in (('code_units', True), ('code_units', 16383), ('signature', '(V)V'),
                           ('signature', '()'), ('class', 'Lunrelated/Other;'), ('method', '')):
            candidate = copy.deepcopy(original)
            candidate['method_sizes'][0][key] = value
            cases.append(candidate)
        for index, candidate in enumerate(cases):
            with self.subTest(case=index):
                report = project.inspect_project_dex(self.directory, 'f' * 40, **self.baseline(candidate))
                self.assertEqual('ERROR', report['status'])
                self.assertEqual('PASS', report['dex_measurement_status'])

    def test_baseline_error_preserves_actual_oversized_measurement(self):
        self.write()
        selected = self.baseline(project.inspect_project_dex(self.directory, COMMIT))
        selected['baseline_sha256'] = '0' * 64
        self.write(17000)
        report = project.inspect_project_dex(self.directory, 'f' * 40, **selected)
        self.assertEqual('ERROR', report['status'])
        self.assertEqual('FAIL', report['dex_measurement_status'])
        self.assertEqual(17000, report['oversized_methods'][0]['code_units'])

    def test_duplicate_json_keys_and_missing_artifacts_fail_closed(self):
        self.write()
        selected = self.baseline(project.inspect_project_dex(self.directory, COMMIT))
        path = selected['baseline']
        path.write_text(path.read_text().replace('"status": "PASS"', '"status": "FAIL", "status": "PASS"', 1))
        selected['baseline_sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
        report = project.inspect_project_dex(self.directory, 'f' * 40, **selected)
        self.assertEqual('ERROR', report['status'])
        self.assertIn('Duplicate key', report['errors'][0])
        path.unlink()
        report = project.inspect_project_dex(self.directory, 'f' * 40, **selected)
        self.assertEqual('ERROR', report['status'])

    def test_cli_retains_complete_inventory_but_prints_bounded_diagnostics_and_summary(self):
        self.write(14000)
        output = self.root / 'report.json'
        summary = self.root / 'summary.md'
        stdout = io.StringIO()
        with contextlib.redirect_stdout(stdout):
            code = project.main([str(self.directory), '--source-commit', COMMIT,
                                 '--report', str(output), '--summary', str(summary)])
        self.assertEqual(0, code)
        self.assertEqual(3, len(json.loads(output.read_text())['method_sizes']))
        self.assertNotIn('method_sizes', json.loads(stdout.getvalue()))
        self.assertIn('critical', summary.read_text())
        self.assertIn('Baseline: **unknown**', summary.read_text())
        self.assertIn('0 / 2,383', summary.read_text())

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
        with contextlib.redirect_stdout(io.StringIO()), patch.dict(os.environ, {
            'GITHUB_STEP_SUMMARY': str(self.root / 'failure-summary.md'),
        }):
            code = project.main([str(self.directory), '--source-commit', COMMIT, '--report', str(output)])
        self.assertEqual(1, code)
        report = json.loads(output.read_text())
        self.assertEqual('FAIL', report['status'])
        self.assertEqual('0/classes.dex', report['dex_files'][0]['path'])
        self.assertFalse(output.with_suffix('.json.tmp').exists())


if __name__ == '__main__':
    unittest.main()
