"""Exercise the production control listener over a real loopback TLS socket.

This verifies transport integration, not a physical Android/Windows pairing.
"""
import asyncio
import base64
import gc
import hashlib
import json
from pathlib import Path
import socket
import sys
import tempfile
import time
from types import SimpleNamespace
import unittest
import uuid
from unittest.mock import patch

import requests
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import DEFAULTS, atomic_json
from desktop.control_settings import Controller
from desktop import control_server as control
from starlette.requests import Request


class UploadBudgetTests(unittest.IsolatedAsyncioTestCase):
    @staticmethod
    def request(headers, chunks):
        data = iter(chunks)

        async def receive():
            chunk, more = next(data)
            if chunk is None:
                await asyncio.sleep(1)
            return dict(type='http.request', body=chunk, more_body=more)

        return Request(dict(type='http', headers=headers), receive)

    async def test_upload_budget_scales_with_size_and_stays_inside_signature_window(self):
        self.assertEqual(15, control._body_deadline(512, control.MESH_REQUEST))
        self.assertLess(15, control._body_deadline(control.MAX_REQUEST, control.MAX_REQUEST))
        self.assertLess(control._body_deadline(control.MAX_REQUEST, control.MAX_REQUEST),
                        control._body_deadline(control.MESH_REQUEST, control.MESH_REQUEST))
        self.assertLess(control._body_deadline(control.MESH_REQUEST, control.MESH_REQUEST), 90)
        request = self.request([(b'content-length', b'6')], [(b'abc', True), (b'def', False)])
        self.assertEqual(b'abcdef', await control._read_body(request, control.MAX_REQUEST))
        chunked = self.request([], [(b'abc', True), (b'def', False)])
        self.assertEqual(b'abcdef', await control._read_body(chunked, control.MAX_REQUEST))

    async def test_stalled_or_misdeclared_body_does_not_reach_dispatch(self):
        length = (b'content-length', b'3')
        for headers, chunks, status in [
            ([length, length], [], 400), ([length, (b'transfer-encoding', b'chunked')], [], 400),
            ([(b'content-length', b'100000000')], [], 413), ([length], [(b'ab', False)], 400),
            ([length], [(b'abcd', False)], 413), ([], [(b'abc', True), (None, False)], 408)
        ]:
            with self.subTest(headers=headers), patch.object(control, '_BODY_IDLE', .01):
                with self.assertRaises(control.ControlError) as failure:
                    await control._read_body(self.request(headers, chunks), control.MESH_REQUEST)
                self.assertEqual(status, failure.exception.status)


class PairedControlTlsTests(unittest.TestCase):
    def setUp(self):
        # Desktop discovery also runs Tk tests in this process. Drain their
        # reference cycles on the UI thread before starting Uvicorn. Otherwise
        # each Tk finalizer can stall the TLS thread waiting for a dead UI.
        gc.collect()
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        atomic_json(self.root / 'settings.json', DEFAULTS)
        self.control = Controller(SimpleNamespace(root=self.root, cfg=dict(DEFAULTS)))
        with self.control.store.tx() as db:
            db.execute('CREATE TABLE gateway_installation (key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES ('gateway_id','tls-integration-pc')")
        self.control.store.observe_runtime(True, [])
        with socket.socket() as reservation:
            reservation.bind(('127.0.0.1', 0))
            port = reservation.getsockname()[1]
        self.control.enable({'host': '127.0.0.1', 'port': port})
        self.addCleanup(self.control.close)
        deadline = time.monotonic() + 5
        while not self.control.description()['enabled'] and time.monotonic() < deadline:
            time.sleep(.02)
        self.assertTrue(self.control.description()['enabled'], 'The production TLS listener did not start')
        self.client = requests.Session()
        self.client.trust_env = False
        self.addCleanup(self.client.close)
        self.certificate = str(self.root / 'data' / 'control-certificate.pem')
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.public = base64.b64encode(self.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()

    def headers(self, token, method, path, body):
        stamp, nonce = str(int(time.time())), uuid.uuid4().hex
        message = '\n'.join(('gptmobile-control-v1', 'tls-integration-pc', method, path,
                             stamp, nonce, hashlib.sha256(body).hexdigest())).encode()
        signature = base64.b64encode(self.key.sign(message, ec.ECDSA(hashes.SHA256()))).decode()
        return {'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json',
                'X-Gateway-Installation-ID': 'tls-integration-pc',
                'X-Gateway-Device-Time': stamp, 'X-Gateway-Device-Nonce': nonce,
                'X-Gateway-Device-Signature': signature}

    def call(self, token, method, path, value=None, headers=None, timeout=None):
        body = json.dumps(value, separators=(',', ':')).encode() if value is not None else b''
        request_timeout = getattr(self, 'request_timeout', (3, 5)) if timeout is None else timeout
        return self.client.request(method, self.control.endpoint + path, data=body,
                                   headers=headers or self.headers(token, method, path, body),
                                   verify=self.certificate, timeout=request_timeout, allow_redirects=False)

    def pair(self):
        invitation = self.control.local('control-pairing-create', {
            'name': 'Transport test', 'repositories': ['owner/approved']})
        response = self.call(invitation['code'], 'POST', '/gateway/pairing/claim', {
            'installation_id': invitation['installation_id'], 'device_name': 'Test device',
            'public_key': self.public})
        self.assertEqual(200, response.status_code, response.text)
        finish = {'pairing_id': response.json()['pairing_id'], 'public_key': self.public}
        self.assertEqual(202, self.call(invitation['code'], 'POST', '/gateway/pairing/finish', finish).status_code)
        self.control.local('control-pairing-confirm', {'pairing_id': finish['pairing_id'], 'approved': True})
        response = self.call(invitation['code'], 'POST', '/gateway/pairing/finish', finish)
        self.assertEqual(200, response.status_code, response.text)
        grant = response.json()
        self.assertEqual(invitation['fingerprint'], grant['fingerprint'])
        return grant

    def test_owner_execution_observation_and_strict_route_survive_signed_proxy(self):
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        from threading import Thread
        calls = []
        class Backend(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                self.rfile.read(int(self.headers.get('Content-Length', '0')))
                calls.append((self.path, self.headers))
                self.send_response(200)
                self.send_header('Content-Type', 'application/json')
                self.send_header('X-Nexus-Gateway-ID', 'tls-integration-pc')
                self.end_headers()
                self.wfile.write(b'{}')

            do_POST = do_GET

        grant = self.pair()
        self.assertEqual('owner', grant['role'])
        server = ThreadingHTTPServer(('127.0.0.1', 0), Backend)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        Thread(target=server.serve_forever, daemon=True).start()
        self.control.supervisor.token = uuid.uuid4().hex
        self.control.supervisor.cfg.update(bind_host='127.0.0.1', port=server.server_port)
        execution = uuid.uuid4().hex
        exclusive = {'gateway': {'exclusive_execution': {'version': 3}, 'store_conversation': True}}
        for method, path, data in [('GET', '/gateway/telemetry', None), ('POST', '/chat/completions', exclusive)]:
            raw = json.dumps(data, separators=(',', ':')).encode() if data else b''
            headers = self.headers(grant['token'], method, path, raw)
            headers['X-Nexus-Execution-ID'] = execution
            if data:
                headers['X-Nexus-Local-Only'] = '1'
            result = self.call(grant['token'], method, path, data, headers)
            self.assertEqual(200, result.status_code, result.text)
            self.assertEqual('tls-integration-pc', result.headers['X-Nexus-Gateway-ID'])
            self.assertEqual(path, calls[-1][0])
            forwarded = calls[-1][1]
            self.assertEqual(execution, forwarded['X-Nexus-Execution-ID'])
            self.assertEqual('paired:' + grant['device_id'], forwarded['X-Gateway-Control-Principal'])
            self.assertNotIn('Authorization', forwarded)
            if data:
                self.assertEqual('1', forwarded['X-Nexus-Local-Only'])
        self.assertEqual(2, len(calls))

    def test_normal_owner_receipt_reports_same_interface_port_without_confirming_profile_binding(self):
        with patch.object(self.control, 'connection_port', return_value=8090):
            owner = self.pair()
        self.assertFalse(owner['engineering_connection'])
        self.assertEqual(8090, owner['gateway_port'])
        settings = self.call(owner['token'], 'GET', '/gateway/settings')
        self.assertTrue(settings.json()['effective']['engineering_enabled'])

    def test_signed_unreal_transfer_through_listener_to_loopback_editor(self):
        from threading import Thread
        import uvicorn
        from fastapi import FastAPI
        from desktop.mesh_studio import native_request
        from gateway_security import DeviceStore
        from test_gateway_unreal_link import Editor, STATUS_INFO, BASE, JOBS, JOB, UID, model, plan, part
        from v14.config import Config
        from v14.identity import Admission, control_grant
        from v14.service import LoadGuard, ServiceState
        from v14.unreal_routes import install_unreal_routes

        grant = self.pair()
        token = grant['token']
        editor = Editor()
        editor.start()
        self.addCleanup(editor.stop)
        native_request(self.root, dict(action='unreal-save', enabled=True, port=editor.port), None)
        self.control.supervisor.token = uuid.uuid4().hex
        journal = self.root / 'data' / 'jobs.sqlite3'
        cfg = Config(mode='open_network', management_token=self.control.supervisor.token, control_journal=str(journal))
        runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=journal,
                                  gateway_conversations=SimpleNamespace(gateway_id=lambda: 'tls-integration-pc'))
        app = FastAPI()
        app.add_middleware(LoadGuard, config=cfg, state=ServiceState())
        app.add_middleware(Admission, config=cfg, store=DeviceStore(self.root / 'auth.db'))
        install_unreal_routes(app, runtime, lambda user: (control_grant(cfg, user) or {}).get('role') == 'owner')
        with socket.socket() as listener, patch.dict('os.environ', LOCALAPPDATA=str(self.root)):
            listener.bind(('127.0.0.1', 0))
            self.control.supervisor.cfg.update(bind_host='127.0.0.1', port=listener.getsockname()[1])
            server = uvicorn.Server(uvicorn.Config(app, proxy_headers=False, log_config=None, access_log=False))
            thread = Thread(target=server.run, kwargs={'sockets': [listener]}, daemon=True)
            thread.start()
            try:
                deadline = time.monotonic() + 5
                while not server.started and time.monotonic() < deadline:
                    time.sleep(.01)
                self.assertTrue(server.started)
                path = BASE + '/status'
                headers = self.headers(token, 'GET', path, b'')
                private = dict(headers, **{'X-Gateway-Conversation-Retention': 'none'})
                self.assertEqual(self.call(token, 'GET', path, headers=private).status_code, 403)
                self.assertFalse(editor.requests)
                ready = self.call(token, 'GET', path, headers=headers)
                self.assertEqual(ready.json(), STATUS_INFO)
                self.assertEqual(ready.headers['X-Content-Type-Options'], 'nosniff')
                self.assertNotEqual(self.call(token, 'GET', path, headers=headers).status_code, 200)
                self.assertEqual(self.call(token, 'GET', '/v1' + path).json(), STATUS_INFO)
                source = model()
                self.call(token, 'POST', JOBS, plan(source)).raise_for_status()
                self.call(token, 'POST', JOB + '/chunk', part(source)).raise_for_status()
                self.assertEqual(self.call(token, 'POST', JOB + '/submit', {}).json()['state'], 'pending')
                self.assertEqual(editor.submissions, [{'jobId': UID}])
                self.assertEqual(self.call(token, 'GET', '/v1' + JOB).json()['id'], UID)
                self.assertEqual(self.call(token, 'POST', BASE + '/tools/call', {}).status_code, 403)
            finally:
                server.should_exit = True
                thread.join(5)
                self.assertFalse(thread.is_alive())

    def test_private_address_one_exchange_restores_same_grant_and_writes_shared_settings(self):
        from desktop.control_store import FIELDS
        from urllib.parse import parse_qs, urlsplit
        # Map the fixture's TLS socket to its test inference address. All requests
        # below traverse the real listener, certificate verification and device signatures.
        self.control.supervisor.cfg.update(access='network', bind_host='192.168.1.8')
        with patch.object(self.control, 'connection_port', return_value=8090):
            original = self.control.endpoint
            self.control.endpoint = 'https://192.168.1.8:8091'
            try:
                address = self.control.local('control-connect-address', {})['address']
            finally:
                self.control.endpoint = original
            uri = urlsplit(address)
            self.assertEqual('http://192.168.1.8:8090/v1', uri._replace(fragment='').geturl())
            code = parse_qs(uri.fragment)['code'][0]
            body = {'public_key': self.public}
            first = self.call(code, 'POST', '/gateway/connect', body)
            self.assertEqual(200, first.status_code, first.text)
            grant = first.json()
            retry = self.call(code, 'POST', '/gateway/connect', body)
            self.assertEqual(grant, retry.json())
            initial = self.call(grant['token'], 'GET', '/gateway/settings').json()
            self.assertEqual(FIELDS, set(initial['writable_fields']))
            self.assertTrue(initial['desired']['engineering_enabled'])
            command = {'installation_id': initial['installation_id'], 'expected_revision': initial['revision'],
                       'command_id': uuid.uuid4().hex, 'changes': {'workers': 3, 'active_chats': 9}}
            receipt = self.call(grant['token'], 'PATCH', '/gateway/settings', command)
            self.assertEqual(200, receipt.status_code)
            self.assertEqual(3, self.control.local('control-settings-read', {})['desired']['workers'])
            self.assertEqual(1, len(self.control.store.devices()))
            other = ec.generate_private_key(ec.SECP256R1())
            self.key = other
            other_key = base64.b64encode(other.public_key().public_bytes(
                serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
            self.assertIn(self.call(code, 'POST', '/gateway/connect', {'public_key': other_key}).status_code, (401, 403))

    def nearby_clients(self):
        from urllib.parse import parse_qs, urlsplit
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from desktop.control_server import create_app
        from v14.config import Config
        from v14.identity import Admission
        from v14.job_catalog import install_routes

        host, phone = '192.168.1.8', '192.168.1.20'
        supervisor = self.control.supervisor
        supervisor.cfg.update(access='network', bind_host=host)
        supervisor.token = uuid.uuid4().hex
        atomic_json(self.root / 'settings.json', supervisor.cfg)
        self.control.endpoint = 'https://' + host + ':8091'
        self.control.allowed_hosts.add(host + ':8091')
        atomic_json(self.root / 'data' / 'account-address-listener.json',
                    dict(endpoint=self.control.endpoint, fingerprint=self.control.fingerprint))
        app = FastAPI()
        app.state.connected_settings_root = self.root
        records = SimpleNamespace(runtime=SimpleNamespace(GATEWAY_DURABLE_JOBS=True), now=time.time,
                                  gateway_id=lambda: 'tls-integration-pc')
        install_routes(app, records, None, SimpleNamespace(instance_id='test'), None)
        app.add_middleware(Admission, config=Config(mode='open_network', host=host, allowed_hosts=(host + ':8090',)))
        tls = create_app(self.control)

        def identity(source=phone, query='?connect=1', headers=None):
            with patch.dict('os.environ', {'GATEWAY_MANAGEMENT_TOKEN': supervisor.token}), \
                    TestClient(app, base_url='http://' + host + ':8090', client=(source, 4321)) as client:
                return client.get('/v1/gateway/identity' + query, headers=headers or {}).json()

        def offer():
            info = identity()
            self.assertEqual(4, info['pairing_code_length'])
            self.assertNotIn('pairing_code', info)
            link = info['approve_connection']
            self.assertNotIn(supervisor.token, link)
            fields = parse_qs(urlsplit(link).query)
            self.assertEqual(['8090'], fields['gateway_port'])
            self.assertEqual([self.control.fingerprint], fields['fingerprint'])
            return fields['code'][0]

        def post(token, action, payload, source=phone):
            path = '/gateway/pairing/' + action
            body = json.dumps(payload).encode()
            with TestClient(tls, base_url=self.control.endpoint, client=(source, 4321)) as client:
                return client.post(path, content=body, headers=self.headers(token, 'POST', path, body))

        return identity, offer, post, phone

    def assert_stale_decisions_rejected(self, pairing_id):
        from desktop.control_store import ControlError
        for approved in (False, True):
            with self.assertRaisesRegex(ControlError, 'pairing_not_pending'):
                self.control.local('control-pairing-confirm', dict(pairing_id=pairing_id, approved=approved))

    def test_nearby_popup_only_when_listening_and_after_signed_request(self):
        import os
        identity, offer, post, phone = self.nearby_clients()
        data = self.root / 'data'
        listening = data / 'phone-approval-listening.json'
        ready = data / 'phone-approval-ready.json'
        self.assertNotIn('pairing_request', identity())
        ticket = offer()
        payload = dict(installation_id='tls-integration-pc', device_name='My Android',
                       public_key=self.public, request_approval=True)
        self.assertEqual('pairing_popup_unavailable', post(ticket, 'claim', payload).json()['error']['code'])
        atomic_json(listening, {})
        self.assertIs(True, identity()['pairing_request'])
        self.assertNotIn('pairing_request', identity(query=''))
        self.assertNotIn('pairing_request', identity('8.8.8.8'))
        self.assertNotIn('pairing_request', identity(headers={'forwarded': 'for=' + phone}))
        self.assertEqual([], self.control.store.pairings())
        self.assertFalse(ready.exists())
        self.assertEqual(403, post(ticket, 'claim', payload, '192.168.1.93').status_code)
        for invalid in (dict(pairing_code='ABCD'), dict(request_approval=1), dict(request_approval=False),
                        dict(request_approval='yes'), dict(device_name='  '), dict(device_name='Phone\u202eABC')):
            self.assertEqual(400, post(ticket, 'claim', {**payload, **invalid}).status_code)
        self.assertFalse(ready.exists())
        os.utime(listening, (time.time() - 40,) * 2)
        self.assertNotIn('pairing_request', identity())
        self.assertEqual(409, post(ticket, 'claim', payload).status_code)
        listening.touch()
        local = self.control.local('control-pairing-list', {})
        self.assertEqual('http://192.168.1.8:8090/v1', local['phone_endpoint'])
        with patch('desktop.phone_approval.atomic_json', side_effect=PermissionError):
            self.assertEqual('pairing_popup_unavailable', post(ticket, 'claim', payload).json()['error']['code'])
            self.assertEqual([], self.control.store.pairings())
        response = post(ticket, 'claim', payload)
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual('awaiting_confirmation', response.json()['state'])
        request_id = response.json()['pairing_id']
        signal = json.loads(ready.read_text())
        self.assertEqual(['signal'], list(signal))
        self.assertRegex(signal['signal'], r'^[a-f0-9]{32}$')
        # Discovery and recovery never display the same request a second time.
        self.assertEqual(429, post(offer(), 'claim', payload).status_code)
        self.assertEqual(response.json(), post(ticket, 'claim', payload).json())
        listening.unlink()
        recovery = dict(payload)
        del recovery['request_approval']
        self.assertEqual(response.json(), post(ticket, 'claim', recovery).json())
        self.assertEqual(signal, json.loads(ready.read_text()))
        item, = self.control.local('control-pairing-list', {})['items']
        self.assertTrue(item['phone_request'])
        self.assertFalse(item['code_claimed'])
        self.assertEqual('My Android', item['device_name'])
        self.assertEqual(request_id, item['pairing_id'])
        self.assertRegex(item['approval_match'], r'^[A-F0-9]{4}( [A-F0-9]{4}){2}$')
        self.assertNotIn(ticket, str(item))
        finish = dict(pairing_id=request_id, public_key=self.public)
        decision = dict(pairing_id=request_id, approved=True)
        self.assertNotEqual(200, post(ticket, 'confirm', decision).status_code)
        self.assertEqual(202, post(ticket, 'finish', finish).status_code)
        self.assertEqual([], self.control.store.devices())
        self.control.local('control-pairing-confirm', decision)
        grant = post(ticket, 'finish', finish).json()
        self.assertTrue(grant['engineering_connection'])
        self.assertEqual('owner', grant['role'])
        self.assertEqual('tls-integration-pc', grant['installation_id'])
        self.assertEqual(item['device_id'], grant['device_id'])
        self.assertEqual(self.control.fingerprint, grant['fingerprint'])
        self.assertEqual(grant, post(ticket, 'finish', finish).json())
        self.assertEqual('pairing_already_completed', post(ticket, 'cancel', finish).json()['error']['code'])
        self.assert_stale_decisions_rejected(request_id)
        self.assertEqual(grant['device_id'], self.control.store.authenticate(grant['token'])['id'])
        self.control.store.revoke(grant['device_id'])
        self.assertEqual(401, post(ticket, 'finish', finish).status_code)
        atomic_json(listening, {})
        self.assertEqual('access_revoked', post(offer(), 'claim', payload).json()['error']['code'])

    def test_supervisor_restart_retires_stale_popup_but_keeps_invitations_and_grants(self):
        grant = self.pair()
        _, offer, post, _ = self.nearby_clients()
        atomic_json(self.root / 'data' / 'phone-approval-listening.json', {})
        claim = dict(installation_id='tls-integration-pc', device_name='Android',
                     public_key=self.public, request_approval=True)
        self.assertEqual(200, post(offer(), 'claim', claim).status_code)
        self.assertEqual(2, len(self.control.store.pairings()))
        self.control.store.retire_superseded_requests()
        original, = self.control.store.pairings()
        self.assertFalse(original['phone_request'])
        self.assertEqual(grant['device_id'], self.control.store.authenticate(grant['token'])['id'])
        self.assertEqual(200, post(offer(), 'claim', claim).status_code)

    def test_nearby_popup_cancel_and_deny_are_terminal(self):
        from desktop.control_store import ControlError
        _, offer, post, _ = self.nearby_clients()
        atomic_json(self.root / 'data' / 'phone-approval-listening.json', {})
        claim = dict(installation_id='tls-integration-pc', device_name='Android',
                     public_key=self.public, request_approval=True)
        ticket = offer()
        request_id = post(ticket, 'claim', claim).json()['pairing_id']
        body = dict(pairing_id=request_id, public_key=self.public)
        self.assertEqual(401, post(ticket, 'cancel', dict(body, pairing_id='wrong-id')).status_code)
        self.assertEqual(401, post(offer(), 'cancel', body).status_code)
        other = ec.generate_private_key(ec.SECP256R1())
        other_key = base64.b64encode(other.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
        with patch.object(self, 'key', other):
            for action in ['cancel', 'finish']:
                self.assertEqual(401, post(ticket, action, dict(body, public_key=other_key)).status_code)
        self.assertEqual(202, post(ticket, 'finish', body).status_code)
        original = (self.root / 'data' / 'phone-approval-ready.json').read_text()
        self.assertEqual('cancelled', post(ticket, 'cancel', body).json()['state'])
        self.assertNotEqual(original, (self.root / 'data' / 'phone-approval-ready.json').read_text())
        self.assertEqual('cancelled', post(ticket, 'cancel', body).json()['state'])
        for action, payload in [('finish', body), ('claim', claim)]:
            self.assertEqual('pairing_cancelled', post(ticket, action, payload).json()['error']['code'])
        with self.assertRaisesRegex(ControlError, 'pairing_not_pending'):
            self.control.local('control-pairing-confirm', dict(pairing_id=request_id, approved=True))
        ticket = offer()
        body['pairing_id'] = post(ticket, 'claim', claim).json()['pairing_id']
        self.control.local('control-pairing-confirm', dict(pairing_id=body['pairing_id'], approved=False))
        self.assertEqual('pairing_denied', post(ticket, 'finish', body).json()['error']['code'])
        self.assertEqual(429, post(offer(), 'claim', claim).status_code)
        self.assertEqual([], self.control.store.devices())

    def test_owner_can_decline_but_cannot_approve_after_disabling_automatic(self):
        from desktop.configuration import gateway_automation, save_gateway_automation
        from desktop.control_store import ControlError
        _, offer, post, _ = self.nearby_clients()
        atomic_json(self.root / 'data' / 'phone-approval-listening.json', {})
        claim = dict(installation_id='tls-integration-pc', device_name='Android',
                     public_key=self.public, request_approval=True)
        ident = post(offer(), 'claim', claim).json()['pairing_id']
        original = gateway_automation(self.root)
        save_gateway_automation(self.root, original, dict(original, automatic=False))
        with self.assertRaises(ControlError) as failed:
            self.control.local('control-pairing-confirm', dict(pairing_id=ident, approved=True))
        self.assertEqual('automatic_gateway_disabled', failed.exception.code)
        decision = self.control.local('control-pairing-confirm', dict(pairing_id=ident, approved=False))
        self.assertEqual('denied', decision['state'])
        self.assertEqual([], self.control.store.devices())

    def test_popup_over_real_tls_rejects_replay_and_reconciles_cancel_race(self):
        from concurrent.futures import ThreadPoolExecutor
        from urllib.parse import parse_qs, urlsplit
        from desktop.phone_approval import offer
        # The TLS socket is bound only to this test process's loopback
        # interface. Model its private-LAN classification for this test.
        self.control.supervisor.cfg.update(access='network')
        self.control.supervisor.token = uuid.uuid4().hex
        atomic_json(self.root / 'data' / 'phone-approval-listening.json', {})
        with patch('desktop.phone_approval.private_lan_ip', side_effect=lambda ip: ip == '127.0.0.1'), \
                patch('desktop.configuration.private_lan_ip', side_effect=lambda ip: ip if ip == '127.0.0.1' else None), \
                patch.dict('os.environ', {'GATEWAY_MANAGEMENT_TOKEN': self.control.supervisor.token}):
            link = offer(self.root, '127.0.0.1', '127.0.0.1', self.control.connection_port(), 'tls-integration-pc')
            token = parse_qs(urlsplit(link).query)['code'][0]
            path = '/gateway/pairing/claim'
            payload = dict(installation_id='tls-integration-pc', device_name='Android',
                           public_key=self.public, request_approval=True)
            body = json.dumps(payload, separators=(',', ':')).encode()
            headers = self.headers(token, 'POST', path, body)
            signed = self.call(token, 'POST', path, payload, headers)
            self.assertEqual(200, signed.status_code)
            replay = self.call(token, 'POST', path, payload, headers)
            self.assertEqual('request_replayed', replay.json()['error']['code'])
            ident = signed.json()['pairing_id']
            self.control.local('control-pairing-confirm', dict(pairing_id=ident, approved=True))
            finish = dict(pairing_id=ident, public_key=self.public)
            def send(action):
                # Separate TLS connections avoid sharing mutable Session state.
                route = '/gateway/pairing/' + action
                raw = json.dumps(finish).encode()
                with requests.Session() as client:
                    client.trust_env = False
                    return client.post(self.control.endpoint + route, data=raw, timeout=5,
                                       headers=self.headers(token, 'POST', route, raw), verify=self.certificate)
            with ThreadPoolExecutor(max_workers=2) as pool:
                grant, cancel = pool.map(send, ('finish', 'cancel'))
            self.assertEqual([200, 409], sorted([grant.status_code, cancel.status_code]))
            if grant.status_code == 200:
                self.assertEqual('pairing_already_completed', cancel.json()['error']['code'])
                self.assertEqual(200, self.call(grant.json()['token'], 'GET', '/gateway/settings').status_code)
            else:
                self.assertEqual('pairing_cancelled', grant.json()['error']['code'])
                self.assertEqual([], self.control.store.devices())

    def test_expiry_removes_request_and_stale_approval_cannot_issue_access(self):
        from desktop.control_store import ControlError
        _, offer, post, _ = self.nearby_clients()
        atomic_json(self.root / 'data' / 'phone-approval-listening.json', {})
        ticket = offer()
        claim = dict(installation_id='tls-integration-pc', device_name='Android',
                     public_key=self.public, request_approval=True)
        accepted = post(ticket, 'claim', claim).json()
        ident = accepted['pairing_id']
        with patch.object(self.control.store, 'now', return_value=accepted['expires_at']):
            self.assertEqual([], self.control.local('control-pairing-list', {})['items'])
            with self.assertRaisesRegex(ControlError, 'pairing_not_pending'):
                self.control.local('control-pairing-confirm', dict(pairing_id=ident, approved=True))
            self.assertEqual(401, post(ticket, 'finish', dict(pairing_id=ident, public_key=self.public)).status_code)
            self.assertEqual([], self.control.store.devices())

    def test_nearby_connect_is_a_signed_request_not_an_owner_invitation(self):
        from desktop.configuration import gateway_automation, save_gateway_automation
        identity, offer, post, phone = self.nearby_clients()
        self.assertNotIn('approve_connection', identity(query=''))
        self.assertNotIn('approve_connection', identity(headers={'x-forwarded-for': phone}))
        self.assertNotIn('approve_connection', identity('8.8.8.8'))
        ticket = offer()
        self.assertRegex(ticket, r'^ask_[0-9]{10}_[a-f0-9]{24}_[a-f0-9]{64}$')
        claim = dict(installation_id='tls-integration-pc', device_name='Android', public_key=self.public)
        self.assertEqual(403, post(ticket, 'claim', claim, '192.168.1.21').status_code)
        tampered = ticket[:-1] + ('0' if ticket[-1] != '0' else '1')
        self.assertEqual(403, post(tampered, 'claim', claim).status_code)
        self.assertEqual([], self.control.store.pairings())
        self.assertEqual('pairing_code_required', post(ticket, 'claim', claim).json()['error']['code'])
        shown = self.control.local('control-pairing-code', {})
        self.assertRegex(shown['code'], '^[A-HJ-NP-Z2-9]{4}$')
        self.assertEqual('http://192.168.1.8:8090/v1', shown['endpoint'])
        self.assertEqual(shown['code'], self.control.local('control-pairing-code', {})['code'])
        wrong = dict(claim, pairing_code='0000')
        for _ in range(4):
            self.assertEqual(401, post(offer(), 'claim', wrong).status_code)
        self.assertEqual(429, post(ticket, 'claim', wrong).status_code)
        self.assertEqual(429, post(ticket, 'claim', dict(claim, pairing_code=shown['code'])).status_code)
        self.assertEqual([], self.control.store.pairings())
        new = self.control.local('control-pairing-code', {'rotate': True})
        self.assertNotEqual(shown['code'], new['code'])
        self.assertEqual(401, post(ticket, 'claim', dict(claim, pairing_code=shown['code'])).status_code)
        claim['pairing_code'] = new['code'].lower()
        reply = post(ticket, 'claim', claim)
        self.assertEqual(401, post(offer(), 'claim', claim).status_code)
        self.assertEqual(200, reply.status_code, reply.text)
        pairing_id = reply.json()['pairing_id']
        self.assertEqual(pairing_id, post(ticket, 'claim', claim).json()['pairing_id'])
        finish = dict(pairing_id=pairing_id, public_key=self.public)
        self.assertEqual(202, post(ticket, 'finish', finish).status_code)
        self.assertEqual([], self.control.store.devices())
        item, = self.control.local('control-pairing-list', {})['items']
        data = '\n'.join(('tls-integration-pc', self.control.fingerprint,
                          hashlib.sha256(ticket.encode()).hexdigest(), self.public))
        expected = hashlib.sha256(data.encode()).hexdigest()[:12].upper()
        self.assertEqual(expected, item['approval_match'].replace(' ', ''))
        self.assertTrue(item['code_claimed'])
        self.assertNotIn('pairing_code', item)
        self.control.local('control-pairing-confirm', dict(pairing_id=pairing_id, approved=False))
        self.assertEqual(401, post(ticket, 'finish', finish).status_code)
        self.assertEqual([], self.control.store.devices())

        ticket = offer()
        claim['pairing_code'] = self.control.local('control-pairing-code', {})['code']
        finish['pairing_id'] = post(ticket, 'claim', claim).json()['pairing_id']
        claim['pairing_code'] = self.control.local('control-pairing-code', {})['code']
        self.assertEqual(429, post(offer(), 'claim', claim).status_code)
        # This otherwise-valid code must still work after a rejected admission.
        self.assertEqual(claim['pairing_code'], self.control.local('control-pairing-code', {})['code'])
        self.control.local('control-pairing-confirm', dict(pairing_id=finish['pairing_id'], approved=True))
        grant = post(ticket, 'finish', finish).json()
        self.assertTrue(grant['engineering_connection'])
        self.assertEqual('owner', grant['role'])
        self.assertEqual(grant['token'], post(ticket, 'finish', finish).json()['token'])
        self.assert_stale_decisions_rejected(finish['pairing_id'])
        self.assertEqual(grant['device_id'], self.control.store.authenticate(grant['token'])['id'])
        self.control.store.revoke(grant['device_id'])
        self.assertEqual(401, post(ticket, 'finish', finish).status_code)
        original = gateway_automation(self.root)
        save_gateway_automation(self.root, original, dict(original, automatic=False))
        self.assertNotIn('approve_connection', identity())
        self.assertEqual(401, post(ticket, 'claim', claim).status_code)

    def test_ip_connection_is_limited_to_selected_peer_and_reuses_device_for_settings(self):
        from urllib.parse import parse_qs, urlsplit
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from desktop.control_server import create_app
        from v14.config import Config
        from v14.identity import Admission
        from v14.job_catalog import install_routes

        host, phone = '192.168.1.8', '192.168.1.20'
        self.control.supervisor.cfg.update(access='network', bind_host=host)
        atomic_json(self.root / 'settings.json', self.control.supervisor.cfg)
        self.control.endpoint = 'https://' + host + ':8091'
        self.control.allowed_hosts.add(host + ':8091')
        self.control.local('control-connect-address', {'host': host, 'phone_ip': phone})
        app = FastAPI()
        app.state.connected_settings_root = self.root
        records = SimpleNamespace(runtime=SimpleNamespace(GATEWAY_DURABLE_JOBS=True), now=time.time,
                                  gateway_id=lambda: 'tls-integration-pc')
        install_routes(app, records, None, SimpleNamespace(instance_id='test'), None)
        app.add_middleware(Admission, config=Config(mode='open_network', host=host, allowed_hosts=(host + ':8090',)))
        def identity(source, headers=None):
            with TestClient(app, base_url='http://' + host + ':8090', client=(source, 4321)) as client:
                return client.get('/v1/gateway/identity', headers=headers or {}).json()
        shared = identity('192.168.1.21')
        self.assertNotIn('phone_connection', shared)
        self.assertEqual(2, shared['network_settings']['workers'])
        self.assertNotIn('network_settings', identity(phone, {'x-forwarded-for': phone}))
        self.assertNotIn('network_settings', identity('8.8.8.8'))
        self.assertNotIn('phone_connection', identity(phone, {'x-forwarded-for': phone}))
        link = identity(phone)['phone_connection']
        ticket = parse_qs(urlsplit(link).query)['code'][0]
        self.assertNotIn(self.control.lan_window['code'], link)
        tls = create_app(self.control)
        def signed(source, token, method, path, payload=None):
            body = json.dumps(payload).encode() if payload is not None else b''
            with TestClient(tls, base_url=self.control.endpoint, client=(source, 4321)) as client:
                return client.request(method, path, content=body, headers=self.headers(token, method, path, body))
        path = '/gateway/connect'
        self.assertEqual(403, signed('192.168.1.21', ticket, 'POST', path, {'public_key': self.public}).status_code)
        grant = signed(phone, ticket, 'POST', path, {'public_key': self.public})
        self.assertEqual(200, grant.status_code, grant.text)
        token = grant.json()['token']
        self.assertEqual(token, signed(phone, ticket, 'POST', path, {'public_key': self.public}).json()['token'])
        self.control.lan_window['deadline'] = 0
        self.assertEqual(403, signed(phone, ticket, 'POST', path, {'public_key': self.public}).status_code)
        current = signed(phone, token, 'GET', '/gateway/settings').json()
        self.assertTrue(current['capabilities']['connectionSettings.v1'])
        self.assertTrue(current['desired']['engineering_enabled'])
        path = '/gateway/settings/connection'
        original = signed(phone, token, 'GET', path).json()
        command = {'original': original, 'changes': {'port': 9234, 'shutdown_seconds': 48}}
        applied = signed(phone, token, 'PATCH', path, command)
        self.assertEqual(200, applied.status_code, applied.text)
        self.assertEqual(9234, applied.json()['port'])
        self.assertEqual(409, signed(phone, token, 'PATCH', path, command).status_code)
        self.assertEqual(8090, self.control.supervisor.cfg['port'])
        self.assertEqual(400, signed(phone, token, 'PATCH', path, {'original': applied.json(), 'changes': {'mcp_config': 'arbitrary'}}).status_code)

    def test_private_network_owner_proof_enables_settings_and_engineering_without_an_invitation(self):
        from desktop.account_address import credential_key, tag
        from desktop.control_store import FIELDS, retained_device_grant
        from desktop.control_server import create_app
        from desktop.workspace_actions import connection
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from urllib.parse import parse_qs, urlsplit
        from v14.config import Config
        from v14.identity import Admission
        from v14.job_catalog import install_routes
        from v14.engineering import EngineeringStore

        host, phone = '192.168.1.8', '192.168.1.25'
        self.control.supervisor.cfg.update(access='network', bind_host=host)
        atomic_json(self.root / 'settings.json', self.control.supervisor.cfg)
        self.control.endpoint = 'https://' + host + ':8091'
        self.control.allowed_hosts.add(host + ':8091')
        atomic_json(self.root / 'data' / 'account-address-listener.json',
                    dict(endpoint=self.control.endpoint, fingerprint=self.control.fingerprint))
        app = FastAPI()
        app.state.connected_settings_root = self.root
        records = SimpleNamespace(runtime=SimpleNamespace(GATEWAY_DURABLE_JOBS=True), now=time.time,
                                  gateway_id=lambda: 'tls-integration-pc')
        install_routes(app, records, None, SimpleNamespace(instance_id='test'), None)
        app.add_middleware(Admission, config=Config(mode='open_network', host=host, allowed_hosts=(host + ':8090',)))
        tls = create_app(self.control)

        def issue(token, path='/gateway/connect', method='POST', payload=None):
            body = json.dumps({'public_key': self.public} if payload is None else payload).encode() if method != 'GET' else b''
            with TestClient(tls, base_url=self.control.endpoint, client=(phone, 4321)) as client:
                return client.request(method, path, content=body, headers=self.headers(token, method, path, body))

        def discover(path):
            with TestClient(app, base_url='http://' + host + ':8090', client=(phone, 4321)) as client:
                return client.get(path).json()

        from desktop.validation_policy import load_policy_snapshot, save_policy_snapshot
        policy = {'owner/repo': {'mirror': str(self.root / 'mirror'), 'image': 'fixture@sha256:' + 'a' * 64,
                                    'commands': [['python3', '-m', 'unittest']]}}
        save_policy_snapshot(self.root, policy, enabled=True, expected_revision=load_policy_snapshot(self.root)['revision'])
        with patch('desktop.account_address.read_token', return_value='ghp_' + 'A' * 40) as secret:
            self.assertNotIn('account_connection', discover('/v1/gateway/identity'))
            offer = discover('/v1/gateway/identity?connect=1')['account_connection']
            fields = {k: v[0] for k, v in parse_qs(urlsplit(offer).query).items()}
            key = credential_key(self.root)
            context = [fields[k] for k in ('installation_id', 'endpoint', 'fingerprint', 'gateway_port', 'expires')]
            self.assertEqual('host_' + fields['expires'] + '_' + tag(key, 'server', *context), fields['code'])
            proof = 'device_' + fields['expires'] + '_' + tag(key, 'device', *context, self.public)
            self.assertIn(issue(fields['code']).status_code, (401, 403))
            self.assertEqual(403, issue(proof[:-1] + ('1' if proof[-1] == '0' else '0')).status_code)
            grant = issue(proof)
            self.assertEqual(200, grant.status_code, grant.text)
            token, principal = (grant.json()[k] for k in ('token', 'principal_id'))
            self.assertEqual(token, issue(proof).json()['token'])
            confirmed = issue(token, '/gateway/settings', 'GET').json()
            self.assertEqual(FIELDS, set(confirmed['writable_fields']))
            self.assertTrue(confirmed['desired']['engineering_enabled'])
            self.assertEqual(['owner/repo'], json.loads(retained_device_grant(self.control.store.path, principal)['repositories']))
            # Exercise the same worker state machine against the new principal and actual SQLite grant.
            import sqlite3
            import threading
            from v14.engineering import EngineeringService
            from v14.execution_binding import fingerprint
            from test_gateway_v14_engineering import Backend, DurableEngineeringTests

            def connect_db():
                db = sqlite3.connect(self.control.store.path)
                db.row_factory = sqlite3.Row
                return db

            runtime = SimpleNamespace(LLAMA_BASE='http://localhost:8080', GATEWAY_DURABLE_JOBS=True,
                                      durable_job_initialized=True, durable_job_lock=threading.RLock(),
                                      _durable_connect=connect_db)
            store = EngineeringStore(runtime)
            backend = Backend()
            service = EngineeringService(store, backend)
            service.capabilities._probe = lambda route, model: {
                'requested_model_id': model, 'reported_model_id': model, 'limits_verified': True,
                'context_tokens': 32768, 'max_output_tokens': 32768, 'model_revision': None,
                'template_digest': None, 'capability_revision': fingerprint([route, model]),
                'supported': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}
            request = {'repository': 'owner/repo', 'branch': 'feature/job', 'base': 'main', 'objective': 'Repair the build',
                       'model': 'local', 'profile_id': 'test-profile', 'request_id': 'private-device', 'chat_id': 12,
                       'acceptance': [{'id': 'build-fix', 'paths': ['file'], 'checks': ['tests']}]}
            DurableEngineeringTests.admit(SimpleNamespace(service=service, runtime=runtime, request=request), principal)
            job = store.create(principal, request)
            for _ in range(7):
                service.tick(job['id'])
            self.assertEqual('MERGE_READY', store.get(job['id'])['state'])
            self.assertNotIn('merge', backend.calls)

            file = self.root / 'approved.json'
            file.write_text('{}')
            local = connection(self.root, 'connection-read', {})['settings']
            connection(self.root, 'connection-save', {'original': local, 'changes': {'mcp_config': str(file)}})
            path = '/gateway/settings/connection'
            current = issue(token, path, 'GET').json()
            self.assertIn(str(file), current['mcp_choices'])
            def select(original, name):
                return issue(token, path, 'PATCH', {'original': original, 'changes': {'mcp_config': name}})
            default = select(current, '').json()
            self.assertEqual(str(file), select(default, str(file)).json()['mcp_config'])
            default = select(issue(token, path, 'GET').json(), '').json()
            file.write_text('{"changed":true}')
            self.assertEqual(400, select(default, str(file)).status_code)
            secret.return_value = None
            self.assertEqual(401, issue(token, '/gateway/settings', 'GET').status_code)
            self.assertIsNone(retained_device_grant(self.control.store.path, principal))
            self.assertNotIn('account_connection', discover('/v1/gateway/identity?connect=1'))
            secret.return_value = 'ghp_' + 'A' * 40
            self.control.store.revoke(grant.json()['device_id'])
            self.assertEqual(401, issue(proof).status_code)

    def test_real_tls_pair_shared_revision_original_receipt_and_revocation(self):
        grant = self.pair()
        initial = self.call(grant['token'], 'GET', '/gateway/settings').json()
        command = {'installation_id': grant['installation_id'], 'expected_revision': initial['revision'],
                   'command_id': uuid.uuid4().hex, 'changes': {'engineering_enabled': True}}
        # Deliberately discard the mutation response; only a read reconciles it.
        response = self.call(grant['token'], 'PATCH', '/gateway/settings', command)
        self.assertEqual(200, response.status_code)
        response.close()
        receipt = self.call(grant['token'], 'GET', '/gateway/settings/commands/' + command['command_id']).json()
        self.assertEqual('applied', receipt['status'])
        self.assertEqual(command['command_id'], receipt['command_id'])
        self.assertEqual(initial['revision'] + 1, receipt['revision'])
        desktop = self.control.local('control-settings-read', {'owner_principal': grant['principal_id']})
        self.assertEqual(receipt['revision'], desktop['revision'])
        self.assertTrue(desktop['effective']['engineering_enabled'])
        stale = dict(command, command_id=uuid.uuid4().hex, changes={'engineering_enabled': False})
        rejected = self.call(grant['token'], 'PATCH', '/gateway/settings', stale)
        self.assertEqual(409, rejected.status_code)
        self.assertEqual('not_dispatched', rejected.json()['dispatch_state'])
        self.assertEqual('rejected', self.call(grant['token'], 'GET', '/gateway/settings/commands/' + stale['command_id']).json()['status'])
        self.control.local('control-device-revoke', {'device_id': grant['device_id']})
        self.assertEqual(401, self.call(grant['token'], 'GET', '/gateway/settings').status_code)

    def test_tls_trust_and_exact_signed_request_are_required(self):
        with self.assertRaises(requests.exceptions.SSLError):
            self.client.get(self.control.endpoint + '/gateway/settings', timeout=(3, 5))
        grant = self.pair()
        headers = self.headers(grant['token'], 'GET', '/gateway/settings', b'')
        self.assertEqual(200, self.call(grant['token'], 'GET', '/gateway/settings', headers=headers).status_code)
        replay = self.call(grant['token'], 'GET', '/gateway/settings', headers=headers)
        self.assertEqual(401, replay.status_code)
        self.assertEqual('request_replayed', replay.json()['error']['code'])
        wrong_key = ec.generate_private_key(ec.SECP256R1())
        self.key = wrong_key
        self.assertEqual(401, self.call(grant['token'], 'GET', '/gateway/settings').status_code)


if __name__ == '__main__':
    unittest.main()
