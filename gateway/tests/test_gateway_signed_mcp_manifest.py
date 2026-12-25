import copy
import hashlib
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from v14.signed_mcp_manifest import (FIELD, FILES_FIELD, KEY_ENV, REQUIRE_FILES_ENV, SCHEMA,
                                     admitted, catalog_digest, file_digest, guard_files, pinned_files, signing_payload)


class SignedManifestTests(unittest.TestCase):
    def setUp(self):
        self.private_key = Ed25519PrivateKey.generate()
        self.public_key = self.private_key.public_key().public_bytes_raw().hex()
        self.rows = [{'name': 'echo', 'inputSchema': {'type': 'object'}}]
        self.name = 'signed-fixture'
        self.config = {'command': sys.executable, 'args': [str(Path(__file__).with_name('fixture_mcp_server.py')), 'manifest']}
        self.sign(self.rows)

    def sign(self, rows):
        digest = catalog_digest(rows)
        signature = self.private_key.sign(signing_payload(self.name, self.config, digest))
        self.config[FIELD] = {'schema': SCHEMA, 'catalog_sha256': digest, 'signature': signature.hex()}

    @contextmanager
    def connection(self):
        import gateway_v14
        runtime = gateway_v14.runtime
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'mcp.json'
            path.write_text(json.dumps({'mcpServers': {self.name: self.config}}), encoding='utf-8')
            with patch.object(runtime, 'gateway_draining', False), \
                    patch.dict(os.environ, {KEY_ENV: self.public_key}), patch.object(runtime, 'MCP_CONFIG_PATH', path), \
                    patch.object(runtime, 'ALLOWED_MCP_SERVERS', {self.name}), patch.object(runtime, 'mcp_sessions', {}), \
                    patch.dict(runtime.mcp_tool_metadata), patch.object(runtime.gateway_catalogue, 'cache', {}):
                try:
                    yield runtime, path
                finally:
                    for session in list(runtime.mcp_sessions.values()):
                        session.close()

    def test_windows_path_and_handle_timestamps_can_differ_but_each_must_be_stable(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory).resolve() / 'plugin.py'
            path.write_bytes(b'reviewed')
            info = path.stat()

            def observation(timestamp, inode=info.st_ino):
                return SimpleNamespace(st_dev=info.st_dev, st_ino=inode, st_mode=info.st_mode,
                                       st_size=info.st_size, st_mtime_ns=info.st_mtime_ns, st_ctime_ns=timestamp)

            with patch('v14.signed_mcp_manifest.os') as windows:
                windows.name = 'nt'
                windows.fstat.side_effect = [observation(20), observation(20)]
                with patch.object(Path, 'lstat', side_effect=[observation(10), observation(10)]):
                    self.assertEqual((hashlib.sha256(b'reviewed').hexdigest(), 8), file_digest(path))
                for path_after, handle_after in [
                        (observation(11), observation(20)), (observation(10), observation(21)),
                        (observation(10, info.st_ino + 1), observation(20)),
                        (observation(10), observation(20, info.st_ino + 1))]:
                    windows.fstat.side_effect = [observation(20), handle_after]
                    with patch.object(Path, 'lstat', side_effect=[observation(10), path_after]), self.assertRaises(ValueError):
                        file_digest(path)

    def test_replaced_handle_is_rejected_before_reading_even_if_size_and_times_match(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory).resolve() / 'plugin.py'
            path.write_bytes(b'reviewed')
            info = path.stat()
            other = SimpleNamespace(st_dev=info.st_dev, st_ino=info.st_ino + 1, st_mode=info.st_mode,
                                    st_size=info.st_size, st_mtime_ns=info.st_mtime_ns, st_ctime_ns=info.st_ctime_ns)
            with patch('v14.signed_mcp_manifest.os.fstat', return_value=other), self.assertRaisesRegex(ValueError, 'before verification'):
                file_digest(path)

    def test_signed_file_inventory_binds_executable_and_script_bytes_before_spawn(self):
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory).resolve() / 'plugin.py'
            script.write_text(Path(self.config['args'][0]).read_text(), encoding='utf-8')
            self.config['args'][0] = str(script)
            self.config[FILES_FIELD] = pinned_files(self.config, [script])
            self.sign(self.rows)
            with self.connection() as (runtime, _):
                session = runtime.get_mcp_session(self.name)
                script.write_text(script.read_text() + '\n# changed after signing\n', encoding='utf-8')
                with patch.object(runtime.subprocess, 'Popen') as spawn, self.assertRaises(PermissionError):
                    session.call('tools/list', {})
                spawn.assert_not_called()
                self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])
                self.assertIsNone(session.process)

    def test_file_change_revokes_held_session_even_when_size_and_mtime_match(self):
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory).resolve() / 'plugin.py'
            script.write_text(Path(self.config['args'][0]).read_text(), encoding='utf-8')
            self.config['args'][0] = str(script)
            self.config[FILES_FIELD] = pinned_files(self.config, [script])
            self.sign(self.rows)
            with self.connection() as (runtime, _):
                self.assertTrue(runtime.get_all_mcp_tools(True))
                session = runtime.get_mcp_session(self.name)
                params = {'name': 'echo', 'arguments': {}}
                self.assertEqual('OK', session.call('tools/call', params)['content'][0]['text'])
                previous = script.stat()
                script.write_bytes(script.read_bytes().replace(b'OK', b'NO'))
                os.utime(script, ns=(previous.st_atime_ns, previous.st_mtime_ns))
                with self.assertRaises(PermissionError):
                    session.call('tools/call', params)
                self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])

    def test_required_file_policy_rejects_legacy_unsigned_and_unbound_inventories(self):
        with patch.dict(os.environ, {REQUIRE_FILES_ENV: 'true'}):
            with self.assertRaises(PermissionError):
                guard_files(self.config)
            with self.connection() as (runtime, _), self.assertRaises(PermissionError):
                runtime.get_mcp_session(self.name).call('tools/list', {})
        files = pinned_files(self.config, [])
        for value in ({}, {'relative': 'a' * 64}, {next(iter(files)): '0' * 64}):
            with self.subTest(value=value), self.assertRaises(PermissionError):
                guard_files(dict(self.config, signedFiles=value))
        with patch.dict(os.environ, {KEY_ENV: self.public_key}):
            self.assertFalse(admitted(self.name, dict(self.config, signedFiles=files), self.public_key))

    def test_wire_lock_rechecks_signature_after_revocation_without_dispatch_or_circuit_penalty(self):
        with self.connection() as (runtime, path):
            self.assertTrue(runtime.get_all_mcp_tools(True))
            session = runtime.get_mcp_session(self.name)
            session.circuit.failures = 2
            lock, waiting = session.write_lock, threading.Event()
            lock.acquire()
            class ObservedLock:
                def __enter__(self):
                    waiting.set()
                    lock.acquire()
                def __exit__(self, *args):
                    lock.release()
            session.write_lock = ObservedLock()
            with ThreadPoolExecutor(max_workers=1) as executor, patch.object(session, '_wait_for_response') as read:
                future = executor.submit(session.call, 'tools/call', {'name': 'echo'}, absolute_timeout=5)
                try:
                    self.assertTrue(waiting.wait(2))
                    path.write_text(json.dumps({'mcpServers': {}}), encoding='utf-8')
                finally:
                    lock.release()
                with self.assertRaises(PermissionError):
                    future.result(timeout=5)
            read.assert_not_called()
            self.assertEqual('NOT_DISPATCHED', session.last_outcome['dispatchState'])
            self.assertEqual(2, session.circuit.snapshot()['consecutiveFailures'])

    def test_revocation_during_response_withholds_data_and_retains_dispatched_identity(self):
        with self.connection() as (runtime, path):
            self.assertTrue(runtime.get_all_mcp_tools(True))
            session = runtime.get_mcp_session(self.name)
            original = session._wait_for_response
            def revoke_after_response(*args, **kwargs):
                result = original(*args, **kwargs)
                path.write_text(json.dumps({'mcpServers': {}}), encoding='utf-8')
                return result
            prior_calls = session.calls
            with patch.object(session, '_wait_for_response', side_effect=revoke_after_response), \
                    self.assertRaises(PermissionError):
                session.call('tools/call', {'name': 'echo'})
            self.assertEqual(prior_calls + 1, session.calls)
            self.assertEqual('RESPONDED', session.last_outcome['dispatchState'])
            self.assertEqual('WITHHELD_AUTHORITY_CHANGED', session.last_failure['outcome'])
            self.assertFalse(session.last_failure['automaticReplay'])
            self.assertEqual(0, session.circuit.snapshot()['consecutiveFailures'])

    def test_cli_pins_reviewed_files_under_the_same_configuration_signature(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'config').write_text(json.dumps({'mcpServers': {self.name: self.config}}), encoding='utf-8')
            (root / 'tools').write_text(json.dumps(self.rows), encoding='utf-8')
            (root / 'key').write_bytes(self.private_key.private_bytes(serialization.Encoding.PEM,
                serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            cli = Path(__file__).resolve().parents[2] / 'scripts/sign_gateway_mcp_manifest.py'
            result = json.loads(subprocess.check_output([sys.executable, str(cli), '--server', self.name,
                '--config', str(root / 'config'), '--tools', str(root / 'tools'), '--key', str(root / 'key'),
                '--pin-file', self.config['args'][0]]))
            self.config.update({key: result[key] for key in (FILES_FIELD, FIELD)})
            self.assertTrue(admitted(self.name, self.config, self.public_key))
            guard_files(self.config)
            self.assertIn(str(Path(sys.executable).resolve()), self.config[FILES_FIELD])
            self.assertIn(str(Path(self.config['args'][0]).resolve()), self.config[FILES_FIELD])

    def test_signatures_bind_name_configuration_and_catalog_to_host_key(self):
        self.assertTrue(admitted(self.name, self.config, self.public_key))
        self.assertFalse(admitted('renamed', self.config, self.public_key))
        self.assertFalse(admitted(self.name, dict(self.config, cwd='/elsewhere'), self.public_key))
        self.assertFalse(admitted(self.name, self.config, None))
        self.assertFalse(admitted(self.name, self.config, Ed25519PrivateKey.generate().public_key().public_bytes_raw().hex()))
        for field, value in [('catalog_sha256', '0' * 64), ('schema', 'other'), ('signature', 'z' * 128)]:
            altered = copy.deepcopy(self.config)
            altered[FIELD][field] = value
            self.assertFalse(admitted(self.name, altered, self.public_key))
        self.assertFalse(admitted(self.name, {}, self.public_key))
        self.assertFalse(admitted(self.name, {}, ''))
        self.assertTrue(admitted(self.name, {}, None))
        self.assertEqual(catalog_digest(self.rows + [{'name': 'b'}]), catalog_digest([{'name': 'b'}] + self.rows))
        with self.assertRaises(ValueError):
            catalog_digest(self.rows * 2)

    def test_signed_plugin_discovery_dispatch_tamper_and_revocation(self):
        import gateway_v14
        runtime = gateway_v14.runtime
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / 'mcp.json'
            def write():
                path.write_text(json.dumps({'mcpServers': {self.name: self.config}}), encoding='utf-8')
            write()
            with patch.object(runtime, 'gateway_draining', False), \
                    patch.dict(os.environ, {KEY_ENV: self.public_key}), patch.object(runtime, 'MCP_CONFIG_PATH', path), \
                    patch.object(runtime, 'ALLOWED_MCP_SERVERS', {self.name}), patch.dict(runtime.mcp_tool_metadata):
                def close_fixture():
                    with runtime.mcp_sessions_lock:
                        session = runtime.mcp_sessions.pop(self.name, None)
                    if session is not None:
                        session.close()
                self.addCleanup(close_fixture)
                params = {'name': 'echo', 'arguments': {}}
                with self.assertRaises(PermissionError):
                    runtime.mcp_call(self.name, 'tools/call', params)
                definitions = runtime.get_all_mcp_tools(True)
                self.assertIn(self.name + '_echo', [row['function']['name'] for row in definitions])
                self.assertEqual('OK', runtime.mcp_call(self.name, 'tools/call', params)['content'][0]['text'])
                with self.assertRaises(PermissionError):
                    runtime.mcp_call(self.name, 'tools/call', dict(params, name='unlisted'))
                self.sign([dict(self.rows[0], description='signed but absent from the server')])
                write()
                self.assertNotIn(self.name + '_echo', [row['function']['name'] for row in runtime.get_all_mcp_tools(True)])
                with self.assertRaises(PermissionError):
                    runtime.mcp_call(self.name, 'tools/call', params)
                del self.config[FIELD]
                write()
                self.assertNotIn(self.name, runtime.load_mcp_config())
                with self.assertRaisesRegex(RuntimeError, 'Unknown MCP server'):
                    runtime.get_mcp_session(self.name)

    def test_cli_signed_connection_rechecks_held_session_and_catalogue_freshness(self):
        import gateway_v14
        runtime = gateway_v14.runtime
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / 'mcp.json'
            path.write_text(json.dumps({'mcpServers': {self.name: self.config}}))
            (root / 'tools').write_text(json.dumps(self.rows))
            (root / 'key').write_bytes(self.private_key.private_bytes(serialization.Encoding.PEM,
                serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            cli = Path(__file__).resolve().parents[2] / 'scripts/sign_gateway_mcp_manifest.py'
            result = json.loads(subprocess.check_output([sys.executable, str(cli), '--server', self.name,
                '--config', str(path), '--tools', str(root / 'tools'), '--key', str(root / 'key')]))
            self.assertEqual(self.public_key, result['public_key'])
            self.assertEqual(self.config[FIELD], result[FIELD])
            with patch.object(runtime, 'gateway_draining', False), \
                    patch.dict(os.environ, {KEY_ENV: self.public_key}), patch.object(runtime, 'MCP_CONFIG_PATH', path), \
                    patch.object(runtime, 'ALLOWED_MCP_SERVERS', {self.name}), patch.object(runtime, 'mcp_sessions', {}), \
                    patch.dict(runtime.mcp_tool_metadata), patch.object(runtime.gateway_catalogue, 'cache', {}):
                session = runtime.get_mcp_session(self.name)
                self.addCleanup(session.close)
                params = {'name': 'echo', 'arguments': {}}
                with self.assertRaises(PermissionError):
                    session.call('tools/call', params)
                self.assertIsNone(session.process)
                self.assertTrue(runtime.get_all_mcp_tools(True))
                self.assertEqual('OK', session.call('tools/call', params)['content'][0]['text'])
                # Make the observation explicitly stale rather than relying on the
                # wall-clock/monotonic resolution between adjacent calls (notably Windows).
                catalogue = runtime.gateway_catalogue
                key = catalogue.key(self.name, self.config)
                with catalogue.lock:
                    cached = catalogue.cache[key]
                    catalogue.cache[key] = (cached[0] - 1, *cached[1:])
                with patch.object(catalogue, 'ttl', 0), self.assertRaises(PermissionError):
                    session.call('tools/call', params)
                path.write_text(json.dumps({'mcpServers': {}}))
                with self.assertRaises(PermissionError):
                    session.call('tools/call', params)
