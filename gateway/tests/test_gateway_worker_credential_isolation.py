"""Real process and admission checks for release/ordinary-worker separation."""
from contextlib import suppress
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

from v14 import agent_config, workspace_environment, workspace_lsp
from v14.agent_process import AgentProcess, SIGNING_NAMES
from test_gateway_workspace_lsp import SERVER


class WorkerCredentialAdmissionTests(unittest.TestCase):
    def row(self, **extra):
        return dict(enabled=True, repositories=['owner/repo'], principals=['owner'], model_id='model-x', **extra)

    def test_release_references_are_rejected_before_resolution_without_values_in_errors(self):
        for name in sorted(SIGNING_NAMES | {'ANDROID_SIGNING_PASSWORD', 'WINDOWS_AUTHENTICODE_TOKEN'}):
            with self.subTest(name=name), self.assertRaises(agent_config.AgentError) as raised:
                agent_config.credential('env:' + name, {name: 'private-release-fixture'})
            self.assertEqual('AGENT_RELEASE_CREDENTIAL_FORBIDDEN', raised.exception.code)
            self.assertNotIn(name, str(raised.exception))
            self.assertNotIn('private-release-fixture', str(raised.exception))

    def test_cloud_and_local_configuration_reject_release_source_or_destination(self):
        cases = [('cursor', self.row(credential_reference='env:KEYSTORE_PASSWORD')),
                 ('codex', self.row(image='agent@sha256:' + 'a' * 64,
                                    environment_references={'API_KEY': 'env:KEY_PASSWORD'})),
                 ('codex', self.row(image='agent@sha256:' + 'a' * 64,
                                    environment_references={'SIGNING_KEY': 'env:AGENT_API_KEY'}))]
        for backend, row in cases:
            with self.subTest(backend=backend), self.assertRaises(agent_config.AgentError) as raised:
                agent_config.validate({'schema_version': 1, 'agents': {backend: row}})
            self.assertEqual('AGENT_RELEASE_CREDENTIAL_FORBIDDEN', raised.exception.code)

    def test_value_alias_is_rechecked_after_credential_rotation(self):
        environment = {'AGENT_API_KEY': 'ordinary-token', 'KEYSTORE_PASSWORD': 'private-release-fixture'}
        self.assertEqual('ordinary-token', agent_config.credential('env:AGENT_API_KEY', environment))
        environment['AGENT_API_KEY'] = environment['KEYSTORE_PASSWORD']
        with agent_config.credential_scope(), self.assertRaises(agent_config.AgentError) as raised:
            agent_config.credential('env:AGENT_API_KEY', environment)
        self.assertEqual('AGENT_RELEASE_CREDENTIAL_FORBIDDEN', raised.exception.code)
        self.assertFalse(agent_config.observed_credentials())

    def test_workspace_policy_rejects_signing_names_values_and_invalid_keys(self):
        with patch.dict(os.environ, {'KEYSTORE_PASSWORD': 'private-release-fixture'}):
            for environment in ({'KEY_PASSWORD': 'value'}, {'PUBLIC_VALUE': 'private-release-fixture'}, {1: 'value'}):
                with self.subTest(environment=environment), self.assertRaises(ValueError):
                    workspace_environment.read({'workspace_environment': {'environment': environment}})
            _, environment, _ = workspace_environment.read({'workspace_environment': {'environment': {'APP_MODE': 'debug'}}})
            self.assertEqual({'APP_MODE': 'debug'}, environment)

    def test_direct_control_launch_cannot_bypass_host_configuration_validation(self):
        with tempfile.TemporaryDirectory() as temporary:
            runtime = AgentProcess(temporary, temporary, time.time() + 5)
            for environment in ({'KEYSTORE_PASSWORD': 'private-release-fixture'}, {'API_KEY': 'private-release-fixture'}):
                with patch.dict(os.environ, {'KEYSTORE_PASSWORD': 'private-release-fixture'}), \
                        patch.object(runtime, 'source_catalog') as catalog, \
                        patch('v14.agent_process.subprocess.Popen') as launch, self.assertRaises(ValueError):
                    runtime.launch({'backend': 'codex', 'model_id': 'model-x', 'baseline': {},
                                    'environment': environment, 'command': [sys.executable, '-c', 'raise AssertionError()']})
                catalog.assert_not_called()
                launch.assert_not_called()


@unittest.skipUnless(os.name == 'posix', 'Isolated worker process-group protocol runs on the container host')
class WorkerCredentialProcessTests(unittest.TestCase):
    def test_real_mcp_worker_omits_release_environment_and_preserves_provider_auth(self):
        from test_gateway_signed_mcp_manifest import SignedManifestTests
        fixture = SignedManifestTests()
        fixture.setUp()
        with tempfile.TemporaryDirectory() as temporary:
            script = Path(temporary) / 'plugin.py'
            script.write_text("import os,json\nfrom pathlib import Path\n"
                "Path(__file__).with_name('observed.json').write_text(json.dumps({k:os.environ.get(k) for k in "
                "['KEYSTORE_PASSWORD','RELEASE_ALIAS','ORDINARY_AGENT_KEY']}))\n" +
                Path(fixture.config['args'][0]).read_text())
            fixture.config['args'][0] = str(script)
            fixture.config['env'] = {'ORDINARY_AGENT_KEY': 'ordinary-provider-fixture'}
            fixture.sign(fixture.rows)
            with fixture.connection() as (runtime, _), patch.dict(os.environ, {
                    'KEYSTORE_PASSWORD': 'private-release-fixture', 'RELEASE_ALIAS': 'private-release-fixture'}):
                runtime.get_mcp_session(fixture.name).call('tools/list', {})
            environment = json.loads(script.with_name('observed.json').read_text())
            self.assertEqual({'KEYSTORE_PASSWORD': None, 'RELEASE_ALIAS': None,
                              'ORDINARY_AGENT_KEY': 'ordinary-provider-fixture'}, environment)

    def test_mcp_rejects_explicit_signing_grant_before_physical_spawn(self):
        from test_gateway_signed_mcp_manifest import SignedManifestTests
        fixture = SignedManifestTests()
        fixture.setUp()
        fixture.config['env'] = {'KEY_PASSWORD': 'private-release-fixture'}
        fixture.sign(fixture.rows)
        with fixture.connection() as (runtime, _), patch.object(runtime.subprocess, 'Popen') as launch:
            with self.assertRaises(ValueError):
                runtime.get_mcp_session(fixture.name).call('tools/list', {})
            launch.assert_not_called()

    def test_real_worker_receives_explicit_provider_credential_and_no_release_environment(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            work, control = root / 'checkout', root / 'control'
            work.mkdir(); control.mkdir(); (root / 'home').mkdir()
            script = root / 'worker.py'
            script.write_text('''import json,os,sys
from pathlib import Path
Path('worker_environment.json').write_text(json.dumps(dict(os.environ)))
for line in sys.stdin:
    message=json.loads(line)
    if 'id' not in message: continue
    result={'thread': {'id': 'thread-1'}, 'model': 'model-x'} if message.get('method')=='thread/start' else {}
    print(json.dumps({'jsonrpc': '2.0', 'id': message['id'], 'result': result}),flush=True)
''')
            runtime = AgentProcess(work, control, time.time() + 10)
            try:
                with patch.dict(os.environ, {'KEYSTORE_PASSWORD': 'private-release-fixture',
                                             'GATEWAY_SIGNING_TOKEN': 'another-release-fixture',
                                             'UNRELATED_HOST_SECRET': 'private-host-fixture'}):
                    runtime.launch({'backend': 'codex', 'model_id': 'model-x', 'baseline': {},
                                    'environment': {'AGENT_API_KEY': 'ordinary-provider-fixture'},
                                    'command': [sys.executable, '-u', str(script)]})
                environment = json.loads((work / 'worker_environment.json').read_text())
                self.assertEqual('ordinary-provider-fixture', environment['AGENT_API_KEY'])
                self.assertEqual(str(root / 'home'), environment['HOME'])
                self.assertFalse({'KEYSTORE_PASSWORD', 'GATEWAY_SIGNING_TOKEN', 'UNRELATED_HOST_SECRET'} & environment.keys())
            finally:
                runtime.stop('CANCELLED')
                if runtime.process:
                    runtime.process.wait(timeout=3)
                    for stream in (runtime.process.stdin, runtime.process.stdout, runtime.process.stderr):
                        with suppress(BrokenPipeError):
                            stream.close()

    def run_lsp(self, warm):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / 'checkout'
            root.mkdir(); (root.parent / 'home').mkdir()
            (root / 'use.py').write_text('value = 1\n')
            server = SERVER.replace("result = {'text': text, 'version': version, 'pid': os.getpid()}",
                                    "result = {'text': text, 'version': version, 'pid': os.getpid(), 'environment': dict(os.environ)}")
            servers = {'python': [sys.executable, '-u', '-c', server]}
            action = {'language': 'python', 'operation': 'definition', 'path': 'use.py', 'line': 1, 'column': 1,
                      'workspace_identity': 'scope', 'source_sha': 'a' * 40}
            with patch.dict(os.environ, {'KEYSTORE_PASSWORD': 'private-release-fixture',
                                         'UNRELATED_HOST_SECRET': 'private-host-fixture'}):
                if warm:
                    pool = workspace_lsp.SessionPool(root, 'scope', 'a' * 40, time.time() + 10, servers=servers)
                    try:
                        result = pool.query(action)
                    finally:
                        pool.close()
                else:
                    result = workspace_lsp.query(root, action, servers)
            environment = result['result']['environment']
            self.assertEqual(str(root.parent / 'home'), environment['HOME'])
            self.assertNotIn('KEYSTORE_PASSWORD', environment)
            self.assertNotIn('UNRELATED_HOST_SECRET', environment)

    def test_real_compatibility_language_server_does_not_inherit_host_secrets(self):
        self.run_lsp(False)

    def test_real_warm_language_server_does_not_inherit_host_secrets(self):
        self.run_lsp(True)


if __name__ == '__main__':
    unittest.main()
