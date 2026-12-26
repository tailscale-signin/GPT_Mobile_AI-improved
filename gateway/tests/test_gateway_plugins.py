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

    def test_redirected_installation_file_rejected_before_lock_creation(self):
        with patch.object(Path, 'is_symlink', lambda p: p.name == 'installed.json'):
            with self.assertRaises(ControlError) as error:
                self.call('install', 'word-count')
        self.assertEqual(503, error.exception.status)
        self.assertFalse((self.root / 'data' / 'plugins' / '.gateway-v14.lock').exists())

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
                duplicate = b'{"id":"word-count","action":"install","action":"remove"}'
                self.assertEqual(400, client.post(path, headers=headers, content=duplicate).status_code)
                install = {'action': 'install', 'id': 'word-count'}
                self.assertEqual(200, client.post(path, headers=headers, json=install).status_code)
                run = dict(action='run', id='word-count', input='A real test')
                result = client.post(path, headers=headers, json=run)
                self.assertEqual(200, result.status_code, result.text)
                self.assertEqual(plugins(self.root, run), result.json())
