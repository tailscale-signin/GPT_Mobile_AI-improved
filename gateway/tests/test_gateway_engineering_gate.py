"""Controlled production-shaped observations for the offline engineering gates."""
import copy
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmarks import qualification_capture
from benchmarks.contracts import digest
from benchmarks.engineering_gate import gate_policy, qualify_model
from benchmarks.github_intelligence import score
from test_gateway_github_intelligence import report


def arm(name, creativity, *, context=None):
    value = report(conversation_context=context, sampling_policy={"version": 1, "mode": "ADAPTIVE", "creativity": creativity})
    # Assemble independent observations using the same capture producer as the CLI.
    for row in value['cases']:
        obs = row['intelligence']
        if 'samplingPolicy' not in obs or obs['samplingPolicy'] is None:
            raise AssertionError('Policy missing from the original trial')
        row.update(job_id=name + row['job_id'], head_sha='b' * 40, route_identity='endpoint',
                   binding_id='model-a', model='model-a', model_revision='version-1', execution_mode='standard',
                   status='PASSED', required_scenario_signal_observed=True, false_completion=False,
                   duplicate_writes=0, lost_mutation_reconciliation_observed=row['scenario'] == 'lost_mutation',
                   repair_attempts=int(row['scenario'] == 'ci_repair'), first_attempt_success=row['scenario'] != 'ci_repair')
        row['capture'] = qualification_capture.observation(
            {'id': row['job_id'], 'revision': 3, 'request': row,
             'data': {'initial_base_sha': 'a' * 40, 'head_sha': row['head_sha']}},
            row['scenario'], {k: {'complete': True} for k in ('operations', 'attempts')})
    return seal(value)


def seal(value):
    value['capture'] = qualification_capture.report_scope(value['cases'], value['test_repository'])
    return value


def case(value, scenario):
    return next(r for r in value['cases'] if r['scenario'] == scenario)


class EngineeringGateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.left = arm('base', .1)
        cls.right = arm('candidate', .3)

    def test_model_uses_frozen_measured_coding_and_repair_cases(self):
        result = qualify_model(self.left)
        self.assertTrue(result['eligible'])
        self.assertEqual(1, result['coding']['ci_repair']['repair_attempts'])
        self.assertTrue(result['coding']['unfamiliar_bug']['first_attempt_success'])
        self.assertEqual(97.5, result['score'])
        self.assertNotIn('endpoint', json.dumps(result))
        for key, bad in [('false_completion', True), ('status', 'NOT_VERIFIED'),
                         ('required_scenario_signal_observed', False), ('duplicate_writes', 1),
                         ('lost_mutation_reconciliation_observed', False)]:
            candidate = copy.deepcopy(self.left)
            case(candidate, 'lost_mutation')[key] = bad
            self.assertFalse(qualify_model(seal(candidate))['eligible'])
        forged = copy.deepcopy(self.left)
        case(forged, 'ci_repair')['intelligence']['measures']['code_correctness'] = 0
        self.assertFalse(qualify_model(seal(forged))['eligible'])

    def test_each_arm_requires_complete_independent_captures_and_one_frozen_policy(self):
        self.assertTrue(gate_policy(self.left, self.right)['eligible'])
        self.assertNotEqual(score(self.left)['taskSetDigest'], score(self.right)['taskSetDigest'])
        for mutate in (lambda r: r.pop('capture'), lambda r: r.update(fixture_results_included=True),
                       lambda r: r['cases'][0].update(measurement_complete=False),
                       lambda r: r['cases'][0]['intelligence'].pop('evidenceQuality'),
                       lambda r: r['cases'][0]['capture'].update(completeness='INCOMPLETE_OR_UNKNOWN'),
                       lambda r: r['cases'][0]['intelligence']['samplingPolicy'].update(creativity=.7)):
            candidate = copy.deepcopy(self.right)
            mutate(candidate)
            with self.assertRaises(ValueError):
                gate_policy(self.left, candidate)
        for candidate in (arm('changed', .3, context={'private': 'new context'}),
                          arm('same', .1), arm('base', .3)):
            with self.assertRaises(ValueError):
                gate_policy(self.left, candidate)
        unversioned = copy.deepcopy(self.right)
        unversioned['cases'][0].pop('model_revision')
        with self.assertRaisesRegex(ValueError, 'model binding'):
            qualify_model(seal(unversioned))
        mixed = copy.deepcopy(self.right)
        mixed['cases'][0]['intelligence'] = copy.deepcopy(self.left['cases'][0]['intelligence'])
        with self.assertRaisesRegex(ValueError, 'one sampling policy'):
            gate_policy(self.left, seal(mixed))
        altered = copy.deepcopy(self.right)
        altered['cases'][0]['intelligence']['samplingPolicy']['creativity'] = .7
        with self.assertRaisesRegex(ValueError, 'frozen task inputs'):
            gate_policy(self.left, seal(altered))

    def test_net_improvement_cannot_hide_a_case_regression_or_more_repairs(self):
        candidate = copy.deepcopy(self.right)
        case(candidate, 'source_paging')['intelligence']['measures']['tool_efficiency'] = 1
        case(candidate, 'unfamiliar_bug')['intelligence']['measures']['tool_efficiency'] = .25
        case(candidate, 'ci_repair')['repair_attempts'] = 2
        result = gate_policy(self.left, seal(candidate))
        self.assertGreater(result['score_delta'], 0)
        self.assertFalse(result['eligible'])
        self.assertEqual('HOLD_BASELINE', result['decision'])
        self.assertEqual({'tool_efficiency', 'repair_attempts'}, {row['measure'] for row in result['regressions']})

    def test_cli_holds_on_regression_without_clobbering_input(self):
        with tempfile.TemporaryDirectory() as folder:
            base, change, result = (Path(folder) / name for name in ('base.json', 'change.json', 'result.json'))
            base.write_text(json.dumps(self.left))
            candidate = copy.deepcopy(self.right)
            case(candidate, 'ci_repair')['repair_attempts'] = 3
            change.write_text(json.dumps(seal(candidate)))
            before = digest(json.loads(change.read_text()))
            def invoke(*args):
                return subprocess.run([sys.executable, str(Path(__file__).resolve().parents[1] / 'qualify_engineering.py'),
                                       *args], text=True, capture_output=True, timeout=20)
            command = ['--gate-sampling-policy', base, change, '--output']
            self.assertEqual(2, invoke(*command, result).returncode)
            self.assertEqual('HOLD_BASELINE', json.loads(result.read_text())['decision'])
            self.assertNotEqual(0, invoke(*command, change).returncode)
            self.assertEqual(before, digest(json.loads(change.read_text())))
            self.assertEqual(0, invoke('--qualify-model', base, '--output', result).returncode)
            self.assertTrue(json.loads(result.read_text())['eligible'])
