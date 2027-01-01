from contextlib import nullcontext
import hashlib
import json
from pathlib import Path
import sys
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering_release_checks import contract, download, verify
from v14.engineering_backend import GitHubEngineeringBackend


class ReleaseChecksTests(unittest.TestCase):
    def test_publication_readback_binds_release_tag_and_binary_digests(self):
        from v14.engineering_release_checks import publication_matches, RELEASE_WORKFLOW
        source = 'b' * 40
        repository = 'owner/repo'
        assets = [{'name': name, 'sha256': 'a' * 64, 'bytes': 123}
                  for name in ('app.apk', 'app.aab')]
        receipt = dict(schemaVersion=1, status='PUBLISHED_VERIFIED', tagState='VERIFIED',
                       assetSourceVerified=True, sourceSha=source, releaseId=12, tag='v1',
                       workflowRun=9, workflowAttempt=2, assets=assets,
                       assetAttestations=[dict(row, sourceSha=source, signerWorkflow=repository + '/' + RELEASE_WORKFLOW,
                                               verification='SIGNATURE_CERTIFICATE_SOURCE_AND_SIGNER_VERIFIED') for row in assets])
        release = dict(id=12, tag_name='v1', draft=False, published_at='2026-12-30T00:00:00Z',
                       assets=[dict(name=row['name'], digest='sha256:' + row['sha256'], size=row['bytes'], state='uploaded')
                               for row in assets])
        run = dict(id=9, run_attempt=2, head_sha=source, status='completed', conclusion='success')
        self.assertTrue(publication_matches(receipt, release, run, source, repository, source))
        self.assertFalse(publication_matches(receipt, dict(release, draft=True), run, source, repository, source))
        self.assertFalse(publication_matches(receipt, release, dict(run, run_attempt=3), source, repository, source))
        self.assertFalse(publication_matches(receipt, release, run, source, repository, 'c' * 40))
        self.assertFalse(publication_matches(receipt, dict(release, assets=release['assets'][:1]), run, source, repository, source))

    def test_normal_settings_round_trip_preserves_release_requirements(self):
        import tempfile
        from desktop import repository_validation as settings
        from desktop.release_checks_dialog import configure
        with tempfile.TemporaryDirectory() as root:
            options = settings.defaults(Path(root), settings.DEFAULT_REPOSITORY)
            before = json.loads(json.dumps(options))
            cfg = {'artifacts': [{'workflow': '.github/workflows/build.yml', 'name': 'package', 'maximum_bytes': 1024}],
                   'installation_checks': [0], 'smoke_checks': [0]}
            configured = configure(options, cfg['artifacts'], [0], [0])
            saved = settings.entry_from_options(configured)
            reloaded = settings.options_for(Path(root), settings.DEFAULT_REPOSITORY, {settings.DEFAULT_REPOSITORY: saved})
            self.assertEqual(cfg, reloaded['post_merge'])
            self.assertEqual(before, options)

    def setUp(self):
        self.body = b'zip fixture bytes'
        self.cfg = {'artifacts': [{'workflow': '.github/workflows/build.yml', 'name': 'package', 'maximum_bytes': 1024}],
                    'installation_checks': [0], 'smoke_checks': [1]}
        self.policy = {'commands': [['install'], ['smoke']], 'post_merge': self.cfg}
        policy_sha = hashlib.sha256(json.dumps(self.policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        self.job = {'id': 'eng_release_fixture', 'revision': 3, 'request': {'repository': 'owner/repo'}, 'data': {'head_sha': 'a' * 40, 'merge_sha': 'b' * 40,
                    'admission': {'policy_sha256': policy_sha, 'post_merge_contract': self.cfg}}}
        self.artifact = {'id': 7, 'name': 'package', 'expired': False, 'created_at': '2026-11-14T02:01:00Z',
                         'digest': 'sha256:' + hashlib.sha256(self.body).hexdigest(), 'size_in_bytes': len(self.body)}
        self.runs = {'.github/workflows/build.yml': {'id': 3, 'run_attempt': 2, 'run_started_at': '2026-11-14T02:00:00Z'}}
        self.backend = SimpleNamespace(root=lambda job: '/repos/owner/repo', paged=Mock(return_value=[self.artifact]),
            token=Mock(return_value='private-fixture-token'), cancellation=lambda job: threading.Event(),
            api=Mock(return_value={'tree': {'sha': 'c' * 40}}),
            github_governor=SimpleNamespace(lease=lambda *args, **kw: nullcontext(), observe=Mock()), record_evidence=Mock(), record_request_start=Mock())
        self.backend.auxiliary_request = lambda job, role, path: GitHubEngineeringBackend.auxiliary_request(
            self.backend, job, role, path)

    def verification(self):
        return patch('v14.engineering_validation.load_policy', return_value=(self.policy, None, None, self.policy['commands'], []))

    def test_download_and_checks_bind_to_merge_and_latest_run_attempt(self):
        with self.verification(), patch('v14.engineering_release_checks.download', return_value=self.body), \
                patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.validate', return_value={'status': 'PASSED'}) as validate:
            result = verify(self.backend, self.job, self.runs)
        self.assertEqual('PASSED', result['artifact_verification'])
        self.assertEqual('PASSED', result['installation_verification'])
        self.assertEqual('PASSED', result['smoke_verification'])
        self.assertFalse(result['device_tested'])
        self.assertEqual(2, result['artifacts'][0]['run_attempt'])
        self.assertEqual([0, 1], [call.kwargs['command_index'] for call in validate.call_args_list])
        for call in validate.call_args_list:
            self.assertEqual('b' * 40, call.args[0]['data']['head_sha'])
            self.assertEqual({'package.zip': self.body}, call.kwargs['artifacts'])

    def test_old_attempt_expired_ambiguous_and_missing_digest_never_pass(self):
        for rows in ([dict(self.artifact, created_at='2026-11-14T01:00:00Z')],
                     [dict(self.artifact, expired=True)], [self.artifact, self.artifact], [dict(self.artifact, digest=None)]):
            with self.subTest(rows=rows), self.verification(), patch('v14.engineering_release_checks.download') as read:
                self.backend.paged.return_value = rows
                self.assertEqual('BLOCKED', verify(self.backend, self.job, self.runs)['status'])
                read.assert_not_called()

    def test_digest_mismatch_and_failed_installation_block_release(self):
        with self.verification(), patch('v14.engineering_release_checks.download', return_value=b'corrupted'):
            self.assertEqual('FAILED', verify(self.backend, self.job, self.runs)['status'])
        with self.verification(), patch('v14.engineering_release_checks.download', return_value=self.body), \
                patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.validate', return_value={'status': 'FAILED'}) as validate:
            result = verify(self.backend, self.job, self.runs)
            self.assertEqual('MERGE_INSTALLATION_CHECK_FAILED', result['reason'])
            self.assertEqual(1, validate.call_count)

    def test_download_drops_credentials_at_signed_storage_and_bounds_bytes(self):
        redirect = Mock(status_code=302, headers={'Location': 'https://fixture.blob.core.windows.net/file?signature=fixture'})
        redirect.__enter__ = Mock(return_value=redirect)
        redirect.__exit__ = Mock(return_value=False)
        storage = Mock(status_code=200, headers={})
        storage.iter_content.return_value = [b'ab', b'cd']
        storage.__enter__ = Mock(return_value=storage)
        storage.__exit__ = Mock(return_value=False)
        with patch('v14.engineering_release_checks.requests.get', side_effect=[redirect, storage]) as get:
            self.assertEqual(b'abcd', download(self.backend, self.job, 7, 4))
            self.assertIn('Authorization', get.call_args_list[0].kwargs['headers'])
            self.assertNotIn('headers', get.call_args_list[1].kwargs)
            self.assertFalse(get.call_args_list[1].kwargs['allow_redirects'])
        with patch('v14.engineering_release_checks.requests.get', side_effect=[redirect, storage]), self.assertRaises(ValueError):
            download(self.backend, self.job, 7, 3)
        redirect.headers['Location'] = 'https://attacker.invalid/file'
        with patch('v14.engineering_release_checks.requests.get', return_value=redirect) as get, self.assertRaises(ValueError):
            download(self.backend, self.job, 7, 4)
        self.assertEqual(1, get.call_count)

    def test_artifact_physical_requests_keep_job_receipts_when_storage_fails(self):
        redirect = Mock(status_code=302, headers={'Location': 'https://fixture.blob.core.windows.net/file?private-signature=fixture'})
        redirect.__enter__ = Mock(return_value=redirect)
        redirect.__exit__ = Mock(return_value=False)
        for storage_failure in (None, requests.Timeout('private-download-detail'), ValueError('private-byte-detail')):
            with self.subTest(failure=type(storage_failure).__name__):
                storage = Mock(status_code=200, headers={})
                storage.__enter__ = Mock(return_value=storage)
                storage.__exit__ = Mock(return_value=False)
                storage.iter_content.return_value = [b'artifact']
                storage.iter_content.side_effect = storage_failure
                self.backend.record_evidence.reset_mock()
                self.backend.record_request_start.reset_mock()
                with patch('v14.engineering_release_checks.requests.get', side_effect=[redirect, storage]):
                    if storage_failure is None:
                        self.assertEqual(b'artifact', download(self.backend, self.job, 7, 10))
                    else:
                        with self.assertRaises(type(storage_failure)) as caught:
                            download(self.backend, self.job, 7, 10)
                        self.assertIs(storage_failure, caught.exception)
                receipts = [call.args[1] for call in self.backend.record_evidence.call_args_list]
                self.assertEqual(['ARTIFACT_REDIRECT', 'ARTIFACT_DOWNLOAD'], [row['request_role'] for row in receipts])
                self.assertEqual([(self.job, row['physical_request_id'], row['request_role'], None) for row in receipts],
                                 [call.args for call in self.backend.record_request_start.call_args_list])
                self.assertEqual([302, 200], [row['status'] for row in receipts])
                self.assertEqual([True, storage_failure is None], [row['success'] for row in receipts])
                self.assertEqual(2, len({row['physical_request_id'] for row in receipts}))
                for row in receipts:
                    self.assertEqual(self.job['id'], row['job_id'])
                    self.assertGreaterEqual(row['transport_and_decode_ms'], 0)
                    self.assertNotIn('result', row)
                text = json.dumps(receipts)
                for private in ('private-signature', 'private-download-detail', 'private-byte-detail', 'private-fixture-token'):
                    self.assertNotIn(private, text)

    def test_invalid_contract_and_changed_policy_do_not_execute(self):
        for change in ({'installation_checks': [True]}, {'smoke_checks': [[]]}, {'artifacts': [{'name': '../escape'}]}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                contract(dict(self.cfg, **change), 2)
        self.policy['commands'].append(['changed'])
        with self.verification(), patch('v14.engineering_release_checks.download') as read:
            self.assertEqual('MERGE_RELEASE_POLICY_CHANGED', verify(self.backend, self.job, self.runs)['reason'])
            read.assert_not_called()


if __name__ == '__main__':
    unittest.main()
