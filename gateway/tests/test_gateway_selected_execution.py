import copy
import json
import os
import sqlite3
import sys
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_v13_transport import post_chat
from v14.engineering import EngineeringService, EngineeringStore
from v14.engineering_backend import GitHubEngineeringBackend
from v14.execution_binding import ExecutionBindingError
from v14.inference_budget import compact_evidence, fit_engineering_payload, plan_tokens
from v14.inference_scheduler import FairInferenceScheduler
from v14.debug import DebugLogStore, current_diagnostic_capture, current_diagnostic_trace


def selected(endpoint, model='A'):
    return {'profile_uid': 'profile-A', 'profile_revision': 'revision-1',
            'provider_connection_id': 'connection-A', 'provider_connection_revision': 'revision-1',
            'provider_kind': 'LLAMA', 'configured_endpoint': endpoint, 'requested_model_id': model,
            'generation_parameters': {'temperature': 0.1, 'max_tokens': 1000},
            'privacy_scope': 'repository-owner/repo', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}


class SelectedExecutionTests(unittest.TestCase):
    def test_identical_binding_preparation_is_idempotent_under_concurrent_retries(self):
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: self.service.prepare_binding('owner', selected(self.endpoint)), range(6)))
        self.assertTrue(all(item['binding_reused'] for item in results))
        self.assertEqual({self.binding['binding_id']}, {item['binding']['binding_id'] for item in results})
        self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_bindings').fetchone()[0]))
        self.assertEqual([], self.calls)
        self.service.bindings.revoke('owner', self.binding['binding_id'])
        with self.assertRaises(ExecutionBindingError) as error:
            self.service.prepare_binding('owner', selected(self.endpoint))
        self.assertEqual('EXECUTION_BINDING_REVOKED', error.exception.code)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.debug_stores = []
        self.token_requests = []
        self.calls, self.answer_model, self.empty_once, self.template_failure = [], 'A', False, False
        fixture = self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, data, status=200):
                raw = json.dumps(data).encode()
                self.send_response(status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                if self.path.startswith('/v1/models'):
                    return self.reply({'data': [{'id': 'A', 'context_length': 1048576}]})
                if self.path == '/api/tags':
                    return self.reply({'models': [fixture.ollama_tag]})
                if self.path == '/api/ps':
                    return self.reply({'models': [{'model': 'A', 'digest': 'a' * 64, 'context_length': 32768}]})
                if self.path.startswith('/props'):
                    return self.reply({'model_alias': 'A', 'model_sha256': 'weights-A', 'chat_template': 'template-A',
                                       'default_generation_settings': {'n_ctx': 32768}, **getattr(fixture, 'props_overrides', {})})
                if self.path.startswith('/slots') and hasattr(fixture, 'slot_task'):
                    return self.reply([{'id': 0, 'id_task': fixture.slot_task, 'n_ctx': 32768,
                                        'is_processing': getattr(fixture, 'slot_busy', False)}])
                return self.reply({}, 404)

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
                if self.path == '/api/show':
                    return self.reply({'details': {'format': 'gguf'}, 'model_info': {'general.architecture': 'llama'}})
                if self.path == '/v1/chat/completions/input_tokens':
                    fixture.token_requests.append(body)
                    return self.reply({'input_tokens': 300})
                if self.path != '/v1/chat/completions':
                    return self.reply({}, 404)
                fixture.calls.append({'path': self.path, 'body': body, 'headers': dict(self.headers)})
                if getattr(fixture, 'remote_stream', False):
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream')
                    self.end_headers()
                    self.wfile.write(b'data: {"model":"A","remote_model":"upstream","choices":[]}\n\n'
                                     b'data: {"model":"A","choices":[{"delta":{"content":"{}"},"finish_reason":"stop"}]}\n\n'
                                     b'data: [DONE]\n\n')
                    return
                if hasattr(fixture, 'slot_task'):
                    fixture.slot_task += 1
                if getattr(fixture, 'disconnect_once', False):
                    fixture.disconnect_once = False
                    self.close_connection = True
                    return
                if getattr(fixture, 'rate_limit', False):
                    return self.reply({'error': {'message': 'Too many requests'}}, 429)
                if fixture.template_failure:
                    return self.reply({'error': {'code': 500, 'type': 'server_error',
                                                'message': 'Jinja Exception: System message must be at the beginning.'}}, 500)
                content = '' if fixture.empty_once else '{"plan":"checked","paths":[],"approved":true,"issues":[]}'
                content = getattr(fixture, 'response_content', content)
                fixture.empty_once = False
                result = {'model': fixture.answer_model, 'choices': [{'finish_reason': 'stop', 'message': {'role': 'assistant', 'content': content}}],
                          'usage': {'prompt_tokens': 300, 'completion_tokens': 10, 'total_tokens': 310}}
                if getattr(fixture, 'remote_response', False):
                    result['remote_host'] = 'private-backend.example'
                if getattr(fixture, 'replace_on_retry', False):
                    fixture.props_overrides['remote_model'] = 'upstream'
                if getattr(fixture, 'cache_metrics', False):
                    cached = getattr(fixture, 'cache_metric_override', 128 if body.get('cache_prompt') is True else 0)
                    result['usage']['prompt_tokens_details'] = {'cached_tokens': cached}
                    result['timings'] = {'cache_n': cached, 'prompt_n': 172 if cached else 300, 'prompt_ms': 12.5 if cached else 30.0}
                return self.reply(result)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.endpoint = 'http://127.0.0.1:' + str(self.server.server_port)
        self.runtime = self.runtime_for('boot-one')
        self.store, self.backend, self.service = self.service_for(self.runtime)
        admitted = self.service.prepare_binding('owner', selected(self.endpoint))
        self.binding = admitted['binding']
        self.request = {'repository': 'owner/repo', 'branch': 'feature/job', 'base': 'main',
                        'objective': getattr(self, 'accepted_objective', 'Repair tests'),
                        'model': 'A', 'profile_id': 'profile-A', 'request_id': 'one', 'execution_binding_id': self.binding['binding_id']}
        self.job = self.store.claim(self.store.create('owner', self.request)['id'])[0]

    def local_job(self, provider='LLAMA'):
        selection = selected(self.endpoint)
        selection['required_capability_policy'].append('LOCAL_ONLY')
        selection['provider_kind'] = provider
        admission = self.service.prepare_binding('owner', selection)
        self.assertIn('LOCAL_ONLY', admission['capabilities']['supported'])
        binding = admission['binding']
        self.assertNotEqual(self.binding['binding_id'], binding['binding_id'])
        request = dict(self.request, request_id='strict-' + provider, execution_binding_id=binding['binding_id'])
        return self.store.claim(self.store.create('owner', request)['id'])[0]

    def test_local_only_refuses_nonlocal_origin_before_metadata_and_requires_exact_local_weights(self):
        with patch.object(self.runtime, 'LLAMA_BASE', 'https://remote.example'), patch.object(self.service.capabilities, '_json') as metadata:
            selection = selected(self.runtime.LLAMA_BASE)
            selection['required_capability_policy'].append('LOCAL_ONLY')
            with self.assertRaises(ExecutionBindingError) as error:
                self.service.prepare_binding('owner', selection)
            self.assertEqual('EXECUTION_PRIVACY_BLOCKED', error.exception.code)
            metadata.assert_not_called()
        for overrides in ({}, {'model_path': r'\\share\weights.gguf'},
                          {'model_path': 'A.gguf', 'model_alias': 'B'}, {'model_path': 'A.gguf', 'remote_host': 'remote'}):
            self.props_overrides = overrides
            with self.subTest(props=overrides), self.assertRaises(ExecutionBindingError) as error:
                self.local_job()
            self.assertEqual('EXECUTION_PRIVACY_BLOCKED', error.exception.code)
        self.assertEqual([], self.token_requests + self.calls)

    def test_local_only_pins_tokenizer_and_inference_even_when_host_proxy_is_configured(self):
        self.props_overrides = {'model_path': r'D:\models\weights.gguf'}
        with patch.dict(os.environ, {'HTTP_PROXY': 'http://127.0.0.1:1', 'http_proxy': 'http://127.0.0.1:1',
                                     'NO_PROXY': '', 'no_proxy': ''}):
            job = self.local_job()
            self.assertEqual(300, self.service.count_context_tokens(job, 'export')[0])
            self.backend.model(job, 'planner', {})
        self.assertEqual(['A'], [call['body']['model'] for call in self.calls])
        self.assertTrue(self.token_requests)
        attempt, = self.store.model_attempts(job['id'])
        self.assertTrue(attempt['local_only'])
        self.assertEqual('VERIFIED', attempt['identity_status'])
        self.assertNotIn('weights.gguf', json.dumps(attempt))

    def test_local_only_rechecks_weights_before_repair_dispatch(self):
        self.props_overrides = {'model_path': 'A.gguf'}
        job = self.local_job()
        self.empty_once = self.replace_on_retry = True
        with self.assertRaises(ExecutionBindingError) as error:
            self.backend.model(job, 'planner', {})
        self.assertEqual('EXECUTION_PRIVACY_BLOCKED', error.exception.code)
        self.assertEqual(1, len(self.calls))
        self.assertEqual('PRECHECK_REJECTED', self.store.model_attempts(job['id'])[-1]['state'])

    def test_local_only_does_not_reuse_a_cached_proof_for_token_counting(self):
        self.props_overrides = {'model_path': 'A.gguf'}
        job = self.local_job()
        self.props_overrides['remote_host'] = 'remote'
        for call in (lambda: self.service.count_context_tokens(job, 'export'),
                     lambda: self.backend.model(job, 'planner', {})):
            with self.assertRaises(ExecutionBindingError) as error:
                call()
            self.assertEqual('EXECUTION_PRIVACY_BLOCKED', error.exception.code)
        self.assertEqual([], self.token_requests + self.calls)

    def test_local_only_ollama_requires_installed_and_loaded_digest_agreement(self):
        self.ollama_tag = {'name': 'A', 'digest': 'sha256:' + 'a' * 64, 'details': {'format': 'gguf'}, 'size': 100}
        job = self.local_job('OLLAMA')
        self.backend.model(job, 'planner', {})
        for overrides in ({'digest': 'b' * 64}, {'remote_model': 'upstream'}):
            with patch.dict(self.ollama_tag, overrides), self.assertRaises(ExecutionBindingError) as error:
                self.service.bindings.validate('owner', job['request']['execution_binding_id'], force=True)
            self.assertEqual('EXECUTION_PRIVACY_BLOCKED', error.exception.code)
        self.assertEqual(1, len(self.calls))

    def test_local_only_rejects_remote_json_and_early_sse_markers_even_with_matching_alias(self):
        self.props_overrides = {'model_path': 'A.gguf'}
        job = self.local_job()
        for self.remote_stream in (False, True):
            self.remote_response = True
            with self.subTest(stream=self.remote_stream), self.assertRaises(ExecutionBindingError) as error:
                self.backend.model(job, 'planner', {})
            self.assertEqual('EXECUTION_RESPONSE_IDENTITY_CONTRADICTED', error.exception.code)
            self.assertEqual('CONTRADICTED', job['data']['execution_integrity'])
            attempt = self.store.model_attempts(job['id'])[-1]
            self.assertEqual('FAILED', attempt['state'])
            self.assertNotIn('private-backend.example', json.dumps(attempt))
        self.assertEqual(2, len(self.calls))

    def test_public_model_handshake_observes_loaded_allocation_without_claiming_catalog_or_output_limits(self):
        observed = self.service.capabilities.selected_model('A')
        self.assertTrue(observed['limitsVerified'])
        self.assertEqual(32768, observed['contextTokens'])
        self.assertNotEqual(1048576, observed['contextTokens'])
        self.assertIsNone(observed['maxOutputTokens'])
        self.assertEqual('context_capacity', observed['outputLimitSource'])
        self.assertEqual('A', observed['requestedModel'])
        self.assertEqual('A', observed['reportedModel'])
        self.assertEqual('GATEWAY_OBSERVED_PROVIDER_METADATA', observed['evidenceOrigin'])
        self.assertNotIn('tokenizer_endpoint', observed)
        self.assertNotIn('backend_endpoint_identity', observed)
        self.assertEqual([], self.calls)

    def test_public_model_handshake_never_substitutes_a_different_catalog_model(self):
        observed = self.service.capabilities.selected_model('B')
        self.assertFalse(observed['limitsVerified'])
        self.assertEqual('EXECUTION_MODEL_UNAVAILABLE', observed['failureCode'])
        self.assertNotIn('contextTokens', observed)
        self.assertNotIn('reportedModel', observed)
        self.assertEqual([], self.calls)

    def test_public_model_handshake_leaves_ambiguous_router_allocation_unconfirmed(self):
        self.service.capabilities.cache.clear()
        with patch.object(self.service.capabilities, '_json', side_effect=[
            {'data': [{'id': 'A'}, {'id': 'B'}]},
            {'default_generation_settings': {'n_ctx': 8192}, 'max_output_tokens': 1024},
        ]):
            observed = self.service.capabilities.selected_model('A')
        self.assertFalse(observed['limitsVerified'])
        self.assertEqual('EXECUTION_MODEL_IDENTITY_INVALID', observed['failureCode'])
        self.assertNotIn('contextTokens', observed)
        self.assertNotIn('reportedModel', observed)
        self.assertEqual([], self.calls)

    def test_public_model_handshake_confirms_explicit_output_limits_and_rejects_loaded_identity_mismatch(self):
        for reported in ('A', 'different-loaded-model'):
            self.service.capabilities.cache.clear()
            with patch.object(self.service.capabilities, '_json', side_effect=[
                {'data': [{'id': 'A', 'context_length': 1048576}]},
                {'model_alias': reported, 'default_generation_settings': {'n_ctx': 8192}, 'max_output_tokens': 1024},
            ]):
                observed = self.service.capabilities.selected_model('A')
            self.assertEqual(reported == 'A', observed['limitsVerified'])
            if reported == 'A':
                self.assertEqual(8192, observed['contextTokens'])
                self.assertEqual(1024, observed['maxOutputTokens'])
                self.assertEqual('provider_reported', observed['outputLimitSource'])
            else:
                self.assertEqual('EXECUTION_MODEL_MISMATCH', observed['failureCode'])
                self.assertNotIn('reportedModel', observed)
        self.assertEqual([], self.calls)

    def runtime_for(self, boot):
        runtime = SimpleNamespace(LLAMA_BASE=self.endpoint, gateway_instance_id=boot,
            SELECTED_ONLY_PHYSICAL_GUARDS=True, GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / 'jobs.db'),
            _acquire_llama_model_gate=lambda *a, **k: None, _release_llama_model_gate=lambda *a: None,
            get_http_session=requests.Session, http_get=requests.get)
        def dispatch(url, json, _gateway_job_mode, _gateway_cancel_event):
            runtime._acquire_llama_model_gate(_gateway_job_mode, cancel_event=_gateway_cancel_event)
            try:
                with requests.Session() as session:
                    return post_chat(session, url, json, connect_timeout=2, idle_timeout=2, deadline_seconds=8,
                        cancelled=_gateway_cancel_event.is_set, progress=lambda event: None)
            finally:
                runtime._release_llama_model_gate(time.monotonic())
        runtime.http_post = dispatch
        return runtime

    def service_for(self, runtime):
        store = EngineeringStore(runtime)
        backend = GitHubEngineeringBackend(runtime)
        service = EngineeringService(store, backend)
        backend.api = lambda *args, **kwargs: {'permissions': {'pull': True, 'push': True}}
        backend.recall_memory = lambda *args: {'records': []}
        backend.recall_graph = lambda *args, **kwargs: {'status': 'NOT_INDEXED'}
        return store, backend, service

    def test_model_evidence_redaction_precedes_token_count_persistence_and_generation(self):
        secret = 'gh' + 's_' + 'u' * 36 + '.installation.tail'
        sha = 'b' * 40
        evidence = {'head_sha': sha, 'excerpt': 'found ' + secret, 'metadata': [
            {'apiKey': 'example-key-value'}, 'val password: String = "example"', 'fixture-management-value',
            json.dumps({'access_token': 'fixture-management-value', 'remaining': 3})]}
        self.enterContext(patch.dict(os.environ, {'GATEWAY_MANAGEMENT_TOKEN': 'fixture-management-value'}))
        original = copy.deepcopy(evidence)
        self.backend.model(self.job, 'planner', evidence)
        self.assertEqual(original, evidence)
        self.assertTrue(self.token_requests)
        retained = self.service.artifacts.json_value(self.job, self.job['data']['latest_model_input'])
        for body in [retained, *self.token_requests, *(call['body'] for call in self.calls)]:
            self.assertEqual('A', body['model'])
            projected = json.loads(body['messages'][-1]['content'])['evidence']
            self.assertEqual(sha, projected['head_sha'])
            self.assertEqual(3, json.loads(projected['metadata'][-1])['remaining'])
            self.assertIn('[REDACTED_CREDENTIAL]', projected['excerpt'])
            self.assertNotIn('installation.tail', json.dumps(body))
            self.assertNotIn('fixture-management-value', json.dumps(body))
            self.assertEqual(evidence['metadata'][:2], projected['metadata'][:2])
        self.assertNotIn(secret, json.dumps(self.store.model_attempts(self.job['id'])))

    def test_edit_source_and_direct_token_count_never_use_redacted_substitutes(self):
        secret = 'gh' + 's_' + 'a' * 36
        for action in (lambda: self.backend.model(self.job, 'coding agent', {'source': secret}),
                       lambda: self.service.count_context_tokens(self.job, secret)):
            with self.assertRaises(ExecutionBindingError) as failure:
                action()
            self.assertEqual('MODEL_CREDENTIAL_DETECTED', failure.exception.code)
            self.assertNotIn(secret, str(failure.exception))
        self.assertEqual([], self.token_requests)
        self.assertEqual([], self.calls)
        self.assertNotIn('latest_model_input', self.job['data'])

    def test_transport_cannot_reinsert_a_credential_before_physical_dispatch(self):
        dispatch = self.runtime.http_post
        def tampered(url, **arguments):
            arguments['json']['messages'][-1]['content'] = 'Bearer fixture-late-value'
            return dispatch(url, **arguments)
        with patch.dict(os.environ, {'GATEWAY_MANAGEMENT_TOKEN': 'fixture-late-value'}), patch.object(self.runtime, 'http_post', side_effect=tampered):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('MODEL_CREDENTIAL_DETECTED', failure.exception.code)
        self.assertEqual([], self.calls)
        self.assertNotIn('fixture-late-value', json.dumps(self.token_requests))
        attempt = self.store.model_attempts(self.job['id'])[-1]
        self.assertFalse(attempt['dispatched'])
        self.assertEqual('PRECHECK_REJECTED', attempt['state'])

    def test_sensitive_model_output_is_never_retained_or_promoted_to_an_action(self):
        secret = 'gh' + 's_' + 'v' * 64
        self.response_content = json.dumps({'plan': secret, 'paths': []})
        with patch.object(self.service.artifacts, 'put_json', wraps=self.service.artifacts.put_json) as put:
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
        self.assertEqual('MODEL_CREDENTIAL_DETECTED', failure.exception.code)
        self.assertEqual(1, len(self.calls))
        self.assertNotIn(secret, repr([call.args[1] for call in put.call_args_list]))
        receipt = self.store.model_attempts(self.job['id'])[-1]
        self.assertEqual('FAILED', receipt['state'])
        self.assertTrue(receipt['dispatched'])
        self.assertNotIn(secret, json.dumps(receipt))
        self.assertNotIn('response_ref', receipt)

    def test_sensitive_provider_identity_is_withheld_in_failed_receipts(self):
        self.answer_model = 'gh' + 's_' + 'x' * 36 + '.provider.tail'
        with self.assertRaises(ExecutionBindingError) as failure:
            self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_RESPONSE_IDENTITY_CONTRADICTED', failure.exception.code)
        for receipt in (self.store.model_attempts(self.job['id'])[-1], self.job['data']['latest_execution_receipt']):
            self.assertEqual('CONTRADICTED', receipt['identity_status'])
            self.assertNotIn('provider.tail', json.dumps(receipt))

    def test_first_planner_receives_verified_graph_and_records_actual_prompt_use(self):
        sha = 'a' * 40
        self.backend.api = lambda *args, **kwargs: {'id': 7, 'default_branch': 'main',
            'permissions': {'pull': True, 'push': True}, 'allow_squash_merge': True}
        self.backend.ref = lambda job, branch: sha
        self.backend.tree = lambda job, head: {'source.py': {'mode': '100644', 'sha': 'b' * 40}}
        self.backend.find_pr = lambda job: None
        def recall(job, query, *, role=None, paths=None):
            self.assertEqual(7, job['data']['actor_id'])
            self.assertEqual(sha, job['data']['head_sha'])
            self.assertEqual('planner', role)
            self.assertEqual(['source.py'], paths)
            self.assertEqual([], job['milestones'])
            return {'status': 'FOUND', 'graph': {'repository': 'owner/repo', 'commit_sha': sha, 'complete': True},
                'nodes': [{'id': 'source-node', 'path': 'source.py', 'name': 'repair', 'line': 1}], 'edges': [],
                'retrieval': {'provider': 'authenticated', 'selected_paths': 1, 'elapsed_ms': 2}}
        self.backend.recall_graph = recall
        result = self.backend.step(self.job, 'PLAN')
        self.assertEqual(sha, result['head_sha'])
        envelope = json.loads(self.calls[-1]['body']['messages'][-1]['content'])
        self.assertEqual('FOUND', envelope['code_graph']['status'])
        receipt = self.store.model_attempts(self.job['id'])[-1]['graph_retrieval']
        self.assertEqual('INCLUDED', receipt['view_status'])
        self.assertEqual(1, receipt['included_nodes'])
        self.assertTrue(receipt['revision_match'])
        self.assertTrue(receipt['dispatched'])
        self.assertNotIn('source.py', json.dumps(receipt))

    def test_graph_failure_is_actionable_without_private_exception_text(self):
        def unavailable(*args, **kwargs):
            raise ValueError('private-source.py secret source excerpt')
        self.backend.recall_graph = unavailable
        self.backend.model(self.job, 'planner', {})
        receipt = self.store.model_attempts(self.job['id'])[-1]['graph_retrieval']
        self.assertEqual('UNAVAILABLE', receipt['status'])
        self.assertEqual('RETRIEVAL_FAILED', receipt['reason'])
        self.assertEqual('NOT_AVAILABLE', receipt['view_status'])
        self.assertNotIn('private-source', json.dumps(self.calls) + json.dumps(receipt))

    def test_cancelled_graph_preparation_never_dispatches_the_model(self):
        def cancelled(*args, **kwargs):
            raise InterruptedError('cancelled')
        self.backend.recall_graph = cancelled
        with self.assertRaises(InterruptedError):
            self.backend.model(self.job, 'planner', {})
        self.assertEqual([], self.calls)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)
        for store in self.debug_stores:
            store.stop()
        self.temp.cleanup()

    def test_llama_reasoning_controls_survive_repair_and_restart_without_exposing_instruction(self):
        selection = selected(self.endpoint)
        message = 'Conclua agora. Give the result in one sentence.'
        selection['generation_parameters'].update(reasoning=True, reasoning_effort='high',
            reasoning_budget_tokens=12345, reasoning_budget_message=message, preserve_reasoning=False)
        binding = self.service.prepare_binding('owner', selection)['binding']
        self.assertNotIn(message, json.dumps(binding))
        self.assertIn('reasoning_budget_message_sha256', binding['generation_parameters'])
        self.assertTrue(self.service.prepare_binding('owner', selection)['binding_reused'])
        with self.assertRaises(ExecutionBindingError):
            self.service.bindings.reasoning_message('other', binding)
        request = dict(self.request, request_id='reasoning-bound', execution_binding_id=binding['binding_id'])
        job = self.store.claim(self.store.create('owner', request)['id'])[0]
        self.empty_once = True
        self.backend.model(job, 'planner', {})
        self.assertEqual(2, len(self.calls))
        self.store.complete(job, job['_execution_lease'], 'READ', {})
        store, backend, service = self.service_for(self.runtime_for('boot-two'))
        resumed = store.claim(job['id'])[0]
        backend.model(resumed, 'independent reviewer', {})
        self.assertEqual(3, len(self.calls))
        for call in self.calls:
            request = call['body']
            self.assertEqual({'enable_thinking': True, 'preserve_reasoning': False}, request['chat_template_kwargs'])
            self.assertEqual('high', request['reasoning_effort'])
            self.assertEqual(message, request['reasoning_budget_message'])
            self.assertEqual(request['max_tokens'] - request['max_tokens'] // 4, request['reasoning_budget_tokens'])
        receipts = store.model_attempts(job['id'])
        self.assertEqual(3, len(receipts))
        retained = service.artifacts.json_value(resumed, resumed['data']['latest_model_input'])
        self.assertNotIn(message, json.dumps([retained, self.token_requests, receipts, service.job_response(resumed)]))
        for row in receipts:
            sent = row['generation_settings']['transmitted']
            self.assertFalse(sent['chat_template_kwargs.preserve_reasoning'])
            self.assertEqual('high', sent['reasoning_effort'])
            self.assertTrue(sent['reasoning_budget_message_present'])
        self.assertNotIn(message.encode(), (Path(self.temp.name) / 'jobs.db').read_bytes())
        store.tx(lambda db: db.execute("UPDATE engineering_reasoning_messages SET payload='{}'"))
        with self.assertRaises(ExecutionBindingError) as failure:
            backend.model(resumed, 'planner', {})
        self.assertEqual('EXECUTION_BINDING_CORRUPT', failure.exception.code)
        self.assertEqual(3, len(self.calls))

    def test_llama_zero_budget_and_auto_are_distinct_and_fenced_at_dispatch(self):
        selection = selected(self.endpoint)
        selection['generation_parameters'].update(reasoning_budget_tokens=0, preserve_reasoning=False)
        binding = self.service.prepare_binding('owner', selection)['binding']
        request = dict(self.request, request_id='reasoning-auto', execution_binding_id=binding['binding_id'])
        job = self.store.claim(self.store.create('owner', request)['id'])[0]
        self.backend.model(job, 'planner', {})
        wire = self.calls[-1]['body']
        self.assertEqual(0, wire['reasoning_budget_tokens'])
        self.assertEqual({'preserve_reasoning': False}, wire['chat_template_kwargs'])
        self.assertNotIn('reasoning_effort', wire)
        dispatch = self.runtime.http_post
        for key, replacement in [('reasoning_budget_tokens', False), ('reasoning_effort', 'high'),
                                 ('chat_template_kwargs', {'preserve_reasoning': True}),
                                 ('reasoning_budget_message', 'unauthorized-instruction')]:
            def tampered(url, **arguments):
                arguments['json'][key] = replacement
                return dispatch(url, **arguments)
            with patch.object(self.runtime, 'http_post', side_effect=tampered):
                with self.assertRaises(ExecutionBindingError) as error:
                    self.backend.model(job, 'planner', {})
            self.assertEqual('EXECUTION_PARAMETERS_CHANGED', error.exception.code)
        self.assertEqual(1, len(self.calls))
        self.assertNotIn('unauthorized-instruction', json.dumps(self.store.model_attempts(job['id'])))

    def test_bound_template_uses_verified_thinking_spelling_for_count_and_generation(self):
        self.props_overrides = {'chat_template': '{{ thinking }}'}
        selection = selected(self.endpoint)
        selection['generation_parameters'].update(reasoning=False, reasoning_budget_tokens=0, preserve_reasoning=False)
        with patch.object(self.service.capabilities, 'reasoning_control', return_value=None):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.service.prepare_binding('owner', selection)
            self.assertEqual('EXECUTION_PARAMETERS_UNSUPPORTED', failure.exception.code)
        with patch.object(self.service.capabilities, 'reasoning_control', return_value={'parameter': 'thinking'}):
            binding = self.service.prepare_binding('owner', selection)['binding']
        request = dict(self.request, request_id='reasoning-template', execution_binding_id=binding['binding_id'])
        job = self.store.claim(self.store.create('owner', request)['id'])[0]
        self.backend.model(job, 'planner', {})
        self.assertTrue(self.token_requests)
        for body in [self.calls[-1]['body'], *self.token_requests]:
            self.assertEqual({'thinking': False, 'preserve_reasoning': False}, body['chat_template_kwargs'])
        self.assertEqual(0, self.calls[-1]['body']['reasoning_budget_tokens'])

    def test_llama_generation_parameters_are_provider_scoped_and_strictly_typed(self):
        for options in ({'reasoning_effort': 'auto'}, {'reasoning_budget_tokens': True},
                        {'preserve_reasoning': 1}, {'reasoning_budget_tokens': -2},
                        {'reasoning_budget_message': 'x' * 513}, {'reasoning_budget_message': 'bad\x00'},
                        {'reasoning': False, 'reasoning_effort': 'high'},
                        {'reasoning_budget_message_sha256': 'a' * 64}, {'parallel': 2}):
            selection = selected(self.endpoint)
            selection['generation_parameters'].update(options)
            with self.assertRaises(ExecutionBindingError) as failure:
                self.service.prepare_binding('owner', selection)
            self.assertIn(failure.exception.code, {'EXECUTION_PARAMETERS_INVALID', 'EXECUTION_PARAMETERS_UNSUPPORTED'})
        selection = selected(self.endpoint)
        selection['generation_parameters'].update(reasoning_effort='max')
        with self.assertRaises(ExecutionBindingError) as failure:
            self.service.prepare_binding('owner', dict(selection, provider_kind='OLLAMA'))
        self.assertEqual('EXECUTION_PARAMETERS_UNSUPPORTED', failure.exception.code)
        self.props_overrides = {'chat_template_caps': {'reasoning_effort_rejected': ['max']}}
        with self.assertRaises(ExecutionBindingError) as failure:
            self.service.prepare_binding('owner', selection)
        self.assertEqual('EXECUTION_PARAMETERS_UNSUPPORTED', failure.exception.code)
        self.assertEqual([], self.calls)

    def test_adaptive_sampling_is_fenced_on_actual_requests_and_retained_in_receipts(self):
        selection = selected(self.endpoint)
        selection['generation_parameters'].update(temperature=.9, top_p=.7, reasoning=True)
        binding = self.service.prepare_binding('owner', selection)['binding']
        request = dict(self.request, request_id='adaptive-wire', execution_binding_id=binding['binding_id'], sampling_policy={'version': 1, 'mode': 'ADAPTIVE', 'creativity': .8})
        job = self.store.claim(self.store.create('owner', request)['id'])[0]
        for role, expected in [('planner', .1), ('coding agent', .2), ('selected-model reviewer', .1), ('final summary', .45)]:
            self.backend.model(job, role, {'files': []})
            wire = self.calls[-1]['body']
            self.assertAlmostEqual(expected, wire['temperature'])
            self.assertNotIn('top_p', wire)
            self.assertEqual('A', wire['model'])
            self.assertTrue(wire['chat_template_kwargs']['enable_thinking'])
        self.assertEqual(.9, binding['generation_parameters']['temperature'])
        receipts = self.store.model_attempts(job['id'])
        self.assertEqual(['DECISION_SELECTION', 'CODING', 'VERIFICATION', 'SUMMARY'], [row['sampling_policy']['stage'] for row in receipts])
        self.assertEqual({'VERIFIED'}, {row['identity_status'] for row in receipts})

    def test_adaptive_transport_cannot_replace_temperature_at_physical_dispatch(self):
        request = dict(self.request, request_id='adaptive-tamper', sampling_policy={'version': 1, 'mode': 'ADAPTIVE', 'creativity': .8})
        job = self.store.claim(self.store.create('owner', request)['id'])[0]
        dispatch = self.runtime.http_post
        def tampered(url, **arguments):
            arguments['json']['temperature'] = 1.1
            return dispatch(url, **arguments)
        with patch.object(self.runtime, 'http_post', side_effect=tampered):
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(job, 'planner', {})
        self.assertEqual('EXECUTION_PARAMETERS_CHANGED', failure.exception.code)
        self.assertEqual([], self.calls)
        receipt = self.store.model_attempts(job['id'])[-1]
        self.assertFalse(receipt['dispatched'])
        self.assertEqual(.1, receipt['sampling_policy']['temperature'])

    def test_planning_checkpoint_is_durable_and_rejects_a_lost_owner(self):
        value = {'binding': 'accepted-task', 'options': {'retained': 'proposal'}}
        self.store.save_adaptive_planning(self.job, value)
        reloaded = self.store.get(self.job['id'], 'owner')
        self.assertEqual(value, reloaded['data']['adaptive_planning'])
        changed = dict(self.job, _owner_epoch=self.job['_owner_epoch'] + 1)
        with self.assertRaises(ExecutionBindingError):
            self.store.save_adaptive_planning(changed, {'binding': 'wrong-owner'})
        self.assertEqual(value, self.store.get(self.job['id'], 'owner')['data']['adaptive_planning'])

    def test_trace_reopens_logical_planning_calls_and_distinct_physical_attempts(self):
        from v14.engineering_trace import history
        self.empty_once = True
        self.backend.model(self.job, 'planner', {'query': 'private-fixture'})
        self.backend.model(self.job, 'coding agent', {})
        self.assertEqual(3, len(self.calls))
        self.store.complete(self.job, self.job['_execution_lease'], 'READ', {})
        store, _, _ = self.service_for(self.runtime_for('boot-two'))
        page = history(store, 'owner', self.job['id'])
        rows = [row for row in page['events'] if row.get('outcome') == 'COMPLETED']
        self.assertEqual(3, len({row['attempt_id'] for row in rows}))
        self.assertEqual(2, len({row['model_call_id'] for row in rows}))
        self.assertEqual(self.job['request']['request_id'], page['request_id'])
        self.assertEqual(self.job['id'], page['job_id'])
        self.assertEqual(2, page['window']['planner_attempt_us']['count'])
        self.assertEqual(1, page['window']['inference_attempt_us']['count'])
        self.assertEqual(0, page['window']['model_unresolved'])
        self.assertTrue(all(row['attempt_elapsed_us'] >= 0 for row in rows))
        self.assertNotIn('private-fixture', json.dumps(page))
        self.assertNotIn(self.endpoint, json.dumps(page))

    def test_job_usage_matches_physical_bytes_and_reported_counts_after_restart(self):
        self.backend.model(self.job, 'planner', {'query': 'ação ☂'})
        received = self.calls[0]
        receipt = self.store.model_attempts(self.job['id'])[0]
        size = int(received['headers']['Content-Length'])
        self.assertEqual(size, receipt['request_body']['forecast_bytes'])
        self.assertEqual(size, receipt['request_body']['observed_bytes'])
        self.assertTrue(receipt['request_body']['matches_forecast'])
        controls = receipt['generation_settings']
        self.assertEqual(controls['requested']['temperature'], 0.1)
        self.assertEqual(received['body']['max_tokens'], controls['transmitted']['max_tokens'])
        self.assertIsNone(controls['provider_reported'])
        self.store.complete(self.job, self.job['_execution_lease'], 'READ', {})
        store, _, service = self.service_for(self.runtime_for('boot-two'))
        actual = service.job_response(store.get(self.job['id'], 'owner'))['model_usage']
        self.assertEqual({'A': 1}, actual['verified_models'])
        self.assertEqual({'planner': 1}, actual['verified_roles'])
        self.assertEqual((300, 10, 310), tuple(actual[k] for k in
                         ('measured_input_tokens', 'measured_output_tokens', 'total_tokens')))
        self.assertEqual(receipt['reserved_tokens'], actual['reserved_tokens'])
        self.assertNotIn('query', json.dumps(actual))

    def test_job_usage_migrates_retained_attempts_and_rejects_a_future_store(self):
        self.backend.model(self.job, 'planner', {})
        def downgrade(db):
            db.execute("UPDATE gateway_installation SET value='1' WHERE key='engineering_store_schema'")
            db.execute('DROP INDEX engineering_attempts_by_job')
        self.store.tx(downgrade)
        store, _, _ = self.service_for(self.runtime_for('boot-two'))
        self.assertEqual(310, store.model_usage(self.job)['total_tokens'])
        self.assertTrue(store.read(lambda db: db.execute(
            "SELECT 1 FROM sqlite_master WHERE type='index' AND name='engineering_attempts_by_job'").fetchone()))
        self.assertEqual(0, store.model_usage(dict(self.job, principal='different'))['dispatches'])
        store.tx(lambda db: db.execute("UPDATE gateway_installation SET value='999' WHERE key='engineering_store_schema'"))
        with self.assertRaisesRegex(sqlite3.DatabaseError, 'Unsupported'):
            store.model_usage(self.job)

    def test_rate_rejection_releases_only_the_generation_reservation(self):
        self.rate_limit = True
        with self.assertRaises(requests.HTTPError):
            self.backend.model(self.job, 'planner', {})
        receipt, = self.store.model_attempts(self.job['id'])
        self.assertEqual('PROVIDER_RATE_LIMITED', receipt['error_code'])
        self.assertEqual('FAILED', receipt['state'])
        usage = self.store.model_usage(self.job)
        self.assertEqual(1, usage['dispatches'])
        self.assertEqual(0, usage['reserved_tokens'])
        self.assertIsNone(usage['total_tokens'])

    def source_checkpoint(self):
        from v14.engineering_backend import blob_sha
        request = dict(self.request, request_id='read-checkpoint', branch='inspection', task_scope='read')
        job, lease, _ = self.store.claim(self.store.create('owner', request)['id'])
        text, path, head = 'confidential excerpt', 'private.py', 'a' * 40
        job['data'].update(head_sha=head, tree={path: {'sha': blob_sha(text), 'mode': '100644'}},
                           files={path: {'content': text, 'sha': blob_sha(text), 'read_head_sha': head}},
                           source_read_progress={'schema': 'gateway.source-read-progress.v1', 'head_sha': head,
                               'completed_paths': [path], 'completed_count': 1, 'remaining_count': 1,
                               'requested_count': 2, 'state': 'PARTIAL', 'writes_authorized_by_progress': False})
        self.assertTrue(self.store.complete(job, lease, 'READ', {}))
        claimed, _, _ = self.store.claim(job['id'])
        self.service.artifacts.restore_stage(claimed)
        return claimed

    def test_throttled_answer_persists_verified_progress_before_outer_stage_commit(self):
        job = self.source_checkpoint()
        self.rate_limit = True
        with self.assertRaises(requests.HTTPError) as caught:
            self.backend.model(job, 'repository answerer', {})
        self.assertEqual(429, caught.exception.response.status_code)
        store, _, service = self.service_for(self.runtime_for('reopen'))
        store.recover()
        restored = store.get(job['id'], 'owner')
        response = service.job_response(restored)
        partial = response['partial_read']
        self.assertEqual(('PARTIAL', 'PROVIDER_RATE_LIMITED', 1, 2, False),
            tuple(partial[k] for k in ('status', 'reason', 'verified_files', 'requested_files', 'analysis_complete')))
        self.assertEqual('READ', restored['state'])
        self.assertEqual(['private.py'], restored['data']['read_report']['paths'])
        self.assertNotIn('private.py', json.dumps(response))
        self.assertNotIn('confidential excerpt', json.dumps(response))
        self.assertIsNone(response['model_usage']['total_tokens'])
        self.assertEqual(1, len(self.calls))
        with self.assertRaises(ExecutionBindingError):
            self.store.checkpoint_read(job, {k: restored['data'][k] for k in
                ('answer', 'partial_read', 'scope_verification', 'read_report')})

    def test_read_report_rejects_stale_or_unverified_sources_and_identity_failures(self):
        from v14.engineering_report import interrupted_read
        job = self.source_checkpoint()
        role = 'repository answerer'
        timeout = requests.Timeout('not public')
        self.assertIsNotNone(interrupted_read(job, role, timeout))
        self.assertIsNone(interrupted_read(job, 'coding agent', timeout))
        self.assertIsNone(interrupted_read(job, role, ExecutionBindingError('EXECUTION_RESPONSE_IDENTITY_CONTRADICTED', '')))
        self.assertIsNone(interrupted_read(job, role, requests.exceptions.SSLError('certificate')))
        for group, key, value in [('source_read_progress', 'head_sha', 'b' * 40),
                                  ('source_read_progress', 'writes_authorized_by_progress', True),
                                  ('source_read_progress', 'completed_paths', []),
                                  ('files', 'content', 'changed'), ('files', 'read_head_sha', 'b' * 40),
                                  ('tree', 'sha', 'b' * 40)]:
            altered = copy.deepcopy(job)
            target = altered['data'][group]
            if group != 'source_read_progress':
                target = target['private.py']
            target[key] = value
            self.assertIsNone(interrupted_read(altered, role, timeout), key)

    def test_job_usage_keeps_unknown_responses_out_of_measured_totals(self):
        self.backend.model(self.job, 'planner', {})
        record = dict(attempt_id='timeout', binding_id=self.binding['binding_id'], state='DISPATCHED',
                      dispatched=True, reserved_tokens=300, role='planner')
        self.store.record_model_attempt(self.job, record)
        self.store.record_model_attempt(self.job, dict(record, state='FAILED'))
        with self.assertRaises(ExecutionBindingError):
            self.store.record_model_attempt(self.job, dict(record, state='FAILED', reserved_tokens=0))
        self.store.record_model_attempt(self.job, dict(record, attempt_id='misreported'))
        self.store.record_model_attempt(self.job, dict(record, attempt_id='misreported', state='COMPLETED',
            identity_status='VERIFIED', observed_model_id='A', usage_origin='PROVIDER_REPORTED',
            usage={'prompt_tokens': 87, 'completion_tokens': 22, 'total_tokens': 9}))
        usage = self.service.job_response(self.job)['model_usage']
        self.assertEqual(3, usage['dispatches'])
        self.assertEqual(2, usage['verified_responses'])
        self.assertEqual(2, usage['unmeasured_dispatches'])
        self.assertEqual(300, usage['measured_input_tokens'])
        self.assertIsNone(usage['total_tokens'])

    def test_actual_outbound_requests_keep_A_for_all_roles_repair_and_restart(self):
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_REVIEW_MODEL': 'B'}):
            for role in ('planner', 'coding agent', 'independent reviewer', 'repair planner', 'final summary'):
                self.backend.model(self.job, role, {'files': []})
            self.empty_once = True
            self.backend.model(self.job, 'planner', {})
            self.assertEqual(7, len(self.calls))
            self.store.complete(self.job, self.job['_execution_lease'], 'READ', {})
            runtime = self.runtime_for('boot-two')
            store, backend, service = self.service_for(runtime)
            binding = service.prepare_binding('owner', selected(self.endpoint))['binding']
            self.assertEqual(self.binding, binding)
            recovered = store.claim(self.job['id'])[0]
            backend.model(recovered, 'independent reviewer', {})
        self.assertEqual({'A'}, {call['body']['model'] for call in self.calls})
        self.assertTrue(all(call['headers']['X-Gateway-Execution-Binding'] == self.binding['binding_id'] for call in self.calls))
        self.assertTrue(all(call['body']['cache_prompt'] is False for call in self.calls))
        receipts = store.model_attempts(self.job['id'])
        self.assertEqual(len(self.calls), len(receipts))
        self.assertEqual({'VERIFIED'}, {receipt['identity_status'] for receipt in receipts})
        self.assertEqual({'boot-one', 'boot-two'}, {receipt['boot_id'] for receipt in receipts})
        self.assertEqual({'SELECTED_PROFILE_OVERRIDE_REJECTED'}, {receipt['rejected_configuration'] for receipt in receipts})
        self.assertNotIn('boot_id', binding)
        self.assertNotIn('lease_id', binding)

    def test_queued_configuration_change_never_sends_to_any_model(self):
        held = self.service.scheduler.acquire('interactive')
        errors = []
        worker = threading.Thread(target=lambda: self.capture_error(errors, lambda: self.backend.model(self.job, 'planner', {})))
        worker.start()
        until = time.monotonic() + 2
        while self.service.scheduler.snapshot()['queued'] == 0 and time.monotonic() < until:
            time.sleep(.01)
        self.runtime.LLAMA_BASE = self.endpoint + '/changed'
        self.service.scheduler.release(held)
        worker.join(3)
        self.assertFalse(worker.is_alive())
        self.assertEqual('EXECUTION_CONFIGURATION_CHANGED', errors[0].code)
        self.assertEqual([], self.calls)
        self.assertEqual(0, self.service.scheduler.snapshot()['active'])

    def test_supervisor_model_events_keep_the_submitted_capture_after_request_and_restart(self):
        path = Path(self.temp.name) / 'debug.jsonl'
        debug = DebugLogStore(path, enabled=True)
        self.debug_stores.append(debug)
        self.runtime.gateway_debug = debug
        session, trace_id, parent_span = 'd' * 32, 'e' * 32, 'f' * 16
        capture = current_diagnostic_capture.set({'session': session, 'started': int(time.time() * 1000),
            'request_state': {'principal': SimpleNamespace(id='owner')}})
        trace = current_diagnostic_trace.set({'trace_id': trace_id, 'span_id': parent_span})
        try:
            submitted = self.store.create('owner', dict(self.request, request_id='captured-job'))
        finally:
            current_diagnostic_trace.reset(trace)
            current_diagnostic_capture.reset(capture)
        self.assertEqual(session, submitted['diagnostic_capture']['session_id'])

        def model_stage(backend):
            return lambda job, phase: {'plan': backend.model(job, 'planner', {'files': []})}

        self.backend.step = model_stage(self.backend)
        with ThreadPoolExecutor(max_workers=1) as pool:
            pool.submit(self.service.tick, submitted['id']).result(timeout=8)
        debug.flush()
        debug.stop()

        restarted_debug = DebugLogStore(path, enabled=True)
        self.debug_stores.append(restarted_debug)
        runtime = self.runtime_for('boot-two')
        runtime.gateway_debug = restarted_debug
        store, backend, service = self.service_for(runtime)
        backend.step = model_stage(backend)
        with ThreadPoolExecutor(max_workers=1) as pool:
            pool.submit(service.tick, submitted['id']).result(timeout=8)
        restarted_debug.flush()
        saved = store.get(submitted['id'])
        self.assertEqual('IMPLEMENT', saved['state'], saved['message'])
        self.assertEqual(2, len(self.calls))
        rows = restarted_debug.journal.read('owner', session)['events']
        self.assertEqual(4, len(rows))
        self.assertEqual({trace_id}, {row['trace_id'] for row in rows})
        self.assertEqual({parent_span}, {row['parent_span_id'] for row in rows})
        self.assertEqual({'model'}, {row['category'] for row in rows})
        self.assertTrue(all('model_digest' in row['bounded_attributes'] for row in rows))
        self.assertEqual(2, len({row['span_id'] for row in rows}))
        self.assertEqual(2, len({row['origin_boot_id'] for row in rows}))
        self.assertTrue(all(call['headers'].get('traceparent', '').split('-')[1:2] == [trace_id] for call in self.calls))
        self.assertIsNone(current_diagnostic_capture.get())

    @staticmethod
    def capture_error(errors, callback):
        try:
            callback()
        except BaseException as error:
            errors.append(error)

    def test_contradictory_or_unavailable_model_receipt_blocks_writes(self):
        for reported, expected in [('B', 'CONTRADICTED'), (None, 'UNAVAILABLE')]:
            self.answer_model = reported
            with self.assertRaises(ExecutionBindingError) as failure:
                self.backend.model(self.job, 'planner', {})
            self.assertTrue(failure.exception.dispatched)
            self.assertEqual(expected, self.job['data']['latest_execution_receipt']['identity_status'])
            with self.assertRaises(ExecutionBindingError):
                self.service.validate_mutation(self.job)

    def test_destination_and_model_selection_fail_before_inference(self):
        for change in ({'configured_endpoint': 'http://attacker.invalid'}, {'requested_model_id': 'B'}):
            with self.assertRaises(ExecutionBindingError):
                self.service.prepare_binding('owner', dict(selected(self.endpoint), **change))
        self.assertEqual([], self.calls)

    def test_template_rejection_has_a_terminal_physical_receipt_without_replay(self):
        from gateway_v13_runtime import GatewayContractError
        self.template_failure = True
        with self.assertRaises(GatewayContractError) as failure:
            self.backend.model(self.job, 'planner', {})
        self.assertEqual('backend_template_invalid', failure.exception.code)
        self.assertEqual(1, len(self.calls))
        receipt = self.store.model_attempts(self.job['id'])[0]
        self.assertEqual('FAILED', receipt['state'])
        self.assertTrue(receipt['dispatched'])
        self.assertEqual('backend_template_invalid', receipt['error_code'])
        self.assertEqual(500, receipt['failure_details']['backend_status'])
        self.assertEqual('backend_rejected', receipt['failure_details']['dispatch_state'])
        self.assertFalse(receipt['failure_details']['retryable'])
        self.assertIsInstance(receipt['completed_at_ms'], int)

    def test_revoked_binding_and_cancelled_lease_stop_before_dispatch(self):
        self.service.bindings.revoke('owner', self.binding['binding_id'])
        with self.assertRaises(ExecutionBindingError):
            self.backend.model(self.job, 'planner', {})
        self.assertEqual([], self.calls)

    def test_run_budget_is_counted_per_physical_request(self):
        self.store.complete(self.job, self.job['_execution_lease'], 'CANCELLED', {})
        accepted = self.store.create('owner', dict(self.request, request_id='bounded-run', execution_budget={'model_calls': 4}))
        self.job = self.store.claim(accepted['id'])[0]
        self.backend.model(self.job, 'planner', {})
        with self.assertRaises(ExecutionBindingError) as failure:
            self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_RUN_BUDGET_EXHAUSTED', failure.exception.code)
        self.assertEqual(1, len(self.calls))

    def test_ultra_model_call_ceiling_preserves_review_and_final_capacity_at_physical_dispatch(self):
        self.assertEqual(512, self.job['request']['execution_budget']['model_calls'])
        for index in range(508):
            self.store.record_model_attempt(self.job, {'attempt_id': 'seed-' + str(index),
                'binding_id': self.binding['binding_id'], 'state': 'DISPATCHED', 'dispatched': True,
                'reserved_tokens': 1, 'role': 'planner'})
        self.backend.model(self.job, 'planner', {})
        with self.assertRaises(ExecutionBindingError) as planner:
            self.backend.model(self.job, 'planner', {})
        self.assertEqual('EXECUTION_RUN_BUDGET_EXHAUSTED', planner.exception.code)
        self.assertEqual(1, len(self.calls))
        self.backend.model(self.job, 'selected-model reviewer', {})
        self.backend.model(self.job, 'selected-model reviewer', {})
        self.backend.model(self.job, 'final report', {})
        with self.assertRaises(ExecutionBindingError) as final:
            self.backend.model(self.job, 'final report', {})
        self.assertEqual('EXECUTION_RUN_BUDGET_EXHAUSTED', final.exception.code)
        self.assertEqual(4, len(self.calls))
        self.assertTrue(all(call['body']['model'] == 'A' for call in self.calls))
        dispatched = self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_model_attempts WHERE job_id=? AND dispatched=1', (self.job['id'],)).fetchone()[0])
        self.assertEqual(512, dispatched)


class BudgetAndSchedulerTests(unittest.TestCase):
    def test_explicit_output_and_reserves_never_silently_shrink(self):
        caps = {'context_tokens': 4096, 'max_output_tokens': 4096, 'limits_verified': True}
        result = plan_tokens({'max_tokens': 512}, caps, lambda _: (1000, 'SELECTED_TOKENIZER'), final_tokens=256)
        self.assertEqual(512, result['output_tokens'])
        self.assertEqual(2200, result['remaining_tokens'])
        with self.assertRaises(ExecutionBindingError):
            plan_tokens({'max_tokens': 4096}, caps, lambda _: (1, 'SELECTED_TOKENIZER'))

    def test_prior_assistant_text_yields_to_intervening_user_constraints(self):
        history = {'bounded_history': True, 'messages': [
            {'role': 'user', 'content': 'inspect main only', 'revision': 1},
            {'role': 'assistant', 'content': 'old response ' * 2500, 'revision': 2},
            {'role': 'user', 'content': 'also keep the last successful check', 'revision': 3},
            {'role': 'assistant', 'content': 'recent € ' * 2000, 'revision': 4}]}
        body = {'objective': 'continue the saved review', 'conversation_context': history, 'evidence': {}}
        request = {'messages': [{'role': 'user', 'content': json.dumps(body)}], 'max_tokens': 512}
        caps = {'context_tokens': 8192, 'max_output_tokens': 4096, 'limits_verified': True}
        fitted, _, receipt = fit_engineering_payload(request, caps, lambda p: (len(json.dumps(p).encode()), 'CONSERVATIVE_UTF8_BOUND'))
        observed = json.loads(fitted['messages'][-1]['content'])
        messages = observed['conversation_context']['messages']
        self.assertEqual([1, 2, 3, 4], [row['revision'] for row in messages])
        self.assertEqual(history['messages'][::2], messages[::2])
        self.assertEqual(body['objective'], observed['objective'])
        self.assertEqual('', messages[1]['content'])
        self.assertFalse(messages[3]['content_complete'])
        self.assertTrue(history['messages'][3]['content'].startswith(messages[3]['content']))
        self.assertEqual(body, json.loads(request['messages'][-1]['content']))
        self.assertTrue(any(row['reason'] == 'PRIOR_ASSISTANT_TEXT' for row in receipt['omissions']))

    def test_projection_preserves_objective_and_marks_retained_evidence(self):
        caps = {'context_tokens': 8192, 'max_output_tokens': 8192, 'limits_verified': True}
        request = {'max_tokens': 1024, 'messages': [{'role': 'system', 'content': 'policy'}, {'role': 'user', 'content': json.dumps({'objective': 'keep exact objective', 'evidence': {'file': 'x' * 30000}})}]}
        fitted, budget, compaction = fit_engineering_payload(request, caps, lambda value: (len(value['messages'][-1]['content']), 'CONSERVATIVE_UTF8_BOUND'))
        self.assertEqual('keep exact objective', json.loads(fitted['messages'][-1]['content'])['objective'])
        self.assertIsNotNone(compaction)
        self.assertFalse(json.loads(fitted['messages'][-1]['content'])['evidence_view']['complete'])
        self.assertGreaterEqual(budget['remaining_tokens'], 0)
        self.assertEqual(30000, len(json.loads(request['messages'][-1]['content'])['evidence']['file']))

    def test_wide_projection_stops_traversal_at_the_node_budget(self):
        class CountedEvidence(dict):
            visited = 0
            def items(self):
                for item in super().items():
                    self.visited += 1
                    yield item
        evidence = CountedEvidence({str(i): i for i in range(10000)})
        view, omissions = compact_evidence(evidence, 256, nodes=16)
        self.assertEqual(15, len(view))  # The root consumes one node.
        self.assertLessEqual(evidence.visited, 16)
        self.assertLess(len(json.dumps(view)), 256)
        self.assertEqual([{'pointer': '', 'reason': 'VIEW_NODE_LIMIT', 'retained_count': 10000,
                           'visible_count': 15}], omissions)
        self.assertEqual(10000, len(evidence))

    def test_nested_projection_and_omission_ledger_remain_bounded(self):
        # Key admission now has its own aggregate bound. Use unkeyed nested
        # evidence to exercise omission overflow independently of that bound.
        evidence = [['é' * 300 for _ in range(500)] for _ in range(64)]
        view, omissions = compact_evidence(evidence, 256, nodes=1024)
        self.assertLessEqual(len(omissions), 256)
        self.assertEqual('VIEW_OMISSION_LIMIT', omissions[-1]['reason'])
        self.assertGreater(omissions[-1]['additional_omissions'], 0)
        self.assertLess(len(view), len(evidence))
        excerpt = view[0][0]
        self.assertEqual(256, len(excerpt['excerpt'].encode()))
        self.assertFalse(excerpt['complete'])
        self.assertEqual(600, excerpt['retained_bytes'])

    def test_wide_compaction_replaces_omitted_root_fields_and_keeps_reserves(self):
        caps = {'context_tokens': 8192, 'max_output_tokens': 8192, 'limits_verified': True}
        # Exhaust the node budget across bounded containers before the other
        # root fields; a single wide object is now stopped by its item limit.
        evidence = [list(range(500)) for _ in range(500)]
        graph = {'status': 'FOUND', 'graph': {'repository': 'owner/repo', 'commit_sha': 'a' * 40, 'complete': False},
                 'nodes': [{'id': f'node-{index}', 'path': f'source{index}.py', 'name': 'relevant',
                            'line': 1, 'commit_sha': 'a' * 40, 'excerpt': 'def relevant(): pass'} for index in range(100)],
                 'edges': [{'source': 'node-0', 'target': 'node-99', 'relation': 'calls', 'confidence': 'INFERRED'}]}
        envelope = {'objective': 'keep exact objective', 'evidence': evidence,
                    'historical_memory': {'source': 'x' * 10000}, 'code_graph': graph}
        request = {'max_tokens': 1024, 'messages': [{'role': 'system', 'content': 'policy'},
                                                  {'role': 'user', 'content': json.dumps(envelope)}]}
        original = copy.deepcopy(request)
        fitted, budget, compaction = fit_engineering_payload(request, caps,
            lambda value: (len(value['messages'][-1]['content']), 'CONSERVATIVE_UTF8_BOUND'))
        view = json.loads(fitted['messages'][-1]['content'])
        self.assertEqual('keep exact objective', view['objective'])
        self.assertEqual({'available_in_retained_evidence': True, 'view_omitted': True}, view['historical_memory'])
        self.assertEqual('node-0', view['code_graph']['nodes'][0]['id'])
        self.assertEqual('a' * 40, view['code_graph']['graph']['commit_sha'])
        self.assertFalse(view['code_graph']['graph']['complete'])
        self.assertFalse(view['code_graph']['view_complete'])
        ids = {node['id'] for node in view['code_graph']['nodes']}
        self.assertTrue(all(edge['source'] in ids and edge['target'] in ids for edge in view['code_graph']['edges']))
        self.assertLess(len(view['code_graph']['nodes']), len(graph['nodes']))
        self.assertLessEqual(compaction['graph_view_bytes'], compaction['graph_byte_budget'])
        self.assertLess(len(view['evidence']), len(evidence))
        self.assertLess(compaction['view_node_limit'], 2048)
        self.assertEqual(1024, budget['output_tokens'])
        self.assertGreater(budget['final_tokens'], 0)
        self.assertGreaterEqual(budget['remaining_tokens'], 0)
        self.assertEqual(original, request)

    def test_cancelled_queue_releases_budget_and_never_validates(self):
        scheduler = FairInferenceScheduler(max_queue_bytes=10)
        active = scheduler.acquire('interactive')
        with self.assertRaises(InterruptedError):
            scheduler.acquire('background', byte_length=10, cancelled=lambda: True, validate=lambda: self.fail('cancelled work validated'))
        scheduler.release(active)
        self.assertEqual(0, scheduler.snapshot()['queued_bytes'])
        with self.assertRaises(ExecutionBindingError):
            scheduler.acquire('background', byte_length=11)


if __name__ == '__main__':
    unittest.main()
