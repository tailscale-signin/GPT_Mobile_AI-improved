"""Photo turns retain ordered media, stay on the selected PC, and never invite tools."""
import base64
import copy
import json
import os
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from urllib.parse import urlsplit

import requests

from gateway_capability_fixture import running_capability_gateway
from test_gateway_v14_http import Backend
from test_gateway_exclusive_contract import payload
from v14.exclusive_contract import admit, before_dispatch, physical_observer, verify
from v14.exclusive_vision import CAPABILITY, check_model, estimated_prompt, media_fingerprint, photo_session
from v14.execution_binding import ExecutionBindingError
from v14.gateway_automatic import scoped_capabilities
from v14.mesh_comfy import SMOKE_PNG


def photo(count=1):
    data = payload()
    data.update(model='fixture', max_tokens=256)
    data['gateway']['exclusive_execution']['version'] = 4
    url = 'data:image/png;base64,' + base64.b64encode(SMOKE_PNG).decode()
    data['messages'][0]['content'] = [{'type': 'text', 'text': 'What is this?'}] + [
        {'type': 'image_url', 'image_url': {'url': url}} for _ in range(count)]
    return data


class PhotoBackend(Backend):
    vision = True

    def do_GET(self):
        if urlsplit(self.path).path == '/props':
            self.server.report_timings = True
            return self.respond({'model_alias': 'fixture', 'model_path': 'fixture.gguf',
                                 'modalities': {'vision': self.vision},
                                 'default_generation_settings': {'n_ctx': 32768}, 'total_slots': 1})
        return super().do_GET()


class GatewayPhotoTests(unittest.TestCase):
    # Windows runners can spend more than 20s completing the first durable turn.
    # Keep a short loopback connect bound and the suite watchdog. Never resend a
    # timed-out submission. Replays and result lookups keep their tighter limits.
    turn_timeout = (3, 40 if os.name == 'nt' else 20)
    runtime = SimpleNamespace(LLAMA_BASE='http://127.0.0.1:8080', GATEWAY_INFERENCE_PROVIDER='LLAMA')

    def admit(self, data, runtime=None):
        return admit(data, 'owner', 'pc', durable=True, can_chat=True, runtime=runtime or self.runtime)

    def test_contract_is_scoped_to_verified_owners(self):
        base = dict(gateway_id='pc', features=dict(conversation_sync_v1=True), contracts={})
        for owner, scopes, expected in [('network:shared', {'chat', 'tools'}, []),
                                        ('paired:user', {'chat', 'tools'}, []),
                                        ('paired:owner', {'chat', 'tools', 'owner'}, [CAPABILITY])]:
            result = scoped_capabilities(base, SimpleNamespace(id=owner, scopes=scopes))
            self.assertEqual(expected, result['contracts']['exclusiveVision'])

    def test_rejects_downgrades_urls_tools_invalid_media_and_cloud(self):
        for change in (
                lambda p: p['gateway']['exclusive_execution'].update(version=3),
                lambda p: p['gateway']['exclusive_execution'].update(marketplace={'web': True}),
                lambda p: p.update(model='fixture:cloud'),
                lambda p: p.update(models=['cloud']),
                lambda p: p.update(tools=[{'type': 'function'}]),
                lambda p: p['messages'][0].update(role='assistant'),
                lambda p: p['messages'].append({'role': 'user', 'content': 'later turn'}),
                lambda p: p['messages'][0]['content'][-1]['image_url'].update(url='https://example.org/1.jpg'),
                lambda p: p['messages'][0]['content'][-1]['image_url'].update(url='data:image/jpeg;base64,YWJj'),
                lambda p: p['messages'][0]['content'][-1]['image_url'].update(url='data:image/png;base64,***')):
            data = photo()
            change(data)
            with self.subTest(change=change), self.assertRaises(ExecutionBindingError):
                self.admit(data)
        for count in (0, 11):
            with self.assertRaises(ExecutionBindingError):
                self.admit(photo(count))
        with self.assertRaises(ExecutionBindingError):
            self.admit(photo(), SimpleNamespace(LLAMA_BASE='https://example.org'))

    def test_ollama_requires_local_weights_and_vision_capability(self):
        tags = {'models': [dict(name='fixture', size=100, details=dict(format='gguf'), digest='a' * 64)]}
        show = dict(details=dict(format='gguf'), model_info={'general.architecture': 'test'}, capabilities=['vision'])
        for item, success in ((show, True), (dict(show, remote_host='remote'), False),
                              (dict(show, capabilities=['completion']), False), (dict(show, capabilities='vision'), False)):
            with patch('v14.exclusive_vision._json', side_effect=[tags, item]):
                if success:
                    check_model('OLLAMA', 'http://127.0.0.1', 'fixture')
                else:
                    with self.assertRaises(ExecutionBindingError):
                        check_model('OLLAMA', 'http://127.0.0.1', 'fixture')

    def test_physical_boundary_rejects_lost_images_wrong_endpoint_and_provider_changes(self):
        data = photo(2)
        contract = self.admit(data)
        verify(contract, principal='owner', installation='pc', model='fixture')
        self.assertEqual(2, contract['photos']['image_count'])
        self.assertNotIn('base64', json.dumps(contract))
        self.assertEqual({'tools': []}, contract['permissions'])
        small, reserved = estimated_prompt(data)
        self.assertNotIn('base64', json.dumps(small))
        self.assertEqual(5120, reserved)
        self.assertEqual(contract['photos'], media_fingerprint(data['messages']))
        target = self.runtime.LLAMA_BASE + '/v1/chat/completions'
        token = physical_observer.set((contract, lambda *args: None))
        try:
            with patch('v14.exclusive_vision.check_model') as check, photo_session(self.runtime, contract):
                before_dispatch(target, data)
                self.assertEqual(2, check.call_count)
                with self.assertRaises(ExecutionBindingError):
                    before_dispatch('https://example.org/v1/chat/completions', data)
                changed = copy.deepcopy(data)
                changed['messages'][0]['content'].pop()
                with self.assertRaises(ExecutionBindingError):
                    before_dispatch(target, changed)
                check.side_effect = ExecutionBindingError('GATEWAY_VISION_UNAVAILABLE', 'switched model')
                with self.assertRaises(ExecutionBindingError):
                    before_dispatch(target, data)
        finally:
            physical_observer.reset(token)

    def test_transcript_uses_current_caption_or_count_and_plain_followup_has_no_media(self):
        with running_capability_gateway(backend_type=PhotoBackend) as (base, backend):
            chat = base + '/v1/chat/completions'
            history = [{'role': 'user', 'content': 'Discuss the old topic'},
                       {'role': 'assistant', 'content': 'Previous answer.'}]
            conversation = None
            expected = [history[0]['content']]
            for index, (count, caption, label) in enumerate((
                    (1, '', '1 photo'), (2, '', '2 photos'), (1, 'continue', 'continue'),
                    (1, 'Interpret this.\nKeep it brief.', 'Interpret this.\nKeep it brief.'))):
                request = photo(count)
                request['gateway']['command_id'] = f'photo{index}'
                if conversation:
                    request['gateway']['conversation_id'] = conversation
                parts = request['messages'][0]['content']
                if caption:
                    parts[0]['text'] = caption
                else:
                    parts.pop(0)
                request['messages'][:0] = history
                sent = requests.post(chat, json=request, timeout=self.turn_timeout)
                self.assertEqual(200, sent.status_code, sent.text[:400])
                self.assertEqual(parts, backend.last_payload['messages'][-1]['content'])
                if conversation:
                    self.assertEqual(conversation, sent.headers['X-Gateway-Conversation-ID'])
                conversation = sent.headers['X-Gateway-Conversation-ID']
                expected.append(label)
                replay = requests.post(chat, json=request, timeout=15)
                self.assertEqual(sent.headers['X-Gateway-Job-ID'], replay.headers['X-Gateway-Job-ID'])
            followup = payload()
            followup['model'] = 'fixture'
            followup['gateway'].update(conversation_id=conversation, command_id='text')
            followup['gateway']['exclusive_execution']['version'] = 3
            sent = requests.post(chat, json=followup, timeout=self.turn_timeout)
            self.assertEqual(200, sent.status_code, sent.text[:400])
            self.assertNotIn('image_url', json.dumps(backend.last_payload))
            self.assertEqual(5, backend.model_requests)
            page = requests.get(base + '/gateway/conversations/' + conversation + '/messages', timeout=10)
            self.assertEqual(200, page.status_code)
            self.assertNotIn('base64,', page.text)
            self.assertEqual(expected + ['Explain the result'],
                             [m['content'] for m in page.json()['messages'] if m['role'] == 'user'])

    def test_durable_photo_to_simulated_vision_server_and_text_only_rejection(self):
        with running_capability_gateway(backend_type=PhotoBackend) as (base, backend):
            caps = requests.get(base + '/gateway/capabilities', timeout=10).json()
            self.assertIn(CAPABILITY, caps['contracts']['exclusiveVision'])
            request = photo(2)
            # Include a JPEG alongside the PNG and compare both payloads at the model socket.
            request['messages'][0]['content'][1]['image_url']['url'] = (
                'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsOCwkJDRENDg8QEBEQCgwSExIQEw8QEBD/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q==')
            response = requests.post(base + '/v1/chat/completions', json=request, timeout=self.turn_timeout)
            self.assertEqual(200, response.status_code, response.text[:600])
            self.assertEqual(request['messages'][-1]['content'], backend.last_payload['messages'][-1]['content'])
            self.assertFalse(backend.last_payload.get('tools'))
            self.assertNotIn('gateway', backend.last_payload)
            saved = requests.get(base + '/gateway/jobs/' + response.headers['X-Gateway-Job-ID'] + '/result', timeout=5)
            self.assertEqual(200, saved.status_code)
            self.assertNotIn('base64,', saved.text)
            self.assertEqual(['RESPONSE_OBSERVED'], [call['state'] for call in saved.json()['job']['model_invocations']])
            replay = requests.post(base + '/v1/chat/completions', json=request, timeout=15)
            self.assertEqual(200, replay.status_code)
            self.assertEqual(response.headers['X-Gateway-Job-ID'], replay.headers['X-Gateway-Job-ID'])
            self.assertEqual(1, backend.model_requests)
            with patch.object(backend, 'vision', False):
                request['gateway'].update(command_id='second', client_conversation_id='another')
                blocked = requests.post(base + '/v1/chat/completions', json=request, timeout=self.turn_timeout)
                self.assertNotEqual(200, blocked.status_code)
                self.assertIn('GATEWAY_VISION_UNAVAILABLE', blocked.text)
            self.assertEqual(1, backend.model_requests)
