"""Exercise the same local catalogue through desktop, signed TLS and connected settings."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from desktop.control_store import ControlError
from desktop.gateway_plugins import plugins


class GatewayPluginTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def call(self, action, key, **args):
        return plugins(self.root, dict(action=action, id=key, **args))

    def test_every_listing_is_distinct_installable_and_runnable_offline(self):
        listing = plugins(self.root, {})
        self.assertEqual(1, listing['version'])
        rows = listing['plugins']
        self.assertGreaterEqual(len(rows), 100)
        self.assertEqual(len(rows), len(set(item['id'] for item in rows)))
        self.assertEqual(len(rows), len(set(item['title'] for item in rows)))
        self.assertGreaterEqual(len(set(item['category'] for item in rows)), 13)
        self.assertTrue(all(row['state'] == 'available' for row in rows))
        with patch('socket.socket', side_effect=AssertionError('network')), \
                patch('subprocess.Popen', side_effect=AssertionError('process')):
            for pack in listing['packs']:
                self.assertTrue(pack['plugins'])
                self.call('install_pack', pack['id'])
            for row in rows:
                with self.subTest(plugin=row['id']):
                    if row['category'] == 'Public connections':
                        # Network integrations are excluded from every offline pack.
                        self.call('install', row['id'])
                        with self.assertRaises(ControlError):
                            self.call('run', row['id'], input=row['example'])
                        self.call('enable', row['id'])
                    self.assertTrue(row['description'] and row['example'])
                    result = self.call('run', row['id'], input=row['example'])
                    self.assertEqual(set(result), {'version', 'id', 'output'})
                    self.assertEqual(row['id'], result['id'])
                    self.assertTrue(result['output'].strip())

    def test_rendering_pack_has_real_calculations_and_rejects_invalid_or_unbounded_inputs(self):
        self.call('install_pack', 'rendering')
        for key, text, expected, invalid in (
                ('texture-blocks', '5 4 8', '32 bytes', '5 4 9'),
                ('frame-storage', '1920 1080 4 16 60', '995,328,000 bytes', '8 8 4 7 2'),
                ('render-tiles', '101 95 64 4', '4 tiles', '101 95 64 64'),
                ('frame-gaps', '1 9\n8 4 2 3 2', 'Missing: 1, 5–7, 9', '0 9\n10'),
                ('frame-batches', '1001 1010 3', '1,1001,1004,4\n2,1005,1007,3\n3,1008,1010,3', '1 10 999999999'),
                ('lens-fov', '18 36 24', 'Horizontal: 90.00°', '0 36 24'),
                ('shutter-angle', '24 180', '20.833 ms', '24 361'),
                ('stereo-budget', '2000 2000 90 150', '1,620,000,000 pixels/s', '2000 2000 90 0')):
            with self.subTest(plugin=key):
                self.assertIn(expected, self.call('run', key, input=text)['output'])
                with self.assertRaises(ControlError) as error:
                    self.call('run', key, input=invalid)
                self.assertEqual(422, error.exception.status)
        self.assertIn('Missing: none', self.call('run', 'frame-gaps', input='0 2\n0 1 2')['output'])
        self.assertIn('0–999999999999', self.call('run', 'frame-gaps', input='0 1000000000000\n1000000000000')['output'])
        self.assertIn('1,0,0,1', self.call('run', 'frame-batches', input='0 0 3')['output'])
        self.assertIn('8 bytes', self.call('run', 'texture-blocks', input='1 1 8')['output'])
        with patch('desktop.gateway_plugins.atomic_json'):
            with self.assertRaises(ControlError) as error:
                self.call('disable', 'lens-fov')
        self.assertEqual(503, error.exception.status)

    def test_disabled_tools_cannot_run_or_reenable_via_starter_pack(self):
        tool = 'word-count'
        self.call('install_pack', 'starter')
        self.assertIn('2', self.call('run', tool, input='Hello world')['output'])
        self.call('disable', tool)
        self.call('install_pack', 'starter')
        self.call('install', tool)
        with self.assertRaises(ControlError) as denied:
            self.call('run', tool, input='abc')
        self.assertEqual(409, denied.exception.status)
        self.call('enable', tool)
        self.call('run', tool, input='Local private sample')
        self.assertNotIn('Local private sample', (self.root / 'data' / 'plugins' / 'installed.json').read_text())
        self.call('remove', tool)
        self.call('remove', tool)
        for command in ('disable', 'enable', 'run'):
            with self.assertRaises(ControlError):
                self.call(command, tool, **({'input': 'test'} if command == 'run' else {}))

    def test_results_for_real_inputs_across_all_categories(self):
        for key, text, expected in (
                ('word-count', 'Olá mundo', 'UTF-8 bytes: 10'),
                ('mip-chain', '4 4 4', '84 bytes'),
                ('sprite-sheet', '1024 1024 128 256', '32 frames'),
                ('terrain-grid', '128 3 0.125', '16 × 0.375 m'),
                ('render-time', '99 2.5 4', '0 h 1 min 2.5 s'),
                ('render-time', '600 0.1 1', '0 h 1 min 0 s'),
                ('timecode', '0 24', '00:00:00:00'),
                ('subtitles', '2.5\nHello\nWorld', '00:00:02,500 --> 00:00:05,000\nWorld'),
                ('contrast', '#000000 #ffffff', '21.00:1'),
                ('gradient', '#000000 #FFFFFF 3', '#000000\n#808080\n#FFFFFF'),
                ('kv-cache', '32 8 128 8192 2', '1.000 GiB'),
                ('context-budget', '100 80 10 20', '10 tokens over capacity'),
                ('json-pointers', '{"a/b~":[true]}', '"/a~1b~0/0": true'),
                ('group-sums', 'name,value\nTest,1.1\nTest,2.2', 'Test,3.3'),
                ('csv-json', 'title,count\n"this, that",04', '"count": "04"'),
                ('json-csv', '[{"item":"=1+2"}]', "'=1+2"),
                ('log-levels', 'ERROR example\nINFO ok\nERROR again', '"ERROR": 2'),
                ('progress', '- [x] One\n- [ ] Two', '1 of 2 complete\n- Two'),
                ('clean-url', 'https://example.org/?q=a&utm_source=user&q=b#t', 'https://example.org/?q=a&q=b#t'),
                ('base64-decode', 'Y2Fmw6k=', 'café'),
                ('weekdays', '2024-02-28 2024-03-04', '4 weekdays'),
                ('weighted-mean', '50 2\n80 1', '60')):
            with self.subTest(plugin=key):
                self.call('install', key)
                self.assertIn(expected, self.call('run', key, input=text)['output'])

    def test_unknown_or_ambiguous_commands_rejected_without_changing_ledger(self):
        for command in (None, [], '', {'action': 'install', 'id': '../tool'}, {'action': 'install', 'id': []},
                        {'action': ['install'], 'id': 'word-count'}, {'action': 'install_pack', 'id': 'unknown'},
                        {'action': 'run', 'id': 'word-count'}, {'action': 'execute', 'id': 'word-count'},
                        {'action': 'install', 'id': 'word-count', 'url': 'https://example.org'}):
            with self.subTest(command=command), self.assertRaises(ControlError) as error:
                plugins(self.root, command)
            self.assertEqual(400, error.exception.status)
        self.assertFalse((self.root / 'data' / 'plugins' / 'installed.json').exists())

    def test_parser_bounds_invalid_input_and_private_errors(self):
        for key, text, status in (
                ('word-count', 'é' * 8193, 413), ('word-count', None, 400),
                ('word-count', '\ud800', 422), ('html-escape', '"' * 16384, 413),
                ('json-format', '{"private-data":1,"private-data":2}', 422),
                ('json-format', '[' * 6000 + ']' * 6000, 422),
                ('json-format', '{"value":NaN}', 422),
                ('group-sums', 'key,value\na,1e1000000000', 422),
                ('csv-json', 'name,name\nA,B', 422),
                ('url-parts', 'https://private-data@example.org', 422),
                ('gradient', '#ffffff #000000 50000000', 422),
                ('weighted-mean', '0 0\n0 0', 422),
                ('frame-budget', '1e-320 1', 422),
                ('render-time', '2.5 3 1', 422),
                ('render-time', '24 0.5 2.5', 422),
                ('render-time', '24 1e1000000 1', 422),
                ('terrain-grid', '2 4 NaN', 422),
                ('normalize', '2 2 2', 422)):
            with self.subTest(plugin=key):
                self.call('install', key)
                with self.assertRaises(ControlError) as error:
                    self.call('run', key, input=text)
                self.assertEqual(status, error.exception.status)
                self.assertNotIn('private-data', str(error.exception))
        self.assertIn('16384', self.call('run', 'word-count', input='é' * 8192)['output'])

    def test_competing_install_failed_write_and_damaged_state_fail_closed(self):
        from v14.state_lock import StateDirectoryLock
        path = self.root / 'data' / 'plugins' / 'installed.json'
        self.call('install', 'word-count')
        original = path.read_bytes()
        lock = StateDirectoryLock(path)
        lock.acquire()
        try:
            with self.assertRaises(ControlError) as error:
                self.call('install_pack', 'starter')
            self.assertEqual(409, error.exception.status)
            with self.assertRaises(ControlError) as error:
                self.call('install_enable', 'paired.nasa-images')
            self.assertEqual(409, error.exception.status)
            self.assertFalse((self.root / 'data' / 'paired-plugins' / 'public-v1.json').exists())
        finally:
            lock.release()
        with patch('desktop.gateway_plugins.atomic_json', side_effect=OSError('full')):
            with self.assertRaises(ControlError) as error:
                self.call('disable', 'word-count')
            self.assertEqual(503, error.exception.status)
            self.assertEqual(original, path.read_bytes())
        for invalid in ('{', '{"version":1,"installed":{"word-count":"yes"}}', '{"version":2,"installed":{}}'):
            path.write_text(invalid, encoding='utf-8')
            with self.assertRaises(ControlError) as error:
                self.call('install', 'word-count')
            self.assertEqual(503, error.exception.status)
            self.assertEqual(invalid, path.read_text(encoding='utf-8'))

    def test_pack_waits_for_another_device_and_uses_the_newly_disabled_state(self):
        from desktop.configuration import atomic_json
        from v14.state_lock import StateDirectoryLock
        path = self.root / 'data' / 'plugins' / 'installed.json'
        self.call('install', 'word-count')
        other = StateDirectoryLock(path)
        other.acquire()
        self.addCleanup(other.release)

        def finish_disable(_):
            # The other device commits its change after the first lock attempt.
            atomic_json(path, {'version': 1, 'installed': {'word-count': False}})
            other.release()

        with patch('desktop.gateway_plugins.sleep', side_effect=finish_disable) as wait, \
                patch('desktop.gateway_plugins.atomic_json', wraps=atomic_json) as write:
            response = self.call('install_pack', 'starter')
        wait.assert_called_once()
        write.assert_called_once()
        self.assertEqual(response, plugins(self.root, {}))
        states = {row['id']: row['state'] for row in response['plugins']}
        starter = next(pack for pack in response['packs'] if pack['id'] == 'starter')
        for key in starter['plugins']:
            self.assertEqual('disabled' if key == 'word-count' else 'enabled', states[key])

    def test_lost_confirmation_never_replays_a_completed_install(self):
        from desktop.configuration import atomic_json

        def lose_reply(*args, **kwargs):
            atomic_json(*args, **kwargs)
            raise OSError('lost confirmation')

        with patch('desktop.gateway_plugins.atomic_json', side_effect=lose_reply) as write:
            with self.assertRaises(ControlError) as error:
                self.call('install_pack', 'starter')
            self.assertEqual(503, error.exception.status)
            write.assert_called_once()
        state = next(row for row in plugins(self.root, {})['plugins'] if row['id'] == 'word-count')
        self.assertEqual('enabled', state['state'])

    def test_unreadable_public_ledger_does_not_silently_commit_offline_install(self):
        self.call('install', 'word-count')
        path = self.root / 'data' / 'plugins' / 'installed.json'
        initial = path.read_bytes()
        public = self.root / 'data' / 'paired-plugins' / 'public-v1.json'
        public.parent.mkdir(exist_ok=True)
        public.write_bytes(b'{')
        with self.assertRaises(ControlError) as error:
            self.call('install_pack', 'rendering')
        self.assertEqual(503, error.exception.status)
        self.assertEqual(initial, path.read_bytes())
        self.assertEqual(b'{', public.read_bytes())

    def test_redirected_installation_file_rejected_before_lock_creation(self):
        with patch.object(Path, 'is_symlink', lambda p: p.name == 'installed.json'):
            with self.assertRaises(ControlError) as error:
                self.call('install', 'word-count')
        self.assertEqual(503, error.exception.status)
        self.assertFalse((self.root / 'data' / 'plugins' / '.gateway-v14.lock').exists())

    def offline_app(self, peer='192.168.1.2', identity='gateway-1', mode='open_network'):
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from desktop.gateway_plugins import install_offline_tools
        from gateway_security import DeviceStore
        from v14.config import Config
        from v14.identity import Admission
        from v14.service import LoadGuard, ServiceState
        app = FastAPI()
        config = Config(mode=mode)
        app.add_middleware(LoadGuard, config=config, state=ServiceState())
        app.add_middleware(Admission, config=config, store=DeviceStore(self.root / 'auth.db'))
        install_offline_tools(app, config, self.root, lambda: identity)
        return self.enterContext(TestClient(app, base_url='http://127.0.0.1:8090', client=(peer, 1234)))

    def test_open_network_install_run_and_reopen_are_scoped_to_the_pc_and_direct_peer(self):
        path = '/gateway/tools/offline-plugins'
        pc = self.offline_app()
        catalog = pc.get('/v1' + path).json()
        def request(command, client=pc):
            return client.post(path, json=dict(scope=catalog['scope'], command=command))
        def states(data):
            return {item['id']: item['state'] for item in data['result']['plugins']}
        self.assertFalse(any(key.startswith('paired.') for key in states(catalog)))
        install = dict(action='install', id='word-count')
        run = dict(action='run', id='word-count', input='private sample')
        self.assertEqual(request(run).status_code, 409)
        self.assertEqual(states(request(install).json())['word-count'], 'enabled')
        self.assertEqual(states(self.offline_app().get(path).json())['word-count'], 'enabled')
        output = request(run).json()['result']
        self.assertEqual(output['id'], 'word-count')
        self.assertIn('2', output['output'])
        self.assertEqual(states(request(dict(action='install_pack', id='starter')).json())['summary'], 'enabled')
        second = self.offline_app(peer='192.168.1.3')
        self.assertEqual(states(second.get(path).json())['word-count'], 'available')
        self.assertEqual(request(install, second).status_code, 409)
        self.assertEqual(request(run, self.offline_app(identity='other-pc')).status_code, 409)
        self.assertEqual(request(dict(action='disable', id='word-count')).status_code, 200)
        self.assertEqual(request(run).status_code, 409)
        self.assertEqual(states(request(dict(action='remove', id='word-count')).json())['word-count'], 'available')
        self.assertFalse((self.root / 'data/plugins/installed.json').exists())
        self.assertFalse((self.root / 'data/paired-plugins/public-v1.json').exists())
        ledgers = list((self.root / 'data').glob('offline-tools-*/installed.json'))
        self.assertEqual(len(ledgers), 1)
        self.assertNotIn('private sample', ledgers[0].read_text())

    def test_offline_surface_refuses_public_services_forwarders_and_unreviewed_commands(self):
        path = '/gateway/tools/offline-plugins'
        pc = self.offline_app()
        scope = pc.get(path).json()['scope']
        for header in ('Origin', 'cookie', 'X-Forwarded-For', 'Tailscale-User-Login', 'Authorization',
                       'Sec-Fetch-Site', 'X-Gateway-Control-Principal', 'X-Gateway-Management'):
            self.assertIn(pc.get(path, headers={header: 'test'}).status_code, (401, 403), header)
        self.assertEqual(self.offline_app(peer='8.8.8.8').get(path).status_code, 403)
        self.assertEqual(self.offline_app(peer='127.0.0.1', mode='loopback').get(path).status_code, 404)
        for action in ('install', 'install_enable', 'run', 'remove', 'disable'):
            self.assertEqual(pc.post(path, json=dict(scope=scope, command=dict(action=action, id='paired.polyhaven'))).status_code, 400)
        for command in ({}, dict(action='install', id='word-count', url='https://example.test'), dict(action='install', id='../bad')):
            self.assertEqual(pc.post(path, json=dict(scope=scope, command=command)).status_code, 400)
        self.assertEqual(pc.post(path, content=b'x' * 131073).status_code, 413)
        self.assertFalse(list((self.root / 'data').glob('**/installed.json')))

    def test_signed_phone_controls_require_authorized_active_owner(self):
        import test_gateway_desktop_phone as fixture
        wrapper = fixture.CanonicalPhoneControlsTests()
        self.addCleanup(wrapper.doCleanups)
        wrapper.setUp()
        client = wrapper.transport
        owner, viewer = client.pair(), wrapper.pair_viewer()
        path = '/gateway/marketplace/plugins'
        token = owner['token']
        install = {'action': 'install_pack', 'id': 'starter'}
        run = {'action': 'run', 'id': 'word-count', 'input': 'Hello world'}
        self.assertEqual(401, client.call('profile-token', 'GET', path).status_code)
        self.assertEqual(403, client.call(viewer['token'], 'GET', path).status_code)
        self.assertEqual(403, client.call(viewer['token'], 'POST', path, install).status_code)
        with wrapper.control.store.tx() as db:
            db.execute('UPDATE gateway_control_devices SET fields=? WHERE id=?', ('["update_mode"]', owner['device_id']))
        caps = client.call(token, 'GET', '/gateway/settings').json()['capabilities']
        self.assertTrue(caps['marketplace.plugins.v1'])
        self.assertTrue(caps['marketplace.install_enable.v1'])
        one_tap = {'action': 'install_enable', 'id': 'paired.nasa-images'}
        self.assertEqual(403, client.call(viewer['token'], 'POST', path, one_tap).status_code)
        row = next(item for item in client.call(token, 'POST', path, one_tap).json()['plugins']
                   if item['id'] == one_tap['id'])
        self.assertTrue(row['can_link'])
        self.assertEqual('enabled', row['state'])
        self.assertNotIn('managed_by', row)
        self.assertEqual(409, client.call(token, 'POST', path, dict(one_tap, managed_by='0' * 64)).status_code)
        from desktop.native_bridge import dispatch
        dispatch(client.root, 'gateway-plugins', {'action': 'install_pack', 'id': 'rendering'}, None)
        dispatch(client.root, 'gateway-plugins', {'action': 'install_enable', 'id': 'paired.clockcrest'}, None)
        snapshot = client.call(token, 'GET', '/gateway/settings').json()
        from v14.paired_plugins import owner_key
        key = owner_key(snapshot['installation_id'], snapshot['principal_id'])
        claim = {'action': 'install_enable', 'id': 'paired.clockcrest', 'managed_by': key}
        linked = client.call(token, 'POST', path, claim)
        self.assertEqual(200, linked.status_code, linked.text)
        listing = dispatch(client.root, 'gateway-plugins', {}, None)
        self.assertEqual(linked.json(), listing)
        self.assertEqual(key, next(item['managed_by'] for item in listing['plugins'] if item['id'] == claim['id']))
        self.assertEqual(200, client.call(token, 'POST', path, dict(claim, action='run', input='{"action":"list"}')).status_code)
        removed = dispatch(client.root, 'gateway-plugins', {'action': 'remove', 'id': claim['id']}, None)
        self.assertEqual(removed, client.call(token, 'GET', path).json())
        self.assertTrue(next(item for item in removed['plugins'] if item['id'] == claim['id'])['skip_auto_install'])
        self.assertEqual(409, client.call(token, 'POST', path, claim).status_code)
        restored = client.call(token, 'POST', path, dict(one_tap, id=claim['id'])).json()
        self.assertTrue(next(item for item in restored['plugins'] if item['id'] == claim['id'])['can_link'])
        self.assertEqual(200, client.call(token, 'POST', path, claim).status_code)
        render = {'action': 'run', 'id': 'lens-fov', 'input': '18 36 24'}
        self.assertIn('90.00°', client.call(token, 'POST', path, render).json()['output'])
        response = client.call(token, 'GET', path)
        self.assertEqual(200, response.status_code, response.text)
        self.assertEqual(plugins(client.root, {}), response.json())
        self.assertEqual(409, client.call(token, 'POST', path, run).status_code)
        self.assertEqual(400, client.call(token, 'POST', path, {}).status_code)
        self.assertEqual(200, client.call(token, 'POST', path, install).status_code)
        result = client.call(token, 'POST', path, run)
        self.assertEqual(200, result.status_code, result.text)
        self.assertEqual(plugins(client.root, run), result.json())
        self.assertEqual('no-store', result.headers['Cache-Control'])
        plugins(client.root, {'action': 'disable', 'id': 'word-count'})
        self.assertEqual(409, client.call(token, 'POST', path, run).status_code)
        with wrapper.control.store.tx() as db:
            db.execute('UPDATE gateway_control_devices SET fields=? WHERE id=?', ('[]', owner['device_id']))
        self.assertEqual(403, client.call(token, 'POST', path, install).status_code)
        wrapper.control.local('control-device-revoke', {'device_id': owner['device_id']})
        self.assertEqual(401, client.call(token, 'GET', path).status_code)

    def test_connected_settings_bind_to_original_installation_and_principal(self):
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from desktop.configuration import atomic_json
        from desktop.control_store import ControlStore
        from v14.control_settings import install_connected_settings
        from v14.identity import Admission
        from v14.config import Config
        atomic_json(self.root / 'settings.json', {})
        store = ControlStore(self.root)
        with store.tx() as db:
            db.execute('CREATE TABLE gateway_installation (key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES ('gateway_id','original-pc')")
        store.observe_runtime(True, [])
        host, principal = '100.64.1.1', 'tailnet:device-' + 'b' * 32
        config = Config(mode='open_network', host=host, account_engineering=True, allowed_hosts=(host + ':8090',))
        app = FastAPI()
        install_connected_settings(app, self.root, config)
        app.add_middleware(Admission, config=config)
        headers = {'X-Gateway-Installation-ID': 'original-pc', 'X-Gateway-Principal-ID': principal}
        path = '/v1/gateway/engineering/connected/marketplace/plugins'
        with patch('v14.identity.accounts.resolve', return_value=principal), patch('v14.identity.accounts.authorized', return_value=True):
            with TestClient(app, base_url='http://' + host + ':8090', client=('100.64.1.2', 4231)) as client:
                for key in headers:
                    self.assertEqual(409, client.get(path, headers={**headers, key: 'other'}).status_code)
                self.assertEqual(403, client.get(path, headers=dict(headers, Origin='http://browser.test')).status_code)
                self.assertEqual(plugins(self.root, {}), client.get(path, headers=headers).json())
                from v14.paired_plugins import owner_key
                linked = {'id': 'paired.clockcrest', 'action': 'install_enable',
                          'managed_by': owner_key('original-pc', principal)}
                reply = client.post(path, headers=headers, json=linked)
                self.assertEqual(200, reply.status_code, reply.text)
                row = next(item for item in reply.json()['plugins'] if item['id'] == linked['id'])
                self.assertEqual(('enabled', linked['managed_by']), (row['state'], row['managed_by']))
                self.assertEqual(plugins(self.root, {}), client.get(path, headers=headers).json())
                duplicate = b'{"id":"word-count","action":"install","action":"remove"}'
                self.assertEqual(400, client.post(path, headers=headers, content=duplicate).status_code)
                install = {'action': 'install', 'id': 'word-count'}
                self.assertEqual(200, client.post(path, headers=headers, json=install).status_code)
                run = dict(action='run', id='word-count', input='A real test')
                result = client.post(path, headers=headers, json=run)
                self.assertEqual(200, result.status_code, result.text)
                self.assertEqual(plugins(self.root, run), result.json())
