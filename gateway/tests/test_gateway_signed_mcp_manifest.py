import copy
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from v14.signed_mcp_manifest import FIELD, KEY_ENV, SCHEMA, admitted, catalog_digest, signing_payload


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
            with patch.dict(os.environ, {KEY_ENV: self.public_key}), patch.object(runtime, 'MCP_CONFIG_PATH', path), \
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
            with patch.dict(os.environ, {KEY_ENV: self.public_key}), patch.object(runtime, 'MCP_CONFIG_PATH', path), \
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
