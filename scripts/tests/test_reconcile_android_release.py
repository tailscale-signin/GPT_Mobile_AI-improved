"""Interrupted Android release readback using the production journal and verifier."""
import hashlib
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_published_release as fixture
import reconcile_android_release as recovery
from release_journal import advance


class InterruptedReleaseTests(unittest.TestCase):
    def setUp(self):
        client = fixture.PublishedReleaseTest()
        client.setUp()
        self.addCleanup(client.doCleanups)
        self.client = client
        self.root = client.root
        client.artifacts.rename(self.root / 'release-artifacts')
        self.reports = self.root / 'build/reports'
        self.selection = self.root, 'owner/repo', fixture.SHA, fixture.TAG
        self.attempt = advance(self.root, 'PREPARED', *self.selection[1:], None)
        advance(self.root, 'CREATE_INTENT', *self.selection[1:], self.attempt)
        self.intent = self.digest(1)
        self.attestations = []

    def digest(self, index):
        return hashlib.sha256(recovery.checkpoint(self.reports, index).read_bytes()).hexdigest()

    def attest(self, command, **options):
        if command == ['gh', '--version']:
            return 'gh version 2.102.0'
        self.assertEqual(['gh', 'attestation', 'verify'], command[:3])
        self.assertIn('owner/repo/.github/workflows/release-build.yml', command)
        self.assertIn('--deny-self-hosted-runners', command)
        for flag in ['--source-digest', '--signer-digest']:
            self.assertEqual(fixture.SHA, command[command.index(flag) + 1])
        self.attestations.append(Path(command[3]).name)
        return '[{"verificationResult":{"verified":true}}]'

    def resume(self, download=None, attest=None, **changes):
        request = dict(root=self.root, repository='owner/repo', source=fixture.SHA, tag=fixture.TAG,
                       signer='b' * 64, release_id=17, attempt=self.attempt, intent_sha256=self.intent)
        request.update(changes)
        # The fixture rejects any API invocation other than exact GET requests.
        with patch.object(recovery.verifier, 'gh_json', self.client.gh_json), \
                patch.object(recovery.verifier.subprocess, 'run', download or self.client.download), \
                patch.object(recovery.verifier.subprocess, 'check_output', attest or self.attest):
            return recovery.recover(**request)

    def publish_intent(self):
        self.assertEqual('UPLOAD_VERIFIED', self.resume())
        self.assertFalse(recovery.checkpoint(self.reports, 3).exists())
        advance(self.root, 'PUBLISH_INTENT', *self.selection[1:], self.attempt)
        self.intent = self.digest(3)

    def test_recover_both_lost_responses_without_replaying_a_github_write(self):
        self.publish_intent()
        self.client.make_published()
        self.assertEqual('PUBLISHED_VERIFIED', self.resume())
        final = json.loads(recovery.checkpoint(self.reports, 4).read_bytes())
        self.assertEqual(self.intent, final['previous'])
        self.assertEqual(17, final['observation']['releaseId'])
        self.assertEqual(sorted(['app.apk', 'app.aab'] * 2), sorted(self.attestations))
        self.assertEqual(8, len(self.client.downloads))
        with self.assertRaisesRegex(ValueError, 'already verified'):
            self.resume()
        self.assertEqual(8, len(self.client.downloads))

    def test_wrong_attempt_signer_repository_or_intent_refuses_before_any_network_read(self):
        for kwargs in [dict(attempt='1'*32), dict(repository='other/repo'), dict(signer='d'*64),
                       dict(intent_sha256='0'*64), dict(release_id=True), dict(source='7'*40), dict(tag='v2')]:
            with self.subTest(kwargs=kwargs), self.assertRaises(ValueError):
                self.resume(**kwargs)
        self.assertFalse(self.client.requests)

    def test_missing_or_changed_journal_cannot_authorize_a_later_checkpoint(self):
        self.publish_intent()
        self.client.requests.clear()
        with self.assertRaises(ValueError):
            self.resume(release_id=18)
        recovery.checkpoint(self.reports, 1).unlink()
        with self.assertRaises(ValueError):
            self.resume()
        self.assertFalse(self.client.requests)

    def test_mismatched_attestation_or_replaced_asset_leaves_publication_unverified(self):
        with self.assertRaises(ValueError):
            self.resume(attest=lambda command, **kw: 'gh version 2.102.0' if command[1] == '--version' else '[]')
        self.assertFalse((self.reports / 'release-upload.json').exists())
        self.publish_intent()
        self.client.make_published()
        self.client.release['assets'][0]['id'] = 300
        self.client.contents[300] = self.client.contents[101]
        with self.assertRaises(ValueError):
            self.resume()
        self.assertFalse((self.reports / 'release-publication.json').exists())
        self.assertFalse(recovery.checkpoint(self.reports, 4).exists())

    def test_out_of_order_publication_never_recovers_a_draft(self):
        self.client.make_published()
        with self.assertRaises(ValueError):
            self.resume()
        self.assertFalse(recovery.checkpoint(self.reports, 2).exists())

    def test_pending_publication_never_reissues_a_write_or_overwrites_a_receipt(self):
        self.publish_intent()
        with self.assertRaisesRegex(ValueError, 'not published'):
            self.resume()
        self.client.make_published()
        receipt = self.reports / 'release-publication.json'
        receipt.write_text('{"previous":true}')
        with self.assertRaisesRegex(ValueError, 'existing receipt'):
            self.resume()
        self.assertEqual('{"previous":true}', receipt.read_text())
        self.assertFalse(recovery.checkpoint(self.reports, 4).exists())

    def test_recover_after_receipt_write_before_checkpoint_without_replacing_original_bytes(self):
        with patch.object(recovery, 'advance', side_effect=InterruptedError('runner exited')):
            with self.assertRaises(InterruptedError):
                self.resume()
        receipt = self.reports / 'release-upload.json'
        original = receipt.read_bytes()
        self.assertFalse(recovery.checkpoint(self.reports, 2).exists())
        self.assertEqual('UPLOAD_VERIFIED', self.resume())
        self.assertEqual(original, receipt.read_bytes())
        self.assertEqual(8, len(self.client.downloads))

    def test_approved_notes_survive_recovery_and_cannot_be_omitted_or_replaced(self):
        notes = self.root / 'release-notes.md'
        notes.write_text('Approved release notes.\n')
        self.client.release['body'] = notes.read_text()
        self.assertEqual('UPLOAD_VERIFIED', self.resume(expected_notes=notes))
        advance(self.root, 'PUBLISH_INTENT', *self.selection[1:], self.attempt)
        self.intent = self.digest(3)
        self.client.make_published()
        with self.assertRaisesRegex(ValueError, 'originally verified'):
            self.resume()
        self.client.release['body'] = 'Another description'
        with self.assertRaisesRegex(ValueError, 'notes'):
            self.resume(expected_notes=notes)
        self.assertFalse(recovery.checkpoint(self.reports, 4).exists())
        self.client.release['body'] = notes.read_text()
        self.assertEqual('PUBLISHED_VERIFIED', self.resume(expected_notes=notes))

    def test_history_is_rechecked_after_remote_asset_reads(self):
        def change(*args, **kwargs):
            self.client.download(*args, **kwargs)
            recovery.checkpoint(self.reports, 1).write_text('{}')
        with self.assertRaises(ValueError):
            self.resume(download=change)
        self.assertFalse((self.reports / 'release-upload.json').exists())
        self.assertFalse(recovery.checkpoint(self.reports, 2).exists())
