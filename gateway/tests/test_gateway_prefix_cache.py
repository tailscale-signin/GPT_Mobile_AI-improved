"""Local protocol fixtures prove qualified warm dispatch and isolation failures."""
import copy
from pathlib import Path
import sys
import time
import unittest
from unittest.mock import patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_v13_runtime import GatewayContractError
from gateway_v13_transport import post_chat
from v14.execution_binding import ExecutionBindingError
from v14.prefix_cache import ENGINEERING_SYSTEM_PREFIX, IDENTITY_FIELDS, counters, qualification
import test_gateway_selected_execution as fixtures


class PrefixCachePhysicalTests(unittest.TestCase):
    tearDown = fixtures.SelectedExecutionTests.tearDown
    runtime_for = fixtures.SelectedExecutionTests.runtime_for
    service_for = fixtures.SelectedExecutionTests.service_for

    def setUp(self):
        fixtures.SelectedExecutionTests.setUp(self)
        self.props_overrides = {'build_info': 'qualified-fixture-build', 'total_slots': 1}
        self.slot_task, self.cache_metrics = 0, True
        self.job['data']['head_sha'] = 'a' * 40
        binding, route, capability = self.service.validate_execution(self.job, force=True)
        now = int(time.time() * 1000)
        self.qualified = dict({key: capability[key] for key in IDENTITY_FIELDS}, schema_version=1,
            protocol='LLAMA_CPP_PREFIX_V1', exclusive_gateway=True, cache_ram_mib=0, cache_reuse=0,
            total_slots=1, slot_id=0, cold_cache_zero_verified=True, warm_cache_hit_verified=True,
            evidence_digest='e' * 64, qualified_at_ms=now - 1000, expires_at_ms=now + 3600000)
        self.runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION = self.qualified

    def model(self, evidence=None, role='planner'):
        return self.backend.model(self.job, role, evidence or {})

    def receipts(self):
        return self.store.model_attempts(self.job['id'])

    def test_exact_qualified_private_prefix_reuses_slot_with_complete_prompt_and_full_budget(self):
        self.model({'observation': 'first'})
        self.model({'observation': 'changed suffix'}, role='coding agent')
        self.assertEqual([False, True], [call['body']['cache_prompt'] for call in self.calls])
        self.assertTrue(all(call['body']['id_slot'] == 0 and call['body']['n_cache_reuse'] == 0 for call in self.calls))
        self.assertTrue(all(call['body']['messages'][0]['content'].startswith(ENGINEERING_SYSTEM_PREFIX) for call in self.calls))
        self.assertIn('changed suffix', self.calls[-1]['body']['messages'][-1]['content'])
        self.assertNotEqual(self.calls[0]['body']['messages'], self.calls[1]['body']['messages'])
        cold, warm = self.receipts()
        self.assertEqual(cold['cache']['identity'], warm['cache']['identity'])
        self.assertEqual('QUALIFIED_PRIVATE_PREFIX', warm['cache']['reason'])
        self.assertEqual(128, warm['cache']['cached_tokens'])
        self.assertTrue(warm['cache']['cache_hit'])
        self.assertEqual(12.5, warm['cache']['prefill_ms'])
        self.assertEqual('PROVIDER_REPORTED', warm['cache']['observation_origin'])
        self.assertEqual(300, warm['budget']['input_tokens'])
        self.assertGreaterEqual(warm['reserved_tokens'], 300 + warm['budget']['output_tokens'])

    def test_absent_qualification_and_caller_cache_flags_never_enable_reuse(self):
        del self.runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION
        original = self.runtime.http_post
        def injected(url, **arguments):
            arguments['json'].update(cache_prompt=True, id_slot=99, n_cache_reuse=1024)
            return original(url, **arguments)
        with patch.object(self.runtime, 'http_post', side_effect=injected):
            self.model()
            self.model()
        self.assertTrue(all(call['body']['cache_prompt'] is False and 'id_slot' not in call['body'] for call in self.calls))
        self.assertEqual('PRIVATE_NAMESPACE_NOT_QUALIFIED', self.receipts()[-1]['cache']['reason'])

    def test_scope_source_and_permission_changes_each_force_cold_completion(self):
        self.model()
        self.model()
        self.job['data']['head_sha'] = 'b' * 40
        self.model()
        self.model()
        self.backend.api = lambda *args, **kwargs: {'permissions': {'pull': True, 'push': False}}
        self.model()
        self.assertEqual([False, True, False, True, False], [call['body']['cache_prompt'] for call in self.calls])
        identities = [row['cache']['identity'] for row in self.receipts()]
        self.assertNotEqual(identities[1], identities[2])
        self.assertNotEqual(identities[3], identities[4])

    def test_changed_or_busy_slot_and_expired_qualification_disable_reuse(self):
        self.model()
        self.slot_task += 9  # A request outside this private lease used the backend.
        self.model()
        self.slot_busy = True
        self.model()
        self.slot_busy = False
        self.qualified['expires_at_ms'] = int(time.time() * 1000) - 1
        self.model()
        self.assertEqual([False] * 4, [call['body']['cache_prompt'] for call in self.calls])
        self.assertEqual('SLOT_STATE_UNVERIFIED', self.receipts()[2]['cache']['reason'])
        self.assertEqual('CACHE_QUALIFICATION_EXPIRED', self.receipts()[3]['cache']['reason'])

    def test_unbound_transport_is_cold_and_invalidates_previous_private_eligibility(self):
        self.model()
        with requests.Session() as session:
            response = post_chat(session, self.endpoint + '/v1/chat/completions',
                {'model': 'A', 'messages': [{'role': 'user', 'content': 'unbound'}], 'max_tokens': 100,
                 'cache_prompt': True, 'id_slot': 0, 'n_cache_reuse': 100},
                connect_timeout=2, idle_timeout=2, deadline_seconds=8, cancelled=lambda: False, progress=lambda event: None)
            response.json()
            response.close()
        self.model()
        self.assertEqual([False] * 3, [call['body']['cache_prompt'] for call in self.calls])
        self.assertNotIn('id_slot', self.calls[1]['body'])

    def test_unknown_dispatched_outcome_does_not_replay_or_seed_next_request(self):
        self.model()
        self.disconnect_once = True
        with self.assertRaises(GatewayContractError):
            self.model()
        self.assertEqual(2, len(self.calls))
        self.assertEqual('UNKNOWN_OUTCOME', self.receipts()[-1]['state'])
        self.assertIsNone(self.runtime.selected_prefix_cache.last)
        self.assertIsNone(self.runtime.selected_prefix_cache.pending)
        self.model()  # A separate explicit operation, not transport replay.
        self.assertFalse(self.calls[-1]['body']['cache_prompt'])

    def test_missing_measurement_never_claims_a_hit_or_seeds_reuse(self):
        self.cache_metrics = False
        self.model()
        self.model()
        self.assertEqual([False, False], [call['body']['cache_prompt'] for call in self.calls])
        for receipt in self.receipts():
            self.assertIsNone(receipt['cache']['cached_tokens'])
            self.assertIsNone(receipt['cache']['cache_hit'])
            self.assertEqual('NOT_VERIFIED', receipt['cache']['next_reuse'])

    def test_reuse_on_cold_request_quarantines_qualification_and_withholds_result(self):
        self.cache_metric_override = 128
        with self.assertRaises(ExecutionBindingError) as failure:
            self.model()
        self.assertEqual('EXECUTION_CACHE_ISOLATION_UNVERIFIED', failure.exception.code)
        self.assertTrue(failure.exception.dispatched)
        self.assertEqual('FAILED', self.receipts()[-1]['state'])
        self.assertIsNone(self.runtime.selected_prefix_cache.last)
        del self.cache_metric_override
        self.model()
        self.assertFalse(self.calls[-1]['body']['cache_prompt'])
        self.assertEqual('CACHE_QUALIFICATION_CONTRADICTED', self.receipts()[-1]['cache']['reason'])

    def test_durable_receipt_failure_cannot_prime_a_cache(self):
        original = self.store.record_model_attempt
        def record(job, receipt):
            if receipt['state'] == 'COMPLETED':
                raise OSError('injected receipt checkpoint failure')
            return original(job, receipt)
        with patch.object(self.store, 'record_model_attempt', side_effect=record):
            with self.assertRaises(OSError):
                self.model()
        self.assertEqual(1, len(self.calls))
        self.assertIsNone(self.runtime.selected_prefix_cache.last)
        self.assertIsNone(self.runtime.selected_prefix_cache.pending)

    def test_recovered_binding_and_job_remain_exact_but_cache_starts_cold_after_restart(self):
        self.model()
        self.model()
        self.store.complete(self.job, self.job['_execution_lease'], 'READ', {})
        runtime = self.runtime_for('boot-two')
        runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION = copy.deepcopy(self.qualified)
        store, backend, service = self.service_for(runtime)
        binding = service.prepare_binding('owner', fixtures.selected(self.endpoint))['binding']
        self.assertEqual(self.binding, binding)
        recovered = store.claim(self.job['id'])[0]
        backend.model(recovered, 'planner', {})
        self.assertEqual([False, True, False], [call['body']['cache_prompt'] for call in self.calls])
        receipt = store.model_attempts(self.job['id'])[-1]
        self.assertEqual('boot-two', receipt['boot_id'])
        self.assertEqual(self.binding['binding_id'], receipt['binding_id'])
        self.assertEqual('VERIFIED', receipt['identity_status'])

    def test_every_identity_and_isolation_dimension_is_required(self):
        binding, route, capability = self.service.validate_execution(self.job, force=True)
        for key in IDENTITY_FIELDS:
            changed = copy.deepcopy(self.qualified)
            changed[key] = 'different'
            self.runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION = changed
            self.assertIsNone(qualification(self.runtime, route, capability)[0], key)
        for change in ({'cache_ram_mib': 8192}, {'exclusive_gateway': False}, {'slot_id': 1},
                       {'total_slots': 2}, {'cache_reuse': 64}, {'warm_cache_hit_verified': False},
                       {'cold_cache_zero_verified': False}, {'evidence_digest': 'unverified'}):
            self.runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION = dict(self.qualified, **change)
            self.assertIsNone(qualification(self.runtime, route, capability)[0], change)
        self.runtime.GATEWAY_PREFIX_CACHE_QUALIFICATION = self.qualified
        self.assertIsNone(qualification(self.runtime, dict(route, endpoint='http://10.0.0.2'), capability)[0])
        self.assertIsNone(qualification(self.runtime, route, dict(capability, total_slots=2))[0])

    def test_invalid_or_conflicting_cache_telemetry_is_not_measurement(self):
        for value in (-1, True, '128', None, 2097153):
            self.assertIsNone(counters({'timings': {'cache_n': value}})['cached_tokens'])
        self.assertIsNone(counters({'timings': {'cache_n': 1}, 'usage': {'prompt_tokens_details': {'cached_tokens': 2}}})['cached_tokens'])


if __name__ == '__main__':
    unittest.main()
