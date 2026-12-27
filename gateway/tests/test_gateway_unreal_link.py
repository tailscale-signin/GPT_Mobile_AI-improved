"""Paired-ownership, upload, recovery and Epic wire contract for Nexus Link."""
import base64
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import uuid

from fastapi import FastAPI
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_gateway_desktop_3d_studio import model, png
from desktop.control_server import ControlError, proxy_permission
from desktop.mesh_studio import manager_request, native_request
from gateway_security import DeviceStore
from v14.config import Config
from v14.identity import Admission
from v14.service import LoadGuard, ServiceState
from v14.unreal_jobs import CHUNK, RETAIN, UnrealJobs
from v14.unreal_mcp import LocalEditor, ProbeError, TOOLSET, STATUS, SUBMIT
from v14.unreal_routes import BASE, install_unreal_routes

UID = '8fe31bd2-391a-4944-8875-023f051adc82'
OWNER = 'paired:fixture'
JOBS = BASE + '/jobs'
JOB = JOBS + '/' + UID
HEADERS = {'X-Gateway-Management': 'fixture', 'X-Gateway-Control-Principal': OWNER,
           'X-Gateway-Principal-ID': OWNER, 'X-Gateway-Installation-ID': 'gateway-1'}
STATUS_INFO = dict(online=True, session='c' * 32, project='Northstar', engine='5.9', level='L_Coast', selection='Rock')


def plan(source, **fields):
    return dict(dict(id=UID, session=STATUS_INFO['session'], name='StudioRock', target='desktop', bytes=len(source),
                     sha256=hashlib.sha256(source).hexdigest(), collision='hulls', placement='surface', yaw=-90,
                     roughness=-1, slot=-1, heightCm=130, shot='turntable', capture=True), **fields)


def part(data, pos=0):
    return {'offset': pos, 'data': base64.b64encode(data).decode()}


class Editor:
    """Test double with a real HTTP listener on an ephemeral loopback port."""
    def __init__(self):
        self.info = dict(STATUS_INFO)
        self.mode = 'search'
        self.requests = []
        self.submissions = []
        self.closed = []
        self.lost = False

    def start(self):
        editor = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_DELETE(self):
                editor.closed.append((self.path, self.headers.get('Mcp-Session-Id')))
                self.send_response(204)
                self.end_headers()

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
                editor.requests.append((self.path, self.headers, body))
                method, params = body['method'], body['params']
                sid = 'test-session'
                if method == 'initialize':
                    if editor.mode == 'redirect':
                        self.send_response(307)
                        self.send_header('Location', 'http://127.0.0.1:1/')
                        self.end_headers()
                        return
                    value = dict(protocolVersion='2025-06-18', capabilities={'tools': {}},
                                 serverInfo={'name': 'other' if editor.mode == 'foreign' else 'unreal-mcp'})
                elif self.headers.get('Mcp-Session-Id') != sid or self.headers.get('MCP-Protocol-Version') != '2025-06-18':
                    self.send_error(403)
                    return
                elif method == 'notifications/initialized':
                    self.send_response(202)
                    self.end_headers()
                    return
                elif method == 'tools/list':
                    def tool(name, fields=None):
                        return dict(name=name, inputSchema=dict(type='object', properties=fields or {}))
                    if editor.mode == 'flat':
                        value = dict(tools=[tool(TOOLSET + '.' + STATUS), tool(TOOLSET + '.' + SUBMIT, {'JobId': {}})])
                    elif editor.mode == 'bad-flat':
                        value = dict(tools=[tool(TOOLSET + '.' + STATUS), tool(TOOLSET + '.' + SUBMIT, {'FilePath': {}})])
                    elif editor.mode == 'missing':
                        value = dict(tools=[tool('Other.execute_python')])
                    elif editor.mode == 'old':
                        value = dict(tools=[tool('list_toolsets'), tool('describe_toolset', {'toolset_name': {}}), tool('call_tool')])
                    elif params.get('cursor') == 'next':
                        value = dict(tools=[tool('call_tool'), tool('describe_toolsets')])
                    else:
                        value = dict(tools=[tool('list_toolsets'), tool('describe_tools', {'tool_names': {}})], nextCursor='next')
                else:
                    name, args = params['name'], params['arguments']
                    if name in ('describe_tools', 'describe_toolset'):
                        param_type = 'number' if editor.mode == 'wrong-type' else 'string'
                        schema = {'properties': {'jobId': {'type': param_type}}}
                        if editor.mode == 'wrong-tool':
                            schema = {'properties': {'filename': {'type': 'string'}}}
                        if editor.mode == 'wrong-required':
                            schema['required'] = ['jobId', 'source']
                        tool = {'name': TOOLSET + '.' + SUBMIT, 'inputSchema': schema}
                        if editor.mode == 'unrelated-tool':
                            tool['name'] = TOOLSET + '.' + STATUS
                        if editor.mode == 'output-only':
                            tool.update(inputSchema={'properties': {}}, outputSchema=schema)
                        value = dict(structuredContent={'tools': [tool]})
                    else:
                        if name == 'call_tool':
                            name = args['toolset_name'] + '.' + args['tool_name']
                            args = args['arguments']
                        if name == TOOLSET + '.' + STATUS:
                            result = editor.info
                        elif name == TOOLSET + '.' + SUBMIT:
                            editor.submissions.append(args)
                            if editor.lost:
                                return
                            result = {'accepted': True}
                        else:
                            self.send_error(400)
                            return
                        value = dict(content=[dict(type='text', text=json.dumps({'returnValue': json.dumps(result)}))])
                wire = json.dumps(dict(jsonrpc='2.0', id=body['id'], result=value)).encode()
                self.send_response(200)
                if method == 'tools/call':
                    self.send_header('Content-Type', 'text/event-stream; charset=utf-8')
                    wire = b': heartbeat\n\nevent: message\ndata: ' + wire + b'\n\n'
                else:
                    self.send_header('Content-Type', 'application/json')
                self.send_header('Mcp-Session-Id', sid)
                self.send_header('Content-Length', str(len(wire)))
                self.end_headers()
                self.wfile.write(wire)

        self.http = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.port = self.http.server_port
        self.thread = threading.Thread(target=self.http.serve_forever, args=(.01,), daemon=True)
        self.thread.start()

    def stop(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join()


class UnrealLinkTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.folder = self.root / 'NexusLink' / 'Jobs' / UID
        environment = patch.dict(os.environ, LOCALAPPDATA=str(self.root))
        environment.start()
        self.addCleanup(environment.stop)
        self.runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=self.root / 'data' / 'jobs.sqlite',
                                       gateway_conversations=SimpleNamespace(gateway_id=lambda: 'gateway-1'))
        self.editor = Editor()
        self.editor.start()
        self.addCleanup(self.editor.stop)
        self.authorized = True
        grants = patch('v14.identity.control_grant', side_effect=lambda cfg, user: dict(
            role='viewer' if user == 'paired:viewer' else 'owner', repositories='[]'))
        grants.start()
        self.addCleanup(grants.stop)
        self.configure()

    def configure(self, enabled=True):
        return native_request(self.root, dict(action='unreal-save', enabled=enabled, port=self.editor.port), None)

    def client(self, headers=HEADERS):
        app = FastAPI()
        cfg = Config(mode='open_network', management_token='fixture')
        app.add_middleware(LoadGuard, config=cfg, state=ServiceState())
        app.add_middleware(Admission, config=cfg, store=DeviceStore(self.root / 'auth.db'))
        install_unreal_routes(app, self.runtime, lambda _: self.authorized)
        return TestClient(app, base_url='http://127.0.0.1:8090', client=('127.0.0.1', 1234), headers=headers)

    def upload(self, client, source=None, **fields):
        source = source or model()
        client.post(JOBS, json=plan(source, **fields)).raise_for_status()
        client.post(JOB + '/chunk', json=part(source)).raise_for_status()

    def test_search_transport_legacy_and_flat(self):
        for mode in ('old', 'search', 'flat'):
            self.editor.mode = mode
            with LocalEditor(self.editor.port) as handle:
                self.assertEqual(handle.status(), STATUS_INFO)
                self.assertTrue(handle.submit(UID, STATUS_INFO['session']))
                self.assertEqual(self.editor.submissions[-1], {'JobId' if mode == 'flat' else 'jobId': UID})
                with self.assertRaises(ProbeError):
                    handle.submit(UID, STATUS_INFO['session'])
        self.assertEqual(len(self.editor.submissions), 3)
        self.assertEqual(self.editor.closed, [('/mcp', 'test-session')] * 3)
        for path, headers, body in self.editor.requests:
            self.assertEqual(path, '/mcp')
            self.assertNotIn('Authorization', headers)
            self.assertNotIn('X-Gateway-Management', headers)
            self.assertNotIn('source.glb', str(body))

    def test_fixed_wire_rejects_generic_calls_redirects_and_foreign_schemas(self):
        for params in (dict(name='execute_python', arguments={}),
                       dict(name='call_tool', arguments={'toolset_name': 'Other', 'tool_name': STATUS, 'arguments': {}}),
                       dict(name=TOOLSET + '.' + SUBMIT, arguments={'jobId': '../bad'})):
            with self.assertRaises(ProbeError):
                LocalEditor(self.editor.port)._exchange('tools/call', params)
        self.assertFalse(self.editor.requests)
        for mode in ('redirect', 'missing', 'foreign', 'bad-flat', 'wrong-type', 'wrong-tool',
                     'wrong-required', 'unrelated-tool', 'output-only'):
            self.editor.mode = mode
            with self.client() as c:
                self.assertEqual(c.get(BASE + '/status').status_code, 503)
        self.assertFalse(self.editor.submissions)

    def test_owner_and_retention_and_instance_are_required(self):
        for headers in ({}, {'X-Gateway-Management': 'fixture', 'X-Gateway-Control-Principal': 'paired:viewer'}):
            with self.client(headers) as c:
                self.assertEqual(c.get(BASE + '/status').status_code, 403)
        with self.client() as c:
            self.assertEqual(c.get('/v1' + BASE + '/status').json(), STATUS_INFO)
            for field, value, status in [('X-Gateway-Conversation-Retention', 'none', 409),
                                         ('X-Gateway-Installation-ID', 'another', 409)]:
                self.assertEqual(c.post(JOBS, json=plan(model()), headers={field: value}).status_code, status)
            self.authorized = False
            self.assertEqual(c.get(BASE + '/status').status_code, 403)
        self.assertFalse(self.editor.submissions)

    def test_runtime_declines_private_or_ambiguous_retention_before_discovery(self):
        for extra, status in [([('x-melo-private-route', '1')], 403), ([('x-nexus-local-only', 'true')], 403),
                              ([('x-gateway-conversation-retention', 'full'), ('x-gateway-conversation-retention', 'none')], 400),
                              ([('x-gateway-conversation-retention', 'none')], 409)]:
            with self.client() as c:
                for route in ('', '/v1'):
                    self.assertEqual(c.get(route + BASE + '/status', headers=extra).status_code, status)
                    self.assertEqual(c.post(route + JOBS, json=plan(model()), headers=extra).status_code, status)
        self.assertFalse(self.editor.requests)

    def test_replaying_only_create_never_resets_a_staged_or_cancelled_transfer(self):
        with self.client() as c:
            self.upload(c)
            c.post(JOB + '/submit', json={}).raise_for_status()
            self.assertEqual(c.post(JOBS, json=plan(model())).json()['state'], 'pending')
            (self.folder / 'result.json').write_text(json.dumps(dict(id=UID, state='cancelled', saved=False)))
        with self.client() as c:
            self.assertEqual(c.post(JOBS, json=plan(model())).json()['state'], 'cancelled')
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'cancelled')
            self.assertEqual(c.post(JOBS, json=plan(model(), name='Changed')).status_code, 409)
            foreign = {'X-Gateway-Control-Principal': 'paired:other', 'X-Gateway-Principal-ID': 'paired:other'}
            self.assertEqual(c.post(JOBS, headers=foreign, json=plan(model())).status_code, 409)
            self.assertEqual(len(self.editor.submissions), 1)

    def test_crashed_editor_reports_uncertainty_and_late_confirmation_without_resubmit(self):
        with self.client() as c:
            self.upload(c)
            c.post(JOB + '/submit', json={}).raise_for_status()
        output = self.folder / 'result.json'
        with self.client() as c:
            with patch('v14.unreal_jobs.time.time', return_value=time.time() + 750):
                for state in (None, 'pending', 'importing'):
                    if state:
                        output.write_text(json.dumps(dict(id=UID, state=state, saved=False)))
                    self.assertEqual(c.get(JOB).json()['state'], 'unknown')
                    self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'unknown')
                (self.folder / 'approved.flag').write_bytes(b'1')
                output.write_text(json.dumps(dict(id=UID, state='saved', saved=True)))
                self.assertTrue(c.get(JOB).json()['saved'])
            self.assertEqual(len(self.editor.submissions), 1)

    def test_pending_pairing_revocation_cancels_only_unapproved_jobs_across_restart(self):
        ids = [UID, str(uuid.uuid4()), str(uuid.uuid4())]
        with self.client() as c:
            for uid in ids:
                path = JOBS + '/' + uid
                c.post(JOBS, json=plan(model(), id=uid)).raise_for_status()
                c.post(path + '/chunk', json=part(model())).raise_for_status()
                self.editor.lost = uid == ids[2]
                c.post(path + '/submit', json={}).raise_for_status()
        approved = self.folder.parent / ids[1]
        (approved / 'approved.flag').write_bytes(b'1')
        jobs = UnrealJobs(self.runtime, lambda _: self.authorized)
        try:
            self.assertTrue(jobs.watching())
            jobs.recheck_pending()
            self.assertFalse((self.folder / 'cancel.flag').exists())
            self.authorized = False
            jobs.recheck_pending()
            self.assertFalse(jobs.watching())
            self.assertTrue((self.folder / 'cancel.flag').is_file())
            self.assertTrue((self.folder.parent / ids[2] / 'cancel.flag').is_file())
            self.assertFalse((approved / 'cancel.flag').exists())
        finally:
            jobs.close()

    def test_disabling_link_requests_cancellation_without_a_phone_poll(self):
        with self.client() as c:
            self.upload(c)
            c.post(JOB + '/submit', json={}).raise_for_status()
            self.configure(False)
            marker = self.folder / 'cancel.flag'
            deadline = time.monotonic() + 6
            while not marker.is_file() and time.monotonic() < deadline:
                time.sleep(.02)
            self.assertTrue(marker.is_file())
            # A marker alone cannot claim that the editor has cancelled the request.
            self.assertEqual(c.get(JOB).json()['state'], 'pending')
            (self.folder / 'result.json').write_text(json.dumps(dict(id=UID, state='cancelled', saved=False)))
            self.assertEqual(c.get(JOB).json()['state'], 'cancelled')

    def test_proxy_paths_and_methods_are_closed(self):
        owner = dict(role='owner', repositories='[]')
        for route, method in ((JOBS, 'POST'), (JOB + '/chunk', 'POST'), (JOB + '/submit', 'POST'),
                              (JOB + '/cancel', 'POST'), (JOB, 'GET'), (JOB + '/frames/before', 'GET')):
            for prefix in ('', '/v1'):
                proxy_permission(prefix + route, method, {}, owner)
                with self.assertRaises(ControlError):
                    proxy_permission(prefix + route, method, {}, dict(owner, role='viewer'))
        for path in ('/tools/call', '/jobs/../status', '/jobs/' + UID + '/reject', '/jobs/' + UID + '/frames/source'):
            with self.assertRaises(ControlError):
                proxy_permission(BASE + path, 'POST', {}, owner)

    def test_wpf_bridge_configuration_is_local_and_defaults_off(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(native_request(tmp, {'action': 'unreal-settings'}, None), dict(enabled=False, port=8000))
        with self.assertRaises(ValueError):
            native_request(self.root, dict(action='unreal-save', enabled=True, port=0, host='remote'), None)
        self.configure(False)
        with self.client() as c:
            self.assertEqual(c.get(BASE + '/status').status_code, 409)
        self.assertFalse(self.editor.requests)
        self.configure()
        with self.client({'X-Gateway-Management': 'fixture'}) as c:
            self.assertEqual(c.get(BASE + '/status').json(), STATUS_INFO)
            self.assertEqual(c.post(JOBS, json=plan(model())).status_code, 403)
        supervisor = SimpleNamespace(cfg={'port': 8090, 'bind_host': '127.0.0.1'}, token='test',
            http=SimpleNamespace(request=lambda method, url, **kw: SimpleNamespace(status_code=200, json=lambda: STATUS_INFO)))
        ready = manager_request(supervisor, {'action': 'unreal-test'})
        self.assertNotIn('session', ready)
        self.assertEqual(ready['selection'], 'Rock')
        for code, reason in ((429, 'busy'), (409, 'settings'), (503, 'offline')):
            supervisor.http.request = lambda *_, **kwargs: SimpleNamespace(status_code=code)
            self.assertEqual(manager_request(supervisor, {'action': 'unreal-test'}), dict(online=False, reason=reason))

    def test_restart_resumes_and_only_one_editor_dispatch(self):
        source = model()
        with self.client() as c:
            payload = plan(source)
            c.post(JOBS, json=payload).raise_for_status()
            self.assertEqual(c.post(JOBS, json=dict(payload, yaw=45)).status_code, 409)
            for _ in range(2):
                self.assertEqual(c.post(JOB + '/chunk', json=part(source[:128])).json()['offset'], 128)
            self.assertEqual(c.post(JOB + '/chunk', json=part(b'wrong')).status_code, 409)
            self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 409)
        disk = UnrealJobs.path(self.runtime).read_bytes()
        self.assertNotIn(b'StudioRock', disk)
        self.assertNotIn(base64.b64encode(source[:128]), disk)
        with self.client() as c:
            self.assertEqual(c.post(JOBS, json=payload).json()['offset'], 128)
            c.post(JOB + '/chunk', json=part(source[128:], 128)).raise_for_status()
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'pending')
            self.assertEqual((self.folder / 'source.glb').read_bytes(), source)
            self.assertEqual(json.loads((self.folder / 'request.json').read_text()), payload)
        with self.client() as c:
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'pending')
            self.assertEqual(self.editor.submissions, [{'jobId': UID}])

    def test_bad_payloads_and_chunks(self):
        with self.client() as c:
            for value in [dict(name='../file'), dict(target='linux'), dict(heightCm=True), dict(slot=-2),
                          dict(bytes=64 * 1024 * 1024 + 1), dict(id='not-a-uuid'), dict(placement='delete'),
                          dict(command='python'), dict(capture=1), dict(slot=0), dict(placement='none'),
                          dict(placement='none', yaw=0), dict(placement='none', shot='none')]:
                self.assertEqual(c.post(JOBS, json=plan(model(), **value)).status_code, 400)
            self.editor.info['selection'] = ''
            self.assertEqual(c.post(JOBS, json=plan(model())).status_code, 409)
            c.post(JOBS, json=plan(model(), placement='origin')).raise_for_status()
            for invalid in [part(b''), part(b'x' * (CHUNK + 1)), dict(data='###', offset=0)]:
                self.assertEqual(c.post(JOB + '/chunk', json=invalid).status_code, 400)
            self.assertEqual(c.post(JOB + '/chunk', json=part(b'abc', 8)).status_code, 409)
            self.assertEqual(c.post(JOB + '/submit', json={'tool': 'fake'}).status_code, 400)
        self.assertFalse(self.editor.submissions)

    def test_invalid_glb_and_digest_never_reach_editor(self):
        for source, digest in ((b'A' * 120, None), (model(lambda obj: obj.update(animations=[{}])), None),
                               (model(), '0' * 64)):
            uid = str(uuid.uuid4())
            with self.client() as c:
                payload = plan(source, id=uid)
                if digest:
                    payload['sha256'] = digest
                c.post(JOBS, json=payload).raise_for_status()
                path = JOBS + '/' + uid
                c.post(path + '/chunk', json=part(source)).raise_for_status()
                self.assertEqual(c.post(path + '/submit', json={}).status_code, 409 if digest else 400)
        self.assertFalse(self.editor.submissions)

    def test_result_and_capture_ownership_save_and_undo(self):
        with self.client() as c:
            self.upload(c)
            c.post(JOB + '/submit', json={}).raise_for_status()
            path = JOB + '/frames/after'
            (self.folder / 'after.png').write_bytes(png())
            receipt = dict(id=UID, state='review', saved=False, report='Assigned 2 materials',
                           message='Artist review', before=False, after=True)
            (self.folder / 'result.json').write_text(json.dumps(receipt))
            self.assertEqual(c.get(path).status_code, 404)
            (self.folder / 'approved.flag').write_bytes(b'1')
            self.assertTrue(c.get(JOB).json()['after'])
            self.assertEqual(c.get(path).content, png())
            foreign = {'X-Gateway-Control-Principal': 'paired:other', 'X-Gateway-Principal-ID': 'paired:other'}
            self.assertEqual(c.get(path, headers=foreign).status_code, 404)
            self.assertEqual(c.post(JOB + '/cancel', headers=foreign, json={}).status_code, 404)
            (self.folder / 'after.png').write_bytes(b'bad')
            self.assertEqual(c.get(path).status_code, 400)
            for state in ('saved', 'undone'):
                receipt.update(state=state, saved=state == 'saved', report='C:/private/hidden.glb')
                (self.folder / 'result.json').write_text(json.dumps(receipt))
                result = c.get(JOB).json()
                self.assertEqual(result['state'], state)
                self.assertNotIn('hidden', result['report'])
            self.assertEqual(c.get(path).status_code, 404)

    def test_disabled_or_changed_target_does_not_send(self):
        with self.client() as c:
            self.upload(c)
            self.configure(False)
            self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 409)
            self.configure()
            self.editor.info['session'] = 'f' * 32
            self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 409)
            self.assertFalse(self.editor.submissions)
            self.assertFalse(self.folder.exists())
            self.assertEqual(c.post(JOB + '/cancel', json={}).json()['state'], 'cancelled')
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'cancelled')

    def test_revocation_during_recheck_aborts_handoff(self):
        with self.client() as c:
            self.upload(c)
            def revoke(_):
                self.authorized = False
                return STATUS_INFO
            with patch.object(LocalEditor, 'status', revoke):
                self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 403)
            self.assertFalse(self.editor.submissions)
            self.assertFalse(self.folder.exists())

    def test_only_one_inflight_handoff_and_no_local_replacement(self):
        with self.client() as c:
            self.upload(c)
            with patch.object(LocalEditor, 'status', side_effect=lambda: self._overlap(c)):
                self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'cancelled')
            self.assertFalse(self.editor.submissions)
            self.assertFalse(self.folder.exists())

    def _overlap(self, c):
        self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 429)
        self.assertEqual(c.post(JOB + '/cancel', json={}).json()['state'], 'cancelled')
        return STATUS_INFO

    def test_existing_folder_is_not_overwritten(self):
        self.folder.mkdir(parents=True)
        asset = self.folder / 'source.glb'
        asset.write_bytes(b'existing local data')
        with self.client() as c:
            self.upload(c)
            self.assertEqual(c.post(JOB + '/submit', json={}).status_code, 503)
        self.assertEqual(asset.read_bytes(), b'existing local data')
        self.assertFalse(self.editor.submissions)

    def test_unknown_admission_is_not_replayed_and_cancel_requires_confirmation(self):
        with self.client() as c:
            self.upload(c)
            self.editor.lost = True
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'unknown')
        with self.client() as c:
            self.assertEqual(c.post(JOB + '/submit', json={}).json()['state'], 'unknown')
            self.assertEqual(len(self.editor.submissions), 1)
            self.assertEqual(c.post(JOB + '/cancel', json={}).json()['state'], 'unknown')
            self.assertTrue((self.folder / 'cancel.flag').exists())
            (self.folder / 'approved.flag').touch()
            self.assertEqual(c.post(JOB + '/cancel', json={}).status_code, 409)
            (self.folder / 'result.json').write_text(json.dumps(dict(id=UID, state='cancelled', saved=False)))
            self.assertEqual(c.get(JOB).json()['state'], 'cancelled')

    def test_expiry_only_removes_known_artifacts(self):
        with self.client() as c:
            self.upload(c)
            c.post(JOB + '/submit', json={}).raise_for_status()
        (self.folder / 'keep').write_text('private')
        jobs = UnrealJobs(self.runtime, lambda _: True)
        try:
            with patch('v14.unreal_jobs.time.time', return_value=time.time() + RETAIN + 1):
                jobs.expire()
        finally:
            jobs.close()
        self.assertFalse((self.folder / 'source.glb').exists())
        self.assertTrue((self.folder / 'keep').exists())
        with self.client() as c:
            self.assertEqual(c.get(JOB).status_code, 404)


if __name__ == '__main__':
    unittest.main()
