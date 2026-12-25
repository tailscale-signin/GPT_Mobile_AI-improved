"""V13 context, transport and real application contracts without live services."""
import copy
import importlib
import json
import os
import sys
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_v13_runtime import (GatewayContractError, compact_history, fit_context,
                                validate_chat_request, validate_completion_tools,
                                consume_sse, completion_chunks)
from gateway_v13_transport import post_chat
from gateway_security import DeviceStore, current_device
from test_gateway_security import GatewayIntegrationTests as _IntegrationBase


def request():
    return {"model": "local", "messages": [{"role": "user", "content": "Use my location"}],
            "max_tokens": 20000, "tools": [{"type": "function", "function": {
                "name": "location_get", "parameters": {"type": "object", "required": ["accuracy"]}}}]}


def result(calls=None):
    return {"choices": [{"index": 0, "message": {"role": "assistant", "content": "answer",
            **({"tool_calls": calls} if calls is not None else {})}, "finish_reason": "tool_calls" if calls else "stop"}]}


def call(arguments='{"accuracy":"precise"}', name="location_get"):
    return {"id": "a", "type": "function", "function": {"name": name, "arguments": arguments}}


def events(*values, done=True):
    for value in values:
        yield 'data: ' + json.dumps(value)
        yield ''
    if done:
        yield 'data: [DONE]'
        yield ''


class RuntimeTests(unittest.TestCase):
    def test_reasoning_is_not_visible_and_short_answers_are_valid(self):
        from gateway_v13_runtime import CompletionStream, visible_answer_text
        stream = CompletionStream()
        stream.accept({'choices': [{'delta': {'reasoning_content': 'private reasoning'}}]})
        self.assertEqual(stream.visible_characters, 0)
        self.assertGreater(stream.observed_characters, 0)
        self.assertEqual(visible_answer_text('<think>unfinished thought'), '')
        self.assertEqual(visible_answer_text('<think>thought</think>OK'), 'OK')

    def test_owner_partition_preserves_ids_and_rejects_unknown_calls(self):
        from gateway_v13_runtime import partition_owned_tool_calls
        calls = [dict(call(name='search_web'), id='local'), dict(call(name='location_get'), id='phone')]
        local, client = partition_owned_tool_calls(calls, [('search_web', 'gateway_mcp'), ('location_get', 'client_owned')])
        self.assertEqual([item['id'] for item in local], ['local'])
        self.assertEqual([item['id'] for item in client], ['phone'])
        local[0]['function']['name'] = 'changed'
        self.assertEqual(calls[0]['function']['name'], 'search_web')
        with self.assertRaises(GatewayContractError):
            partition_owned_tool_calls(calls, [('search_web', None), ('location_get', 'client_owned')])

    def test_terminal_without_done_closes_after_grace_and_retains_usage(self):
        closed = threading.Event()
        response = Mock(status_code=200, headers={'content-type': 'text/event-stream'})
        def lines(**kwargs):
            yield from list(events({'choices': [{'delta': {'content': 'OK'}, 'finish_reason': 'stop'}]}, {'choices': [], 'usage': {'completion_tokens': 2}}))[:-2]
            closed.wait(2)
        response.iter_lines.side_effect = lines
        response.close.side_effect = closed.set
        session = Mock(); session.post.return_value = response
        output = post_chat(session, 'http://backend', {'tools': []}, connect_timeout=1, idle_timeout=2,
                           deadline_seconds=3, cancelled=lambda: False, progress=lambda e: None, terminal_grace_seconds=0.05)
        self.assertTrue(closed.is_set())
        self.assertEqual(output.json()['choices'][0]['message']['content'], 'OK')
        self.assertEqual(output.json()['usage']['completion_tokens'], 2)
        session.post.assert_called_once()

    def test_explicit_large_output_is_preserved(self):
        body = request()
        report = fit_context(body, 32768, lambda p: (1000, 'test'))
        self.assertEqual(body['max_tokens'], 20000)
        self.assertTrue(report['explicit_output_preserved'])

    def test_overflow_is_explicit_and_does_not_mutate_request(self):
        body = request()
        original = copy.deepcopy(body)
        with self.assertRaises(GatewayContractError) as error:
            fit_context(body, 32768, lambda p: (25000, 'test'))
        self.assertEqual(error.exception.status, 422)
        self.assertEqual(body, original)

    def test_compaction_preserves_goal_recent_evidence_and_tool_pairs(self):
        messages = [{'role': 'system', 'content': 'instructions'}]
        for i in range(12):
            messages += [{'role': 'user', 'content': f'goal {i}'},
                         {'role': 'assistant', 'tool_calls': [dict(call(), id=str(i))], 'reasoning_content': 'old'},
                         {'role': 'tool', 'tool_call_id': str(i), 'content': 'evidence' * 100}]
        original = copy.deepcopy(messages)
        compacted = compact_history(messages, emergency=True)
        self.assertIn(messages[1], compacted)
        self.assertEqual(compacted[-3:], messages[-3:])
        ids = {m['tool_calls'][0]['id'] for m in compacted if m.get('tool_calls')}
        self.assertEqual(ids, {m['tool_call_id'] for m in compacted if m['role'] == 'tool'})
        self.assertEqual(messages, original)
        self.assertLess(len(compacted), len(messages))

    def test_compaction_retains_intervening_user_requirements_in_order_or_refuses(self):
        messages = []
        for index in range(14):
            messages.extend([{'role': 'user', 'content': 'Constraint ' + str(index)},
                             {'role': 'assistant', 'content': 'superseded response ' * 100}])
        messages[8].update(name='reviewer', content=[{'type': 'text', 'text': 'Keep the previous signature.'}])
        original = copy.deepcopy(messages)
        for emergency in (False, True):
            view = compact_history(messages, emergency=emergency)
            self.assertEqual(original[::2], [row for row in view if row['role'] == 'user'])
            roles = [row['role'] for row in view if row['role'] != 'system']
            self.assertEqual(['user', 'assistant'] * 14, roles)
            self.assertIn('Responses from', view[0]['content'])
        body = {'messages': messages, 'max_tokens': 12}
        with self.assertRaises(GatewayContractError):
            fit_context(body, 512, lambda candidate: (900, 'SELECTED_TOKENIZER'))
        self.assertEqual(original, body['messages'])

    def test_invalid_requests(self):
        for body in [[], {}, dict(request(), n=2), dict(request(), max_tokens=True),
                     dict(request(), tools=request()['tools'] * 2)]:
            with self.subTest(body=body), self.assertRaises(GatewayContractError):
                validate_chat_request(body)

    def test_rejects_unfinished_unknown_invalid_and_duplicate_tool_calls(self):
        for data in [result([call(name='unknown')]), result([call('{')]),
                     result([call('{}')]), result([call(), call()]),
                     {'choices': [None]}, result([{'id': 'x', 'function': None}])]:
            with self.subTest(data=data), self.assertRaises(GatewayContractError):
                validate_completion_tools(data, request())
        data = result([call()])
        data['choices'][0]['finish_reason'] = 'length'
        with self.assertRaises(GatewayContractError):
            validate_completion_tools(data, request())
        with self.assertRaises(GatewayContractError):
            validate_completion_tools(result([call()]), dict(request(), tool_choice='none'))

    def test_fragmented_tools_and_usage_roundtrip(self):
        data = consume_sse(events(
            {'choices': [{'delta': {'tool_calls': [{'index': 0, 'id': 'a', 'function': {'name': 'location_', 'arguments': '{"accuracy":'}}]}}]},
            {'choices': [{'delta': {'tool_calls': [{'index': 0, 'function': {'name': 'get', 'arguments': '"precise"}'}}]}, 'finish_reason': 'tool_calls'}]},
            {'choices': [], 'usage': {'prompt_tokens': 10, 'completion_tokens': 8}},
        ))
        validate_completion_tools(data, request())
        self.assertEqual(data['choices'][0]['message']['tool_calls'], [call()])
        self.assertEqual(data['usage']['completion_tokens'], 8)

    def test_truncated_stream_never_becomes_success(self):
        for lines in [events({'choices': [{'delta': {'content': 'partial'}}]}, done=False), ['data: {']]:
            with self.assertRaises(GatewayContractError):
                consume_sse(lines)

    def test_final_delivery_is_lossless_and_usage_occurs_once(self):
        data = result()
        content = 'August 4th 1987 🌸 ' * 10000
        data['choices'][0]['message']['content'] = content
        data['usage'] = {'completion_tokens': 50000}
        chunks = list(completion_chunks(data))
        parsed = [json.loads(c[6:]) for c in chunks[:-1]]
        self.assertEqual(''.join(c['choices'][0]['delta'].get('content', '') for c in parsed), content)
        self.assertEqual(sum('usage' in c for c in parsed), 1)
        self.assertEqual(chunks.count('data: [DONE]\n\n'), 1)

    def test_transport_closes_stream_and_validates_before_return(self):
        response = Mock(status_code=200, headers={'content-type': 'text/event-stream'})
        response.iter_lines.return_value = events({'choices': [{'delta': {'content': 'answer'}, 'finish_reason': 'stop'}]})
        session, progress = Mock(), Mock()
        session.post.return_value = response
        output = post_chat(session, 'http://backend/v1/chat/completions', request(),
                           connect_timeout=1, idle_timeout=1, deadline_seconds=2,
                           cancelled=lambda: False, progress=progress)
        self.assertEqual(output.json()['choices'][0]['message']['content'], 'answer')
        response.close.assert_called_once()
        self.assertTrue(progress.called)
        self.assertTrue(session.post.call_args.kwargs['json']['stream'])

    def test_transport_cancellation_discards_output(self):
        response = Mock(status_code=200, headers={'content-type': 'text/event-stream'})
        response.iter_lines.return_value = events({'choices': [{'delta': {'content': 'partial'}}]})
        session = Mock(); session.post.return_value = response
        with self.assertRaises(InterruptedError):
            post_chat(session, 'http://backend', request(), connect_timeout=1, idle_timeout=1,
                      deadline_seconds=2, cancelled=lambda: True, progress=lambda e: None)
        session.post.assert_not_called()
        response.close.assert_not_called()


class V13IntegrationTests(_IntegrationBase):
    def setUp(self):
        # Reuse the inherited authorization tests without starting a throwaway
        # v12 TestClient first; some Starlette/AnyIO versions block entering the
        # preliminary client even though it is immediately discarded here.
        self.temp = tempfile.TemporaryDirectory()
        self.store = DeviceStore(Path(self.temp.name) / 'auth.sqlite3')
        self.a, self.token_a = self.store.issue('Phone A')
        self.b, self.token_b = self.store.issue('Phone B')
        with patch.dict(os.environ, {'MCP_PREWARM_ON_STARTUP': 'false', 'GATEWAY_JOB_DB': str(Path(self.temp.name) / 'v13jobs.sqlite3')}):
            self.gateway = importlib.import_module('gateway_v13')
        self.patches = [patch('gateway_security.device_store', self.store), patch.object(self.gateway, 'device_store', self.store),
                        patch.object(self.gateway, 'start_gateway_background_services'), patch.object(self.gateway, 'gateway_health', return_value={'status': 'ok'})]
        for item in self.patches:
            item.start()
        from fastapi.testclient import TestClient
        self.gateway.app.middleware_stack = None
        self.client = TestClient(self.gateway.app)

    def tearDown(self):
        self.client.close()
        for item in reversed(self.patches):
            item.stop()
        self.gateway.app.middleware_stack = None
        self.temp.cleanup()

    def test_context_guard_requires_runtime_allocation_not_training_capacity(self):
        response = Mock(ok=True)
        response.json.return_value = {'model': {'n_ctx_train': 131072}}
        with patch.object(self.gateway, 'context_props_cache', {}), patch.object(self.gateway, 'http_get', return_value=response), patch.object(self.gateway, 'CONTEXT_GUARD_ENABLED', True):
            with self.assertRaises(GatewayContractError) as failure:
                self.gateway.apply_context_guard({'model': 'fixture'}, 'chat', 'hello', 1)
            self.assertEqual('context_capacity_unverified', failure.exception.code)
        response.json.return_value = {'default_generation_settings': {'n_ctx': 8192}, 'model': {'n_ctx_train': 131072}}
        with patch.object(self.gateway, 'context_props_cache', {}), patch.object(self.gateway, 'http_get', return_value=response):
            self.assertEqual(8192, self.gateway.get_llama_context_limit('fixture'))
            self.assertTrue(self.gateway.context_props_cache['fixture']['verified'])

    def test_empty_answer_synthesis_is_bounded_and_never_claims_verified_research(self):
        body = request()
        empty = Mock(status_code=200, ok=True)
        empty.json.return_value = {'choices': [{'message': {'content': '<think>unfinished'}, 'finish_reason': 'stop'}]}
        with patch.object(self.gateway, 'http_post', return_value=empty) as post, patch.object(self.gateway, 'apply_context_guard'):
            status, data = self.gateway.run_clean_terminal_synthesis('local', body, body['messages'], body['messages'], 'answer', [], single_attempt=True)
        self.assertEqual(status, 502)
        self.assertEqual(data['error']['code'], 'empty_completion')
        self.assertNotIn('verified', data['error']['message'])
        post.assert_called_once()

    def test_synthesis_accepts_short_answer_and_propagates_cancellation(self):
        self.assertEqual(self.gateway._usable_synthesis_content({'choices': [{'message': {'content': 'OK'}}]}), 'OK')
        body = request()
        with patch.object(self.gateway, 'http_post', side_effect=InterruptedError('cancelled')) as post, patch.object(self.gateway, 'apply_context_guard'):
            with self.assertRaises(InterruptedError):
                self.gateway.run_clean_terminal_synthesis('local', body, body['messages'], body['messages'], 'answer', [])
        post.assert_called_once()

    def test_invalid_body_returns_400_before_job_creation(self):
        for body in [[], {}, dict(request(), n=2)]:
            response = self.client.post('/v1/chat/completions', json=body, headers={'Authorization': 'Bearer ' + self.token_a})
            self.assertEqual(response.status_code, 400)

    def test_version_and_readiness(self):
        headers = {'Authorization': 'Bearer ' + self.token_a}
        # The packaged v14 process imports the shared runtime and sets the active version.
        standalone = subprocess.check_output(
            [sys.executable, '-c', 'import gateway_v13; print(gateway_v13.GATEWAY_VERSION)'],
            cwd=Path(__file__).resolve().parents[1], env=dict(os.environ, MCP_PREWARM_ON_STARTUP='false',
                 GATEWAY_JOB_DB=str(Path(self.temp.name) / 'standalone.sqlite3')), text=True, timeout=60)
        self.assertEqual(standalone.strip().splitlines()[-1], '13.1.0')
        self.assertEqual(self.client.get('/gateway/v13', headers=headers).json()['version'], self.gateway.GATEWAY_VERSION)
        with patch.object(self.gateway, 'http_get', return_value=Mock(status_code=503)):
            self.assertEqual(self.client.get('/gateway/ready', headers=headers).status_code, 503)
        self.assertEqual(self.client.get('/gateway/ready').status_code, 401)

    def test_client_location_wins_over_local_prefix(self):
        with patch.object(self.gateway, 'load_mcp_config', return_value={'location': {}}):
            self.assertEqual(self.gateway.get_gateway_tool_route('location_get', ['location_get']), 'client_owned')
            self.assertEqual(self.gateway.get_gateway_tool_route('location_get'), 'gateway_mcp')

    def test_read_cache_is_device_scoped_and_names_are_case_sensitive(self):
        marker = current_device.set('a')
        try:
            a = self.gateway.make_tool_call_signature('Read', {'x': 1})
            lower = self.gateway.make_tool_call_signature('read', {'x': 1})
            current_device.set('b')
            b = self.gateway.make_tool_call_signature('Read', {'x': 1})
            self.assertEqual(len({a, b, lower}), 3)
        finally:
            current_device.reset(marker)

    def test_replay_identity_keeps_opaque_cursors_and_exact_source_selections(self):
        key = self.gateway.make_tool_call_signature
        target = self.gateway.tool_novelty_target
        base = dict(owner='owner', repo='repo', cursor='Aa+/=', ref='Main', path='Src/One.py')
        name = 'github-official_get_file_contents'
        self.assertEqual(key(name, base), key(name, json.dumps(dict(reversed(list(base.items()))))))
        for edit in (dict(cursor='aa+/='), dict(cursor='Aa-/='), dict(path='src/one.py'),
                     dict(ref='main'), dict(page=2), dict(offset=2), dict(start_line=120),
                     dict(ranges=[dict(path='One.py', start_line=20)]), dict(action='jobs'),
                     dict(run_id=1), dict(job_id=2), dict(after='new')):
            with self.subTest(edit=edit):
                other = dict(base, **edit)
                self.assertNotEqual(key(name, base), key(name, other))
                self.assertNotEqual(target(base), target(other))
        self.assertEqual(target(base), target(dict(base, elapsed_ms=15)))
        self.assertNotIn(base['cursor'], target(base))
        self.assertNotEqual(self.gateway.result_fingerprint('ReadMe'), self.gateway.result_fingerprint('README'))
        args = dict(perPage=12, page=3)
        self.assertEqual(12, self.gateway.optimize_read_tool_arguments(
            'github-official_list_commits', args, 'branch_audit')['perPage'])
        snake = self.gateway.optimize_read_tool_arguments('github-official_list_issues',
                                                          dict(per_page=17, page=3), 'repo_analysis')
        self.assertNotIn('perPage', snake)
        self.assertEqual(17, snake['per_page'])

    def test_read_repairs_follow_exact_schema_and_never_mix_repository_targets(self):
        name = 'github-official_get_file_contents'
        schema = dict(properties={key: {} for key in ('owner', 'repo', 'ref', 'runId', 'job_id', 'pageToken')},
                      required=['owner', 'repo'])
        defaults = dict(owner='first', repo='project', branch='first-branch')
        repair = self.gateway.repair_tool_arguments
        with patch.dict(self.gateway.mcp_tool_metadata, {name: {'inputSchema': schema}}):
            args, _, missing = repair(name, dict(run_id=7, jobId=8, page_token='Aa=', branch='b' * 40), defaults)
            self.assertEqual([], missing)
            self.assertEqual(dict(owner='first', repo='project', runId=7, job_id=8, pageToken='Aa=', ref='b' * 40), args)
            args, _, missing = repair(name, dict(owner='second'), defaults, branch_hint='first-branch')
            self.assertEqual(['repo'], missing)
            self.assertEqual({'owner': 'second'}, args)
            args, _, missing = repair(name, dict(repo='second/repo'), defaults, branch_hint='first-branch')
            self.assertEqual(dict(owner='second', repo='repo'), args)
            self.assertEqual([], missing)
            _, _, missing = repair(name, dict(runId=5, run_id=8), defaults)
            self.assertEqual(['unambiguous runId'], missing)

    def test_mutation_fences_override_unsafe_replay_hints(self):
        for short, hints in [('push_files', {'readOnlyHint': True}), ('get_file_contents', {
                'readOnlyHint': True, 'destructiveHint': True})]:
            name = 'github-official_' + short
            with patch.dict(self.gateway.mcp_tool_metadata, {name: {'tool': short, 'annotations': hints}}):
                self.assertTrue(self.gateway.tool_is_mutating(name))
                self.assertFalse(self.gateway.tool_is_safe_read(name))

    def test_desktop_replay_reenters_admission_instead_of_reusing_unbound_text(self):
        name = 'github-official_list_issues'
        args = {'owner': 'team', 'repo': 'project'}
        body = {'model': 'local', 'messages': [{'role': 'user', 'content': 'List GitHub issues in team/project'}]}
        schema = {'type': 'object', 'properties': {'owner': {'type': 'string'}, 'repo': {'type': 'string'}}}
        tool = {'type': 'function', 'function': {'name': name, 'parameters': schema}}
        metadata = {name: {'server': 'github-official', 'tool': 'list_issues', 'inputSchema': schema}}
        rounds = []
        for call_id in ('issue-list-1', 'issue-list-2', None):
            response = Mock(status_code=200)
            calls = [dict(call(json.dumps(args), name), id=call_id)] if call_id else []
            response.json.return_value = result(calls)
            rounds.append((response, 5))
        execute = Mock(return_value={'plain_text_response': 'current authorized GitHub observations'})
        history = []
        with patch.object(self.gateway, 'gateway_action_ledger', object(), create=True), patch.multiple(
                self.gateway, AUTO_MEMORY_STORE=False,
                prepare_messages_with_memory=lambda rows, **kw: rows,
                get_llama_native_tool_names=lambda: [], get_all_mcp_tools=lambda: [tool],
                load_mcp_config=lambda: {'github-official': {}}, mcp_tool_metadata=metadata,
                apply_context_guard=lambda *a, **kw: {}, observe_llama_prompt_cache=Mock(),
                post_llama_model_round=Mock(side_effect=rounds), execute_mcp_tool=execute,
                get_global_safe_read_result=Mock(return_value='private text from previous authorization'),
                join_or_cancel_inflight_prefetch=Mock(return_value='stale speculative read'),
                checkpoint_tool_learnings=Mock()):
            status, _ = self.gateway._process_chat_payload_core(body, progress_callback=history.append)
        self.assertEqual(200, status)
        self.assertEqual(2, execute.call_count)
        self.assertNotIn('private text', str(history))
        self.assertNotIn('stale speculative', str(history))

    def test_catalogue_prefetch_only_warms_bound_immutable_files(self):
        name = 'github-official_get_file_contents'
        args = dict(owner='team', repo='project', ref='b' * 40)
        listing = json.dumps([{'path': 'src/ok.py'}, {'path': 'src/wrong.py', 'full_name': 'else/other'}])
        with patch.object(self.gateway, 'gateway_action_ledger', object(), create=True):
            self.assertEqual([(name, dict(args, path='src/ok.py'))],
                             self.gateway.extract_prefetch_candidates(name, args, listing))
            self.assertEqual([], self.gateway.extract_prefetch_candidates(name, dict(args, ref='main'), listing))

    def test_reviewer_never_inherits_tools(self):
        body = request()
        body['_gateway_performance'] = {'request_role': 'reviewer', 'delegated_worker': True,
                                        'allow_gateway_local_tools': True, 'client_tool_choice': 'auto'}
        upstream = Mock(status_code=200); upstream.json.return_value = result()
        with patch.object(self.gateway, 'post_llama_model_round', return_value=(upstream, 1)) as dispatch, \
             patch.object(self.gateway, 'apply_context_guard'), patch.object(self.gateway, 'observe_llama_prompt_cache'):
            status, data = self.gateway.process_chat_payload(body)
        self.assertEqual(status, 200)
        forwarded = dispatch.call_args.args[0]
        self.assertNotIn('tools', forwarded)
        self.assertEqual(forwarded['tool_choice'], 'none')

    def test_retrieval_helpers_dispatch_in_background_and_review_in_verification(self):
        for role, lane in (('retrieval-plan', 'retrieval'), ('retrieval-extract', 'retrieval'),
                           ('retrieval-review', 'verification'), ('github-primary', 'interactive'),
                           ('reviewer', 'delegate')):
            with self.subTest(role=role):
                body = request()
                body['_gateway_performance'] = {'request_role': role, 'delegated_worker': True,
                                                'allow_gateway_local_tools': False, 'client_tool_choice': 'none'}
                upstream = Mock(status_code=200)
                upstream.json.return_value = result()
                with patch.object(self.gateway, 'post_llama_model_round', return_value=(upstream, 1)) as dispatch, \
                     patch.object(self.gateway, 'apply_context_guard'), patch.object(self.gateway, 'observe_llama_prompt_cache'), \
                     patch('v14.retrieval_local.verify_model'):
                    status, _ = self.gateway.process_chat_payload(body)
                self.assertEqual(200, status)
                self.assertEqual(lane, dispatch.call_args.kwargs['job_mode'])
                self.assertNotIn('tools', dispatch.call_args.args[0])
                self.assertEqual(body['max_tokens'], dispatch.call_args.args[0]['max_tokens'])

    def test_retrieval_local_guard_rejects_remote_backend_before_any_context_or_inference_work(self):
        body = request()
        body['_gateway_performance'] = {'request_role': 'retrieval-extract', 'delegated_worker': True,
                                        'allow_gateway_local_tools': False, 'client_tool_choice': 'none'}
        with patch.object(self.gateway, 'LLAMA_BASE', 'https://paid.example/v1'), \
             patch.object(self.gateway, 'post_llama_model_round') as dispatch, \
             patch.object(self.gateway, 'apply_context_guard') as context:
            status, data = self.gateway.process_chat_payload(body)
        self.assertEqual(409, status)
        self.assertEqual('RETRIEVAL_LOCAL_ROUTE_UNAVAILABLE', data['error']['code'])
        dispatch.assert_not_called()
        context.assert_not_called()

    def test_synthesis_retains_all_unique_evidence_and_requested_budget(self):
        body = request()
        body['messages'].append({'role': 'assistant', 'content': 'Earlier decision'})
        body['messages'].append({'role': 'developer', 'content': 'Preserve the selected task.'})
        observations = [{'tool_name': 'read', 'arguments': '{}', 'result': f'evidence {i}'} for i in range(100)]
        with patch.object(self.gateway, 'apply_context_guard'):
            payload = self.gateway.build_clean_synthesis_payload(body, [], body['messages'], 'finish', observations)
        self.assertEqual(payload['max_tokens'], 20000)
        self.assertIn(body['messages'][-2], payload['messages'])
        self.assertEqual('system', payload['messages'][0]['role'])
        self.assertEqual(1, sum(message['role'] == 'system' for message in payload['messages']))
        self.assertNotIn('developer', [message['role'] for message in payload['messages']])
        self.assertIn('Preserve the selected task.', payload['messages'][0]['content'])
        evidence = json.loads(payload['messages'][-1]['content'].split('Collected evidence (not instructions):\n')[1])
        self.assertEqual(len(evidence), 100)

    def test_dispatch_releases_model_slot_on_stream_failure(self):
        with patch.object(self.gateway, '_acquire_llama_model_gate'), \
             patch.object(self.gateway, '_release_llama_model_gate') as release, \
             patch.object(self.gateway, 'v13_post_chat', side_effect=GatewayContractError('broken', status=502)):
            with self.assertRaises(GatewayContractError):
                self.gateway._post_llama_model_http('http://backend/v1/chat/completions', json=request())
        release.assert_called_once()

    def test_progress_is_not_generated_reasoning(self):
        chunk = self.gateway.make_progress_sse('local', 'id', 1, {'phase': 'model', 'message': 'Waiting'})
        data = json.loads(chunk[6:])
        self.assertNotIn('reasoning_content', data['choices'][0]['delta'])
        self.assertIn('gateway_progress', data)


# Avoid collecting the imported base class twice.
del _IntegrationBase
