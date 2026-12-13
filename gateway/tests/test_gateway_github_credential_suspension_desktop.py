"""Desktop suspension behavior through durable owners; external dispatch is mocked."""
from contextlib import closing, contextmanager, nullcontext
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop import account_address, github_setup, native_bridge, repository_validation, workspace_actions
from desktop.configuration import DEFAULTS, atomic_json
from desktop.control_settings import Controller
from desktop.control_store import ControlError, ControlStore, github_credentials_suspended, retained_device_grant
from desktop.validation_policy import load_policy_snapshot
from v14.engineering_crypto import EngineeringCipher


class DesktopCredentialSuspensionTests(unittest.TestCase):
    PUBLIC_KEY = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEOuAj+2wg42Ny8ZUCMdxlUiOMAqZMuuUXuPIKxKdcxEgFlRBzoEnWMdtW0Mc6oPTA/mYltvwwt9ZIzY1Y8Fl6Cg=='

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        # Preserve the Windows process/runtime roots while removing ambient
        # credentials and user configuration from this deterministic fixture.
        isolated_environment = {}
        for name in ('PATH', 'SystemRoot', 'WINDIR'):
            if value := os.environ.get(name):
                isolated_environment[name] = value
        environment = patch.dict(os.environ, isolated_environment, clear=True)
        environment.start()
        self.addCleanup(environment.stop)
        atomic_json(self.root / 'settings.json', DEFAULTS)
        self.store = ControlStore(self.root)
        with self.store.tx() as db:
            db.execute('CREATE TABLE gateway_installation (key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES ('gateway_id','desktop-suspension-fixture')")
        self.store.observe_runtime(True, [])

    def command(self, changes):
        return {'installation_id': 'desktop-suspension-fixture', 'command_id': uuid.uuid4().hex,
                'expected_revision': self.store.snapshot(local=True)['revision'], 'changes': changes}

    def suspend(self, value=True):
        receipt = self.store.patch('local:single-user', self.command({'github_credentials_suspended': value}), local=True)
        self.assertEqual('applied', receipt['status'])
        return receipt

    def addon(self):
        path = self.root / 'data' / 'mcp.json'
        atomic_json(path, {'mcpServers': {'github-official': {'env': {'GITHUB_TOKEN': 'addon-fixture-token'}}}})
        return path

    @staticmethod
    def response(payload):
        raw = json.dumps(payload).encode('utf-8')
        return nullcontext(SimpleNamespace(status_code=200, headers={}, iter_content=lambda size: iter((raw,))))

    def test_configured_connection_denies_before_windows_environment_and_mcp_resolution(self):
        self.addon()
        self.suspend()
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'environment-fixture-token'}), \
                patch.object(github_setup, 'read_token', return_value='windows-fixture-token') as windows, \
                patch.object(github_setup, 'load_addons', wraps=github_setup.load_addons) as addons, \
                patch.object(github_setup.GitHubEngineeringBackend, 'configured_credential',
                             wraps=github_setup.GitHubEngineeringBackend.configured_credential) as fallback:
            with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                github_setup.configured_connection(self.root, dict(DEFAULTS))
        windows.assert_not_called()
        addons.assert_not_called()
        fallback.assert_not_called()

    def test_account_key_and_retained_grant_deny_before_token_read_then_resume_unchanged(self):
        # The public fixture has no private signing authority and avoids making
        # this policy test depend on host entropy availability.
        public_key = self.PUBLIC_KEY
        invitation = self.store.pairing_create({'name': 'Ordinary paired owner', 'repositories': ['owner/repo']})
        claim = self.store.pairing_claim(invitation['code'], {'installation_id': 'desktop-suspension-fixture',
                                                            'device_name': 'Android', 'public_key': public_key})
        self.store.pairing_confirm(claim['pairing_id'], True)
        paired, status = self.store.pairing_finish(invitation['code'], {'pairing_id': claim['pairing_id'],
                                                                     'public_key': public_key}, b'p' * 32)
        self.assertEqual(200, status)
        ordinary = retained_device_grant(self.store.path, paired['principal_id'])
        self.assertIsNotNone(ordinary)
        controller = Controller(SimpleNamespace(root=self.root, cfg=dict(DEFAULTS)))
        with patch.object(account_address, 'read_token', return_value='ghp_' + 'A' * 40) as windows:
            key = account_address.credential_key(self.root)
            self.assertIsNotNone(key)
            generation = account_address.tag(key, 'credential generation', 'desktop-suspension-fixture')
            issued = self.store.connect_account_key(public_key, generation, b's' * 32)
            principal = issued['principal_id']
            original = retained_device_grant(self.store.path, principal)
            self.assertIsNotNone(original)
            self.suspend()
            windows.reset_mock()
            self.assertIsNone(account_address.credential_key(self.root))
            self.assertIsNone(self.store.grant(principal))
            self.assertIsNone(retained_device_grant(self.store.path, principal))
            with self.assertRaises(ControlError) as denied:
                self.store.connect_account_key(public_key, generation, b's' * 32)
            self.assertEqual('account_connection_changed', denied.exception.code)
            self.assertEqual(ordinary, retained_device_grant(self.store.path, paired['principal_id']))
            self.assertTrue(self.store.snapshot(paired['principal_id'])['effective']['github_credentials_suspended'])
            host = controller.local('control-settings-read', {})
            self.assertTrue(host['effective']['github_credentials_suspended'])
            windows.assert_not_called()
            resumed = controller.local('control-settings-patch', self.command({'github_credentials_suspended': False}))
            self.assertEqual('applied', resumed['status'])
            self.assertFalse(github_credentials_suspended(self.root))
            self.assertEqual(key, account_address.credential_key(self.root))
            self.assertEqual(original, self.store.grant(principal))
            self.assertEqual(original, retained_device_grant(self.store.path, principal))

    def test_connection_probe_rechecks_suspension_after_each_governor_admission(self):
        payloads = [{'login': 'fixture-user', 'id': 17},
                    {'full_name': 'owner/repo', 'private': True, 'default_branch': 'main'}, {}]
        urls = ['https://api.github.com/user', 'https://api.github.com/repos/owner/repo',
                'https://api.github.com/repos/owner/repo/git/ref/heads/main']
        for suspend_at in (1, 2, 3):
            with self.subTest(admission=suspend_at):
                self.suspend(False)
                admitted = 0

                @contextmanager
                def lease(token):
                    nonlocal admitted
                    admitted += 1
                    if admitted == suspend_at:
                        self.suspend()
                    yield

                governor = Mock()
                governor.lease.side_effect = lease
                with patch.object(github_setup.requests, 'get', side_effect=[self.response(row) for row in payloads]) as get:
                    with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                        github_setup.test_connection('probe-fixture-token', 'owner/repo', governor=governor, root=self.root)
                self.assertEqual(suspend_at, governor.lease.call_count)
                self.assertEqual(urls[:suspend_at - 1], [call.args[0] for call in get.call_args_list])
                self.assertEqual(suspend_at - 1, governor.observe.call_count)
                self.assertEqual(int(suspend_at > 1), governor.bind_account.call_count)
                self.assertTrue(github_credentials_suspended(self.root))

    def test_connection_probe_retains_encrypted_installation_owned_physical_receipts(self):
        request_id = uuid.uuid4()
        payloads = [
            {'full_name': 'owner/repo', 'private': False, 'default_branch': 'main'},
            {'object': {'sha': 'a' * 40}},
        ]
        with patch.object(github_setup.requests, 'get',
                          side_effect=[self.response(row) for row in payloads]):
            result = github_setup.test_connection(
                None, 'owner/repo', root=self.root, request_id=request_id)
        self.assertEqual('Public access to owner/repo confirmed.', result)
        with closing(sqlite3.connect(self.store.path)) as db, db:
            row = db.execute(
                'SELECT installation_id,request_id,receipt FROM desktop_github_request_receipts'
            ).fetchone()
            self.assertEqual(('desktop-suspension-fixture', request_id.hex), row[:2])
            self.assertNotIn('owner/repo', row[2])
            identity = 'desktop-github-check:desktop-suspension-fixture:' + request_id.hex
            receipt = json.loads(EngineeringCipher.decrypt(db, identity, row[2]))
        self.assertEqual('DESKTOP_INSTALLATION', receipt['owner_kind'])
        self.assertEqual('SUCCEEDED', receipt['state'])
        self.assertFalse(receipt['authenticated'])
        self.assertEqual(2, len(receipt['physical_requests']))
        self.assertEqual(
            ['/repos/owner/repo', '/repos/owner/repo/git/ref/heads/main'],
            [item['path'] for item in receipt['physical_requests']],
        )
        self.assertTrue(all(item['finished'] and item['success'] for item in receipt['physical_requests']))
        self.assertTrue(all(item['physical_request_id'].startswith('ghd_') for item in receipt['physical_requests']))

    def test_connection_probe_rejects_consumed_request_identity_before_dispatch(self):
        request_id = uuid.uuid4()
        payloads = [
            {'full_name': 'owner/repo', 'private': False, 'default_branch': 'main'},
            {'object': {'sha': 'a' * 40}},
        ]
        with patch.object(github_setup.requests, 'get',
                          side_effect=[self.response(row) for row in payloads]):
            github_setup.test_connection(None, 'owner/repo', root=self.root, request_id=request_id)
        with patch.object(github_setup.requests, 'get') as get:
            with self.assertRaisesRegex(ValueError, 'already used'):
                github_setup.test_connection(None, 'owner/repo', root=self.root, request_id=request_id)
        get.assert_not_called()

    def test_suspended_workspace_status_and_removal_do_not_resolve_a_fallback(self):
        addon = self.addon()
        original = addon.read_bytes()
        self.suspend()
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'environment-fixture-token'}), \
                patch.object(github_setup, 'configured_connection', wraps=github_setup.configured_connection) as connection, \
                patch.object(github_setup, 'read_token') as windows, \
                patch.object(github_setup, 'load_addons', wraps=github_setup.load_addons) as addons, \
                patch('desktop.github_credentials.remove_token') as remove:
            status = workspace_actions.dispatch(self.root, 'workspace-github-read', {})
            remove.assert_not_called()
            removed = workspace_actions.dispatch(self.root, 'workspace-github-remove', {})
        self.assertEqual(status, removed)
        self.assertEqual('Suspended by this host', status['source'])
        self.assertTrue(status['suspended'])
        self.assertFalse(status['configured'])
        connection.assert_not_called()
        windows.assert_not_called()
        addons.assert_not_called()
        remove.assert_called_once_with(self.root)
        self.assertEqual(original, addon.read_bytes())
        check = json.loads((self.root / 'data' / 'desktop-check-repository.json').read_text())
        self.assertIsNone(check['ready'])
        self.assertTrue(github_credentials_suspended(self.root))

    def test_suspended_workspace_connect_and_test_do_not_read_save_or_dispatch_credentials(self):
        self.suspend()
        with patch.object(github_setup, 'read_token') as windows, \
                patch.object(github_setup, 'load_addons') as addons, \
                patch.object(github_setup.requests, 'get') as get, \
                patch('desktop.github_credentials.save_token') as save:
            for action in ('workspace-github-connect', 'workspace-github-test'):
                with self.subTest(action=action), self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                    workspace_actions.dispatch(self.root, action, {'token': 'connect-fixture-token', 'repository': 'owner/repo'})
        windows.assert_not_called()
        addons.assert_not_called()
        get.assert_not_called()
        save.assert_not_called()

    def test_revocation_suspends_before_deletion_and_stays_suspended_on_failure(self):
        command = self.command({'github_credentials_suspended': True})
        command.pop('changes')
        def remove(root):
            self.assertTrue(github_credentials_suspended(root))
            raise ValueError('controlled removal failure')
        with patch('desktop.github_credentials.remove_token', side_effect=remove) as removal:
            with self.assertRaisesRegex(ValueError, 'controlled removal'):
                workspace_actions.dispatch(self.root, 'workspace-github-revoke', command)
            self.assertTrue(github_credentials_suspended(self.root))
            self.suspend(False)
            with self.assertRaisesRegex(ValueError, 'Refresh'):
                workspace_actions.dispatch(self.root, 'workspace-github-revoke', command)
            removal.assert_called_once_with(self.root)
            self.assertFalse(github_credentials_suspended(self.root))

    def test_active_token_removal_preserves_explicit_environment_and_mcp_fallback(self):
        addon = self.addon()
        original = addon.read_bytes()
        for environment, expected in (({'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'environment-fixture-token'}, 'Gateway environment'),
                                      ({}, 'github-official')):
            with self.subTest(source=expected):
                saved = {'token': 'windows-fixture-token'}
                with patch.dict(os.environ, environment), \
                        patch.object(github_setup, 'read_token', side_effect=lambda root: saved['token']), \
                        patch('desktop.github_credentials.remove_token', side_effect=lambda root: saved.update(token=None)) as remove:
                    before = workspace_actions.dispatch(self.root, 'workspace-github-read', {})
                    self.assertEqual('Windows Credential Manager', before['source'])
                    after = workspace_actions.dispatch(self.root, 'workspace-github-remove', {})
                remove.assert_called_once_with(self.root)
                self.assertEqual(expected, after['source'])
                self.assertTrue(after['configured'])
                self.assertFalse(after['suspended'])
                self.assertEqual(original, addon.read_bytes())

    def test_native_adapter_submits_boolean_suspend_and_resume_to_actual_host_control(self):
        controller = Controller(SimpleNamespace(root=self.root, cfg=dict(DEFAULTS)))

        def request(root, action, *, payload):
            self.assertEqual(self.root, root)
            return {'result': controller.local(action, payload)}

        with patch.object(native_bridge, 'request', side_effect=request) as ipc:
            for value in (True, False):
                with self.subTest(suspended=value):
                    command = self.command({'github_credentials_suspended': value})
                    bounded = native_bridge.settings_payload(command)
                    self.assertEqual('local:single-user', bounded['owner_principal'])
                    self.assertIs(value, bounded['changes']['github_credentials_suspended'])
                    receipt = native_bridge.control(self.root, 'control-settings-patch', command)
                    self.assertEqual('applied', receipt['status'])
                    self.assertIs(value, receipt['snapshot']['desired']['github_credentials_suspended'])
                    self.assertIs(value, receipt['snapshot']['effective']['github_credentials_suspended'])
                    self.assertIs(value, github_credentials_suspended(self.root))
                    self.assertFalse((self.root / 'data' / 'native-settings-pending.json').exists())
                    ipc.assert_called_with(self.root, 'control-settings-patch', payload=bounded)

    def test_native_adapter_retires_actual_rejections_without_resuming_or_mixing_settings(self):
        self.suspend()
        before = self.store.snapshot(local=True)
        controller = Controller(SimpleNamespace(root=self.root, cfg=dict(DEFAULTS)))
        cases = [({'github_credentials_suspended': False, 'workers': 3}, 'credential_suspension_command_required'),
                 ({'github_credentials_suspended': 'false'}, 'invalid_setting_value'),
                 ({'github_credentials_suspended': 0}, 'invalid_setting_value')]
        with patch.object(native_bridge, 'request', side_effect=lambda root, action, payload: {'result': controller.local(action, payload)}):
            for changes, code in cases:
                with self.subTest(changes=changes):
                    receipt = native_bridge.control(self.root, 'control-settings-patch', self.command(changes))
                    self.assertEqual(('rejected', 'not_dispatched', code),
                                     (receipt['status'], receipt['dispatch_state'], receipt['error']['code']))
                    self.assertFalse((self.root / 'data' / 'native-settings-pending.json').exists())
                    self.assertTrue(github_credentials_suspended(self.root))
        after = self.store.snapshot(local=True)
        self.assertEqual(before['revision'], after['revision'])
        self.assertEqual(before['desired'], after['desired'])
        self.assertEqual(before['effective'], after['effective'])

    def test_repository_setup_rechecks_root_authority_before_authenticated_clone_popen(self):
        options = repository_validation.defaults(self.root)
        before = load_policy_snapshot(self.root)

        def create_job():
            self.suspend()
            return None

        with patch.object(repository_validation, 'executable', side_effect=lambda name: '/fixture/' + name), \
                patch.object(repository_validation, 'check_docker'), \
                patch('desktop.windows_job.create', side_effect=create_job) as create, \
                patch.object(repository_validation.subprocess, 'Popen', side_effect=AssertionError('Git dispatched after suspension')) as popen, \
                patch.object(repository_validation, 'pin_image') as image:
            with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                repository_validation.setup(self.root, options, before['revision'], prepare=True, token='clone-fixture-token')
        create.assert_called_once_with()
        popen.assert_not_called()
        image.assert_not_called()
        self.assertFalse(Path(options['mirror']).exists())
        after = load_policy_snapshot(self.root)
        self.assertEqual(before['revision'], after['revision'])
        self.assertEqual(before['repositories'], after['repositories'])

    def test_existing_mirror_fetch_uses_managed_guard_before_authenticated_popen(self):
        mirror = self.root / 'mirror.git'
        mirror.mkdir()

        def create_job():
            self.suspend()
            return None

        with patch.dict(os.environ, {'GATEWAY_DESKTOP_MANAGED': '1', 'GATEWAY_DESKTOP_ROOT': str(self.root)}), \
                patch.object(repository_validation, 'check_mirror', return_value='a' * 40) as check, \
                patch('desktop.windows_job.create', side_effect=create_job) as create, \
                patch.object(repository_validation.subprocess, 'Popen', side_effect=AssertionError('Git dispatched after suspension')) as popen:
            with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                repository_validation.prepare_mirror('/fixture/git', 'owner/repo', mirror, token='fetch-fixture-token')
        check.assert_called_once_with('/fixture/git', 'owner/repo', mirror, cancel=None)
        create.assert_called_once_with()
        popen.assert_not_called()
        self.assertTrue(mirror.is_dir())


if __name__ == '__main__':
    unittest.main()
