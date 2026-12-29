"""Behavioral coverage for update trust, crash recovery, settings and local maintenance."""
import asyncio
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import requests
from desktop.configuration import DEFAULTS, atomic_json, environment, save_public_repository_maps, validate
from desktop import releases
from desktop.manager import Supervisor, RESTART, read_pointer, request
from v14 import VERSION
from v14.config import Config
from v14.maintenance import prepare
from v14.service import ServiceState, LoadGuard
from v14.state_lock import StateDirectoryAlreadyOwned


def bundle(path, number='15.0.1'):
    path.mkdir(parents=True)
    (path / 'Gateway.exe').write_bytes(b'fixture executable')
    atomic_json(path / 'release.json', dict(version=number, stateSchema=1, bootstrapProtocol=1,
        files={'Gateway.exe': hashlib.sha256(b'fixture executable').hexdigest()}))


def metadata(number='15.0.1', **kwargs):
    name = f'Gateway-{number}-windows-x64.zip'
    asset = dict(name=name, digest='sha256:'+'a'*64, size=123,
        browser_download_url=f'https://github.com/{releases.REPOSITORY}/releases/download/gateway-v{number}/{name}')
    asset.update(kwargs)
    return dict(tag_name='gateway-v'+number, assets=[asset], draft=False, prerelease=False)


class SettingsTests(unittest.TestCase):
    def test_initial_auto_backend_uses_only_recognized_loopback_candidates(self):
        from desktop.configuration import installer_settings, discover_local_backend
        with patch('desktop.configuration._local_llama_available', side_effect=lambda port: port == 8081) as probe:
            self.assertEqual('http://127.0.0.1:8081', discover_local_backend())
            self.assertEqual([8080, 8081], [call.args[0] for call in probe.call_args_list])
        with patch('desktop.configuration._local_llama_available', return_value=False):
            self.assertEqual(DEFAULTS['backend'], discover_local_backend())
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            plan = root / 'plan.json'
            plan.write_text(json.dumps({'backend': 'auto'}), encoding='utf-8')
            with patch('desktop.configuration.discover_local_backend', return_value='http://127.0.0.1:8081'):
                self.assertEqual('http://127.0.0.1:8081', installer_settings(root, plan)['backend'])
            atomic_json(root / 'settings.json', validate({'backend': 'http://127.0.0.1:8080'}))
            with patch('desktop.configuration.discover_local_backend') as probe:
                self.assertEqual('http://127.0.0.1:8080', installer_settings(root, plan)['backend'])
                probe.assert_not_called()

    def test_defaults_are_private_and_conservative(self):
        cfg = validate({})
        self.assertEqual('notify', cfg['update_mode'])
        self.assertEqual('loopback', cfg['access'])
        self.assertEqual(2, cfg['workers'])
        self.assertFalse(cfg['debug_mode'])

    def test_invalid_settings_fail_before_persistence(self):
        for update in [{'port': 80}, {'port': True}, {'schema': True}, {'workers': 9}, {'backend':'http://example.com'},
                       {'backend':'https://user:secret@example.com'}, {'backend':'http://127.0.0.1:8090'},
                       {'backend':'http://localhost:8080/v1'}, {'backend':None}, {'update_mode':'nightly'},
                       {'access':'public'}, {'command':'evil'}, {'mcp_config':'relative.json'},
                       {'bind_host':'not-an-ip'}]:
            with self.subTest(update=update), self.assertRaises((ValueError, TypeError)):
                validate(update)

    def test_managed_environment_cannot_inherit_unsafe_gateway_overrides(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {'GATEWAY_HOST':'0.0.0.0', 'GATEWAY_LEGACY_BEARER':'true'}):
            cfg = validate({'access':'tailscale','tailnet_host':'pc.tailnet.ts.net','tailnet_user':'owner@example.com'})
            env = environment(temp, cfg, 'secret')
            self.assertEqual('127.0.0.1', env['GATEWAY_HOST'])
            self.assertNotIn('GATEWAY_LEGACY_BEARER', env)
            self.assertEqual('secret', env['GATEWAY_MANAGEMENT_TOKEN'])
            self.assertEqual('loopback', env['GATEWAY_AUTH_MODE'])
            with patch.dict(os.environ, env, clear=True):
                Config.from_env().validate()

    def test_managed_environment_preserves_explicit_engineering_github_configuration(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        inherited = {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'github-official',
                     'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'dedicated-host-secret',
                     'GATEWAY_AUTH_MODE': 'open_network', 'GATEWAY_REMOTE_ENGINEERING': 'true'}
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, inherited, clear=True):
            cfg = validate({})
            env = environment(temp, cfg, 'management-secret')
            self.assertEqual('github-official', env.get('GATEWAY_ENGINEERING_GITHUB_SERVER'))
            self.assertEqual('dedicated-host-secret', env.get('GATEWAY_ENGINEERING_GITHUB_TOKEN'))
            self.assertEqual('loopback', env['GATEWAY_AUTH_MODE'])
            self.assertEqual('false', env['GATEWAY_REMOTE_ENGINEERING'])
            backend = GitHubEngineeringBackend(SimpleNamespace(load_mcp_config=lambda: {
                'github-official': {'env': {'GITHUB_TOKEN': 'selected-host-secret'}}}))
            with patch.dict(os.environ, env, clear=True):
                self.assertEqual('selected-host-secret', backend.token())
            self.assertNotIn('secret', json.dumps(cfg))
            self.assertNotIn('secret', (Path(temp) / 'data' / 'mcp.json').read_text())

    def test_managed_launch_preserves_explicit_enterprise_origins_without_listener_overrides(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        inherited = {'GATEWAY_ENGINEERING_GITHUB_HOST': 'https://git.example.test:8443/api/v3',
                     'GATEWAY_ENGINEERING_GITHUB_STORAGE_ORIGINS': 'https://objects.example.test:9443',
                     'GATEWAY_HOST': '0.0.0.0', 'GATEWAY_AUTH_MODE': 'open_network'}
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, inherited, clear=True):
            env = environment(temp, validate({}))
            with patch.dict(os.environ, env, clear=True):
                backend = GitHubEngineeringBackend(SimpleNamespace())
            self.assertEqual('git.example.test:8443', backend.origins.host)
            self.assertEqual(('https://objects.example.test:9443',), backend.storage_hosts)
            self.assertEqual('127.0.0.1', env['GATEWAY_HOST'])
            self.assertEqual('loopback', env['GATEWAY_AUTH_MODE'])

    def test_public_maps_default_without_granting_engineering_and_can_be_disabled(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            cfg = validate({'bind_host': '0.0.0.0'})
            self.assertEqual('true', environment(root, cfg)['GATEWAY_PUBLIC_REPOSITORY_MAPS'])
            self.assertEqual('false', environment(root, cfg)['GATEWAY_REMOTE_ENGINEERING'])
            save_public_repository_maps(root, False)
            self.assertEqual('false', environment(root, cfg)['GATEWAY_PUBLIC_REPOSITORY_MAPS'])
            self.assertNotIn('public_repository_maps', cfg)

    def test_managed_engine_uses_windows_token_and_returns_to_addon_on_removal(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {}, clear=True):
            env = environment(temp, validate({}))
            backend = GitHubEngineeringBackend(SimpleNamespace(load_mcp_config=lambda: {
                'github-official': {'env': {'GITHUB_TOKEN': 'addon-fixture'}}}))
            with patch.dict(os.environ, env), patch('desktop.github_credentials.read_token', side_effect=['windows-fixture', None]) as credential:
                self.assertEqual('windows-fixture', backend.token())
                self.assertEqual('addon-fixture', backend.token())
                credential.assert_called_with(str(Path(temp).resolve()))
            self.assertNotIn('windows-fixture', env.values())

    @unittest.skipUnless(os.name == 'nt', 'Uses Windows Credential Manager')
    def test_windows_credential_manager_save_replace_and_remove(self):
        from desktop.github_credentials import read_token, remove_token, save_token
        with tempfile.TemporaryDirectory(prefix='GitHub setup ü ') as temp, tempfile.TemporaryDirectory() as other:
            try:
                self.assertIsNone(read_token(temp))
                save_token(temp, 'credential-fixture-one')
                self.assertEqual('credential-fixture-one', read_token(temp))
                self.assertIsNone(read_token(other))
                token = 'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67
                save_token(temp, token)
                self.assertEqual(token, read_token(temp))
            finally:
                remove_token(temp)
            self.assertIsNone(read_token(temp))
            self.assertEqual([], list(Path(temp).iterdir()))

    def test_github_credential_storage_accepts_stateless_tokens_within_windows_blob_limit(self):
        import ctypes
        from desktop.github_credentials import Credential, save_token, token_bytes

        token = 'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67
        self.assertEqual(520, len(token))
        for value in (token, 'ghs_' + 'A' * 36, 'ghp_' + 'A' * 36, 'github_pat_' + 'A_' * 30,
                      'ghs_' + 'A' * (2560 - 4)):
            with self.subTest(length=len(value)):
                self.assertEqual(value.encode('ascii'), token_bytes(value))
        for value in (None, 123, '', 'has space', 'line\nfeed', 'tab\tvalue', 'null\x00value', 'delete\x7f',
                      'unicode-\u00e9', token + '\r\n', 'ghs_' + 'A' * (2561 - 4)):
            with self.subTest(kind=type(value).__name__), self.assertRaises(ValueError):
                token_bytes(value)

        captured, records = [], []
        def write(pointer, flags):
            record = ctypes.cast(pointer, ctypes.POINTER(Credential)).contents
            captured.append(ctypes.string_at(record.CredentialBlob, record.CredentialBlobSize))
            records.append(pointer._obj)
            return True
        with tempfile.TemporaryDirectory() as directory, patch('desktop.github_credentials.windows_credentials',
                return_value=SimpleNamespace(CredWriteW=write)):
            save_token(directory, token)
        self.assertEqual([token.encode('ascii')], captured)
        self.assertEqual(b'\x00' * len(token), ctypes.string_at(records[0].CredentialBlob, records[0].CredentialBlobSize))

    def test_debug_mode_is_explicit_and_persists_only_inside_managed_log_directory(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {'GATEWAY_DEBUG_LOG': '/arbitrary/file', 'GATEWAY_DEBUG_MODE': 'true'}):
            self.assertEqual('false', environment(temp, validate({}), 'secret')['GATEWAY_DEBUG_MODE'])
            cfg = validate({'debug_mode': True})
            env = environment(temp, cfg, 'secret')
            self.assertEqual('true', env['GATEWAY_DEBUG_MODE'])
            self.assertEqual((Path(temp) / 'logs' / 'gateway-debug.jsonl').resolve(), Path(env['GATEWAY_DEBUG_LOG']).resolve())
        with self.assertRaises(ValueError):
            validate({'debug_mode': 'yes'})

    def test_atomic_json_replacement_failure_preserves_last_good_file(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'settings.json'
            atomic_json(path, {'old':True})
            with patch('desktop.configuration.os.replace', side_effect=OSError('disk full')):
                with self.assertRaises(OSError):
                    atomic_json(path, {'old':False})
            self.assertEqual({'old':True}, json.loads(path.read_text()))
            self.assertEqual([path], list(Path(temp).iterdir()))

    def test_control_request_retries_transient_windows_response_sharing_violation(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            response = json.dumps({'id': 'accepted-id', 'accepted': True})
            reads = iter([PermissionError('response is being replaced'), response])

            def read_text(path, *args, **kwargs):
                if path.name == 'response.json':
                    value = next(reads)
                    if isinstance(value, OSError):
                        raise value
                    return value
                return Path.read_text(path, *args, **kwargs)

            with patch('desktop.manager.uuid.uuid4', return_value=SimpleNamespace(hex='accepted-id')), \
                    patch('desktop.manager.Path.read_text', autospec=True, side_effect=read_text), \
                    patch('desktop.manager.StateDirectoryLock.acquire', side_effect=[None, StateDirectoryAlreadyOwned('running')]), \
                    patch('desktop.manager.time.sleep'):
                self.assertEqual({'id': 'accepted-id', 'accepted': True}, request(root, 'restart', timeout=1))


    def test_manager_response_retries_windows_access_denial_with_unchanged_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            path = root / 'response.json'
            atomic_json(path, {'id': 'old', 'accepted': True})
            manager = Supervisor.__new__(Supervisor)
            manager.root = root
            actual_replace = os.replace
            attempts = []
            payload = {'id': 'new', 'accepted': True}

            def transient_replace(source, destination):
                attempts.append(Path(source).read_bytes())
                if len(attempts) <= 2:
                    error = PermissionError(13, 'Windows reader denies replacement')
                    error.winerror = 5
                    raise error
                return actual_replace(source, destination)

            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.replace', side_effect=transient_replace), \
                    patch('desktop.configuration.time.sleep') as sleep:
                manager.respond(payload)
            self.assertEqual(3, len(attempts))
            self.assertEqual(2, sleep.call_count)
            self.assertTrue(all(value == attempts[0] for value in attempts))
            self.assertEqual(payload, json.loads(path.read_text(encoding='utf-8')))
            self.assertEqual([path], list(root.iterdir()))

    def test_manager_response_permanent_windows_denial_preserves_previous_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            path = root / 'response.json'
            old = {'id': 'prior', 'accepted': True}
            atomic_json(path, old)
            manager = Supervisor.__new__(Supervisor)
            manager.root = root
            denied = PermissionError(13, 'Persistent replacement denial')
            denied.winerror = 5
            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.replace', side_effect=denied) as replace, \
                    patch('desktop.configuration.time.sleep') as sleep:
                with self.assertRaises(PermissionError) as caught:
                    manager.respond({'id': 'new', 'accepted': True})
            self.assertIs(denied, caught.exception)
            self.assertEqual(6, replace.call_count)
            self.assertEqual(5, sleep.call_count)
            self.assertEqual(old, json.loads(path.read_text(encoding='utf-8')))
            self.assertEqual([path], list(root.iterdir()))

    def test_settings_preflight_rejects_invalid_origin_without_writing_installation(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/'install';settings=Path(temp)/'chosen.json'
            settings.write_text('{"backend":"http://remote.example"}')
            result=subprocess.run([sys.executable,str(Path(__file__).resolve().parents[1]/'desktop'/'entry.py'),
                'validate-settings','--root',str(root),'--settings-file',str(settings),'--quiet'],capture_output=True,text=True,timeout=10)
            self.assertNotEqual(0,result.returncode)
            self.assertIn('HTTPS',result.stderr)
            self.assertFalse(root.exists())


class ReleaseTests(unittest.TestCase):
    def test_only_newer_stable_compatible_official_digest_assets(self):
        bad = [metadata('15.0.0'), metadata('14.99.0'), metadata(digest=None), metadata(size=0), metadata(browser_download_url='https://evil.example/file')]
        bad += [dict(metadata('15.2.0'), prerelease=True), dict(metadata('15.3.0'), draft=True)]
        self.assertIsNone(releases.choose(bad, '15.0.0'))
        self.assertEqual('15.1.0', releases.choose(bad+[metadata(),metadata('15.1.0')], '15.0.0')['version'])

    def test_gateway16_upgrade_preserves_stable_channel_and_cannot_downgrade(self):
        candidates = [metadata('15.9.0'), metadata('16.0.0'), metadata('16.0.1')]
        self.assertEqual('16.0.1', releases.choose(candidates, '15.0.0')['version'])
        self.assertEqual('16.0.1', releases.choose(candidates, '16.0.0')['version'])
        self.assertIsNone(releases.choose(candidates, '16.0.1'))
        self.assertIsNone(releases.choose([dict(metadata('16.0.2'), prerelease=True)], '16.0.1'))


    def test_v17_update_is_admitted_only_with_official_bounded_digest_metadata(self):
        candidates = [metadata('17.0.0')]
        self.assertEqual('17.0.0', releases.choose(candidates, '16.0.0')['version'])
        self.assertIsNone(releases.choose(candidates, '17.0.0'))
        self.assertIsNone(releases.choose([metadata('17.0.1', digest=None)], '17.0.0'))

    def test_catalog_checks_every_page_and_selects_highest_stable_gateway(self):
        # GitHub may publish an Android release or backport after the newest Gateway.
        session = Mock()
        responses = []
        for items, more in (([metadata('17.0.2')], True), ([metadata('18.2.0')], True),
                            ([metadata('18.1.0'), dict(metadata('19.0.0'), prerelease=True)], False)):
            response = requests.Response()
            response.status_code = 200
            response._content = json.dumps(items).encode()
            response._content_consumed = True
            if more:
                response.headers['Link'] = '<https://other.invalid/>; rel="next"'
            responses.append(response)
        session.get.side_effect = responses
        self.assertEqual('18.2.0', releases.check('17.0.1', session)['version'])
        self.assertEqual([releases.RELEASES_URL, releases.RELEASES_URL + '&page=2', releases.RELEASES_URL + '&page=3'],
                         [call.args[0] for call in session.get.call_args_list])

    def test_latest_missing_digest_reports_incomplete_release_instead_of_current(self):
        session = Mock()
        response = requests.Response()
        response.status_code = 200
        response._content_consumed = True
        response._content = json.dumps([metadata('18.0.1'), metadata('18.0.2', digest=None)]).encode()
        session.get.return_value = response
        with self.assertRaisesRegex(ValueError, 'missing its verified Windows package'):
            releases.check('18.0.0', session)

    def test_rejects_archive_paths_links_case_collisions_and_expansion(self):
        for names in [['../escape'], ['/absolute'], ['a\\b'], ['C:evil'], ['NUL'], ['foo.'], ['a','A'], ['x/../y'], ['a//b']]:
            with self.subTest(names=names), tempfile.TemporaryDirectory() as temp:
                archive = Path(temp)/'update.zip'
                with zipfile.ZipFile(archive, 'w') as zipped:
                    for name in names:
                        info = zipfile.ZipInfo(name)
                        info.filename = name  # Preserve malicious Windows separators in the archive bytes.
                        zipped.writestr(info,b'x')
                with self.assertRaises(ValueError):
                    releases.extract(archive, Path(temp)/'stage')
                self.assertFalse((Path(temp)/'stage').exists())
        with tempfile.TemporaryDirectory() as temp:
            archive = Path(temp)/'update.zip'
            with zipfile.ZipFile(archive,'w') as zipped:
                link = zipfile.ZipInfo('link');link.create_system=3;link.external_attr=0o120777<<16
                zipped.writestr(link,'target')
            with self.assertRaises(ValueError):
                releases.extract(archive, Path(temp)/'stage')
            with zipfile.ZipFile(archive,'w') as zipped:
                zipped.writestr('large',b'01234')
            with patch.object(releases,'MAX_EXPANDED',4), self.assertRaises(ValueError):
                releases.extract(archive,Path(temp)/'stage')

    def test_extraction_and_full_runtime_integrity(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);bundle(root/'original')
            archive=root/'update.zip'
            with zipfile.ZipFile(archive,'w') as zipped:
                for p in (root/'original').iterdir():
                    zipped.write(p,p.name)
            releases.extract(archive,root/'stage')
            self.assertEqual('15.0.1', releases.validate_release(root/'stage')['version'])
            (root/'stage'/'Gateway.exe').write_bytes(b'tampered')
            with self.assertRaises(ValueError):
                releases.validate_release(root/'stage')

    def test_extra_nested_manifest_is_not_exempt_from_hash_inventory(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/'release';bundle(root)
            (root/'nested').mkdir();(root/'nested'/'release.json').write_text('{}')
            with self.assertRaises(ValueError):
                releases.validate_release(root)

    def test_incompatible_state_schema_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)/'release';bundle(root)
            data=json.loads((root/'release.json').read_text());data['stateSchema']=2
            atomic_json(root/'release.json',data)
            with self.assertRaises(ValueError):
                releases.validate_release(root)

    def test_digest_mismatch_deletes_partial_download(self):
        response=Mock(status_code=200,url='https://github.com/valid')
        response.__enter__=Mock(return_value=response);response.__exit__=Mock(return_value=False)
        response.iter_content.return_value=[b'bad']
        session=Mock();session.get.return_value=response
        candidate=releases.choose([metadata(size=3)],'15.0.0')
        with tempfile.TemporaryDirectory() as temp:
            target=Path(temp)/'release.zip'
            with self.assertRaises(ValueError):
                releases.download(candidate,target,session)
            self.assertFalse(target.exists())

    def test_untrusted_redirect_is_rejected_before_contact(self):
        response=Mock(status_code=302,headers={'Location':'http://localhost/private'})
        session=Mock();session.get.return_value=response
        with tempfile.TemporaryDirectory() as temp, self.assertRaises(ValueError):
            releases.download(releases.choose([metadata()],'15.0.0'),Path(temp)/'release.zip',session)
        self.assertEqual(1,session.get.call_count)


class StatusPublicationTests(unittest.TestCase):
    @staticmethod
    def windows_error(code):
        error = PermissionError(13, 'File replacement denied')
        error.winerror = code
        return error

    def test_permanent_failure_after_transient_status_denial_is_not_retried(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'status.json'
            atomic_json(path, {'state': 'running'})
            permanent = OSError(28, 'Disk full')
            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.replace', side_effect=[self.windows_error(32), permanent]) as replace, \
                    patch('desktop.configuration.time.sleep') as sleep:
                with self.assertRaises(OSError) as caught:
                    atomic_json(path, {'state': 'stopped'}, retry_windows_sharing=True)
            self.assertIs(permanent, caught.exception)
            self.assertEqual(2, replace.call_count)
            sleep.assert_called_once()
            self.assertEqual({'state': 'running'}, json.loads(path.read_text()))
            self.assertEqual([path], list(Path(temp).iterdir()))

    def test_fsync_failure_never_attempts_status_publication_or_retry(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'status.json'
            atomic_json(path, {'state': 'running'})
            error = self.windows_error(5)
            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.fsync', side_effect=error), \
                    patch('desktop.configuration.os.replace') as replace, \
                    patch('desktop.configuration.time.sleep') as sleep:
                with self.assertRaises(PermissionError) as caught:
                    atomic_json(path, {'state': 'stopped'}, retry_windows_sharing=True)
            self.assertIs(error, caught.exception)
            replace.assert_not_called()
            sleep.assert_not_called()
            self.assertEqual({'state': 'running'}, json.loads(path.read_text()))
            self.assertEqual([path], list(Path(temp).iterdir()))

    @unittest.skipUnless(os.name == 'nt', 'Requires actual Windows file-sharing semantics')
    def test_windows_reader_release_allows_atomic_status_publication(self):
        import ctypes
        from ctypes import wintypes

        kernel = ctypes.WinDLL('kernel32', use_last_error=True)
        kernel.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID, wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
        kernel.CreateFileW.restype = wintypes.HANDLE
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        kernel.CloseHandle.restype = wintypes.BOOL
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'status.json'
            atomic_json(path, {'state': 'starting'})
            # Share read/write, but deliberately withhold FILE_SHARE_DELETE.
            handle = kernel.CreateFileW(str(path), 0x80000000, 0x1 | 0x2, None, 3, 0x80, None)
            self.assertNotEqual(ctypes.c_void_p(-1).value, handle)
            observed_codes = []
            replace = os.replace

            def publish(source, destination):
                nonlocal handle
                try:
                    return replace(source, destination)
                except OSError as error:
                    observed_codes.append(error.winerror)
                    self.assertEqual({'state': 'starting'}, json.loads(path.read_text()))
                    # Release only after the real OS refusal, then let the
                    # production retry run without a thread-scheduling race.
                    if handle is not None:
                        self.assertTrue(kernel.CloseHandle(handle))
                        handle = None
                    raise

            with patch('desktop.configuration.os.replace', side_effect=publish):
                try:
                    atomic_json(path, {'state': 'running'}, retry_windows_sharing=True)
                finally:
                    if handle is not None:
                        self.assertTrue(kernel.CloseHandle(handle))
            self.assertTrue(observed_codes)
            self.assertTrue(all(code in (5, 32) for code in observed_codes))
            self.assertEqual({'state': 'running'}, json.loads(path.read_text()))
            self.assertEqual([path], list(Path(temp).iterdir()))

    def test_transient_windows_status_lock_reuses_the_synced_payload(self):
        for code in (5, 32):
            with self.subTest(winerror=code), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / 'status.json'
                old, new = {'state': 'rollback'}, {'state': 'running', 'version': VERSION}
                atomic_json(path, old)
                original = path.read_bytes()
                replacement = json.dumps(new, indent=2).encode()
                replace = os.replace
                sources = []

                def locked_replace(source, destination):
                    self.assertEqual(path, destination)
                    self.assertEqual(original, path.read_bytes())
                    self.assertEqual(replacement, source.read_bytes())
                    sources.append(source)
                    if len(sources) <= 2:
                        raise self.windows_error(code)
                    replace(source, destination)

                with patch('desktop.configuration.sys.platform', 'win32'), \
                        patch('desktop.configuration.os.replace', side_effect=locked_replace) as replacement_call, \
                        patch('desktop.configuration.os.fsync', wraps=os.fsync) as sync, \
                        patch('desktop.configuration.time.sleep') as sleep:
                    atomic_json(path, new, retry_windows_sharing=True)
                self.assertEqual(3, replacement_call.call_count)
                self.assertEqual(1, len(set(sources)))
                sync.assert_called_once()
                self.assertEqual([.01, .02], [call.args[0] for call in sleep.call_args_list])
                self.assertEqual(new, json.loads(path.read_text()))
                self.assertEqual([path], list(Path(temp).iterdir()))

    def test_persistent_windows_status_lock_is_bounded_and_preserves_last_file(self):
        for code in (5, 32):
            with self.subTest(winerror=code), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / 'status.json'
                atomic_json(path, {'state': 'rollback'})
                original = path.read_bytes()
                error = self.windows_error(code)
                with patch('desktop.configuration.sys.platform', 'win32'), \
                        patch('desktop.configuration.os.replace', side_effect=error) as replace, \
                        patch('desktop.configuration.time.sleep') as sleep:
                    with self.assertRaises(PermissionError) as raised:
                        atomic_json(path, {'state': 'running'}, retry_windows_sharing=True)
                self.assertIs(error, raised.exception)
                self.assertEqual(6, replace.call_count)
                self.assertEqual([.01, .02, .04, .08, .16], [call.args[0] for call in sleep.call_args_list])
                self.assertEqual(original, path.read_bytes())
                self.assertEqual([path], list(Path(temp).iterdir()))

    def test_other_errors_platforms_and_non_status_writes_do_not_retry(self):
        cases = [
            ('win32', True, OSError(28, 'Disk full')),
            ('win32', True, PermissionError(13, 'No Windows error code')),
            ('win32', True, self.windows_error(19)),
            ('win32', False, self.windows_error(5)),
            ('linux', True, self.windows_error(5)),
        ]
        for platform, enabled, error in cases:
            with self.subTest(platform=platform, enabled=enabled, error=repr(error)), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / ('status.json' if enabled else 'settings.json')
                atomic_json(path, {'previous': True})
                original = path.read_bytes()
                with patch('desktop.configuration.sys.platform', platform), \
                        patch('desktop.configuration.os.replace', side_effect=error) as replace, \
                        patch('desktop.configuration.time.sleep') as sleep:
                    with self.assertRaises(OSError) as raised:
                        atomic_json(path, {'previous': False}, retry_windows_sharing=enabled)
                self.assertIs(error, raised.exception)
                replace.assert_called_once()
                sleep.assert_not_called()
                self.assertEqual(original, path.read_bytes())
                self.assertEqual([path], list(Path(temp).iterdir()))

    def test_supervisor_publishes_state_only_after_the_atomic_replace(self):
        with tempfile.TemporaryDirectory() as temp:
            manager = Supervisor.__new__(Supervisor)
            manager.root = Path(temp)
            manager.status = {'state': 'rollback', 'version': VERSION, 'updatedAt': 1}
            previous = dict(manager.status)
            path = manager.root / 'status.json'
            atomic_json(path, previous)
            error = self.windows_error(5)
            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.replace', side_effect=error), \
                    patch('desktop.configuration.time.sleep'):
                with self.assertRaises(PermissionError):
                    manager.publish(state='running')
            self.assertEqual(previous, manager.status)
            self.assertEqual(previous, json.loads(path.read_text()))
            replace = os.replace
            attempts = []

            def transient_replace(source, destination):
                self.assertEqual(previous, manager.status)
                attempts.append(source)
                if len(attempts) == 1:
                    raise error
                replace(source, destination)

            with patch('desktop.configuration.sys.platform', 'win32'), \
                    patch('desktop.configuration.os.replace', side_effect=transient_replace), \
                    patch('desktop.configuration.time.sleep'):
                manager.publish(state='running')
            self.assertEqual(2, len(attempts))
            self.assertEqual('running', manager.status['state'])
            self.assertEqual(manager.status, json.loads(path.read_text()))
            self.assertEqual([path], list(manager.root.iterdir()))


class UpdateTransactionTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        bundle(self.root/'releases'/'15.0.1')
        atomic_json(self.root/'current.json',{'version':'15.0.0'})
        self.manager=Supervisor.__new__(Supervisor)
        self.manager.status = {'version': '15.0.0', 'state': 'starting'}
        self.manager._request_claimed = self.manager._request_busy = False
        self.manager.root = self.root
        for method in ('stop','backup','spawn','control','publish','discard_failed_start'):
            setattr(self.manager,method,Mock())
        self.manager.log=Mock()
        self.manager.stop.return_value=True
        self.manager.spawn.return_value={'instanceId': 'original-runtime', 'checks':{'backend':'unreachable'}}
        self.manager.control.return_value={'accepted': True, 'service': {'draining': False}}

    def tearDown(self):
        self.temp.cleanup()

    def test_headless_supervisor_collects_dashboard_without_tray_or_notifications(self):
        manager = self.manager
        manager.headless = True
        manager.tray = None
        manager.observer_stop = Mock()
        observer = Mock()
        with patch('desktop.manager.threading.Thread', return_value=observer) as thread:
            manager.start_desktop_observer()
            manager.notify('15.0.1')
            thread.assert_called_once()
        self.assertIsNone(manager.tray)
        self.assertIs(manager.observer_thread, observer)
        observer.start.assert_called_once_with()
        self.assertFalse((self.root / 'notified.json').exists())

    def test_windows_control_file_sharing_failures_preserve_the_request_for_one_dispatch(self):
        path = self.root / 'request.json'
        atomic_json(path, {'action': 'stop', 'id': 'real-stop'})
        with patch('desktop.manager.sys.platform', 'win32'):
            with patch.object(Path, 'read_text', side_effect=PermissionError('busy reader')):
                self.assertEqual((None, None), self.manager.take_control_request())
            with patch.object(Path, 'unlink', side_effect=PermissionError('busy file')):
                self.assertEqual((None, None), self.manager.take_control_request())
            self.assertEqual(('stop', 'real-stop'), self.manager.take_control_request())
            self.assertEqual((None, None), self.manager.take_control_request())

    def test_watchdog_keeps_trying_after_five_crashes_and_records_recovery(self):
        manager = self.manager
        manager.start_desktop_observer = Mock()
        clock = [0.0]
        starts = []
        manager.child = Mock()
        manager.child.poll.return_value = 1

        def boot():
            starts.append(clock[0])
            if 1 < len(starts) <= 7:
                raise RuntimeError('fixture failure')
            if len(starts) == 8:
                manager.child.poll.return_value = None
                atomic_json(self.root / 'request.json', {'action': 'stop', 'id': 'fixture'})
            return 0

        def sleep(seconds):
            clock[0] += seconds

        manager.boot = boot
        manager.respond = Mock()
        with patch('desktop.manager.load', return_value={'update_mode': 'off'}), \
                patch('desktop.manager.time.monotonic', side_effect=lambda: clock[0]), \
                patch('desktop.manager.time.sleep', side_effect=sleep):
            self.assertEqual(0, manager.run())
        self.assertEqual([0, 2, 6, 14, 30, 62, 126, 254], starts)
        self.assertEqual('crash_recovery', manager.startup_reason)
        self.assertTrue(any(call.kwargs.get('recoveryAttempt') == 7 for call in manager.publish.mock_calls))
        manager.respond.assert_called_once_with({'id': 'fixture', 'accepted': True, 'error': 'Active work must finish before restarting'})

    def test_busy_gateway_never_changes_pointer_or_cancels_work(self):
        self.manager.stop.return_value=False
        self.assertFalse(self.manager.activate('15.0.1'))
        self.assertEqual('15.0.0',read_pointer(self.root)['version'])
        self.manager.backup.assert_not_called()

    def test_activation_is_pending_until_new_process_passes_health(self):
        self.assertTrue(self.manager.activate('15.0.1'))
        self.assertTrue(read_pointer(self.root)['pending'])
        self.assertEqual(0,self.manager.boot())
        self.assertEqual('15.0.1',read_pointer(self.root)['version'])
        self.assertNotIn('pending',read_pointer(self.root))
        self.manager.control.assert_called_with('resume')

    def test_gateway16_trial_keeps_v15_state_and_rolls_back_without_erasing_jobs(self):
        bundle(self.root/'releases'/'16.0.0', number='16.0.0')
        state = self.root/'state'; state.mkdir()
        checkpoint = state/'saved-job.json'; checkpoint.write_text('{"job_id":"accepted-job","checkpoint":"VERIFY"}')
        self.assertTrue(self.manager.activate('16.0.0'))
        self.assertEqual('15.0.0', read_pointer(self.root)['previous'])
        self.manager.spawn.side_effect = RuntimeError('candidate did not become healthy')
        self.assertEqual(RESTART, self.manager.boot())
        self.assertEqual('15.0.0', read_pointer(self.root)['version'])
        self.assertEqual('VERIFY', json.loads(checkpoint.read_text())['checkpoint'])
        self.assertEqual('16.0.0', read_pointer(self.root)['failedVersion'])

    def test_unhealthy_candidate_rolls_back_and_blocks_automatic_retry(self):
        self.manager.activate('15.0.1')
        self.manager.spawn.side_effect=RuntimeError('bad runtime')
        self.assertEqual(RESTART,self.manager.boot())
        self.assertEqual({'version':'15.0.0','failedVersion':'15.0.1'},read_pointer(self.root))
        self.manager.spawn.side_effect=None
        self.manager.boot()
        self.assertEqual('15.0.1',read_pointer(self.root)['failedVersion'])

    def test_healthy_rollback_runtime_survives_transient_windows_status_publication_denial(self):
        self.manager.status = {'version': '15.0.0', 'state': 'starting'}
        self.manager.publish = lambda **values: Supervisor.publish(self.manager, **values)
        self.manager.activate('15.0.1')
        self.manager.spawn.side_effect = TimeoutError('candidate health check failed')
        self.assertEqual(RESTART, self.manager.boot())
        self.assertEqual('rollback', json.loads((self.root / 'status.json').read_text())['state'])
        self.manager.spawn.reset_mock(side_effect=True)
        self.manager.control.reset_mock()
        replace = os.replace
        status_attempts = []

        def publish(source, destination):
            if destination == self.root / 'status.json':
                status_attempts.append(source)
                if len(status_attempts) == 1:
                    self.assertEqual('rollback', json.loads(destination.read_text())['state'])
                    raise StatusPublicationTests.windows_error(5)
            return replace(source, destination)

        with patch('desktop.configuration.sys.platform', 'win32'), \
                patch('desktop.configuration.os.replace', side_effect=publish), \
                patch('desktop.configuration.time.sleep'):
            self.assertEqual(0, self.manager.boot())
        self.assertEqual(2, len(status_attempts))
        self.assertEqual(1, len(set(status_attempts)))
        self.manager.spawn.assert_called_once_with('15.0.0')
        self.manager.control.assert_called_once_with('resume')
        status = json.loads((self.root / 'status.json').read_text())
        self.assertEqual('running', status['state'])
        self.assertEqual('15.0.0', status['version'])
        self.assertEqual(status, self.manager.status)
        self.assertEqual('15.0.1', read_pointer(self.root)['failedVersion'])
        self.assertEqual([], list(self.root.glob('*.tmp-*')))

    def test_interrupted_trial_returns_to_previous_before_start(self):
        atomic_json(self.root/'current.json',dict(version='15.0.1',previous='15.0.0',pending=True,attempted=True))
        self.assertEqual(RESTART,self.manager.boot())
        self.assertEqual('15.0.0',read_pointer(self.root)['version'])
        self.manager.spawn.assert_not_called()

    def test_backup_failure_restarts_previous_without_switch(self):
        self.manager.backup.side_effect=OSError('disk full')
        with self.assertRaises(OSError):
            self.manager.activate('15.0.1')
        self.assertEqual('15.0.0',read_pointer(self.root)['version'])
        self.manager.spawn.assert_called_once_with('15.0.0')
        self.manager.control.assert_called_once_with('resume')

    def test_downgrade_is_refused_before_stop(self):
        with self.assertRaises(ValueError):
            self.manager.activate('14.9.0')
        self.manager.stop.assert_not_called()

    def test_windows_locked_request_is_consumed_once_and_preserves_the_next_command(self):
        manager = self.manager
        inbox = self.root / 'request.json'
        atomic_json(inbox, {'action': 'check', 'id': 'first'})
        with patch('desktop.manager.sys.platform', 'win32'), patch.object(Path, 'read_text', side_effect=PermissionError(13, 'sharing')):
            self.assertEqual((None, None), manager.take_control_request())
        atomic_json(inbox, {'action': 'stop', 'id': 'second'})
        self.assertEqual(('check', 'first'), manager.take_control_request())
        self.assertEqual(('stop', 'second'), manager.take_control_request())
        self.assertEqual((None, None), manager.take_control_request())

    def test_new_supervisor_does_not_replay_a_command_claimed_before_a_crash(self):
        atomic_json(self.root / 'request.claimed.json', {'id': 'abandoned', 'action': 'stop'})
        self.assertEqual((None, None), self.manager.take_control_request())
        atomic_json(self.root / 'request.json', {'id': 'new', 'action': 'check'})
        self.assertEqual(('check', 'new'), self.manager.take_control_request())

    def test_stopping_absent_supervisor_does_not_stop_next_launch(self):
        self.assertEqual({'accepted': True, 'supervisorAbsent': True}, request(self.root, 'stop', timeout=1))
        self.assertFalse((self.root/'request.json').exists())


class StopRecoveryTests(unittest.TestCase):
    def manager(self):
        manager=Supervisor.__new__(Supervisor)
        manager.child=Mock();manager.child.poll.return_value=None
        manager.cfg={'shutdown_seconds':10};manager.log=Mock()
        return manager

    def test_lost_prepare_response_restores_admission_without_forcing_stop(self):
        manager=self.manager();manager.control=Mock(side_effect=[requests.Timeout('lost prepare'), {}])
        with self.assertRaises(requests.Timeout):
            manager.stop()
        self.assertEqual(['prepare','resume'],[c.args[0] for c in manager.control.call_args_list])
        manager.child.terminate.assert_not_called()

    def test_lost_shutdown_response_reconciles_exited_child(self):
        manager=self.manager();manager.child.poll.side_effect=[None,0]
        manager.control=Mock(side_effect=[{},requests.ConnectionError('lost shutdown')])
        self.assertTrue(manager.stop())
        self.assertEqual(['prepare','shutdown'],[c.args[0] for c in manager.control.call_args_list])

    def test_shutdown_timeout_restores_admission_and_never_kills(self):
        manager=self.manager();manager.control=Mock(return_value={})
        manager.child.wait.side_effect=subprocess.TimeoutExpired('engine',35)
        with self.assertRaises(subprocess.TimeoutExpired):
            manager.stop()
        manager.control.assert_called_with('resume')
        manager.child.terminate.assert_not_called()


class InstallerStopSmokeTests(unittest.TestCase):
    def test_stop_smoke_retries_matching_refusal_with_original_command_budget(self):
        from desktop import smoke_windows
        clock = [0.0]
        request = Mock(side_effect=[
            smoke_windows.ManagerRequestError({'error': smoke_windows.BUSY_STOP_ERROR}),
            {'accepted': True, 'id': 'confirmed'},
        ])
        with patch.object(smoke_windows, 'request', request), patch('time.monotonic', side_effect=lambda: clock[0]), \
                patch('time.sleep', side_effect=lambda delay: clock.__setitem__(0, clock[0] + delay)):
            self.assertEqual({'accepted': True, 'id': 'confirmed'}, smoke_windows.request_stop_when_idle('fixture'))
        self.assertEqual(2, request.call_count)
        self.assertEqual([50, 49.75], [call.kwargs['timeout'] for call in request.call_args_list])

    def test_stop_smoke_persistent_refusal_keeps_idle_window(self):
        from desktop import smoke_windows
        clock = [0.0]
        request = Mock(side_effect=smoke_windows.ManagerRequestError({'error': smoke_windows.BUSY_STOP_ERROR}))
        with patch.object(smoke_windows, 'request', request), patch('time.monotonic', side_effect=lambda: clock[0]), \
                patch('time.sleep', side_effect=lambda delay: clock.__setitem__(0, clock[0] + delay)):
            with self.assertRaises(smoke_windows.ManagerRequestError):
                smoke_windows.request_stop_when_idle('fixture')
        self.assertEqual(2, clock[0])
        self.assertEqual(8, request.call_count)

    def test_stop_smoke_never_replays_unknown_outcome_or_other_refusal(self):
        from desktop import smoke_windows
        for failure in (TimeoutError('unknown'), smoke_windows.ManagerRequestError({'error': 'Other refusal'})):
            with self.subTest(failure=type(failure)):
                request = Mock(side_effect=failure)
                with patch.object(smoke_windows, 'request', request), patch('time.sleep') as sleep:
                    with self.assertRaises(type(failure)):
                        smoke_windows.request_stop_when_idle('fixture')
                request.assert_called_once()
                sleep.assert_not_called()

    def test_stop_smoke_retains_failure_receipt_before_raising(self):
        from desktop import smoke_windows
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            output = root / 'output'
            child = Mock()
            child.poll.return_value = None
            atomic_json(root / 'status.json', {'state': 'running', 'version': VERSION})
            with patch.object(smoke_windows, 'request_stop_when_idle',
                              side_effect=smoke_windows.ManagerRequestError({'error': smoke_windows.BUSY_STOP_ERROR})):
                with self.assertRaises(AssertionError) as raised:
                    smoke_windows.stop_checked(root, child, 'fixture stop', output)
            self.assertIsInstance(raised.exception.__cause__, smoke_windows.ManagerRequestError)
            child.wait.assert_not_called()
            receipt = json.loads((output / 'smoke-failure.json').read_text(encoding='utf-8'))
            self.assertEqual('fixture stop', receipt['phase'])
            self.assertFalse(receipt['stopAcknowledged'])
            self.assertTrue(receipt['stopRequestRefusedBusy'])
            self.assertEqual('ManagerRequestError', receipt['stopRequestErrorType'])
            self.assertEqual('running', receipt['supervisorState'])


class MaintenanceTests(unittest.TestCase):
    def prepare_when_idle(self, http, url, headers):
        # A resumed engine may be inside a physical repository-maintenance tick.
        # Keep the original two-second budget and wait for the real drain fence.
        deadline = time.monotonic() + 2
        while True:
            remaining = min(2, deadline - time.monotonic())
            self.assertGreater(remaining, 0, 'Engine did not become idle within the preparation budget')
            response = http.post(url, headers=headers, json={'action': 'prepare'}, timeout=remaining)
            if response.status_code == 200:
                self.assertTrue(response.json()['accepted'])
                self.assertTrue(response.json()['service']['draining'])
                return
            self.assertEqual(409, response.status_code)
            self.assertEqual({'error': 'work_in_progress'}, response.json())
            remaining = deadline - time.monotonic()
            if remaining > 0:
                time.sleep(min(.05, remaining))

    def test_prepare_wait_retries_only_busy_then_requires_confirmed_draining(self):
        http = Mock()
        http.post.side_effect = [
            Mock(status_code=409, json=lambda: {'error': 'work_in_progress'}),
            Mock(status_code=200, json=lambda: {'accepted': True, 'service': {'draining': True}})
        ]
        with patch('time.sleep'):
            self.prepare_when_idle(http, 'maintenance', {'X-Gateway-Management': 'test-secret'})
        self.assertEqual(2, http.post.call_count)
        for call in http.post.call_args_list:
            self.assertEqual({'action': 'prepare'}, call.kwargs['json'])
            self.assertGreater(call.kwargs['timeout'], 0)
            self.assertLessEqual(call.kwargs['timeout'], 2)

    def test_prepare_wait_does_not_retry_other_failures_or_accept_unconfirmed_draining(self):
        for status, body in [
            (401, {'error': 'unauthorized'}),
            (409, {'error': 'prepare_required'}),
            (200, {'accepted': False, 'service': {'draining': True}}),
            (200, {'accepted': True, 'service': {'draining': False}})
        ]:
            with self.subTest(status=status, body=body):
                http = Mock()
                http.post.return_value = Mock(status_code=status, json=lambda: body)
                with self.assertRaises(AssertionError):
                    self.prepare_when_idle(http, 'maintenance', {})
                self.assertEqual(1, http.post.call_count)

    def test_prepare_wait_keeps_original_total_budget_when_busy(self):
        clock = [0.0]
        def consume_budget(*args, **kwargs):
            clock[0] += kwargs['timeout']
            return Mock(status_code=409, json=lambda: {'error': 'work_in_progress'})
        http = Mock()
        http.post.side_effect = consume_budget
        with patch('time.monotonic', side_effect=lambda: clock[0]), patch('time.sleep') as sleep:
            with self.assertRaisesRegex(AssertionError, 'preparation budget'):
                self.prepare_when_idle(http, 'maintenance', {})
        self.assertEqual(2, clock[0])
        self.assertEqual(1, http.post.call_count)
        sleep.assert_not_called()

    def test_prepare_does_not_cancel_requests_workers_or_persisted_work(self):
        state=ServiceState();runtime=SimpleNamespace(gateway_draining=False)
        engineering=SimpleNamespace(store=Mock())
        for requests_count, workers, pending in [(1,{},0),(0,{'worker':(threading.Event(),None)},0),(0,{},1)]:
            state.active_requests=requests_count;state.workers=workers
            with patch('v14.maintenance.pending_work',return_value=pending):
                self.assertFalse(prepare(runtime,state,engineering))
            self.assertFalse(state.draining)
            for signal,_ in workers.values():
                self.assertFalse(signal.is_set())
        state.workers={};state.active_requests=0
        with patch('v14.maintenance.pending_work',return_value=0):
            self.assertTrue(prepare(runtime,state,engineering))
        self.assertTrue(runtime.gateway_draining)

    def test_stale_prepare_cannot_redrain_after_resume(self):
        state=ServiceState();runtime=SimpleNamespace(gateway_draining=False)
        generation=state.maintenance_generation
        with state.lock:
            state.maintenance_generation += 1
            state.draining = False
            runtime.gateway_draining = False
        with patch('v14.maintenance.pending_work',return_value=0):
            self.assertFalse(prepare(runtime,state,SimpleNamespace(),generation))
        self.assertFalse(state.draining)
        self.assertFalse(runtime.gateway_draining)

    def test_request_body_in_flight_blocks_prepare_and_accounting_recovers(self):
        async def run():
            state=ServiceState();entered=asyncio.Event();release=asyncio.Event()
            async def receive():
                entered.set();await release.wait()
                return {'type':'http.request','body':b'{}','more_body':False}
            async def app(scope,receive,send):
                await receive()
            async def send(message):
                pass
            guard=LoadGuard(app,Config(),state)
            task=asyncio.create_task(guard({'type':'http','method':'POST','path':'/completion'},receive,send))
            await entered.wait()
            self.assertEqual(1,state.snapshot()['activeRequests'])
            with patch('v14.maintenance.pending_work',return_value=0):
                self.assertFalse(prepare(SimpleNamespace(),state,None))
            release.set();await task
            self.assertEqual(0,state.snapshot()['activeRequests'])
        asyncio.run(run())

    def test_real_engine_local_secret_quiesce_resume_shutdown_with_backend_offline(self):
        root=Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as temp:
            temp=Path(temp)
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
            cfg=validate(dict(port=port,backend='http://127.0.0.1:1',access='tailscale',tailnet_host='pc.tailnet.ts.net',tailnet_user='owner@example.com'))
            env=environment(temp,cfg,'test-secret');env['GATEWAY_START_QUIESCED']='1'
            with (temp/'log').open('w+') as log:
                child=subprocess.Popen([sys.executable,str(root/'gateway.py')],env=env,stdout=log,stderr=subprocess.STDOUT)
                http=requests.Session();http.trust_env=False
                url=f'http://127.0.0.1:{port}/gateway/admin/maintenance';headers={'X-Gateway-Management':'test-secret'}
                try:
                    deadline=time.monotonic()+20
                    while time.monotonic()<deadline:
                        if child.poll() is not None:
                            log.seek(0);self.fail(log.read())
                        try:
                            health=http.get(url,headers=headers,timeout=8)
                            if health.status_code==200:
                                break
                        except requests.RequestException:
                            pass
                        time.sleep(.1)
                    else:
                        log.seek(0);self.fail('Engine startup timed out: ' + log.read())
                    self.assertTrue(health.json()['runtimeHealthy'])
                    self.assertFalse(health.json()['ready'])
                    self.assertTrue(health.json()['service']['draining'])
                    self.assertEqual(401,http.get(url,timeout=2).status_code)
                    self.assertEqual(401,http.get(url,headers=dict(headers,**{'Tailscale-User-Login':'owner@example.com'}),timeout=2).status_code)
                    self.assertEqual(401,http.get(url,headers=dict(headers,Origin=f'http://127.0.0.1:{port}'),timeout=2).status_code)
                    self.assertEqual(200,http.post(url,headers=headers,json={'action':'resume'},timeout=2).status_code)
                    self.assertEqual(409,http.post(url,headers=headers,json={'action':'shutdown'},timeout=2).status_code)
                    self.prepare_when_idle(http,url,headers)
                    self.assertEqual(200,http.post(url,headers=headers,json={'action':'shutdown'},timeout=2).status_code)
                    self.assertEqual(0,child.wait(timeout=15))
                finally:
                    if child.poll() is None:
                        child.terminate();child.wait(timeout=10)


if __name__=='__main__':
    unittest.main()
