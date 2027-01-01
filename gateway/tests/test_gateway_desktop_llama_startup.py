"""The phone can save bounded settings. Starting llama-server stays on the workstation."""
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import atomic_json
from desktop.control_store import ControlError, ControlStore, FIELDS, startup_preference
from v14.llama_launch import launch


RESOURCES = dict(gpu_layers='auto', fit_target=[1024, 512], parallel=2, kv_unified_per_slot=4096)
BACKEND = 'http://127.0.0.1:8080'


class StartupSettingsTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix='PC launch settings ')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        executable = self.root / ('llama-server.exe' if os.name == 'nt' else 'llama-server')
        model = self.root / 'model name.gguf'
        model.touch()
        executable.touch()
        self.profile = dict(executable=str(executable), model=str(model), reasoning='on', ctx_size=8192,
                            parallel=1, gpu_layers=5, fit_target=2048, kv_unified_per_slot=2048)
        self.path = self.root / 'data/llama-server.json'
        atomic_json(self.root / 'settings.json', dict(backend=BACKEND))
        self.store = ControlStore(self.root)
        with self.store.tx() as db:
            db.execute('CREATE TABLE gateway_installation (key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES ('gateway_id','pc')")
        self.store.observe_runtime(True, [])

    def pair(self, **scope):
        invitation = self.store.pairing_create(dict(repositories=['owner/project'], **scope))
        key = uuid4().hex
        claim = self.store.pairing_claim(invitation['code'], dict(installation_id='pc', device_name='Phone', public_key=key))
        self.store.pairing_confirm(claim['pairing_id'], True)
        reply, _ = self.store.pairing_finish(invitation['code'], dict(pairing_id=claim['pairing_id'], public_key=key), b'k' * 32)
        return reply['principal_id']

    def enable(self):
        atomic_json(self.path, dict(self.profile, use_gateway_startup=True))

    def command(self, value, revision=0):
        return dict(installation_id='pc', expected_revision=revision, command_id=uuid4().hex,
                    changes={'llama_startup': value})

    def assert_hidden(self, snapshot):
        for field in ('desired', 'effective', 'writable_fields'):
            self.assertNotIn('llama_startup', snapshot[field])
        self.assertNotIn('llamaStartup.v1', snapshot['capabilities'])

    def arguments(self):
        help_text = b'--sleep-idle-seconds\n--host\n--port\n--model\n--reasoning\n--ctx-size\n--gpu-layers auto all\n--parallel\n--fit\n--fit-target\n--kv-unified-per-slot\n'
        responses = [subprocess.CompletedProcess([], 0, help_text), subprocess.CompletedProcess([], 0)]
        with patch('subprocess.run', side_effect=responses) as run:
            launch(self.root, BACKEND, check_only=False)
        return run.call_args_list[-1].args[0]

    def test_legacy_and_scoped_grants_are_not_elevated(self):
        previous = self.pair()
        self.assertEqual(FIELDS, set(self.store.snapshot(previous)['writable_fields']))
        self.enable()
        for principal in (previous, self.pair(fields=['workers']), self.pair(role='viewer')):
            self.assert_hidden(self.store.snapshot(principal))
            denied = self.store.patch(principal, self.command(RESOURCES))
            self.assertEqual('field_permission_required', denied['error']['code'])
        self.assertEqual({}, startup_preference(self.root))
        granted = self.pair(fields=['llama_startup'])
        self.assertEqual(['llama_startup'], self.store.snapshot(granted)['writable_fields'])
        self.store.revoke(granted[7:])
        with self.assertRaises(ControlError):
            self.store.patch(granted, self.command(RESOURCES))

    def test_owner_save_is_revisioned_and_applies_only_to_explicit_launch(self):
        self.enable()
        before = self.path.read_bytes()
        owner = self.pair()
        command = self.command(RESOURCES)
        self.assertEqual({}, self.store.snapshot(owner)['desired']['llama_startup'])
        with patch('subprocess.run') as run:
            accepted = self.store.patch(owner, command)
            self.assertEqual('applied', accepted['status'])
            snapshot = accepted['snapshot']
            self.assertNotIn(str(self.root), json.dumps(snapshot))
            self.assertEqual(RESOURCES, snapshot['desired']['llama_startup'])
            self.assertEqual(RESOURCES, snapshot['effective']['llama_startup'])
            self.assertFalse(snapshot['pending'])
            self.assertEqual(1, ControlStore(self.root).patch(owner, command)['revision'])
            self.assertEqual('settings_changed_elsewhere', self.store.patch(owner, self.command({}))['error']['code'])
            observed = dict(snapshot['effective'], llama_startup={'model': 'bad'})
            self.store.apply_observed(1, observed, [{'field': 'llama_startup', 'reason': 'waiting_for_jobs'}])
            self.assertFalse(self.store.snapshot(owner)['pending'])
            run.assert_not_called()
        self.assertEqual(RESOURCES, startup_preference(self.root))
        args = self.arguments()
        for option, value in (('--gpu-layers', 'auto'), ('--parallel', '2'), ('--kv-unified-per-slot', '4096'),
                              ('--fit-target', '1024,512'), ('--model', self.profile['model']), ('--reasoning', 'on')):
            self.assertEqual(value, args[args.index(option) + 1])
        self.assertEqual(before, self.path.read_bytes())
        self.store.patch(owner, self.command(dict(gpu_layers='all', fit_target=300, parallel=-1), 1))
        self.assertNotIn('--kv-unified-per-slot', self.arguments())
        self.store.patch(owner, self.command({}, 2))
        self.assertEqual({}, startup_preference(self.root))
        args = self.arguments()
        self.assertEqual('2048', args[args.index('--kv-unified-per-slot') + 1])
        self.assertEqual('superseded', self.store.receipt(owner, command['command_id'])['status'])

    def test_opt_out_hides_and_ignores_saved_preferences_including_replayed_snapshots(self):
        self.enable()
        owner = self.pair()
        saved = self.command(RESOURCES)
        self.store.patch(owner, saved)
        rejected = self.command({'parallel': 1}, 1)
        self.assertEqual('rejected', self.store.patch(owner, rejected)['status'])
        for profile in (self.profile, dict(self.profile, use_gateway_startup=False)):
            atomic_json(self.path, profile)
            self.assert_hidden(self.store.snapshot(owner))
            self.assert_hidden(self.store.patch(owner, rejected)['snapshot'])
            self.assert_hidden(self.store.receipt(owner, saved['command_id'])['snapshot'])
            self.assertEqual('rejected', self.store.patch(owner, self.command({}, 1))['status'])
            args = self.arguments()
            self.assertEqual('5', args[args.index('--gpu-layers') + 1])
        # Unrelated edits do not erase the dormant preference.
        self.store.patch(owner, dict(self.command({}, 1), changes={'workers': 3}))
        self.enable()
        self.assertEqual(RESOURCES, self.store.snapshot(owner)['effective']['llama_startup'])

    def test_unknown_fields_bad_types_and_excess_context_fail_without_dispatch(self):
        self.enable()
        owner = self.pair()
        for invalid in (None, [], 'auto', {'parallel': 2}, dict(RESOURCES, use_gateway_startup=True),
                        dict(RESOURCES, executable='C:/bad.exe'), dict(RESOURCES, model='D:/model.gguf'),
                        dict(RESOURCES, reasoning='auto'), dict(RESOURCES, ctx_size=81920), dict(RESOURCES, host='0.0.0.0'),
                        dict(RESOURCES, gpu_layers='3'), dict(RESOURCES, gpu_layers=True), dict(RESOURCES, parallel=False),
                        dict(RESOURCES, parallel=0), dict(RESOURCES, parallel=1.0), dict(RESOURCES, fit_target=[]),
                        dict(RESOURCES, fit_target=[True]), dict(RESOURCES, fit_target=[0] * 17),
                        dict(RESOURCES, kv_unified_per_slot=4097), dict(RESOURCES, kv_unified_per_slot=2**30)):
            with self.subTest(invalid=invalid):
                result = self.store.patch(owner, self.command(invalid))
                self.assertEqual(('rejected', 'not_dispatched', 'invalid_setting_value'),
                                 (result['status'], result['dispatch_state'], result['error']['code']))
        self.assertEqual({}, startup_preference(self.root))
        self.assertEqual(0, self.store.snapshot(owner)['revision'])

    def test_connected_account_owner_uses_existing_authenticated_settings_route(self):
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from v14.config import Config
        from v14.control_settings import install_connected_settings
        from v14.identity import Admission
        principal = 'tailnet:device-' + 'a' * 32
        host = '100.64.1.1'
        config = Config(mode='open_network', host=host, account_engineering=True, allowed_hosts=(host + ':8090',))
        app = FastAPI()
        install_connected_settings(app, self.root, config)
        app.add_middleware(Admission, config=config)
        headers = {'X-Gateway-Installation-ID': 'pc', 'X-Gateway-Principal-ID': principal}
        path = '/v1/gateway/engineering/connected/settings'
        with patch('v14.identity.accounts.resolve', return_value=principal), patch('v14.identity.accounts.authorized', return_value=True):
            with TestClient(app, base_url='http://' + host + ':8090', client=('100.64.1.2', 4231)) as client:
                self.assert_hidden(client.get(path, headers=headers).json())
                self.enable()
                self.assertIn('llama_startup', client.get(path, headers=headers).json()['writable_fields'])
                command = self.command(RESOURCES)
                receipt = client.patch(path, json=command, headers=headers)
                self.assertEqual(200, receipt.status_code, receipt.text)
                self.assertEqual('applied', receipt.json()['status'])
                replay = client.get(path + '/commands/' + command['command_id'], headers=headers).json()
                self.assertEqual(RESOURCES, replay['snapshot']['effective']['llama_startup'])
                self.assertEqual(RESOURCES, startup_preference(self.root))


if __name__ == '__main__':
    unittest.main()
