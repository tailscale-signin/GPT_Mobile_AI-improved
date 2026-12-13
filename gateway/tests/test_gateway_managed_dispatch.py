"""Credential controls on the managed host and inside the queued MCP call."""
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_github_credential_suspension as fixtures
from desktop import addons


@unittest.skipUnless(os.name == 'posix', 'Requires POSIX owner permissions')
class ManagedPosixTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / 'mcp.json'
        self.key = self.path.parent / '.gateway-credentials' / 'addons.aes256'
        self.document = {'mcpServers': {'example': {'env': {'KEY': 'fixture-private'}}}}
        self.path.write_text(json.dumps(self.document))
        addons.managed_config(self.path)

    def test_migration_reopen_and_disabled_edit_retain_private_credentials(self):
        self.assertEqual(0o600, self.key.stat().st_mode & 0o777)
        self.assertEqual(0o700, self.key.parent.stat().st_mode & 0o777)
        original = self.path.read_bytes()
        self.assertNotIn(b'fixture-private', original)
        addons.managed_config(self.path)
        self.assertEqual(original, self.path.read_bytes())
        document, revision = addons.load_addons(self.path)
        self.assertEqual(self.document, document)
        addons.save_addons(self.path, revision, {'example': False})
        self.assertNotIn(b'fixture-private', self.path.read_bytes())
        self.assertTrue(addons.load_addons(self.path)[0]['mcpServers']['example']['disabled'])
        with self.assertRaises(ValueError):
            addons.save_addons(self.path, revision, {'example': True})

    def test_unavailable_shared_or_substituted_key_never_replaces_the_document(self):
        original = self.path.read_bytes()
        self.key.chmod(0o644)
        with self.assertRaises(ValueError):
            addons.managed_config(self.path)
        self.key.unlink()
        with self.assertRaises(ValueError):
            addons.managed_config(self.path)
        self.assertFalse(self.key.exists())
        alternate = self.path.parent / 'other'
        alternate.write_bytes(b'x' * 32)
        alternate.chmod(0o600)
        self.key.symlink_to(alternate)
        with self.assertRaises(ValueError):
            addons.managed_config(self.path)
        self.assertEqual(original, self.path.read_bytes())

    def test_ciphertext_is_bound_to_exact_path_and_tampering_is_rejected(self):
        copy = self.path.with_name('renamed.json')
        copy.write_bytes(self.path.read_bytes())
        with self.assertRaises(ValueError):
            addons.load_addons(copy)
        document = json.loads(self.path.read_bytes())
        document['payload'] = ('A' if document['payload'][0] != 'A' else 'B') + document['payload'][1:]
        self.path.write_text(json.dumps(document))
        with self.assertRaises(ValueError):
            addons.load_addons(self.path)


class AdmissionTests(fixtures.HostPolicyFixture):
    session = fixtures.MCPCredentialSuspensionTests.session

    def rotate(self):
        self.suspend()
        self.suspend(False)

    def test_queued_mutation_cannot_outlive_a_suspend_resume_cycle(self):
        session = self.session()
        lock = session.call_lock
        rotate = self.rotate

        class PolicyChange:
            def acquire(self, **options):
                rotate()
                return lock.acquire(**options)

            def release(self):
                lock.release()

        with patch.object(session, 'call_lock', PolicyChange()), self.assertRaisesRegex(PermissionError, 'POLICY_CHANGED'):
            session.call('tools/call', {'name': 'create_issue'})
        self.assertEqual([], session.sent)
        self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])
        self.assertEqual({'content': []}, session.call('tools/call', {'name': 'get_me'}))

    def test_resumed_host_withholds_an_old_result_without_claiming_no_write(self):
        session = self.session()
        receive = session._wait_for_response

        def rotated(*args, **kwargs):
            answer = receive(*args, **kwargs)
            self.rotate()
            return answer

        with patch.object(session, '_wait_for_response', rotated), self.assertRaisesRegex(PermissionError, 'POLICY_CHANGED'):
            session.call('tools/call', {'name': 'create_issue'})
        self.assertEqual(1, len(session.sent))
        self.assertEqual('RESPONDED', session.last_failure['dispatchState'])
        self.assertEqual('WITHHELD_AUTHORITY_CHANGED', session.last_failure['outcome'])
        self.assertFalse(session.last_failure['automaticReplay'])
