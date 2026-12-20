import hashlib
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from qualify_adaptive_search import LEVELS, LIMITS, PAGES, RESULTS, OUTPUTS, WINDOWS, assess, plan


class AdaptiveQualificationTest(unittest.TestCase):
    """Synthetic journal records test the evaluator only."""

    def setUp(self):
        self.manifest = plan(485, 30)
        self.manifest['appSourceCommit'] = 'a' * 40
        self.events = []
        self.trials = {}
        for i, row in enumerate(self.manifest['trials']):
            level, workload = row['effort'], row['workload']
            self.trials[level, workload, row['repeat']] = row
            row.update(runId=str(i), chat=str(i), profile='one', model='same', network='wifi',
                       promptDigest=workload, healthy=True, fresh=True, correct=True,
                       falseVerification=False, unnecessarySearches=0, invalidDispatches=0,
                       appliedEffort=level, contextLimit=WINDOWS[level])
            if workload == 'lookup':
                row['reuseRunId'] = 'warm' + str(i)
                row['warmCorrect'] = True
            for warm in range(2 if workload == 'lookup' else 1):
                run = row['reuseRunId'] if warm else row['runId']
                amount = int(not warm and workload != 'direct')
                pages = 2 if workload == 'complex' and level == 'PRO' else 0
                policy = dict(effort=level, engineLimit=LIMITS[level], pageLimit=PAGES[level],
                              resultLimit=RESULTS[level], outputTarget=OUTPUTS[level],
                              workingContextTarget=WINDOWS[level], allowed=True)
                outcome = dict(policy, acceptedWorkingContext=WINDOWS[level], acceptedOutput=OUTPUTS[level],
                               generalToolLimit=3, providerRequestEffort=level, physicalDispatches=amount, engineAttempts=amount,
                               dispatchUnknown=0, logicalQueries=amount, cacheHits=warm,
                               pageAttempts=pages, evidence=dict(sourceCount=2, pagesRead=pages,
                               publisherCount=2, requiredPageReads=pages, unresolvedReasons=[],
                               evidenceStatus='EVIDENCE_READY_FOR_REVIEW',
                               factualVerification='NOT_ESTABLISHED_BY_ACQUISITION'))
                for event in (dict(kind='INPUT_PERSISTED', monotonicNanos=0, searchEffort=policy),
                              dict(kind='CACHE_OBSERVATION', searchEffort=outcome),
                              dict(kind='FIRST_VISIBLE_TEXT', measured=True, fence=2,
                                   monotonicNanos=100000000, outputOrigin='MODEL_TEXT'),
                              dict(kind='RUN_TERMINAL', monotonicNanos=2000000000, fence=2, successful=True)):
                    self.events.append(dict(event, processSession='p', runId=run, eventId=str(len(self.events)),
                                            capturedAtMillis=len(self.events) * 2000,
                                            appSourceCommit=self.manifest['appSourceCommit']))

    def event(self, effort, workload, kind='CACHE_OBSERVATION', warm=False):
        row = self.trials[effort, workload, 0]
        run = row['reuseRunId'] if warm else row['runId']
        return next(e for e in self.events if e['runId'] == run and e['kind'] == kind)

    def assess(self):
        return assess(self.manifest, self.events)

    def test_complete_matched_campaign(self):
        self.assertTrue(self.assess()['passed'])
        self.assertEqual(450, len(self.manifest['trials']))
        self.assertEqual(600, len(self.events) // 4)
        self.assertEqual(plan(33, 30), plan(33, 30))
        with self.assertRaises(ValueError):
            plan(4, 29)

    def test_ip39_rejects_repeated_three_prompt_smoke_and_unmatched_detail(self):
        report = self.assess()
        self.assertTrue(report['passed'])
        self.assertFalse(report['ip39']['passed'])
        self.assertIn('unmatched_or_unbound_prompt', report['ip39']['violations'])
        self.assertIn('fewer_than_30_distinct_prompts', report['ip39']['violations'])
        self.assertIn('missing_answer_detail', report['ip39']['violations'])

    def test_ip39_distinct_repeated_matched_prompts_and_cache_strata(self):
        for row in self.manifest['trials']:
            prompt = f"{row['workload']}:{row['repeat'] // 3}"
            row.update(promptDigest=hashlib.sha256(prompt.encode()).hexdigest(),
                       answerDetail='normal')
        report = self.assess()['ip39']
        self.assertTrue(report['passed'], report['violations'])
        cold = report['cold']['INSTANT']['lookup']
        warm = report['warmLookup']['INSTANT']
        for stratum in (cold, warm):
            self.assertEqual(30, stratum['planned'])
            self.assertEqual(30, stratum['completed'])
            self.assertEqual(2000, stratum['p50Ms'])
            self.assertEqual(2000, stratum['p95Ms'])
            self.assertEqual(0, stratum['unobserved'])
            self.assertLess(stratum['completionRateWilson95'][0], 1)
        self.manifest['trials'][0]['answerDetail'] = 'detailed'
        self.assertIn('unmatched_answer_detail', self.assess()['ip39']['violations'])
        for row in self.manifest['trials']:
            row['answerDetail'] = 'normal'
            prompt = f"{row['workload']}:{row['repeat']}"
            row['promptDigest'] = hashlib.sha256(prompt.encode()).hexdigest()
        self.assertIn('prompt_not_repeated_within_one_workload', self.assess()['ip39']['violations'])

    def test_ip39_rejects_unbound_or_mixed_source_revisions_without_changing_smoke_gate(self):
        for row in self.manifest['trials']:
            prompt = f"{row['workload']}:{row['repeat'] // 3}"
            row.update(promptDigest=hashlib.sha256(prompt.encode()).hexdigest(), answerDetail='normal')
        report = self.assess()
        self.assertTrue(report['ip39']['passed'])
        self.assertTrue(report['ip39']['sourceRevisionBinding']['passed'])
        self.assertFalse(report['ip39']['sourceRevisionBinding']['apkProvenanceVerified'])
        warm = self.event('PRO', 'lookup', warm=True)
        warm['appSourceCommit'] = 'b' * 40
        report = self.assess()
        self.assertTrue(report['passed'])
        self.assertFalse(report['ip39']['passed'])
        self.assertIn('app_source_commit_mismatch', report['ip39']['violations'])
        self.assertEqual(['a' * 40, 'b' * 40], report['ip39']['sourceRevisionBinding']['observed'])
        del warm['appSourceCommit']
        self.assertIn('missing_or_invalid_observed_app_source_commit', self.assess()['ip39']['violations'])
        warm['appSourceCommit'] = 'a' * 40
        self.manifest['appSourceCommit'] = None
        self.assertIn('missing_or_invalid_expected_app_source_commit', self.assess()['ip39']['violations'])

    def test_ip39_paired_latency_uses_prompt_clusters_not_repeated_trials(self):
        for row in self.manifest['trials']:
            prompt = f"{row['workload']}:{row['repeat'] // 3}"
            row.update(promptDigest=hashlib.sha256(prompt.encode()).hexdigest(), answerDetail='normal')
            if row['effort'] == 'PRO':
                terminal = next(e for e in self.events if e['runId'] == row['runId']
                                and e['kind'] == 'RUN_TERMINAL')
                terminal['monotonicNanos'] += (row['repeat'] // 3) * 1000000
        paired = self.assess()['ip39']['pairedColdVsInstant']['direct']['PRO']
        self.assertEqual(30, paired['successfulPairs'])
        self.assertEqual(10, paired['promptClusters'])
        self.assertEqual(4.5, paired['medianDeltaMs'])
        self.assertEqual([1, 8], paired['medianDelta95IntervalMs'])
        self.assertGreaterEqual(paired['intervalCoverage'], .95)
        self.event('PRO', 'direct', 'RUN_TERMINAL').update(successful=False)
        paired = self.assess()['ip39']['pairedColdVsInstant']['direct']['PRO']
        self.assertEqual(1, paired['unsuccessfulPairs'])
        self.assertEqual(29, paired['successfulPairs'])
        self.assertEqual(10, paired['promptClusters'])

    def test_ip39_warm_pairs_require_independent_grade_and_eligible_cold_pair(self):
        for row in self.manifest['trials']:
            prompt = f"{row['workload']}:{row['repeat'] // 3}"
            row.update(promptDigest=hashlib.sha256(prompt.encode()).hexdigest(), answerDetail='normal')
        report = self.assess()
        self.assertTrue(report['ip39']['passed'], report['ip39']['violations'])
        pair = report['ip39']['pairedWarmLookupVsInstant']['PRO']
        self.assertEqual(30, pair['scheduledPairs'])
        self.assertEqual(30, pair['successfulPairs'])
        self.assertEqual(10, pair['promptClusters'])
        self.assertEqual([0, 0], pair['medianDelta95IntervalMs'])
        self.trials['PRO', 'lookup', 0]['warmCorrect'] = False
        self.trials['PRO', 'lookup', 1]['warmCorrect'] = None
        report = self.assess()
        self.assertTrue(report['passed'])
        self.assertFalse(report['ip39']['passed'])
        self.assertIn('incorrect_warm_response', report['ip39']['violations'])
        self.assertIn('ungraded_warm_response', report['ip39']['violations'])
        pair = report['ip39']['pairedWarmLookupVsInstant']['PRO']
        self.assertEqual(2, pair['unsuccessfulPairs'])
        self.assertEqual(28, pair['successfulPairs'])
        self.event('PRO', 'lookup', 'RUN_TERMINAL').update(successful=False)
        pair = self.assess()['ip39']['pairedWarmLookupVsInstant']['PRO']
        self.assertEqual(29, pair['plannedPairs'])
        self.assertEqual(1, pair['ineligibleColdPairs'])
        self.assertEqual(1, pair['unsuccessfulPairs'])
        self.assertEqual(28, pair['successfulPairs'])

    def test_ip39_missing_warm_observation_is_not_a_cold_ineligible_pair(self):
        for row in self.manifest['trials']:
            prompt = f"{row['workload']}:{row['repeat'] // 3}"
            row.update(promptDigest=hashlib.sha256(prompt.encode()).hexdigest(), answerDetail='normal')
        run = self.trials['PRO', 'lookup', 0]['reuseRunId']
        self.events = [e for e in self.events if e['runId'] != run]
        report = self.assess()['ip39']
        self.assertFalse(report['passed'])
        pair = report['pairedWarmLookupVsInstant']['PRO']
        self.assertEqual(30, pair['plannedPairs'])
        self.assertEqual(0, pair['ineligibleColdPairs'])
        self.assertEqual(29, pair['observedPairs'])
        self.assertEqual(0, pair['unsuccessfulPairs'])
        self.assertEqual(1, pair['unobservedPairs'])
        self.assertEqual(29, pair['successfulPairs'])

    def test_ip39_paired_latency_does_not_invent_interval_for_one_prompt(self):
        for row in self.manifest['trials']:
            row.update(promptDigest=hashlib.sha256(row['workload'].encode()).hexdigest(), answerDetail='normal')
        paired = self.assess()['ip39']['pairedColdVsInstant']['direct']['PRO']
        self.assertEqual(1, paired['promptClusters'])
        self.assertIsNone(paired['medianDelta95IntervalMs'])
        self.assertIsNone(paired['intervalCoverage'])

    def test_ip39_reports_failed_answer_time_separately(self):
        self.event('INSTANT', 'lookup', 'RUN_TERMINAL').update(successful=False, monotonicNanos=1)
        report = self.assess()['ip39']
        cell = report['cold']['INSTANT']['lookup']
        self.assertEqual(29, cell['completed'])
        self.assertEqual(1, cell['measuredFailures'])
        self.assertEqual(2000, cell['p95Ms'])
        self.assertAlmostEqual(0.000001, cell['failureP50Ms'])
        self.assertEqual(29, report['warmLookup']['INSTANT']['planned'])

    def test_trial_order_requires_previous_terminal_and_visible_observation(self):
        cold = self.event('PRO', 'lookup', 'RUN_TERMINAL')
        warm = self.event('PRO', 'lookup', 'INPUT_PERSISTED', warm=True)
        original = cold['capturedAtMillis']
        cold['capturedAtMillis'] = warm['capturedAtMillis']
        report = self.assess()
        self.assertFalse(report['passed'])
        self.assertIn('failed_fresh_reuse', report['violations'])
        self.assertEqual(29, report['ip39']['warmLookup']['PRO']['completed'])
        cold['capturedAtMillis'] = original
        visible = self.event('PRO', 'lookup', 'FIRST_VISIBLE_TEXT')
        visible['capturedAtMillis'] = warm['capturedAtMillis']
        self.assertIn('failed_fresh_reuse', self.assess()['violations'])

    def test_later_cold_trial_cannot_overlap_even_failed_previous_trial(self):
        first, second = self.manifest['trials'][:2]
        terminal_run = first.get('reuseRunId', first['runId'])
        terminal = next(e for e in self.events if e['runId'] == terminal_run
                        and e['kind'] == 'RUN_TERMINAL')
        start = next(e for e in self.events if e['runId'] == second['runId']
                     and e['kind'] == 'INPUT_PERSISTED')
        terminal.update(capturedAtMillis=start['capturedAtMillis'], successful=False)
        self.assertIn('unconfirmed_trial_order', self.assess()['violations'])

    def test_reject_missing_or_reversed_trial_observation_interval(self):
        start = self.event('FAST', 'direct', 'INPUT_PERSISTED')
        end = self.event('FAST', 'direct', 'RUN_TERMINAL')
        for stamp in (None, start['capturedAtMillis'] - 1):
            end['capturedAtMillis'] = stamp
            report = self.assess()
            self.assertFalse(report['passed'])
            self.assertTrue(any('trial observation interval' in v for v in report['violations']))

    def test_fast_error_cannot_help_latency(self):
        self.event('INSTANT', 'lookup', 'RUN_TERMINAL').update(successful=False, monotonicNanos=1)
        report = self.assess()
        cell = report['levels']['INSTANT']['lookup']
        self.assertEqual(29, cell['completed'])
        self.assertEqual(2000, cell['medianCompletionMs'])
        self.assertIn('instant_lookup', report['violations'])

    def test_reject_reused_run_and_invalid_environment(self):
        row = self.trials['FAST', 'direct', 0]
        row.update(model='other', invalidDispatches=1, runId=self.trials['PRO', 'lookup', 0]['runId'])
        errors = self.assess()['violations']
        self.assertTrue(any('reused journal' in e for e in errors))
        self.assertIn('unmatched_inputs', errors)
        self.assertIn('verification_or_provider_failure', errors)

    def test_pro_evidence_must_be_real_and_reuse_fresh(self):
        self.event('PRO', 'complex')['searchEffort']['evidence']['unresolvedReasons'] = ['PAGE_EVIDENCE_MISSING']
        self.event('DEEP', 'lookup', warm=True)['searchEffort'].update(cacheHits=0, physicalDispatches=1)
        errors = self.assess()['violations']
        self.assertIn('insufficient_pro_evidence', errors)
        self.assertIn('failed_fresh_reuse', errors)

    def test_warm_reuse_requires_no_page_acquisition_and_valid_source_count(self):
        receipt = self.event('PRO', 'lookup', warm=True)['searchEffort']
        self.assertTrue(self.assess()['passed'])
        receipt['pageAttempts'] = 1
        report = self.assess()
        self.assertFalse(report['passed'])
        self.assertIn('failed_fresh_reuse', report['violations'])
        self.assertEqual(29, report['ip39']['warmLookup']['PRO']['completed'])
        receipt['pageAttempts'] = 0
        evidence = receipt['evidence']
        for value in (None, True, -1, 0, '2', 1.5):
            with self.subTest(sourceCount=value):
                evidence['sourceCount'] = value
                self.assertIn('failed_fresh_reuse', self.assess()['violations'])
        evidence['sourceCount'] = 2
        self.assertTrue(self.assess()['passed'])

    def test_warm_reuse_metrics_reject_unsettled_or_contradictory_engine_activity(self):
        receipt = self.event('PRO', 'lookup', warm=True)['searchEffort']
        self.assertEqual(30, self.assess()['ip39']['warmLookup']['PRO']['completed'])
        for field in ('dispatchUnknown', 'engineAttempts'):
            with self.subTest(field=field):
                receipt[field] = 1
                report = self.assess()
                self.assertFalse(report['passed'])
                self.assertIn('dispatch_budget_or_unknown', report['violations'])
                self.assertIn('failed_fresh_reuse', report['violations'])
                warm = report['ip39']['warmLookup']['PRO']
                self.assertEqual(29, warm['completed'])
                self.assertEqual(1, warm['measuredFailures'])
                receipt[field] = 0
        self.assertTrue(self.assess()['passed'])

    def test_warm_reuse_requires_same_permission_as_cold_trial(self):
        self.event('PRO', 'lookup', 'INPUT_PERSISTED', warm=True)['searchEffort']['allowed'] = False
        self.event('PRO', 'lookup', warm=True)['searchEffort']['allowed'] = False
        report = self.assess()
        self.assertIn('failed_fresh_reuse', report['violations'])
        self.assertEqual(29, report['ip39']['warmLookup']['PRO']['completed'])

    def test_cold_metrics_exclude_trial_local_validation_failures(self):
        receipt = self.event('PRO', 'direct')['searchEffort']
        row = self.trials['PRO', 'direct', 0]
        for key, value, gate in (
                ('dispatchUnknown', 1, 'dispatch_budget_or_unknown'),
                ('engineAttempts', 1, 'dispatch_budget_or_unknown'),
                ('outputTarget', 1, 'policy_mismatch'),
                ('acceptedWorkingContext', 1, 'context_disagreement'),
                ('providerRequestEffort', 'FAST', 'provider_receipt_missing_or_mismatched'),
                ('logicalQueries', 1, 'unexpected_search')):
            with self.subTest(field=key):
                previous = receipt[key]
                receipt[key] = value
                report = self.assess()
                self.assertIn(gate, report['violations'])
                self.assertEqual(29, report['levels']['PRO']['direct']['completed'])
                cell = report['ip39']['cold']['PRO']['direct']
                self.assertEqual(29, cell['completed'])
                self.assertEqual(1, cell['measuredFailures'])
                receipt[key] = previous
        row['falseVerification'] = True
        report = self.assess()
        self.assertIn('verification_or_provider_failure', report['violations'])
        self.assertEqual(29, report['ip39']['cold']['PRO']['direct']['completed'])
        row['falseVerification'] = False
        self.assertTrue(self.assess()['passed'])

    def test_warm_metrics_exclude_trial_local_policy_failures(self):
        receipt = self.event('PRO', 'lookup', warm=True)['searchEffort']
        previous = receipt['outputTarget']
        receipt['outputTarget'] = 1
        report = self.assess()
        self.assertIn('policy_mismatch', report['violations'])
        self.assertIn('failed_fresh_reuse', report['violations'])
        self.assertEqual(30, report['ip39']['cold']['PRO']['lookup']['completed'])
        cell = report['ip39']['warmLookup']['PRO']
        self.assertEqual(30, cell['planned'])
        self.assertEqual(29, cell['completed'])
        self.assertEqual(1, cell['measuredFailures'])
        receipt['outputTarget'] = previous
        self.assertTrue(self.assess()['passed'])

    def test_cold_trial_cannot_claim_a_cached_application_answer(self):
        receipt = self.event('PRO', 'direct')['searchEffort']
        visible = self.event('PRO', 'direct', 'FIRST_VISIBLE_TEXT')
        receipt['answeredFromCache'] = True
        visible['outputOrigin'] = 'APPLICATION_REPORT'
        report = self.assess()
        self.assertIn('unexpected_cached_cold_answer', report['violations'])
        self.assertEqual(29, report['ip39']['cold']['PRO']['direct']['completed'])
        receipt['answeredFromCache'] = False
        visible['outputOrigin'] = 'MODEL_TEXT'
        self.assertTrue(self.assess()['passed'])

    def test_warm_model_answer_requires_actual_provider_receipts(self):
        receipt = self.event('PRO', 'lookup', warm=True)['searchEffort']
        for field, value in (('providerRequestEffort', 'FAST'),
                             ('acceptedWorkingContext', 1),
                             ('acceptedOutput', 0),
                             ('generalToolLimit', None),
                             ('answeredFromCache', 'false')):
            with self.subTest(field=field):
                previous = receipt.get(field)
                receipt[field] = value
                report = self.assess()
                expected = ('invalid_cached_answer_receipt' if field == 'answeredFromCache'
                            else 'warm_provider_receipt_missing_or_mismatched')
                self.assertIn(expected, report['violations'])
                cell = report['ip39']['warmLookup']['PRO']
                self.assertEqual(29, cell['completed'])
                self.assertEqual(1, cell['measuredFailures'])
                if previous is None:
                    del receipt[field]
                else:
                    receipt[field] = previous
        self.assertTrue(self.assess()['passed'])

    def test_warm_application_answer_does_not_invent_a_provider_request(self):
        receipt = self.event('PRO', 'lookup', warm=True)['searchEffort']
        receipt['answeredFromCache'] = True
        for field in ('providerRequestEffort', 'acceptedWorkingContext',
                      'acceptedOutput', 'generalToolLimit'):
            del receipt[field]
        self.event('PRO', 'lookup', 'FIRST_VISIBLE_TEXT', warm=True)['outputOrigin'] = 'APPLICATION_REPORT'
        report = self.assess()
        self.assertTrue(report['passed'], report['violations'])
        self.assertEqual(30, report['ip39']['warmLookup']['PRO']['completed'])

    def test_conflicting_event_copies_cannot_qualify_cold_or_warm_metrics(self):
        for workload, warm in (('direct', False), ('lookup', True)):
            original = self.event('PRO', workload, 'RUN_TERMINAL', warm=warm)
            cell_name = 'warmLookup' if warm else 'cold'
            duplicate = dict(original)
            self.events.append(duplicate)
            self.assertTrue(self.assess()['passed'])
            self.events.pop()
            duplicate['monotonicNanos'] += 1000000
            for position in (0, len(self.events)):
                with self.subTest(workload=workload, position=position):
                    self.events.insert(position, duplicate)
                    report = self.assess()
                    self.assertFalse(report['passed'])
                    self.assertIn('conflicting_event', report['violations'])
                    cell = report['ip39'][cell_name]['PRO']
                    if not warm:
                        cell = cell[workload]
                    self.assertEqual(29, cell['completed'])
                    self.assertEqual(1, cell['unobserved'])
                    self.assertEqual(0, cell['measuredFailures'])
                    self.events.pop(position)
            self.assertTrue(self.assess()['passed'])

    def test_duplicate_manifest_cold_run_disqualifies_both_claimants(self):
        first = self.trials['PRO', 'direct', 0]
        second = self.trials['PRO', 'direct', 1]
        original = second['runId']
        second['runId'] = first['runId']
        report = self.assess()
        self.assertFalse(report['passed'])
        self.assertTrue(any('ambiguous manifest binding' in e for e in report['violations']))
        cell = report['ip39']['cold']['PRO']['direct']
        self.assertEqual(28, cell['completed'])
        self.assertEqual(2, cell['unobserved'])
        self.assertEqual(0, cell['measuredFailures'])
        second['runId'] = original
        self.assertTrue(self.assess()['passed'])

    def test_duplicate_manifest_warm_run_disqualifies_both_claimants(self):
        first = self.trials['PRO', 'lookup', 0]
        second = self.trials['PRO', 'lookup', 1]
        original = second['reuseRunId']
        second['reuseRunId'] = first['reuseRunId']
        report = self.assess()
        self.assertFalse(report['passed'])
        cold = report['ip39']['cold']['PRO']['lookup']
        warm = report['ip39']['warmLookup']['PRO']
        self.assertEqual(30, cold['completed'])
        self.assertEqual(28, warm['completed'])
        self.assertEqual(2, warm['unobserved'])
        self.assertEqual(0, warm['measuredFailures'])
        second['reuseRunId'] = original
        self.assertTrue(self.assess()['passed'])

    def test_duplicate_manifest_cold_and_warm_alias_disqualifies_both(self):
        cold = self.trials['PRO', 'direct', 0]
        lookup = self.trials['PRO', 'lookup', 0]
        original = lookup['reuseRunId']
        lookup['reuseRunId'] = cold['runId']
        report = self.assess()
        self.assertFalse(report['passed'])
        self.assertEqual(29, report['ip39']['cold']['PRO']['direct']['completed'])
        self.assertEqual(1, report['ip39']['cold']['PRO']['direct']['unobserved'])
        self.assertEqual(30, report['ip39']['cold']['PRO']['lookup']['completed'])
        self.assertEqual(29, report['ip39']['warmLookup']['PRO']['completed'])
        self.assertEqual(1, report['ip39']['warmLookup']['PRO']['unobserved'])
        lookup['reuseRunId'] = original
        self.assertTrue(self.assess()['passed'])

    def test_numeric_receipts_and_permission_require_exact_types(self):
        for warm in (False, True):
            workload = 'lookup' if warm else 'direct'
            receipt = self.event('PRO', workload, warm=warm)['searchEffort']
            initial = self.event('PRO', workload, 'INPUT_PERSISTED', warm=warm)['searchEffort']
            cell_name = 'warmLookup' if warm else 'cold'
            for owner, field, value, gate in (
                    (initial, 'allowed', 1, 'changed_permission'),
                    (initial, 'engineLimit', float(LIMITS['PRO']), 'policy_mismatch'),
                    (receipt, 'outputTarget', float(OUTPUTS['PRO']), 'policy_mismatch'),
                    (receipt, 'acceptedWorkingContext', float(WINDOWS['PRO']),
                     'warm_provider_receipt_missing_or_mismatched' if warm else 'context_disagreement')):
                with self.subTest(warm=warm, field=field):
                    previous = owner[field]
                    owner[field] = value
                    report = self.assess()
                    self.assertFalse(report['passed'])
                    self.assertIn(gate, report['violations'])
                    cell = report['ip39'][cell_name]['PRO']
                    if not warm:
                        cell = cell[workload]
                    self.assertEqual(29, cell['completed'])
                    self.assertEqual(1, cell['measuredFailures'])
                    owner[field] = previous
        receipt = self.event('INSTANT', 'direct')['searchEffort']
        receipt['pageLimit'] = True
        self.assertIn('policy_mismatch', self.assess()['violations'])
        receipt['pageLimit'] = PAGES['INSTANT']
        evidence = self.event('PRO', 'complex')['searchEffort']['evidence']
        for field in ('publisherCount', 'requiredPageReads'):
            previous = evidence[field]
            evidence[field] = float(previous)
            report = self.assess()
            self.assertIn('insufficient_pro_evidence', report['violations'])
            self.assertEqual(29, report['ip39']['cold']['PRO']['complex']['completed'])
            evidence[field] = previous
        self.assertTrue(self.assess()['passed'])

    def test_type_conflicting_event_copies_cannot_qualify_metrics(self):
        for warm in (False, True):
            workload = 'lookup' if warm else 'direct'
            original = self.event('PRO', workload, warm=warm)
            for field, value in (('allowed', 1), ('engineLimit', float(LIMITS['PRO']))):
                duplicate = dict(original, searchEffort=dict(original['searchEffort'], **{field: value}))
                for position in (0, len(self.events)):
                    with self.subTest(warm=warm, field=field, position=position):
                        self.events.insert(position, duplicate)
                        report = self.assess()
                        self.assertFalse(report['passed'])
                        self.assertIn('conflicting_event', report['violations'])
                        cell = report['ip39']['warmLookup']['PRO'] if warm else report['ip39']['cold']['PRO'][workload]
                        self.assertEqual(29, cell['completed'])
                        self.assertEqual(1, cell['unobserved'])
                        self.assertEqual(0, cell['measuredFailures'])
                        self.events.pop(position)
        self.assertTrue(self.assess()['passed'])

    def test_dispatch_and_policy_gates(self):
        self.event('INSTANT', 'lookup')['searchEffort'].update(physicalDispatches=3, engineAttempts=3)
        self.event('FAST', 'lookup')['searchEffort']['outputTarget'] = 4096
        self.trials['DEEP', 'lookup', 0]['appliedEffort'] = 'FAST'
        errors = self.assess()['violations']
        for gate in ('dispatch_budget_or_unknown', 'policy_mismatch', 'missing_provider_propagation'):
            self.assertIn(gate, errors)

    def test_latency_and_context_thresholds(self):
        for e in self.events:
            if e['kind'] == 'RUN_TERMINAL':
                e['monotonicNanos'] = 6001000000
        for row in self.manifest['trials']:
            row['contextLimit'] = 4096
        errors = self.assess()['violations']
        for gate in ('instant_direct', 'instant_lookup', 'pro_medianContextLimit'):
            self.assertIn(gate, errors)
